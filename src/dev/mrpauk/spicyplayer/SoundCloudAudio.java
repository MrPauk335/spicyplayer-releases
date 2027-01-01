package dev.mrpauk.spicyplayer;

import android.content.Context;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Запасной источник полных треков — SoundCloud.
 *
 * Нужен для треков, которых нет на YouTube в полной версии (только клип/обрезанная версия) или чей
 * официальный ролик age-restricted и не отдаёт поток без входа. На SoundCloud такие треки часто лежат
 * целиком, с той же длительностью, что и версия в Spotify.
 *
 *  - client_id добывается из HTML главной SoundCloud и кэшируется в памяти (при 401/403 — заново);
 *  - поиск: api-v2 /search/tracks (без авторизации, с client_id);
 *  - подбор: та же логика, что у YouTubeAudio (стоп-слова, совпадение названия/исполнителя, длительность),
 *    но мягче к исполнителю: на SoundCloud перезаливы часто без имени артиста в названии/канале, поэтому
 *    при точной длительности достаточно сильного совпадения названия (с точностью до пары секунд);
 *  - поток: media.transcodings → подписанный HLS (fMP4 AAC). Скачиваем init-сегмент (#EXT-X-MAP) + все
 *    сегменты подряд в один .m4a (проверено ffprobe: валидный AAC в MP4, длительность совпадает).
 */
public final class SoundCloudAudio {

    private static final String TAG = "SpicyPlayer";
    private static final String API = "https://api-v2.soundcloud.com";
    // Важно: десктопный UA. С мобильным SoundCloud редиректит на m.soundcloud.com (Next.js-страница
    // без a-v2.sndcdn.com/assets/*.js), и client_id из неё не достать.
    private static final String UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 "
            + "(KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36";

    private static final Object CID_LOCK = new Object();
    private static volatile String clientId = "";
    private static final Pattern CID_PATTERN =
            Pattern.compile("client_id\\s*[:=]\\s*\"?([a-zA-Z0-9]{32})");
    private static final Pattern SCRIPT_PATTERN =
            Pattern.compile("https://a-v2\\.sndcdn\\.com/assets/[A-Za-z0-9_\\-]+\\.js");
    private static final Pattern MAP_URI_PATTERN = Pattern.compile("URI=\"([^\"]+)\"");

    private SoundCloudAudio() {}

    /** Ссылка на аудио SoundCloud: m3u8 (HLS fMP4) или прямой файл. */
    public static final class Resolved {
        public String url = "";
        public boolean hls = false;
    }

    private static final class HttpException extends IOException {
        final int code;
        HttpException(int code, String msg) { super(msg); this.code = code; }
    }

    // ------------------------------------------------------------------ HTTP

    private static byte[] readBytes(InputStream in, int maxBytes) throws IOException {
        try (InputStream is = in) {
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            byte[] buf = new byte[16384];
            int total = 0, n;
            while (total < maxBytes && (n = is.read(buf)) > 0) {
                int take = Math.min(n, maxBytes - total);
                bo.write(buf, 0, take);
                total += take;
            }
            return bo.toByteArray();
        }
    }

    private static HttpURLConnection open(String url, int readTimeoutMs) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(10000);
        c.setReadTimeout(readTimeoutMs);
        c.setInstanceFollowRedirects(true);
        c.setRequestProperty("User-Agent", UA);
        c.setRequestProperty("Accept-Language", "ru-RU,ru;q=0.9,en;q=0.8");
        return c;
    }

    private static byte[] httpGetBytes(String url, String accept, int maxBytes) throws IOException {
        HttpURLConnection c = open(url, 15000);
        try {
            if (accept != null) c.setRequestProperty("Accept", accept);
            int code = c.getResponseCode();
            if (code != 200) {
                String body = "";
                try {
                    InputStream es = c.getErrorStream();
                    if (es != null) body = new String(readBytes(es, 200), StandardCharsets.UTF_8).replace('\n', ' ');
                } catch (Throwable ignored) {}
                if (code == 401 || code == 403 || code == 429 || code == 202) {
                    // 202 (пустой ответ) SoundCloud отдаёт при слишком частых запросах без токена — это троттлинг
                    throw new HttpException(code, "HTTP " + code);
                }
                throw new IOException("HTTP " + code + (body.isEmpty() ? "" : " " + body));
            }
            return readBytes(c.getInputStream(), maxBytes);
        } finally {
            c.disconnect();
        }
    }

    // ------------------------------------------------------------------ client_id

    private static String findClientId(String text) {
        if (text == null || text.isEmpty()) return null;
        Matcher m = CID_PATTERN.matcher(text);
        return m.find() ? m.group(1) : null;
    }

    private static String getClientId(boolean force) throws IOException {
        if (!force && !clientId.isEmpty()) return clientId;
        synchronized (CID_LOCK) {
            if (!force && !clientId.isEmpty()) return clientId;
            String html = new String(httpGetBytes("https://soundcloud.com/", "text/html", 3_000_000), StandardCharsets.UTF_8);
            String cid = findClientId(html);
            if (cid != null) {
                clientId = cid;
                Log.i(TAG, "sc client_id: inline");
                return cid;
            }
            Matcher m = SCRIPT_PATTERN.matcher(html);
            Set<String> srcs = new LinkedHashSet<>();
            while (m.find() && srcs.size() < 24) srcs.add(m.group());
            int tried = 0;
            for (String s : srcs) {
                if (++tried > 20) break;
                try {
                    String js = new String(httpGetBytes(s, "*/*", 4_000_000), StandardCharsets.UTF_8);
                    cid = findClientId(js);
                    if (cid != null) {
                        clientId = cid;
                        Log.i(TAG, "sc client_id: " + s.substring(Math.max(0, s.length() - 36)));
                        return cid;
                    }
                } catch (Throwable ignored) {}
            }
            Log.w(TAG, "sc client_id not found: html=" + html.length() + " scripts=" + srcs.size() + " tried=" + tried);
            throw new IOException("SoundCloud: не удалось получить client_id");
        }
    }

    private static String withClientId(String url, String cid) {
        return url + (url.contains("?") ? "&" : "?") + "client_id=" + cid;
    }

    private static final Object API_LOCK = new Object();
    private static final Object CACHE_LOCK = new Object();
    private static final long MAX_DOWNLOAD_BYTES = 35L * 1024 * 1024;
    private static final int MAX_SEG_BYTES = 12 * 1024 * 1024;
    private static long lastApiAt = 0;

    /** GET к api-v2 с общим ограничением частоты: SoundCloud отвечает 202 (пусто) на пачку запросов подряд. */
    private static byte[] apiGet(String fullUrl) throws IOException {
        // Держим API_LOCK только на расчёт задержки, а не на всё время HTTP-запроса
        long sleepMs;
        synchronized (API_LOCK) {
            long now = System.currentTimeMillis();
            long target = Math.max(now, lastApiAt + 400L);
            sleepMs = target - now;
            lastApiAt = target;
        }
        if (sleepMs > 0) {
            try {
                Thread.sleep(sleepMs);
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
                throw new IOException("отменено");
            }
        }
        return httpGetBytes(fullUrl, "application/json, text/javascript, */*; q=0.01", 3_000_000);
    }

    private static JSONObject apiJson(String pathAndQuery) throws IOException {
        boolean refreshed = false;
        int throttled = 0;
        while (true) {
            String cid = getClientId(refreshed);
            String full = API + pathAndQuery + (pathAndQuery.contains("?") ? "&" : "?") + "client_id=" + cid;
            try {
                byte[] b = apiGet(full);
                return new JSONObject(new String(b, StandardCharsets.UTF_8));
            } catch (HttpException he) {
                if ((he.code == 401 || he.code == 403) && !refreshed) {
                    refreshed = true;
                    continue;
                }
                if ((he.code == 202 || he.code == 429) && throttled < 3) {
                    throttled++;
                    Log.w(TAG, "sc api throttled (HTTP " + he.code + "), retry " + throttled);
                    try {
                        Thread.sleep(1500L * throttled);
                    } catch (InterruptedException ie) {
                        Thread.currentThread().interrupt();
                        throw new IOException("отменено");
                    }
                    continue;
                }
                throw he;
            } catch (JSONException je) {
                throw new IOException("SoundCloud: ответ не разобран: " + je.getMessage());
            }
        }
    }

    // ------------------------------------------------------------------ поиск и подбор

    private static JSONArray search(String query) throws IOException {
        String enc = URLEncoder.encode(query, "UTF-8");
        JSONObject j = apiJson("/search/tracks?q=" + enc + "&limit=15&offset=0&linked_partitioning=1");
        JSONArray col = j.optJSONArray("collection");
        return col == null ? new JSONArray() : col;
    }

    private static YouTubeAudio.Cand parse(JSONObject o) {
        if (o == null) return null;
        long id = o.optLong("id", 0);
        if (id <= 0) return null;
        if (!o.optBoolean("streamable", true)) return null;
        String policy = o.optString("policy", "ALLOW");
        if ("BLOCK".equalsIgnoreCase(policy)) return null;
        String access = o.optString("access", "playable");
        if ("blocked".equalsIgnoreCase(access)) return null;
        YouTubeAudio.Cand c = new YouTubeAudio.Cand();
        c.id = String.valueOf(id);
        c.title = o.optString("title", "");
        JSONObject u = o.optJSONObject("user");
        c.channel = u == null ? "" : u.optString("username", "");
        JSONObject pm = o.optJSONObject("publisher_metadata");
        c.meta = pm == null ? "" : pm.optString("artist", "");
        long dur = o.optLong("duration", 0);
        c.durSec = (int) Math.round(dur / 1000.0);
        c.plays = o.optLong("playback_count", 0);
        return c;
    }

    private static double score(YouTubeAudio.Cand c, String title, String artists, long durationMs) {
        String rawTitle = c.title == null ? "" : c.title.toLowerCase(Locale.ROOT);
        String rawMeta = ((c.channel == null ? "" : c.channel) + " "
                + (c.meta == null ? "" : c.meta)).toLowerCase(Locale.ROOT);
        String low = rawTitle + " " + rawMeta;
        if (YouTubeAudio.hasBadWord(low, title)) return -100.0;

        String titleFull = YouTubeAudio.normFull(c.title);
        String metaFull = YouTubeAudio.normFull((c.channel == null ? "" : c.channel) + " "
                + (c.meta == null ? "" : c.meta));
        String tFull = YouTubeAudio.normFull(title);
        if (tFull.isEmpty()) return -100.0;
        Set<String> tw = YouTubeAudio.words(tFull);
        Set<String> cw = YouTubeAudio.words(titleFull);
        double trel = tw.isEmpty() ? 0.0 : (double) YouTubeAudio.common(tw, cw) / tw.size();
        if (trel < 1.0) {
            Set<String> twp = YouTubeAudio.words(YouTubeAudio.normPhonetic(tFull));
            Set<String> cwp = YouTubeAudio.words(YouTubeAudio.normPhonetic(titleFull));
            if (!twp.isEmpty()) trel = Math.max(trel, (double) YouTubeAudio.common(twp, cwp) / twp.size());
        }
        if (!tFull.isEmpty() && titleFull.contains(tFull)) trel = 1.0;
        if (trel < 0.6) return -100.0;

        double am = (artists == null || artists.trim().isEmpty()) ? 1.0
                : YouTubeAudio.artistMatchScore(titleFull, metaFull, artists);
        double expSec = durationMs / 1000.0;
        double diff = (expSec > 0 && c.durSec > 0) ? Math.abs(c.durSec - expSec) : 9999.0;
        if (expSec > 25 && c.durSec > 0) {
            double tol = expSec > 60 ? Math.max(6.0, expSec * 0.04) : Math.max(4.0, expSec * 0.25);
            if (diff > tol) return -100.0;
        }
        boolean artistOk = am >= 0.999;
        boolean titleStrong = trel >= 0.999;
        boolean durExact = diff <= 2.5;
        // либо совпал исполнитель + нормальное название, либо название один-в-один и точная длительность,
        // либо (перезалив без артиста: «урал страдает» без «бля») сильное название и длительность в пределах 1 с
        if (!(artistOk && trel >= 0.5) && !(titleStrong && durExact) && !(trel >= 0.6 && diff <= 1.0)) {
            return -100.0;
        }
        double s = 4.0 * trel;
        if (artistOk) s += 4.0; else s += 3.0 * am;
        if (diff <= 1.0) s += 3.0; else if (diff <= 2.5) s += 2.0;
        if (c.plays > 0) s += Math.min(0.4, Math.log10(c.plays + 1) * 0.05);
        return s;
    }

    private static boolean hasExactGood(List<YouTubeAudio.Cand> pool, String title, String artists, long durationMs) {
        double exp = durationMs / 1000.0;
        for (YouTubeAudio.Cand c : pool) {
            if (Math.abs(c.durSec - exp) <= 2.5 && score(c, title, artists, durationMs) >= 10.0) return true;
        }
        return false;
    }

    /** Кандидаты SoundCloud: точные по длительности первыми, затем по счёту. До 3 штук. */
    public static List<YouTubeAudio.Cand> findCandidates(String title, String artists, long durationMs) {
        try {
            return findCandidatesChecked(title, artists, durationMs);
        } catch (IOException e) {
            Log.w(TAG, "sc search: " + e);
            return Collections.emptyList();
        }
    }

    /**
     * То же, что findCandidates, но если поиск не удался по сети/троттлингу (HTTP 202/429, обрыв) —
     * бросает IOException, чтобы вызывающий не принял это за «трека нет на SoundCloud».
     */
    public static List<YouTubeAudio.Cand> findCandidatesChecked(String title, String artists, long durationMs) throws IOException {
        String t = title == null ? "" : title.trim();
        if (t.isEmpty()) return Collections.emptyList();
        String aFull = artists == null ? "" : artists.trim();
        String aMain = aFull;
        int ci = aMain.indexOf(", ");
        if (ci > 0) aMain = aMain.substring(0, ci).trim();

        LinkedHashSet<String> queries = new LinkedHashSet<>();
        if (!aMain.isEmpty()) queries.add(aMain + " " + t);
        if (!aFull.isEmpty() && !aFull.equals(aMain)) queries.add(aFull + " " + t);
        queries.add(t);
        String st = YouTubeAudio.searchTitle(t);
        if (!st.isEmpty() && !st.equalsIgnoreCase(t)) {
            if (!aMain.isEmpty()) queries.add(aMain + " " + st);
            queries.add(st);
        }

        final double exp = durationMs / 1000.0;
        List<YouTubeAudio.Cand> pool = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        int qi = 0;
        int okQueries = 0;
        IOException lastErr = null;
        for (String q : queries) {
            if (qi > 0 && hasExactGood(pool, t, aFull, durationMs)) break;
            qi++;
            JSONArray col;
            try {
                col = search(q);
                okQueries++;
            } catch (IOException e) {
                lastErr = e;
                Log.w(TAG, "sc search: " + e);
                continue;
            } catch (Throwable e) {
                lastErr = new IOException(String.valueOf(e.getMessage()));
                Log.w(TAG, "sc search: " + e);
                continue;
            }
            for (int i = 0; i < col.length(); i++) {
                YouTubeAudio.Cand c = parse(col.optJSONObject(i));
                if (c == null || seen.contains(c.id)) continue;
                if (score(c, t, aFull, durationMs) < 0) continue;
                seen.add(c.id);
                pool.add(c);
            }
        }
        if (okQueries == 0 && lastErr != null) throw lastErr;
        Collections.sort(pool, new Comparator<YouTubeAudio.Cand>() {
            @Override public int compare(YouTubeAudio.Cand x, YouTubeAudio.Cand y) {
                int tx = Math.abs(x.durSec - exp) <= 2.5 ? 0 : 1;
                int ty = Math.abs(y.durSec - exp) <= 2.5 ? 0 : 1;
                if (tx != ty) return tx - ty;
                double sx = score(x, title, artists, durationMs);
                double sy = score(y, title, artists, durationMs);
                if (sx != sy) return sx > sy ? -1 : 1;
                return Double.compare(Math.abs(x.durSec - exp), Math.abs(y.durSec - exp));
            }
        });
        return new ArrayList<>(pool.subList(0, Math.min(3, pool.size())));
    }

    // ------------------------------------------------------------------ потоки

    /** Получить подписанную ссылку на поток (HLS m3u8 или прямой файл). */
    public static Resolved resolve(String id) throws IOException {
        JSONObject tr = apiJson("/tracks/" + id);
        JSONObject media = tr.optJSONObject("media");
        JSONArray transcodings = media == null ? null : media.optJSONArray("transcodings");
        if (transcodings == null || transcodings.length() == 0) {
            throw new IOException("SoundCloud: нет потоков");
        }
        JSONObject best = null;
        int bestScore = -1;
        String bestProto = "";
        for (int i = 0; i < transcodings.length(); i++) {
            JSONObject t = transcodings.optJSONObject(i);
            if (t == null) continue;
            JSONObject fmt = t.optJSONObject("format");
            String mime = fmt == null ? "" : fmt.optString("mime_type", "");
            // protocol лежит в format.protocol (в старом API был и на верхнем уровне — проверяем оба)
            String proto = fmt == null ? "" : fmt.optString("protocol", "");
            if (proto.isEmpty()) proto = t.optString("protocol", "");
            String preset = t.optString("preset", "");
            String url = t.optString("url", "");
            if (url.isEmpty()) continue;
            int sc = -1;
            if (proto.contains("progressive") && mime.startsWith("audio/mpeg")) {
                sc = 60 + (preset.contains("160") ? 5 : 0);
            } else if (proto.contains("hls") && mime.startsWith("audio/mp4")) {
                sc = 80;
                if ("aac_160k".equals(preset)) sc = 100;
                else if ("aac_96k".equals(preset)) sc = 90;
            }
            if (sc > bestScore) {
                bestScore = sc;
                best = t;
                bestProto = proto;
            }
        }
        if (best == null) throw new IOException("SoundCloud: нет подходящего аудиопотока");
        String url = best.optString("url", "");
        boolean refreshed = false;
        int throttled = 0;
        JSONObject j;
        while (true) {
            String cid = getClientId(refreshed);
            try {
                j = new JSONObject(new String(apiGet(withClientId(url, cid)), StandardCharsets.UTF_8));
                break;
            } catch (HttpException he) {
                if ((he.code == 401 || he.code == 403) && !refreshed) {
                    refreshed = true;
                    continue;
                }
                if ((he.code == 202 || he.code == 429) && throttled < 3) {
                    throttled++;
                    Log.w(TAG, "sc resolve throttled (HTTP " + he.code + "), retry " + throttled);
                    try {
                        Thread.sleep(1500L * throttled);
                    } catch (InterruptedException ie) {
                        Thread.currentThread().interrupt();
                        throw new IOException("отменено");
                    }
                    continue;
                }
                throw he;
            } catch (JSONException je) {
                throw new IOException("SoundCloud: поток не разобран");
            }
        }
        String resolved = j.optString("url", "");
        if (resolved.isEmpty()) throw new IOException("SoundCloud: пустая ссылка на поток");
        Resolved r = new Resolved();
        r.url = resolved;
        r.hls = bestProto.contains("hls") || resolved.contains(".m3u8");
        return r;
    }

    private static String resolveUrl(String base, String ref) throws IOException {
        try {
            URL u = new URL(new URL(base), ref);
            if (!"https".equalsIgnoreCase(u.getProtocol())) {
                throw new IOException("SoundCloud: небезопасная схема сегмента");
            }
            return u.toString();
        } catch (IOException ie) {
            throw ie;
        } catch (Exception e) {
            throw new IOException("SoundCloud: плохая ссылка сегмента");
        }
    }

    /** Скачивает сегмент в свежий буфер на каждую попытку (при ретрае байты не склеиваются). */
    private static byte[] downloadSegmentBytes(String url) throws IOException {
        IOException last = null;
        for (int attempt = 0; attempt < 3; attempt++) {
            HttpURLConnection c = null;
            try {
                c = open(url, 25000);
                int code = c.getResponseCode();
                if (code != 200) throw new IOException("HTTP " + code);
                long cl = c.getContentLengthLong();
                if (cl > MAX_SEG_BYTES) throw new IOException("SoundCloud: сегмент слишком большой");
                ByteArrayOutputStream bo = new ByteArrayOutputStream(200_000);
                try (InputStream in = c.getInputStream()) {
                    byte[] buf = new byte[32768];
                    int n;
                    while ((n = in.read(buf)) > 0) {
                        if (bo.size() + n > MAX_SEG_BYTES) throw new IOException("SoundCloud: сегмент превысил лимит");
                        bo.write(buf, 0, n);
                    }
                }
                if (cl > 0 && bo.size() < cl) throw new IOException("SoundCloud: сегмент оборван");
                return bo.toByteArray();
            } catch (IOException e) {
                last = e;
                try { Thread.sleep(300L * (attempt + 1)); } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    throw new IOException("отменено");
                }
            } finally {
                if (c != null) c.disconnect();
            }
        }
        throw last != null ? last : new IOException("SoundCloud: сегмент не скачан");
    }

    private static void downloadDirect(String url, File part, YouTubeAudio.Progress cb) throws IOException {
        if (url == null || !url.startsWith("https://")) throw new IOException("SoundCloud: небезопасная ссылка потока");
        HttpURLConnection c = open(url, 25000);
        try {
            int code = c.getResponseCode();
            if (code != 200) throw new IOException("HTTP " + code);
            long cl = c.getContentLengthLong();
            if (cl > MAX_DOWNLOAD_BYTES) throw new IOException("SoundCloud: файл слишком большой");
            long got = 0;
            try (InputStream in = c.getInputStream(); FileOutputStream out = new FileOutputStream(part)) {
                byte[] buf = new byte[32768];
                int n;
                while ((n = in.read(buf)) > 0) {
                    got += n;
                    if (got > MAX_DOWNLOAD_BYTES) throw new IOException("SoundCloud: превышен лимит размера файла");
                    out.write(buf, 0, n);
                    if (cb != null && cl > 0) cb.onProgress((int) Math.min(100, got * 100 / cl));
                }
            }
            if (cl > 0 && got < cl) throw new IOException("SoundCloud: загрузка оборвана (" + got + "/" + cl + ")");
            if (cb != null) cb.onProgress(100);
        } finally {
            c.disconnect();
        }
    }

    private static void downloadHls(String m3u8, File part, YouTubeAudio.Progress cb) throws IOException {
        HttpURLConnection c = open(m3u8, 15000);
        String baseUrl;
        String pl;
        try {
            c.setRequestProperty("Accept", "*/*");
            int code = c.getResponseCode();
            if (code != 200) throw new IOException("HTTP " + code);
            baseUrl = c.getURL().toString();
            pl = new String(readBytes(c.getInputStream(), 1_000_000), StandardCharsets.UTF_8);
        } finally {
            c.disconnect();
        }
        String init = null;
        boolean encrypted = false;
        List<String> segs = new ArrayList<>();
        for (String line : pl.split("\\r?\\n")) {
            line = line.trim();
            if (line.isEmpty()) continue;
            if (line.startsWith("#EXT-X-KEY:")) {
                if (!line.contains("METHOD=NONE")) encrypted = true;
            } else if (line.startsWith("#EXT-X-MAP:")) {
                Matcher m = MAP_URI_PATTERN.matcher(line);
                if (m.find()) init = resolveUrl(baseUrl, m.group(1));
            } else if (!line.startsWith("#")) {
                segs.add(resolveUrl(baseUrl, line));
            }
        }
        if (encrypted) throw new IOException("SoundCloud: поток зашифрован");
        if (segs.isEmpty()) throw new IOException("SoundCloud: пустой плейлист");
        int total = segs.size() + (init != null ? 1 : 0);
        int idx = 0;
        try (OutputStream out = new FileOutputStream(part)) {
            if (init != null) {
                out.write(downloadSegmentBytes(init));
                idx++;
                if (cb != null) cb.onProgress(idx * 100 / total);
            }
            // Сегменты качаем по 4 параллельно (каждый — отдельное TLS-соединение): на телефоне
            // последовательная загрузка 15-20 сегментов занимает в 2-3 раза дольше.
            final int par = 4;
            for (int base = 0; base < segs.size(); base += par) {
                int n = Math.min(par, segs.size() - base);
                final byte[][] buf = new byte[n][];
                final Throwable[] err = new Throwable[n];
                Thread[] workers = new Thread[n];
                for (int k = 0; k < n; k++) {
                    final int kk = k;
                    final String seg = segs.get(base + k);
                    workers[k] = new Thread(() -> {
                        try {
                            buf[kk] = downloadSegmentBytes(seg);
                        } catch (Throwable e) {
                            err[kk] = e;
                        }
                    }, "sc-seg-" + k);
                    workers[k].start();
                }
                for (Thread t : workers) {
                    try {
                        t.join();
                    } catch (InterruptedException ie) {
                        Thread.currentThread().interrupt();
                        throw new IOException("отменено");
                    }
                }
                for (int k = 0; k < n; k++) {
                    if (err[k] != null || buf[k] == null) {
                        Throwable e = err[k];
                        if (e instanceof IOException) throw (IOException) e;
                        throw new IOException("SoundCloud: сегмент не скачан" + (e == null ? "" : ": " + e));
                    }
                    out.write(buf[k]);
                    idx++;
                    if (cb != null) cb.onProgress(idx * 100 / total);
                }
                out.flush();
            }
        }
    }

    public static void download(Resolved r, File part, YouTubeAudio.Progress cb) throws IOException {
        if (r == null || r.url == null || r.url.isEmpty()) throw new IOException("SoundCloud: пустая ссылка");
        if (r.hls) downloadHls(r.url, part, cb);
        else downloadDirect(r.url, part, cb);
    }

    /** Скачать полный трек с SoundCloud в part-файл (для DeviceSync). */
    public static void downloadTrack(Track t, File part, YouTubeAudio.Progress cb) throws IOException {
        if (t == null || t.title == null || t.title.trim().isEmpty()) {
            throw new IOException("SoundCloud: пустой трек");
        }
        List<YouTubeAudio.Cand> cands = findCandidates(t.title, t.artists, t.durationMs);
        if (cands.isEmpty()) throw new IOException("SoundCloud: не нашёл подходящего аудио");
        IOException last = null;
        for (YouTubeAudio.Cand cand : cands) {
            try {
                Resolved r = resolve(cand.id);
                if (part.exists()) part.delete();
                download(r, part, cb);
                if (part.length() < 50000) {
                    last = new IOException("файл слишком маленький");
                    continue;
                }
                Log.i(TAG, "sc download OK: " + cand.id + " (" + cand.title + ") " + part.length() + " bytes");
                return;
            } catch (Throwable e) {
                last = (e instanceof IOException) ? (IOException) e : new IOException(String.valueOf(e.getMessage()));
                try { if (part.exists()) part.delete(); } catch (Throwable ignored) {}
            }
        }
        throw last != null ? last : new IOException("SoundCloud: не удалось скачать");
    }

    // ------------------------------------------------------------------ кэш для плеера

    private static String cacheKey(Track t) {
        String id = t.id == null ? "" : t.id.trim();
        if (!id.isEmpty()) return id.replaceAll("[^A-Za-z0-9_-]", "_");
        String raw = ((t.artists == null ? "" : t.artists) + "_" + (t.title == null ? "" : t.title)).trim();
        return "h" + Integer.toHexString(raw.hashCode());
    }

    private static void pruneCache(File dir, String keepKey) {
        File[] fs = dir.listFiles();
        if (fs == null) return;
        List<File> files = new ArrayList<>();
        long total = 0;
        for (File f : fs) {
            if (f.getName().endsWith(LocalLibrary.EXT) && f.length() > 8192) {
                files.add(f);
                total += f.length();
            }
        }
        if (files.size() <= 12 && total <= 80L * 1024 * 1024) return;
        Collections.sort(files, new Comparator<File>() {
            @Override public int compare(File a, File b) { return Long.compare(a.lastModified(), b.lastModified()); }
        });
        int remaining = files.size();
        for (File f : new ArrayList<>(files)) {
            if (remaining <= 12 && total <= 80L * 1024 * 1024) break;
            if (f.getName().equals(keepKey + LocalLibrary.EXT)) continue;
            long len = f.length();
            if (f.delete()) {
                total -= len;
                remaining--;
            }
        }
    }

    /** Уже скачанный в кэш плеера файл SoundCloud для трека, или null (без сети). */
    public static File cachedFile(Context context, Track t) {
        if (context == null || t == null) return null;
        synchronized (CACHE_LOCK) {
            try {
                File dir = new File(LocalLibrary.baseDir(context), "sc_cache");
                File f = new File(dir, cacheKey(t) + LocalLibrary.EXT);
                if (f.exists() && f.length() > 50000) return f;
            } catch (Throwable ignored) {}
            return null;
        }
    }

    /**
     * Для плеера: найти трек на SoundCloud и скачать его в кэш приложения (sc_cache/&lt;id&gt;.m4a).
     * Возвращает готовый локальный файл или null. Вызывать с фонового потока.
     */
    public static File ensureCachedFile(Context context, Track t) {
        if (context == null || t == null || t.title == null || t.title.trim().isEmpty()) return null;
        File part = null;
        try {
            File dir = new File(LocalLibrary.baseDir(context), "sc_cache");
            if (!dir.exists()) dir.mkdirs();
            String key = cacheKey(t);
            File dst = new File(dir, key + LocalLibrary.EXT);
            synchronized (CACHE_LOCK) {
                if (dst.exists() && dst.length() > 50000) {
                    dst.setLastModified(System.currentTimeMillis());
                    return dst;
                }
            }
            part = new File(dir, key + "_" + System.nanoTime() + ".part");
            if (part.exists()) part.delete();
            downloadTrack(t, part, null);
            synchronized (CACHE_LOCK) {
                if (dst.exists() && dst.length() > 50000) {
                    part.delete();
                    part = null;
                    dst.setLastModified(System.currentTimeMillis());
                    return dst;
                }
                if (dst.exists()) dst.delete();
                if (!part.renameTo(dst)) {
                    part.delete();
                    part = null;
                    return null;
                }
                part = null;
                pruneCache(dir, key);
            }
            Log.i(TAG, "soundcloud cached " + t.id + " (" + t.title + ") " + dst.length() + " bytes");
            return dst;
        } catch (Throwable e) {
            Log.w(TAG, "soundcloud cache: " + e);
            return null;
        } finally {
            try {
                if (part != null && part.exists()) part.delete();
            } catch (Throwable ignored) {}
        }
    }
}
