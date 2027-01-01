package dev.mrpauk.spicyplayer;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Поиск и загрузка аудио с YouTube прямо с телефона (без ПК, yt-dlp и ffmpeg).
 *
 * Используется внутренний InnerTube API YouTube (тот же, что у приложения YouTube):
 *  - POST https://www.youtube.com/youtubei/v1/search   — поиск роликов (compactVideoRenderer);
 *  - POST https://www.youtube.com/youtubei/v1/player   — получение прямых ссылок на аудио-дорожки
 *    (adaptiveFormats, mimeType audio/mp4 — это AAC в контейнере fMP4, itag 140, ~130 кбит/с; играется
 *    MediaPlayer'ом как есть, конвертация не нужна);
 *  - скачивание — кусками по 512 КБ через HTTP Range: цельный поток YouTube режет до ~30 КБ/с, а свежие
 *    range-запросы отдаются на полной скорости (~5 МБ/с).
 *
 * Клиент — VISIONOS (Apple Vision Pro): отдаёт ссылки без шифрования сигнатуры; запасной — ANDROID_VR.
 * Часть роликов без visitorData отвечает «Sign in to confirm you're not a bot» — visitorData берём из
 * ответа поиска и передаём в контексте и заголовком X-Goog-Visitor-Id.
 *
 * Логика выбора ролика (score, стоп-слова, допуск по длительности) — порт прежнего tools/sync_full.py.
 */
public final class YouTubeAudio {

    private static final String TAG = "SpicyPlayer";
    private static final String SEARCH_URL = "https://www.youtube.com/youtubei/v1/search?prettyPrint=false";
    private static final String MUSIC_SEARCH_URL = "https://music.youtube.com/youtubei/v1/search?prettyPrint=false";
    private static final String PLAYER_URL = "https://www.youtube.com/youtubei/v1/player?prettyPrint=false";
    private static final int CHUNK = 512 * 1024;
    private static final long VISITOR_TTL_MS = 30 * 60 * 1000L;
    /** Допуск длительности: точное совпадение с версией Spotify (текст синхронизирован под неё). */
    private static final double DUR_EXACT_SEC = 2.5;

    private YouTubeAudio() {}

    // ------------------------------------------------------------------ модели

    public static final class Cand {
        public String id = "";
        public String title = "";
        public String channel = "";
        public int durSec = 0;
        /** Альбомный трек из каталога YouTube Music (ATV): та же версия, что в стриминге. */
        public boolean atv = false;
        /** Доп. метаданные кандидата (SoundCloud: publisher_metadata.artist). */
        public String meta = "";
        /** SoundCloud: число прослушиваний — лёгкий тай-брейк при равном счёте. */
        public long plays = 0;
    }

    public static final class Stream {
        public String url = "";
        public String mime = "";
        public String ua = "";
        public long size = 0;
        public int itag = 0;
        public int durMs = 0;
    }

    public interface Progress {
        void onProgress(int pct);
    }

    /** Ссылка на аудио протухла (403/410) или сервер отдал файл целиком вместо диапазона. */
    public static final class UrlExpiredException extends IOException {
        public UrlExpiredException(String m) { super(m); }
    }

    /** Не удалось получить аудио-поток (ролик недоступен, бот-проверка, нет mp4-дорожки). */
    public static final class NoStreamException extends IOException {
        public NoStreamException(String m) { super(m); }
    }

    // ------------------------------------------------------------------ InnerTube-клиенты

    private static final class Client {
        final String name, version, ua, make, model, osName, osVer;
        final int num, sdk;
        Client(String name, String version, String ua, String make, String model, String osName, String osVer, int num, int sdk) {
            this.name = name; this.version = version; this.ua = ua; this.make = make; this.model = model;
            this.osName = osName; this.osVer = osVer; this.num = num; this.sdk = sdk;
        }
    }

    private static final Client VISIONOS = new Client(
            "VISIONOS", "1.02",
            "Mozilla/5.0 (Macintosh; Intel Mac OS X 15_7_3) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/26.0 Safari/605.1.15",
            "Apple", "RealityDevice17,1", "visionOS", "26.5.23O471", 101, 0);
    private static final Client ANDROID_VR = new Client(
            "ANDROID_VR", "1.65.10",
            "com.google.android.apps.youtube.vr.oculus/1.65.10 (Linux; U; Android 12L; eureka-user Build/SQ3A.220605.009.A1) gzip",
            "Oculus", "Quest 3", "Android", "12L", 28, 32);
    private static final Client WEB_REMIX = new Client(
            "WEB_REMIX", "1.20240101.01.00",
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36",
            "", "", "", "", 67, 0);
    private static final Client[] CLIENTS = { VISIONOS, ANDROID_VR };

    private static volatile String visitorData = "";
    private static volatile long visitorAt = 0;
    /** Экономия места (как в Spotify Normal/Low): предпочитать ~48 кбит/с HE-AAC (itag 139) вместо ~128 кбит/с (itag 140). */
    private static volatile boolean economyQuality = false;

    public static void setEconomyQuality(boolean on) {
        economyQuality = on;
    }

    public static boolean isEconomyQuality() {
        return economyQuality;
    }

    // ------------------------------------------------------------------ HTTP

    private static String readAll(InputStream in) throws IOException {
        try (InputStream is = in) {
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            byte[] buf = new byte[16384];
            int n;
            while ((n = is.read(buf)) > 0) bo.write(buf, 0, n);
            return new String(bo.toByteArray(), StandardCharsets.UTF_8);
        }
    }

    private static JSONObject post(String url, JSONObject body, Client cl) throws IOException {
        return post(url, body, cl, "https://www.youtube.com");
    }

    private static JSONObject post(String url, JSONObject body, Client cl, String origin) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        try {
            c.setConnectTimeout(8000);
            c.setReadTimeout(12000);
            c.setRequestMethod("POST");
            c.setDoOutput(true);
            c.setRequestProperty("Content-Type", "application/json");
            c.setRequestProperty("User-Agent", cl.ua);
            c.setRequestProperty("X-Youtube-Client-Name", String.valueOf(cl.num));
            c.setRequestProperty("X-Youtube-Client-Version", cl.version);
            c.setRequestProperty("Origin", origin);
            c.setRequestProperty("Accept-Language", "en-US,en;q=0.9");
            String vd = visitorData;
            if (vd != null && !vd.isEmpty()) c.setRequestProperty("X-Goog-Visitor-Id", vd);
            byte[] out = body.toString().getBytes(StandardCharsets.UTF_8);
            c.setFixedLengthStreamingMode(out.length);
            try (OutputStream os = c.getOutputStream()) {
                os.write(out);
            }
            int code = c.getResponseCode();
            if (code != 200) {
                String err = "";
                try {
                    InputStream es = c.getErrorStream();
                    if (es != null) err = readAll(es);
                } catch (Throwable ignored) {}
                throw new IOException("HTTP " + code + (err.isEmpty() ? "" : " " + err.substring(0, Math.min(120, err.length()))));
            }
            return new JSONObject(readAll(c.getInputStream()));
        } catch (IOException e) {
            throw e;
        } catch (Throwable t) {
            throw new IOException("ответ YouTube не разобран: " + t);
        } finally {
            c.disconnect();
        }
    }

    private static JSONObject clientJson(Client cl) throws Exception {
        JSONObject o = new JSONObject();
        o.put("clientName", cl.name);
        o.put("clientVersion", cl.version);
        o.put("userAgent", cl.ua);
        o.put("deviceMake", cl.make);
        o.put("deviceModel", cl.model);
        o.put("osName", cl.osName);
        o.put("osVersion", cl.osVer);
        if (cl.sdk > 0) o.put("androidSdkVersion", cl.sdk);
        o.put("hl", "en");
        o.put("gl", "US");
        if (!visitorData.isEmpty()) o.put("visitorData", visitorData);
        return o;
    }

    private static void rememberVisitor(JSONObject resp) {
        try {
            JSONObject rc = resp.optJSONObject("responseContext");
            String vd = rc == null ? "" : rc.optString("visitorData", "");
            if (!vd.isEmpty()) {
                visitorData = vd;
                visitorAt = System.currentTimeMillis();
            }
        } catch (Throwable ignored) {}
    }

    private static void ensureVisitor() {
        if (!visitorData.isEmpty() && System.currentTimeMillis() - visitorAt < VISITOR_TTL_MS) return;
        try {
            JSONObject body = new JSONObject();
            body.put("context", new JSONObject().put("client", clientJson(VISIONOS)));
            body.put("query", "music");
            JSONObject j = post(SEARCH_URL, body, VISIONOS);
            rememberVisitor(j);
        } catch (Throwable ignored) {}
    }

    /** Сбросить visitorData: при массовых запросах YouTube начинает резать скачивание (403 после 1 МБ) —
     *  с новым visitorData лимит снимается. Следующий запрос сам получит новый. */
    public static void refreshVisitor() {
        visitorData = "";
        visitorAt = 0;
    }

    // ------------------------------------------------------------------ поиск

    /** Поиск роликов YouTube; возвращает кандидатов (videoId, название, канал, длительность). */
    public static List<Cand> search(String query) throws IOException {
        ensureVisitor();
        JSONObject body = new JSONObject();
        try {
            body.put("context", new JSONObject().put("client", clientJson(VISIONOS)));
            body.put("query", query);
        } catch (Exception e) {
            throw new IOException("запрос не собран: " + e);
        }
        JSONObject j = post(SEARCH_URL, body, VISIONOS);
        rememberVisitor(j);
        List<Cand> out = new ArrayList<>();
        collect(j, out);
        return out;
    }

    private static void collect(Object o, List<Cand> out) {
        if (o instanceof JSONObject) {
            JSONObject j = (JSONObject) o;
            JSONObject v = j.optJSONObject("compactVideoRenderer");
            if (v == null) v = j.optJSONObject("videoRenderer");
            if (v != null) {
                Cand c = parseCand(v);
                if (!c.id.isEmpty()) out.add(c);
            }
            JSONArray names = j.names();
            if (names != null) {
                for (int i = 0; i < names.length(); i++) {
                    String k = names.optString(i, "");
                    if ("compactVideoRenderer".equals(k) || "videoRenderer".equals(k)) continue;
                    collect(j.opt(k), out);
                }
            }
        } else if (o instanceof JSONArray) {
            JSONArray a = (JSONArray) o;
            for (int i = 0; i < a.length(); i++) collect(a.opt(i), out);
        }
    }

    private static Cand parseCand(JSONObject v) {
        Cand c = new Cand();
        c.id = v.optString("videoId", "");
        c.title = textOf(v.optJSONObject("title"));
        c.channel = firstNonEmpty(
                textOf(v.optJSONObject("longBylineText")),
                textOf(v.optJSONObject("shortBylineText")),
                textOf(v.optJSONObject("ownerText")));
        c.durSec = parseDur(textOf(v.optJSONObject("lengthText")));
        return c;
    }

    private static String firstNonEmpty(String... a) {
        for (String s : a) if (s != null && !s.isEmpty()) return s;
        return "";
    }

    /** Текст из {"simpleText": ...} или {"runs":[{"text":...}, ...]}. */
    private static String textOf(JSONObject o) {
        if (o == null) return "";
        String s = o.optString("simpleText", "");
        if (!s.isEmpty()) return s;
        JSONArray runs = o.optJSONArray("runs");
        if (runs == null) return "";
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < runs.length(); i++) {
            JSONObject r = runs.optJSONObject(i);
            if (r != null) sb.append(r.optString("text", ""));
        }
        return sb.toString();
    }

    /** "3:03" → 183, "1:02:03" → 3723, иначе 0. */
    static int parseDur(String s) {
        if (s == null) return 0;
        s = s.trim();
        if (s.isEmpty()) return 0;
        String[] p = s.split(":");
        try {
            int sec = 0;
            for (String x : p) {
                String d = x.replaceAll("[^0-9]", "");
                if (d.isEmpty()) return 0;
                sec = sec * 60 + Integer.parseInt(d);
            }
            return sec;
        } catch (Throwable t) {
            return 0;
        }
    }

    // ------------------------------------------------------------------ поиск в YouTube Music (альбомные треки)

    /**
     * Поиск в каталоге YouTube Music (клиент WEB_REMIX). Возвращает только альбомные треки
     * (musicVideoType = MUSIC_VIDEO_TYPE_ATV, «Композиция») — это те же студийные версии, что в Spotify:
     * обычный поиск YouTube вместо них часто отдаёт клипы/лайвы/радио-версии с другой структурой
     * (из-за этого текст песни «съезжал»: у «Грабли» куплет 2 в клипе на 16 с раньше, чем в стриминге).
     */
    public static List<Cand> searchMusic(String query) throws IOException {
        ensureVisitor();
        JSONObject body = new JSONObject();
        try {
            JSONObject cl = new JSONObject();
            cl.put("clientName", WEB_REMIX.name);
            cl.put("clientVersion", WEB_REMIX.version);
            cl.put("hl", "ru");
            cl.put("gl", "RU");
            body.put("context", new JSONObject().put("client", cl));
            body.put("query", query);
        } catch (Exception e) {
            throw new IOException("запрос не собран: " + e);
        }
        JSONObject j = post(MUSIC_SEARCH_URL, body, WEB_REMIX, "https://music.youtube.com");
        List<Cand> out = new ArrayList<>();
        collectMusic(j, out);
        return out;
    }

    private static void collectMusic(Object o, List<Cand> out) {
        if (o instanceof JSONObject) {
            JSONObject j = (JSONObject) o;
            JSONObject it = j.optJSONObject("musicResponsiveListItemRenderer");
            if (it != null) {
                Cand c = parseMusicItem(it);
                if (c != null && !c.id.isEmpty()) out.add(c);
            }
            JSONArray names = j.names();
            if (names != null) {
                for (int i = 0; i < names.length(); i++) {
                    String k = names.optString(i, "");
                    if ("musicResponsiveListItemRenderer".equals(k)) continue;
                    collectMusic(j.opt(k), out);
                }
            }
        } else if (o instanceof JSONArray) {
            JSONArray a = (JSONArray) o;
            for (int i = 0; i < a.length(); i++) collectMusic(a.opt(i), out);
        }
    }

    private static Cand parseMusicItem(JSONObject it) {
        try {
            JSONObject overlay = it.optJSONObject("overlay");
            JSONObject o2 = overlay == null ? null : overlay.optJSONObject("musicItemThumbnailOverlayRenderer");
            JSONObject content = o2 == null ? null : o2.optJSONObject("content");
            JSONObject play = content == null ? null : content.optJSONObject("musicPlayButtonRenderer");
            JSONObject pe = play == null ? null : play.optJSONObject("playNavigationEndpoint");
            JSONObject we = pe == null ? null : pe.optJSONObject("watchEndpoint");
            if (we == null) return null;
            String vid = we.optString("videoId", "");
            if (vid.isEmpty()) return null;
            JSONObject cfg = we.optJSONObject("watchEndpointMusicSupportedConfigs");
            JSONObject mc = cfg == null ? null : cfg.optJSONObject("watchEndpointMusicConfig");
            String type = mc == null ? "" : mc.optString("musicVideoType", "");
            if (!"MUSIC_VIDEO_TYPE_ATV".equals(type)) return null;
            JSONArray cols = it.optJSONArray("flexColumns");
            Cand c = new Cand();
            c.id = vid;
            c.atv = true;
            if (cols != null && cols.length() > 0) {
                JSONObject col = cols.optJSONObject(0);
                JSONObject r = col == null ? null : col.optJSONObject("musicResponsiveListItemFlexColumnRenderer");
                c.title = textOf(r == null ? null : r.optJSONObject("text"));
            }
            String sub = "";
            if (cols != null && cols.length() > 1) {
                JSONObject col = cols.optJSONObject(1);
                JSONObject r = col == null ? null : col.optJSONObject("musicResponsiveListItemFlexColumnRenderer");
                sub = textOf(r == null ? null : r.optJSONObject("text"));
            }
            // «Композиция • Noize MC» → исполнители после •
            int dot = sub.indexOf('•');
            String artists = dot >= 0 ? sub.substring(dot + 1).trim() : sub.trim();
            c.channel = artists.isEmpty() ? "" : artists + " - Topic";
            return c;
        } catch (Throwable t) {
            return null;
        }
    }

    /** Длительность ролика в секундах (videoDetails.lengthSeconds) через player; 0 — не удалось. */
    public static int durationOf(String videoId) {
        for (Client cl : CLIENTS) {
            try {
                JSONObject body = new JSONObject();
                body.put("context", new JSONObject().put("client", clientJson(cl)));
                body.put("videoId", videoId);
                body.put("contentCheckOk", true);
                body.put("racyCheckOk", true);
                JSONObject j = post(PLAYER_URL, body, cl);
                JSONObject vd = j.optJSONObject("videoDetails");
                if (vd != null) {
                    int len = vd.optInt("lengthSeconds", 0);
                    if (len > 0) return len;
                }
            } catch (Throwable ignored) {}
        }
        return 0;
    }

    // ------------------------------------------------------------------ потоки

    /** Получить прямой аудио-поток (audio/mp4) для ролика. */
    public static Stream resolve(String videoId) throws IOException {
        ensureVisitor();
        String lastErr = null;
        for (Client cl : CLIENTS) {
            JSONObject j;
            try {
                JSONObject body = new JSONObject();
                body.put("context", new JSONObject().put("client", clientJson(cl)));
                body.put("videoId", videoId);
                body.put("contentCheckOk", true);
                body.put("racyCheckOk", true);
                j = post(PLAYER_URL, body, cl);
            } catch (Exception e) {
                lastErr = e.getMessage();
                continue;
            }
            JSONObject ps = j.optJSONObject("playabilityStatus");
            String status = ps == null ? "" : ps.optString("status", "");
            if (!"OK".equals(status)) {
                lastErr = ps == null ? ("статус " + status) : ps.optString("reason", status);
                continue;
            }
            JSONObject sd = j.optJSONObject("streamingData");
            JSONArray af = sd == null ? null : sd.optJSONArray("adaptiveFormats");
            if (af == null) {
                lastErr = "нет потоков";
                continue;
            }
            Stream best = null;
            int bestScore = -1;
            for (int i = 0; i < af.length(); i++) {
                JSONObject f = af.optJSONObject(i);
                if (f == null) continue;
                String mime = f.optString("mimeType", "");
                String url = f.optString("url", "");
                if (!mime.startsWith("audio/") || url.isEmpty()) continue;
                boolean mp4 = mime.contains("mp4");
                if (!mp4) continue;   // webm/opus не берём: сохраняем как .m4a и играем MediaPlayer'ом
                int itag = f.optInt("itag", 0);
                int br = f.optInt("bitrate", 0);
                int score;
                if (economyQuality) {
                    // Предпочитаем itag 139 (~48 кбит/с HE-AAC), иначе самый лёгкий audio/mp4.
                    score = (itag == 139 ? 100000 : 0) - br / 1000;
                } else {
                    score = (itag == 140 ? 100000 : 0) + br / 1000;
                }
                if (score > bestScore) {
                    bestScore = score;
                    Stream s = new Stream();
                    s.url = url;
                    s.mime = mime;
                    s.ua = cl.ua;
                    s.size = f.optLong("contentLength", 0);
                    s.itag = itag;
                    s.durMs = f.optInt("approxDurationMs", 0);
                    best = s;
                }
            }
            if (best != null) return best;
            lastErr = "нет аудио-дорожки mp4";
        }
        throw new NoStreamException(lastErr == null || lastErr.isEmpty() ? "не удалось получить аудио" : lastErr);
    }

    /**
     * Скачать поток в файл part кусками по 512 КБ (HTTP Range).
     * Бросает UrlExpiredException, если ссылка протухла — тогда поток надо получить заново (resolve).
     */
    public static void download(Stream s, File part, Progress cb) throws IOException {
        if (s.size <= 0) {
            plainDownload(s, part, cb);
            return;
        }
        long total = s.size;
        android.util.Log.i(TAG, "yt download start: itag=" + s.itag + " size=" + total + " host=" + hostOf(s.url));
        try (FileOutputStream out = new FileOutputStream(part)) {
            long pos = 0;
            while (pos < total) {
                long end = Math.min(total - 1, pos + CHUNK - 1);
                long expect = end - pos + 1;
                int attempt = 0;
                while (true) {
                    attempt++;
                    HttpURLConnection c = null;
                    try {
                        String reqUrl = (attempt == 2)
                                ? (s.url + (s.url.contains("?") ? "&" : "?") + "range=" + pos + "-" + end)
                                : s.url;
                        c = (HttpURLConnection) new URL(reqUrl).openConnection();
                        c.setConnectTimeout(10000);
                        c.setReadTimeout(20000);
                        c.setRequestProperty("User-Agent", s.ua);
                        if (attempt != 2) c.setRequestProperty("Range", "bytes=" + pos + "-" + end);
                        int code = c.getResponseCode();
                        if (code == 403 || code == 410) {
                            String body = "";
                            try { InputStream es = c.getErrorStream(); if (es != null) body = readAll(es); } catch (Throwable ignored) {}
                            body = body.replace('\n', ' ');
                            android.util.Log.w(TAG, "yt chunk pos=" + pos + " try=" + attempt + " HTTP " + code + " msg=" + c.getResponseMessage()
                                    + " body=" + body.substring(0, Math.min(200, body.length())));
                            if (attempt < 2) {
                                c.disconnect();
                                try { Thread.sleep(600L); } catch (InterruptedException ie) { throw new IOException("отменено"); }
                                continue;
                            }
                            throw new UrlExpiredException("HTTP " + code);
                        }
                        if (code == 200 && pos > 0 && attempt != 2) throw new UrlExpiredException("сервер отдал файл целиком");
                        if (code != 206 && code != 200) throw new IOException("HTTP " + code);
                        long written = 0;
                        try (InputStream in = c.getInputStream()) {
                            byte[] buf = new byte[32768];
                            int n;
                            while (written < expect && (n = in.read(buf)) > 0) {
                                int take = (int) Math.min(n, expect - written);
                                out.write(buf, 0, take);
                                written += take;
                                if (cb != null) {
                                    int pct = (int) Math.min(100, (pos + written) * 100 / total);
                                    cb.onProgress(pct);
                                }
                            }
                        } finally {
                            c.disconnect();
                        }
                        if (written <= 0) throw new IOException("пустой ответ");
                        pos += written;
                        break;
                    } catch (UrlExpiredException e) {
                        if (c != null) c.disconnect();
                        throw e;
                    } catch (IOException e) {
                        if (c != null) c.disconnect();
                        if (attempt >= 4) throw new IOException("кусок " + pos + ": " + e.getMessage());
                        try { Thread.sleep(500L * attempt); } catch (InterruptedException ie) { throw new IOException("отменено"); }
                    }
                }
            }
        }
    }

    private static String hostOf(String url) {
        try {
            return new URL(url).getHost();
        } catch (Throwable t) {
            return "?";
        }
    }

    private static void plainDownload(Stream s, File part, Progress cb) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(s.url).openConnection();
        try {
            c.setConnectTimeout(15000);
            c.setReadTimeout(30000);
            c.setRequestProperty("User-Agent", s.ua);
            int code = c.getResponseCode();
            if (code == 403 || code == 410) throw new UrlExpiredException("HTTP " + code);
            if (code != 200) throw new IOException("HTTP " + code);
            long cl = c.getContentLengthLong();
            long got = 0;
            try (InputStream in = c.getInputStream(); FileOutputStream out = new FileOutputStream(part)) {
                byte[] buf = new byte[32768];
                int n;
                while ((n = in.read(buf)) > 0) {
                    out.write(buf, 0, n);
                    got += n;
                    if (cb != null && cl > 0) cb.onProgress((int) Math.min(100, got * 100 / cl));
                }
            }
            if (cb != null) cb.onProgress(100);
        } finally {
            c.disconnect();
        }
    }

    // ------------------------------------------------------------------ выбор ролика (порт бывшего sync_full.py)

    private static final String[] BAD_WORDS = {
            "cover", "кавер", "live", "концерт", "remix", "ремикс", "slowed", "nightcore",
            "karaoke", "караоке", "instrumental", "инструментал", "минус", "минусовка", "acapella", "акапелла", "reaction",
            "реакция", "8d", "bass boosted", "sped up", "speed up", "mashup", "топ ", "top 100",
            "teaser", "тизер", "бэкстейдж", "бекстейдж", "backstage", "making of", "фрагмент",
            "отрывок", "snippet", "gta", "mods", "unofficial", "неофициальн", "акустика", "acoustic",
            "пародия", "parody", "прикол", "prank",
            // разборы/обучение/переводы — на трек «Грабли» без них попадал ролик «На пианино, Synthesia»,
            // на «Чайлдфри» — «(инструментал)», на «Монополию» — «Текст песни» с чужим звуком
            "пианино", "piano", "synthesia", "tutorial", "туториал", "урок", "уроки", "разбор", "табы", "таб ", "аккорды",
            "как играть", "гитара", "гитаре", "guitar", "drum", "барабаны", "metallica", "оркестр", "хор", "перевод",
            "на украинском", "українською", "диско-версия", "mood", "deep house", "phonk",
            "нейро", "ai cover", "голосами", "на русском", "озвучка"
    };
    private static final String[] GOOD_CHANNELS = { "topic", "official", "официальн", "records", "music", "musicvideo" };
    private static final String[] GOOD_TITLE_WORDS = { "официальное видео", "официальный", "official", "премьера", "премьера песни", "клип" };

    static String norm(String s) {
        if (s == null) return "";
        s = s.toLowerCase(Locale.ROOT);
        s = Normalizer.normalize(s, Normalizer.Form.NFKC);
        s = s.replaceAll("\\(.*?\\)|\\[.*?\\]", " ");
        s = s.replaceAll("[^\\p{L}\\p{N}_\\s]", " ");
        return s.replaceAll("\\s+", " ").trim();
    }

    /** То же, но без вырезания скобок: «Капитан Америка (Не берёт трубу)» — скобки часть названия. */
    static String normFull(String s) {
        if (s == null) return "";
        s = s.toLowerCase(Locale.ROOT);
        s = Normalizer.normalize(s, Normalizer.Form.NFKC);
        s = s.replaceAll("[^\\p{L}\\p{N}_\\s]", " ");
        return s.replaceAll("\\s+", " ").trim();
    }

    /**
     * Название только из букв/цифр — для поисковых запросов: «сумасшедшая ⊥____⊥» → «сумасшедшая».
     * С символами вроде ⊥____⊥ поиск YouTube возвращает 0 результатов, хотя сам ролик есть.
     */
    static String searchTitle(String s) {
        if (s == null) return "";
        String r = Normalizer.normalize(s, Normalizer.Form.NFKC);
        r = r.replaceAll("[^\\p{L}\\p{N}\\s]+", " ");
        return r.replaceAll("\\s+", " ").trim();
    }

    /** Есть ли в тексте ролика стоп-слово, которого нет в названии самого трека. */
    static boolean hasBadWord(String textLower, String rawTrackTitle) {
        String rawT = rawTrackTitle == null ? "" : rawTrackTitle.toLowerCase(Locale.ROOT);
        for (String w : BAD_WORDS) {
            if (hasWord(textLower, w) && !hasWord(rawT, w)) return true;
        }
        return false;
    }

    private static boolean hasWord(String text, String w) {
        w = w.trim();
        if (w.isEmpty()) return false;
        if (w.contains(" ")) return text.contains(w);
        return Pattern.compile("(?<![a-zа-я0-9ё])" + Pattern.quote(w) + "(?![a-zа-я0-9ё])").matcher(text).find();
    }

    static Set<String> words(String s) {
        Set<String> out = new HashSet<>();
        if (s == null) return out;
        for (String w : s.split(" ")) if (!w.isEmpty()) out.add(w);
        return out;
    }

    static int common(Set<String> a, Set<String> b) {
        int n = 0;
        for (String w : a) if (b.contains(w)) n++;
        return n;
    }

    /** Транслитерация кириллицы в латиницу: «Монеточка» → «monetochka», «Король и Шут» → «korol i shut». */
    static String translitRuToLat(String s) {
        if (s == null || s.isEmpty()) return "";
        StringBuilder sb = new StringBuilder(s.length() * 2);
        for (int i = 0; i < s.length(); i++) {
            char ch = s.charAt(i);
            switch (ch) {
                case 'а': sb.append('a'); break;
                case 'б': sb.append('b'); break;
                case 'в': sb.append('v'); break;
                case 'г': sb.append('g'); break;
                case 'д': sb.append('d'); break;
                case 'е': sb.append('e'); break;
                case 'ё': sb.append('e'); break;
                case 'ж': sb.append("zh"); break;
                case 'з': sb.append('z'); break;
                case 'и': sb.append('i'); break;
                case 'й': sb.append('y'); break;
                case 'к': sb.append('k'); break;
                case 'л': sb.append('l'); break;
                case 'м': sb.append('m'); break;
                case 'н': sb.append('n'); break;
                case 'о': sb.append('o'); break;
                case 'п': sb.append('p'); break;
                case 'р': sb.append('r'); break;
                case 'с': sb.append('s'); break;
                case 'т': sb.append('t'); break;
                case 'у': sb.append('u'); break;
                case 'ф': sb.append('f'); break;
                case 'х': sb.append('h'); break;
                case 'ц': sb.append("ts"); break;
                case 'ч': sb.append("ch"); break;
                case 'ш': sb.append("sh"); break;
                case 'щ': sb.append("shch"); break;
                case 'ъ': case 'ь': break;
                case 'ы': sb.append('y'); break;
                case 'э': sb.append('e'); break;
                case 'ю': sb.append("yu"); break;
                case 'я': sb.append("ya"); break;
                case 'і': case 'ї': sb.append('i'); break;
                case 'є': sb.append('e'); break;
                case 'ґ': sb.append('g'); break;
                default: sb.append(ch);
            }
        }
        return sb.toString();
    }

    /** Фонетическая нормализация для сравнения латинской транслитерации Spotify с кириллицей YouTube. */
    static String normPhonetic(String s) {
        String t = translitRuToLat(normFull(s));
        if (t.isEmpty()) return "";
        t = t.replace("shch", "s").replace("sch", "s").replace("sh", "s").replace("ch", "c")
                .replace("zh", "j").replace("kh", "h").replace("ph", "f").replace("ck", "k")
                .replace("qu", "k").replace("tz", "ts").replace("x", "ks").replace("w", "v")
                .replace("oo", "u").replace("ee", "i").replace("iy", "y").replace("ij", "y")
                .replace("yi", "y").replace("ey", "y").replace("ya", "a").replace("ia", "a")
                .replace("yu", "u").replace("iu", "u").replace("ye", "e").replace("ie", "e")
                .replace("y", "i");
        StringBuilder sb = new StringBuilder(t.length());
        char prev = 0;
        for (int i = 0; i < t.length(); i++) {
            char c = t.charAt(i);
            if (c != prev || c == ' ') sb.append(c);
            prev = c;
        }
        return sb.toString().replaceAll("\\s+", " ").trim();
    }

    /** Проверка совпадения исполнителя (с учётом кириллица↔латиница транслитерации и всех соавторов). */
    static double artistMatchScore(String titleFull, String ch, String trackArtists) {
        if (trackArtists == null || trackArtists.trim().isEmpty()) return 1.0;
        String hayRaw = titleFull + " " + ch;
        String hayTr = normPhonetic(hayRaw);
        Set<String> hayWordsTr = words(hayTr);
        String[] parts = trackArtists.split(",");
        double best = 0.0;
        for (String p : parts) {
            String aRaw = norm(p);
            if (aRaw.isEmpty()) continue;
            if (titleFull.contains(aRaw) || ch.contains(aRaw)) return 1.0;
            String aTr = normPhonetic(aRaw);
            if (!aTr.isEmpty() && (hayTr.contains(aTr) || (aTr.length() >= 4 && hayTr.replace(" ", "").contains(aTr.replace(" ", ""))))) {
                return 1.0;
            }
            Set<String> aw = words(aTr);
            if (!aw.isEmpty()) {
                int hit = common(aw, hayWordsTr);
                if (hit > 0) {
                    best = Math.max(best, (double) hit / aw.size());
                } else if (aTr.length() >= 5) {
                    // Небольшой запас на нестандартную транслитерацию (напр. Dolphin/Delfin, Aria/Ariya)
                    for (String hw : hayWordsTr) {
                        if (hw.length() < 4) continue;
                        if (editDist(aTr, hw) <= (aTr.length() >= 7 ? 2 : 1)) {
                            best = Math.max(best, 0.85);
                            break;
                        }
                    }
                }
            }
        }
        return best;
    }

    private static int editDist(String a, String b) {
        int n = a.length(), m = b.length();
        if (Math.abs(n - m) > 2) return 9;
        int[] prev = new int[m + 1];
        int[] cur = new int[m + 1];
        for (int j = 0; j <= m; j++) prev[j] = j;
        for (int i = 1; i <= n; i++) {
            cur[0] = i;
            for (int j = 1; j <= m; j++) {
                int cost = a.charAt(i - 1) == b.charAt(j - 1) ? 0 : 1;
                cur[j] = Math.min(Math.min(cur[j - 1] + 1, prev[j] + 1), prev[j - 1] + cost);
            }
            int[] tmp = prev; prev = cur; cur = tmp;
        }
        return prev[m];
    }

    static double scoreCandidate(Cand c, String trackTitle, String trackArtists, long durationMs) {
        String rawTitle = c.title == null ? "" : c.title.toLowerCase(Locale.ROOT);
        String rawCh = c.channel == null ? "" : c.channel.toLowerCase(Locale.ROOT);
        String title = norm(c.title);
        String titleFull = normFull(c.title);
        String tTitle = norm(trackTitle);
        String tFull = normFull(trackTitle);
        String artistMain = trackArtists == null ? "" : trackArtists;
        int ci = artistMain.indexOf(", ");
        if (ci > 0) artistMain = artistMain.substring(0, ci);
        String tArtist = norm(artistMain);
        String ch = norm(c.channel);
        String low = rawTitle + " " + rawCh;
        String rawT = trackTitle == null ? "" : trackTitle.toLowerCase(Locale.ROOT);
        for (String w : BAD_WORDS) {
            if (hasWord(low, w) && !hasWord(rawT, w)) return -100.0;
        }
        // Релевантность названия обязательна: без неё ролик с другим треком того же исполнителя и той же
        // длины («Valentin Strykalo - Topic — Я бью женщин и детей» вместо «Ебашь, Альбина») набирал больше
        // баллов, чем нужный ролик. Сравниваем и по полному названию: скобки — часть названия
        // («Капитан Америка (Не берёт трубу)»).
        double trel = 0;
        Set<String> tw = words(tFull);
        if (!tw.isEmpty()) trel = (double) common(tw, words(titleFull)) / tw.size();
        if (trel < 1.0 && !tFull.isEmpty()) {
            Set<String> twp = words(normPhonetic(tFull));
            Set<String> cwp = words(normPhonetic(titleFull));
            if (!twp.isEmpty()) trel = Math.max(trel, (double) common(twp, cwp) / twp.size());
        }
        if (!tTitle.isEmpty() && title.contains(tTitle)) trel = 1.0;
        boolean candInTrack = !titleFull.isEmpty() && tFull.contains(titleFull);
        if (trel < 0.5 && !candInTrack) return -100.0;
        double s = trel >= 0.999 ? 6.0 : 4.0 * trel;
        if (!tArtist.isEmpty()) {
            double am = artistMatchScore(titleFull, ch, trackArtists);
            // Строгий фильтр исполнителя: никогда не включаем чужой/NN трек с тем же названием (напр. MONATIK вместо Монеточки)
            if (am <= 0.0) return -100.0;
            s += (am >= 0.999 ? 4.0 : 3.0 * am);
        }
        for (String g : GOOD_CHANNELS) {
            if (ch.contains(g)) { s += 2; break; }
        }
        if (ch.contains("topic")) s += 3;
        for (String g : GOOD_TITLE_WORDS) {
            if (rawTitle.contains(g)) { s += 2; break; }
        }
        if (c.atv) s += 3;   // альбомный трек YouTube Music — та же студийная версия, что в Spotify
        double exp = durationMs / 1000.0;
        if (c.durSec > 0 && exp > 25) {
            double diff = Math.abs(c.durSec - exp);
            double wide = exp > 60 ? Math.max(20.0, exp * 0.06) : Math.max(8.0, exp * 0.3);
            if (diff <= DUR_EXACT_SEC) s += 8;
            else if (diff <= 5.0) s += 5;
            else if (diff <= 10.0) s += 2;
            else if (diff <= wide) { /* допускаем, но без бонуса */ }
            else return -100.0;
        }
        return s;
    }

    /** 0 — длительность точно как у трека Spotify (под неё синхронизирован текст), 1 — близко, 2 — далеко/неизвестно. */
    static int durTier(int durSec, double exp) {
        if (durSec <= 0 || exp <= 25) return 2;
        double d = Math.abs(durSec - exp);
        if (d <= DUR_EXACT_SEC) return 0;
        if (d <= 6.0) return 1;
        return 2;
    }

    private static boolean hasExact(List<Cand> pool, double exp) {
        for (Cand c : pool) if (durTier(c.durSec, exp) == 0) return true;
        return false;
    }

    /**
     * Кандидаты: сначала точное совпадение длительности (tier 0), потом счёт, потом близость длительности.
     * Допуск по длительности: длинные треки max(20 с, 6 %), короткие max(8 с, 30 %).
     */
    static List<Cand> pickCandidates(List<Cand> entries, final String title, final String artists, final long durationMs, int limit) {
        final double exp = durationMs / 1000.0;
        final double tol = exp > 60 ? Math.max(20.0, exp * 0.06) : (exp > 25 ? Math.max(8.0, exp * 0.3) : -1);
        List<Cand> ok = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (Cand e : entries) {
            if (e == null || e.id.isEmpty() || seen.contains(e.id)) continue;
            seen.add(e.id);
            if (tol > 0 && e.durSec > 0 && Math.abs(e.durSec - exp) > tol) continue;
            if (scoreCandidate(e, title, artists, durationMs) >= 4) ok.add(e);
        }
        Collections.sort(ok, new Comparator<Cand>() {
            @Override
            public int compare(Cand x, Cand y) {
                int tx = durTier(x.durSec, exp), ty = durTier(y.durSec, exp);
                if (tx != ty) return tx - ty;
                double sx = scoreCandidate(x, title, artists, durationMs), sy = scoreCandidate(y, title, artists, durationMs);
                if (sx != sy) return sx > sy ? -1 : 1;
                double dx = x.durSec > 0 ? Math.abs(x.durSec - exp) : 9999;
                double dy = y.durSec > 0 ? Math.abs(y.durSec - exp) : 9999;
                return dx < dy ? -1 : (dx > dy ? 1 : 0);
            }
        });
        return new ArrayList<>(ok.subList(0, Math.min(limit, ok.size())));
    }

    /**
     * Найти подходящие ролики. Сначала YouTube Music (альбомные треки ATV — та же студийная версия, что в
     * стриминге; длительность совпадает с треком Spotify, а значит текст не съезжает), затем обычный поиск
     * YouTube как запасной вариант (если альбомного трека нет или он не отдаёт поток, напр. age-restricted).
     * Возвращает до 3 кандидатов: точные по длительности первыми.
     */
    public static List<Cand> findCandidates(String title, String artists, long durationMs) {
        String t = title == null ? "" : title.trim();
        String a = artists == null ? "" : artists;
        int ci = a.indexOf(", ");
        if (ci > 0) a = a.substring(0, ci);
        a = a.trim();
        // «чистое» название без символов/эмодзи — отдельные запросы (см. searchTitle)
        String st = searchTitle(t);
        double exp = durationMs / 1000.0;
        List<Cand> pool = new ArrayList<>();
        Set<String> seen = new HashSet<>();

        // 1) YouTube Music: альбомные треки (ATV)
        LinkedHashSet<String> musicQueries = new LinkedHashSet<>();
        if (!a.isEmpty()) addQuery(musicQueries, a + " " + t);
        addQuery(musicQueries, t);
        if (!st.isEmpty() && !st.equalsIgnoreCase(t)) {
            if (!a.isEmpty()) addQuery(musicQueries, a + " " + st);
            addQuery(musicQueries, st);
        }
        for (String q : musicQueries) {
            List<Cand> items;
            try {
                items = searchMusic(q);
            } catch (Throwable e) {
                continue;
            }
            List<Cand> atv = new ArrayList<>();
            for (Cand c : items) {
                if (c.id.isEmpty() || seen.contains(c.id)) continue;
                // релевантность названия/исполнителя без длительности (она ещё неизвестна)
                if (scoreCandidate(c, title, artists, 0) < 4) continue;
                atv.add(c);
            }
            Collections.sort(atv, new Comparator<Cand>() {
                @Override
                public int compare(Cand x, Cand y) {
                    double sx = scoreCandidate(x, title, artists, 0), sy = scoreCandidate(y, title, artists, 0);
                    return sx == sy ? 0 : (sx > sy ? -1 : 1);
                }
            });
            int probed = 0;
            for (Cand c : atv) {
                if (probed >= 4) break;
                int d = durationOf(c.id);
                if (d <= 0) continue;
                c.durSec = d;
                seen.add(c.id);
                pool.add(c);
                probed++;
                // точное совпадение уже нашли — остальных не опрашиваем (меньше запросов = реже 403)
                if (durTier(c.durSec, exp) == 0) break;
            }
            if (hasExact(pool, exp)) break;
        }

        // 2) обычный поиск YouTube (запасные варианты; первый запрос — даже если точная версия уже есть:
        //    альбомный трек может быть age-restricted и не отдать поток)
        LinkedHashSet<String> queries = new LinkedHashSet<>();
        // «артист название» первым: с «audio» YouTube нередко отдаёт каверы/разборы вместо официального видео
        if (!a.isEmpty()) addQuery(queries, a + " " + t);
        addQuery(queries, (a.isEmpty() ? t + " audio" : a + " " + t + " audio"));
        if (!a.isEmpty()) addQuery(queries, a + " " + t + " topic");
        if (!a.isEmpty()) addQuery(queries, t + " " + a + " песня");
        addQuery(queries, t);
        if (!st.isEmpty() && !st.equalsIgnoreCase(t)) {
            if (!a.isEmpty()) addQuery(queries, a + " " + st);
            addQuery(queries, st);
        }
        int qi = 0;
        for (String q : queries) {
            if (qi > 0 && hasExact(pool, exp)) break;
            qi++;
            List<Cand> entries;
            try {
                entries = search(q);
            } catch (Throwable e) {
                continue;
            }
            for (Cand c : entries) {
                if (c.id.isEmpty() || seen.contains(c.id)) continue;
                if (scoreCandidate(c, title, artists, durationMs) < 4) continue;
                seen.add(c.id);
                pool.add(c);
            }
        }

        return pickCandidates(pool, title, artists, durationMs, 3);
    }

    private static void addQuery(Set<String> set, String q) {
        if (q == null) return;
        q = q.replaceAll("\\s+", " ").trim();
        if (!q.isEmpty()) set.add(q);
    }
}
