package dev.mrpauk.spicyplayer;

import android.os.Handler;
import android.os.Looper;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Текст песни из нескольких источников (как в Spicy Lyrics):
 *   0) Spicy Lyrics developer API — community-база с послоговой синхронизацией (нужен свой ключ);
 *   1) Spotify color-lyrics (spclient, по токену веб-сессии) — синхронные строки из каталога Spotify (Musixmatch);
 *   2) LRCLIB (lrclib.net) — синхронный LRC или обычный текст.
 * Синхронный вариант всегда приоритетнее обычного текста. Кэш в памяти и на диске (для оффлайна).
 */
public final class LyricsRepository {

    public static final class Result {
        public final List<String> lines;
        /** Timestamps (ms) for each line when the lyrics are time-synced, otherwise null. */
        public final List<Long> times;
        public final String message;
        /** Откуда текст: «Spotify · Musixmatch», «LRCLIB» и т.п. */
        public final String source;
        /** Строки с пословной/послоговой синхронизацией (Spicy Lyrics или синтез из построчных таймингов). */
        public List<SpicyLyricsApi.Line> syl;
        /** Атрибуция, которую нужно показать вместе с текстом (требование ToS Spicy Lyrics). */
        public String credit = "";
        public String creditUrl = "";
        /** Для community-синка Spicy Lyrics: ссылки на профили загрузившего и сделавшего (каждая кликабельна). */
        public String creditUploader = "", creditUploaderUrl = "", creditMaker = "", creditMakerUrl = "";
        /** Ключ Spicy Lyrics задан, но API его не принял (например, key_not_found / 401 / 403 / 429). */
        public String spicyError = "";

        public boolean isSynced() {
            return times != null && !times.isEmpty() && times.size() == lines.size();
        }

        private Result(List<String> lines, List<Long> times, String message, String source) {
            this.lines = lines;
            this.times = times;
            this.message = message;
            this.source = source == null ? "" : source;
        }
    }

    public interface Callback { void onResult(Result r); }

    private static final String UA = "Mozilla/5.0 (Linux; Android 16; SpicyPlayer/2.0) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0 Safari/537.36";
    private static final String SPCLIENT = "https://spclient.wg.spotify.com";
    private static final ExecutorService IO = Executors.newFixedThreadPool(2);
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final Map<String, Result> CACHE = new ConcurrentHashMap<>();
    private static final Pattern TIME_TAG = Pattern.compile("\\[\\d{1,3}:\\d{1,2}(?:[.:]\\d{1,3})?]");
    private static final Pattern META_TAG = Pattern.compile("^\\[[a-zA-Z]+:.*]$");
    private static final Pattern WORD_TAG = Pattern.compile("<\\d{1,3}:\\d{1,2}(?:[.:]\\d{1,3})?>");
    private static final Pattern SYNC_LINE = Pattern.compile("^((?:\\[\\d{1,3}:\\d{1,2}(?:[.:]\\d{1,3})?])+)(.*)$");
    private static final Pattern TAG = Pattern.compile("\\[(\\d{1,3}):(\\d{1,2})(?:[.:](\\d{1,3}))?]");

    private LyricsRepository() {}

    private static String key(String trackId, String artist, String title) {
        if (trackId != null && !trackId.isEmpty()) return "id:" + trackId;
        return ((artist == null ? "" : artist) + "\u0001" + (title == null ? "" : title)).toLowerCase();
    }

    /** Сбросить кэш в памяти (после смены ключа Spicy Lyrics). */
    public static void clearCache() {
        CACHE.clear();
    }

    /** Полный сброс кэша в памяти и на диске (после смены ключа Spicy Lyrics). */
    public static void clearCache(android.content.Context ctx) {
        CACHE.clear();
        if (ctx == null) return;
        try {
            java.io.File dir = lyricsDir(ctx);
            java.io.File[] fs = dir.listFiles();
            if (fs != null) for (java.io.File f : fs) f.delete();
        } catch (Throwable ignored) {}
    }

    private static java.io.File lyricsDir(android.content.Context ctx) {
        java.io.File d = new java.io.File(ctx.getApplicationContext().getFilesDir(), "lyrics");
        if (!d.exists()) d.mkdirs();
        return d;
    }

    private static String diskKey(String k) {
        try {
            java.security.MessageDigest md = java.security.MessageDigest.getInstance("MD5");
            byte[] d = md.digest(k.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            for (byte b : d) sb.append(String.format("%02x", b));
            return sb.toString();
        } catch (Throwable t) {
            return Integer.toHexString(k.hashCode());
        }
    }

    private static Result readDisk(android.content.Context ctx, String k) {
        if (ctx == null || k == null) return null;
        try {
            java.io.File f = new java.io.File(lyricsDir(ctx), diskKey(k) + ".json");
            if (!f.exists() || f.length() == 0) return null;
            byte[] buf = new byte[(int) f.length()];
            try (java.io.FileInputStream fi = new java.io.FileInputStream(f)) {
                int off = 0, n;
                while (off < buf.length && (n = fi.read(buf, off, buf.length - off)) > 0) off += n;
            }
            JSONObject o = new JSONObject(new String(buf, StandardCharsets.UTF_8));
            JSONArray la = o.optJSONArray("lines");
            if (la == null || la.length() == 0) return null;
            List<String> lines = new ArrayList<>(la.length());
            for (int i = 0; i < la.length(); i++) lines.add(la.optString(i, ""));
            JSONArray ta = o.optJSONArray("times");
            List<Long> times = null;
            if (ta != null && ta.length() == lines.size()) {
                times = new ArrayList<>(ta.length());
                for (int i = 0; i < ta.length(); i++) times.add(ta.optLong(i, 0L));
            }
            Result r = new Result(lines, times, null, o.optString("source", ""));
            r.credit = o.optString("credit", "");
            r.creditUrl = o.optString("creditUrl", "");
            r.creditUploader = o.optString("creditUploader", "");
            r.creditUploaderUrl = o.optString("creditUploaderUrl", "");
            r.creditMaker = o.optString("creditMaker", "");
            r.creditMakerUrl = o.optString("creditMakerUrl", "");
            JSONArray sa = o.optJSONArray("syl");
            if (sa != null && sa.length() == lines.size()) {
                List<SpicyLyricsApi.Line> sl = new ArrayList<>(sa.length());
                for (int i = 0; i < sa.length(); i++) {
                    JSONObject lo = sa.optJSONObject(i);
                    if (lo == null) { sl.add(new SpicyLyricsApi.Line()); continue; }
                    SpicyLyricsApi.Line line = new SpicyLyricsApi.Line();
                    line.text = lo.optString("text", "");
                    line.startMs = lo.optLong("startMs", 0L);
                    line.endMs = lo.optLong("endMs", 0L);
                    line.oppositeAligned = lo.optBoolean("oppositeAligned", false);
                    JSONArray wa = lo.optJSONArray("words");
                    if (wa != null) {
                        for (int j = 0; j < wa.length(); j++) {
                            JSONObject wo = wa.optJSONObject(j);
                            if (wo == null) continue;
                            List<SpicyLyricsApi.Syl> parts = null;
                            JSONArray pa = wo.optJSONArray("parts");
                            if (pa != null && pa.length() > 0) {
                                parts = new ArrayList<>(pa.length());
                                for (int m = 0; m < pa.length(); m++) {
                                    JSONObject po = pa.optJSONObject(m);
                                    if (po == null) continue;
                                    parts.add(new SpicyLyricsApi.Syl(
                                            po.optString("t", ""),
                                            po.optLong("s", 0L),
                                            po.optLong("e", 0L),
                                            po.optBoolean("p", false)));
                                }
                            }
                            line.words.add(new SpicyLyricsApi.Word(
                                    wo.optString("t", ""),
                                    wo.optLong("s", 0L),
                                    wo.optLong("e", 0L),
                                    parts));
                        }
                    }
                    sl.add(line);
                }
                r.syl = sl;
            }
            return r;
        } catch (Throwable t) {
            android.util.Log.w("SpicyPlayer", "lyrics readDisk: " + t);
            return null;
        }
    }

    private static void writeDisk(android.content.Context ctx, String k, Result r) {
        if (ctx == null || k == null || r == null || r.lines == null || r.lines.isEmpty()) return;
        try {
            JSONObject o = new JSONObject();
            JSONArray la = new JSONArray();
            for (String s : r.lines) la.put(s == null ? "" : s);
            o.put("lines", la);
            if (r.times != null && r.times.size() == r.lines.size()) {
                JSONArray ta = new JSONArray();
                for (Long t : r.times) ta.put(t == null ? 0L : t);
                o.put("times", ta);
            }
            o.put("source", r.source);
            o.put("credit", r.credit == null ? "" : r.credit);
            o.put("creditUrl", r.creditUrl == null ? "" : r.creditUrl);
            o.put("creditUploader", r.creditUploader == null ? "" : r.creditUploader);
            o.put("creditUploaderUrl", r.creditUploaderUrl == null ? "" : r.creditUploaderUrl);
            o.put("creditMaker", r.creditMaker == null ? "" : r.creditMaker);
            o.put("creditMakerUrl", r.creditMakerUrl == null ? "" : r.creditMakerUrl);
            if (r.syl != null && r.syl.size() == r.lines.size()) {
                JSONArray sa = new JSONArray();
                for (SpicyLyricsApi.Line line : r.syl) {
                    JSONObject lo = new JSONObject();
                    lo.put("text", line.text == null ? "" : line.text);
                    lo.put("startMs", line.startMs);
                    lo.put("endMs", line.endMs);
                    lo.put("oppositeAligned", line.oppositeAligned);
                    JSONArray wa = new JSONArray();
                    for (SpicyLyricsApi.Word w : line.words) {
                        JSONObject wo = new JSONObject();
                        wo.put("t", w.text == null ? "" : w.text);
                        wo.put("s", w.startMs);
                        wo.put("e", w.endMs);
                        if (w.parts != null && !w.parts.isEmpty()) {
                            JSONArray pa = new JSONArray();
                            for (SpicyLyricsApi.Syl s : w.parts) {
                                JSONObject po = new JSONObject();
                                po.put("t", s.text == null ? "" : s.text);
                                po.put("s", s.startMs);
                                po.put("e", s.endMs);
                                po.put("p", s.partOfWord);
                                pa.put(po);
                            }
                            wo.put("parts", pa);
                        }
                        wa.put(wo);
                    }
                    lo.put("words", wa);
                    sa.put(lo);
                }
                o.put("syl", sa);
            }
            java.io.File dir = lyricsDir(ctx);
            java.io.File tmp = new java.io.File(dir, diskKey(k) + ".tmp");
            java.io.File dst = new java.io.File(dir, diskKey(k) + ".json");
            try (java.io.FileOutputStream fo = new java.io.FileOutputStream(tmp)) {
                fo.write(o.toString().getBytes(StandardCharsets.UTF_8));
            }
            if (!tmp.renameTo(dst)) {
                try (java.io.FileOutputStream fo = new java.io.FileOutputStream(dst)) {
                    fo.write(o.toString().getBytes(StandardCharsets.UTF_8));
                }
                tmp.delete();
            }
        } catch (Throwable t) {
            android.util.Log.w("SpicyPlayer", "lyrics writeDisk: " + t);
        }
    }

    public static void load(final android.content.Context ctx, final String token, final String trackId,
                            final String artist, final String title,
                            final String album, final long durationMs, final Callback cb) {
        final String k = key(trackId, artist, title);
        Result c = CACHE.get(k);
        if (c != null) {
            MAIN.post(() -> cb.onResult(c));
            return;
        }
        IO.execute(() -> {
            // Сначала проверяем дисковый кэш — мгновенно работает без интернета
            Result disk = readDisk(ctx, k);
            if (disk != null) {
                CACHE.put(k, disk);
                MAIN.post(() -> cb.onResult(disk));
                return;
            }
            Result r;
            try {
                r = fetch(ctx, token, trackId, artist, title, album, durationMs);
            } catch (Throwable e) {
                android.util.Log.w("SpicyPlayer", "lyrics fetch: " + e);
                r = null;
            }
            if (r == null) r = new Result(null, null, "Текста нет", "");
            if (r.lines != null && !r.lines.isEmpty()) {
                CACHE.put(k, r);
                writeDisk(ctx, k, r);
            }
            final Result res = r;
            MAIN.post(() -> cb.onResult(res));
        });
    }

    private static Result fetch(android.content.Context ctx, String token, String trackId, String artist, String title,
                                String album, long durationMs) {
        // 0) Spicy Lyrics developer API — послоговая «community sync» база
        Result sl = null;
        String spicyErr = "";
        String slKey = SpicyLyricsApi.getKey(ctx);
        if (!slKey.isEmpty() && Recs.isSpotifyId(trackId)) {
            SpicyLyricsApi.Result sr = SpicyLyricsApi.fetch(slKey, trackId);
            if (sr.ok()) {
                sl = fromSpicy(sr);
                if (sl != null && sl.isSynced()) return sl;
            } else {
                // 404 lyrics_not_found — нормально (просто нет синка), остальные ошибки показываем в подвале
                if (sr.status == 401 || sr.status == 403 || sr.status == 429) {
                    spicyErr = sr.error == null || sr.error.isEmpty() ? ("http_" + sr.status) : sr.error;
                }
                android.util.Log.i("SpicyPlayer", "spicy lyrics: " + sr.error + " (" + sr.status + ")");
            }
        }
        // 1) Spotify color-lyrics (синхронные строки из каталога Spotify)
        Result sp = null;
        if (token != null && !token.isEmpty() && Recs.isSpotifyId(trackId)) {
            sp = fetchSpotify(token, trackId);
            if (sp != null && sp.isSynced()) { sp.spicyError = spicyErr; return withWords(sp); }
        } else {
            android.util.Log.i("SpicyPlayer", "lyrics: spotify skip (token=" + (token != null && !token.isEmpty()) + ", id=" + trackId + ")");
        }
        // 2) LRCLIB
        Result lr = fetchLrclib(artist, title, album, durationMs);
        if (lr != null && lr.isSynced()) { lr.spicyError = spicyErr; return withWords(lr); }
        // синхронного нет: отдаём обычный текст (Spicy → Spotify → LRCLIB)
        Result res;
        if (sl != null) res = sl;
        else if (sp != null) res = sp;
        else if (lr != null) res = lr;
        else res = new Result(null, null, "Текста нет", "");
        res.spicyError = spicyErr;
        return res;
    }

    /** Spicy Lyrics API → Result (строки + послоговые/пословные данные + атрибуция). */
    private static Result fromSpicy(SpicyLyricsApi.Result sr) {
        List<String> texts = new ArrayList<>();
        List<Long> times = new ArrayList<>();
        List<SpicyLyricsApi.Line> keep = new ArrayList<>();
        for (SpicyLyricsApi.Line l : sr.lines) {
            if (l.text == null || l.text.trim().isEmpty()) continue;
            texts.add(l.text.trim());
            times.add(l.startMs);
            keep.add(l);
        }
        if (texts.isEmpty()) return null;
        boolean synced = !"Static".equals(sr.type);
        // Подпись источника — по полю source ответа (spicy_lyrics / apple_music / spotify / unknown),
        // а не «Spicy Lyrics» всегда: Apple Music приходит тем же endpoint'ом, когда синка сообщества нет.
        String who;
        if ("spicy_lyrics".equals(sr.source)) who = "Spicy Lyrics";
        else if ("apple_music".equals(sr.source)) who = "Apple Music";
        else if ("spotify".equals(sr.source)) who = "Spotify";
        else who = "Spicy Lyrics API";
        String src = "Syllable".equals(sr.type) ? who + " · по слогам" : who;
        Result r = new Result(texts, synced ? times : null, null, src);
        r.credit = sr.credit();
        r.creditUrl = !sr.uploaderUrl.isEmpty() ? sr.uploaderUrl : sr.makerUrl;
        r.creditUploader = sr.uploader;
        r.creditUploaderUrl = sr.uploaderUrl;
        r.creditMaker = sr.maker;
        r.creditMakerUrl = sr.makerUrl;
        if (synced) r.syl = keep;
        return r;
    }

    /** Послоговой синхронизации нет — раскладываем построчные тайминги по словам. */
    private static Result withWords(Result r) {
        if (r != null && r.syl == null && r.isSynced()) {
            r.syl = SpicyLyricsApi.fromLineSynced(r.lines, r.times);
        }
        return r;
    }

    // ------------------------------------------------------------ Spotify color-lyrics

    private static Result fetchSpotify(String token, String trackId) {
        try {
            String url = SPCLIENT + "/color-lyrics/v2/track/" + trackId
                    + "?format=json&vocalRemoval=false&market=from_token";
            String bearer = token.startsWith("Bearer ") ? token : "Bearer " + token;
            String body = httpGet(url, bearer, true);
            if (body == null || body.isEmpty()) return null;
            JSONObject o = new JSONObject(body);
            JSONObject lyr = o.optJSONObject("lyrics");
            if (lyr == null) return null;
            String syncType = lyr.optString("syncType", "");
            String provider = lyr.optString("providerDisplayName", lyr.optString("provider", ""));
            JSONArray arr = lyr.optJSONArray("lines");
            if (arr == null || arr.length() == 0) return null;
            boolean synced = "LINE_SYNCED".equals(syncType);
            List<String> texts = new ArrayList<>();
            List<Long> times = synced ? new ArrayList<>() : null;
            for (int i = 0; i < arr.length(); i++) {
                JSONObject ln = arr.optJSONObject(i);
                if (ln == null) continue;
                String w = ln.optString("words", "");
                w = w == null ? "" : w.replace('\n', ' ').trim();
                if (w.isEmpty()) continue; // пустые служебные строки (интро/паузы) пропускаем
                long ms = 0;
                try {
                    ms = Long.parseLong(ln.optString("startTimeMs", "0").trim());
                } catch (Exception ignored) {}
                texts.add(w);
                if (times != null) times.add(ms);
            }
            if (texts.isEmpty()) return null;
            String src = (provider == null || provider.isEmpty()) ? "Spotify" : "Spotify · " + provider;
            return new Result(texts, times, null, src);
        } catch (Throwable t) {
            android.util.Log.w("SpicyPlayer", "spotify lyrics: " + t);
            return null;
        }
    }

    // ------------------------------------------------------------ LRCLIB

    private static Result fetchLrclib(String artist, String title, String album, long durationMs) {
        try {
            String base = "https://lrclib.net/api/";
            long durSec = Math.round(durationMs / 1000.0);
            StringBuilder q = new StringBuilder();
            q.append("artist_name=").append(enc(artist)).append("&track_name=").append(enc(title));
            if (durSec > 0) q.append("&duration=").append(durSec);
            if (album != null && !album.isEmpty()) q.append("&album_name=").append(enc(album));
            String[] netErr = {null};
            String body = httpGetChecked(base + "get?" + q, null, false, netErr);
            if (netErr[0] != null) return null; // нет связи — не ждём ещё 2 таймаута
            Result r = parseOne(body);
            if (r != null) return r;

            String sbody = httpGetChecked(base + "search?track_name=" + enc(title) + "&artist_name=" + enc(artist), null, false, netErr);
            if (netErr[0] != null) return null;
            r = pick(sbody);
            if (r != null) return r;

            if (artist != null && !artist.isEmpty()) {
                String tbody = httpGetChecked(base + "search?track_name=" + enc(title), null, false, netErr);
                r = pick(tbody);
                if (r != null) return r;
            }
            return null;
        } catch (Exception e) {
            return null;
        }
    }

    private static Result parseOne(String body) {
        if (body == null || body.isEmpty()) return null;
        try {
            JSONObject o = new JSONObject(body);
            return fromJson(o);
        } catch (Throwable ignored) {}
        return null;
    }

    private static Result pick(String body) {
        if (body == null) return null;
        try {
            JSONArray arr = new JSONArray(body);
            Result plain = null;
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                Result r = fromJson(o);
                if (r == null) continue;
                if (r.isSynced()) return r;   // синхронный вариант лучше обычного текста
                if (plain == null) plain = r;
            }
            return plain;
        } catch (Throwable ignored) {}
        return null;
    }

    private static Result fromJson(JSONObject o) {
        if (o == null) return null;
        if (o.optBoolean("instrumental", false)) {
            List<String> l = new ArrayList<>();
            l.add("Инструментальная композиция");
            return new Result(l, null, null, "LRCLIB");
        }
        String synced = o.optString("syncedLyrics", "");
        if (synced != null && !synced.trim().isEmpty()) {
            Result r = parseSynced(synced);
            if (r != null && !r.lines.isEmpty()) return r;
        }
        List<String> lines = plainLines(o.optString("plainLyrics", ""));
        if (!lines.isEmpty()) return new Result(lines, null, null, "LRCLIB");
        return null;
    }

    /** Parses LRC "[mm:ss.xx] text" lines into (timeMs, text) pairs sorted by time. */
    private static Result parseSynced(String synced) {
        List<long[]> order = new ArrayList<>(); // {timeMs, seq}
        List<String> texts = new ArrayList<>();
        int seq = 0;
        for (String raw : synced.split("\\r?\\n")) {
            String line = raw.trim();
            if (line.isEmpty()) continue;
            Matcher m = SYNC_LINE.matcher(line);
            if (!m.matches()) continue;
            String tags = m.group(1);
            String text = WORD_TAG.matcher(m.group(2) == null ? "" : m.group(2)).replaceAll("").trim();
            Matcher tm = TAG.matcher(tags);
            while (tm.find()) {
                long min = Long.parseLong(tm.group(1));
                long sec = Long.parseLong(tm.group(2));
                String frac = tm.group(3);
                long ms = 0;
                if (frac != null && !frac.isEmpty()) {
                    if (frac.length() == 1) ms = Long.parseLong(frac) * 100;
                    else if (frac.length() == 2) ms = Long.parseLong(frac) * 10;
                    else ms = Long.parseLong(frac.substring(0, 3));
                }
                order.add(new long[]{min * 60000L + sec * 1000L + ms, seq++});
                texts.add(text);
            }
        }
        if (texts.isEmpty()) return null;
        Collections.sort(order, (a, b) -> a[0] != b[0] ? Long.compare(a[0], b[0]) : Long.compare(a[1], b[1]));
        List<String> lines = new ArrayList<>(order.size());
        List<Long> times = new ArrayList<>(order.size());
        long lastTime = -1;
        for (long[] o : order) {
            if (o[0] == lastTime) continue; // duplicate tag for the same moment
            lastTime = o[0];
            times.add(o[0]);
            lines.add(texts.get((int) o[1]));
        }
        if (lines.isEmpty()) return null;
        return new Result(lines, times, null, "LRCLIB");
    }

    private static List<String> plainLines(String plain) {
        List<String> out = new ArrayList<>();
        if (plain == null) return out;
        for (String raw : plain.split("\\r?\\n")) {
            String line = raw.trim();
            if (line.isEmpty()) continue;
            if (META_TAG.matcher(line).matches()) continue;
            line = TIME_TAG.matcher(line).replaceAll("");
            line = WORD_TAG.matcher(line).replaceAll("");
            line = line.trim();
            if (line.isEmpty()) continue;
            if (!out.isEmpty() && out.get(out.size() - 1).equals(line)) continue;
            out.add(line);
        }
        return out;
    }

    private static String enc(String s) {
        try {
            return URLEncoder.encode(s == null ? "" : s, "UTF-8");
        } catch (Exception e) {
            return "";
        }
    }

    private static String httpGet(String urlStr, String bearer, boolean webPlayer) {
        return httpGetChecked(urlStr, bearer, webPlayer, null);
    }

    private static String httpGetChecked(String urlStr, String bearer, boolean webPlayer, String[] netErrOut) {
        try {
            HttpURLConnection c = (HttpURLConnection) new URL(urlStr).openConnection();
            c.setConnectTimeout(6000);
            c.setReadTimeout(9000);
            c.setRequestProperty("User-Agent", UA);
            c.setRequestProperty("Accept", "application/json");
            if (bearer != null) c.setRequestProperty("Authorization", bearer);
            if (webPlayer) {
                c.setRequestProperty("App-Platform", "WebPlayer");
                c.setRequestProperty("Origin", "https://open.spotify.com");
                c.setRequestProperty("Referer", "https://open.spotify.com/");
            }
            int code = c.getResponseCode();
            if (code >= 400) {
                android.util.Log.w("SpicyPlayer", "lyrics http " + code + " " + urlStr);
                c.disconnect();
                return null;
            }
            InputStream in = c.getInputStream();
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) bo.write(buf, 0, n);
            in.close();
            c.disconnect();
            return new String(bo.toByteArray(), StandardCharsets.UTF_8);
        } catch (java.net.UnknownHostException | java.net.ConnectException | java.net.SocketTimeoutException e) {
            if (netErrOut != null) netErrOut[0] = e.getClass().getSimpleName();
            return null;
        } catch (Exception e) {
            return null;
        }
    }
}
