package dev.mrpauk.spicyplayer;

import android.content.Context;
import android.util.Log;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Третий запасной источник полных треков (после YouTube и SoundCloud) — muzofond.fm.
 * Помогает с русским андеграундом, которого нет на YouTube/SoundCloud или он там только как 30с SNIP
 * (пример: «itzice, k1n1ch — Не нажимай на эту кнопку (the race freestyle)», 320 кбит/с MP3).
 */
public final class MuzofondAudio {

    private static final String TAG = "SpicyPlayer";
    private static final String UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36";
    private static final String REFERER = "https://muzofond.fm/";
    private static final Pattern DUR_P = Pattern.compile("data-duration=\"(\\d+)\"");
    private static final Pattern URL_P = Pattern.compile("class=\"play\"[^>]*data-url=\"([^\"]+)\"");
    private static final Pattern ART_P = Pattern.compile("class=\"artist\"[^>]*>(.*?)</span>", Pattern.DOTALL);
    private static final Pattern TRK_P = Pattern.compile("class=\"track\"[^>]*>(.*?)</span>", Pattern.DOTALL);
    private static final Pattern TAG_P = Pattern.compile("<[^>]+>");

    private static final long MIN_REQ_GAP_MS = 400L;
    private static long lastReqMs = 0L;
    private static final Object RATE_LOCK = new Object();

    private static final int CACHE_MAX_FILES = 10;
    private static final long CACHE_MAX_BYTES = 60L * 1024 * 1024;
    private static final long MAX_DOWNLOAD_BYTES = 35L * 1024 * 1024;
    private static final Pattern NUM_ENTITY_P = Pattern.compile("&#(\\d+);");
    private static final Pattern HEX_ENTITY_P = Pattern.compile("&#[xX]([0-9a-fA-F]+);");
    private static final Object CACHE_LOCK = new Object();

    public static final class Cand {
        public final String url;
        public final String artist;
        public final String title;
        public final int durSec;
        public final double score;

        Cand(String url, String artist, String title, int durSec, double score) {
            this.url = url;
            this.artist = artist;
            this.title = title;
            this.durSec = durSec;
            this.score = score;
        }
    }

    public interface Progress { void onProgress(int pct); }

    private MuzofondAudio() {}

    private static void throttle() {
        synchronized (RATE_LOCK) {
            long wait = MIN_REQ_GAP_MS - (System.currentTimeMillis() - lastReqMs);
            if (wait > 0) {
                try {
                    Thread.sleep(wait);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                }
            }
            lastReqMs = System.currentTimeMillis();
        }
    }

    private static String fetchSearchHtml(String query) throws IOException {
        throttle();
        String enc = URLEncoder.encode(query, "UTF-8").replace("+", "%20");
        HttpURLConnection c = (HttpURLConnection) new URL("https://muzofond.fm/search/" + enc).openConnection();
        c.setConnectTimeout(3500);
        c.setReadTimeout(6000);
        c.setInstanceFollowRedirects(true);
        c.setRequestProperty("User-Agent", UA);
        c.setRequestProperty("Accept-Language", "ru-RU,ru;q=0.9,en;q=0.8");
        try {
            int code = c.getResponseCode();
            if (code == 451 || code == 404) return "";
            if (code != 200) throw new IOException("HTTP " + code);
            // Читаем байты целиком и декодируем UTF-8 один раз — иначе кириллица рвётся на границе чанка
            ByteArrayOutputStream bo = new ByteArrayOutputStream(65536);
            try (InputStream in = c.getInputStream()) {
                byte[] buf = new byte[8192];
                int n;
                while ((n = in.read(buf)) > 0 && bo.size() < 450_000) {
                    int take = Math.min(n, 450_000 - bo.size());
                    bo.write(buf, 0, take);
                }
            }
            return new String(bo.toByteArray(), StandardCharsets.UTF_8);
        } finally {
            c.disconnect();
        }
    }

    private static String stripAndDecode(String s) {
        if (s == null) return "";
        s = TAG_P.matcher(s).replaceAll("");
        s = s.replace("&amp;", "&")
                .replace("&quot;", "\"")
                .replace("&#39;", "'")
                .replace("&#039;", "'")
                .replace("&apos;", "'")
                .replace("&lt;", "<")
                .replace("&gt;", ">")
                .replace("&nbsp;", " ")
                .replace("&mdash;", "—")
                .replace("&ndash;", "–")
                .replace("&laquo;", "«")
                .replace("&raquo;", "»");
        s = decodeNumericEntities(s, NUM_ENTITY_P, 10);
        s = decodeNumericEntities(s, HEX_ENTITY_P, 16);
        return s.replaceAll("\\s+", " ").trim();
    }

    private static String decodeNumericEntities(String s, Pattern p, int radix) {
        Matcher m = p.matcher(s);
        StringBuffer sb = new StringBuffer();
        while (m.find()) {
            try {
                int cp = Integer.parseInt(m.group(1), radix);
                if (cp > 0 && cp <= 0x10FFFF) {
                    m.appendReplacement(sb, Matcher.quoteReplacement(new String(Character.toChars(cp))));
                }
            } catch (Throwable ignored) {}
        }
        m.appendTail(sb);
        return sb.toString();
    }

    private static double score(String candArtist, String candTitle, int durSec,
                                String trackTitle, String trackArtists, long durationMs) {
        String low = (candArtist + " " + candTitle).toLowerCase(Locale.ROOT);
        if (YouTubeAudio.hasBadWord(low, trackTitle)) return -100.0;

        String tNorm = YouTubeAudio.norm(trackTitle);
        String tFull = YouTubeAudio.normFull(trackTitle);
        String cNorm = YouTubeAudio.norm(candTitle);
        String cFull = YouTubeAudio.normFull(candTitle);

        double trel = 0;
        Set<String> tw = YouTubeAudio.words(tFull);
        if (!tw.isEmpty()) trel = (double) YouTubeAudio.common(tw, YouTubeAudio.words(cFull)) / tw.size();
        if (trel < 1.0 && !tFull.isEmpty()) {
            Set<String> twp = YouTubeAudio.words(YouTubeAudio.normPhonetic(tFull));
            Set<String> cwp = YouTubeAudio.words(YouTubeAudio.normPhonetic(cFull));
            if (!twp.isEmpty()) trel = Math.max(trel, (double) YouTubeAudio.common(twp, cwp) / twp.size());
        }
        if (!tNorm.isEmpty() && cNorm.contains(tNorm)) trel = 1.0;
        if (trel < 0.7) return -100.0;

        double am = YouTubeAudio.artistMatchScore(cFull, YouTubeAudio.norm(candArtist), trackArtists);
        if (am <= 0.0) return -100.0;

        double s = 6.0 * trel + 4.0 * am;
        double exp = durationMs / 1000.0;
        if (durSec > 0 && exp > 25) {
            double diff = Math.abs(durSec - exp);
            double tol = Math.max(8.0, exp * 0.05);
            if (diff > tol) return -100.0;
            if (diff <= 2.5) s += 8.0;
            else if (diff <= 5.0) s += 4.0;
        } else if (durSec <= 0 && exp > 25) {
            return -100.0;
        }
        return s;
    }

    /** Поиск до 3 кандидатов. Бросает IOException при сетевой ошибке / троттлинге. */
    public static List<Cand> findCandidatesChecked(String title, String artists, long durationMs) throws IOException {
        String st = YouTubeAudio.searchTitle(title);
        String t = st.isEmpty() ? (title == null ? "" : title.trim()) : st;
        if (t.isEmpty()) return Collections.emptyList();
        String a = artists == null ? "" : artists;
        int ci = a.indexOf(',');
        if (ci > 0) a = a.substring(0, ci);
        a = a.trim();

        LinkedHashSet<String> queries = new LinkedHashSet<>();
        if (!a.isEmpty()) queries.add(a + " " + t);
        queries.add(t);

        List<Cand> out = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        IOException lastErr = null;
        boolean anyOk = false;

        for (String q : queries) {
            String html;
            try {
                html = fetchSearchHtml(q);
                anyOk = true;
            } catch (IOException e) {
                lastErr = e;
                continue;
            }
            if (html.isEmpty()) continue;
            String[] parts = html.split("<li class=\"item\"");
            for (int i = 1; i < parts.length; i++) {
                String p = parts[i];
                if (p.length() > 6000) p = p.substring(0, 6000);
                Matcher um = URL_P.matcher(p);
                if (!um.find()) continue;
                String mp3 = um.group(1).trim();
                if (!mp3.startsWith("https://") || seen.contains(mp3)) continue;
                Matcher dm = DUR_P.matcher(p.substring(0, Math.min(350, p.length())));
                int dur = 0;
                if (dm.find()) {
                    try { dur = Integer.parseInt(dm.group(1)); } catch (NumberFormatException ignored) {}
                }
                Matcher am = ART_P.matcher(p);
                Matcher tm = TRK_P.matcher(p);
                String ar = am.find() ? stripAndDecode(am.group(1)) : "";
                String tr = tm.find() ? stripAndDecode(tm.group(1)) : "";
                double sc = score(ar, tr, dur, title, artists, durationMs);
                if (sc < 8.0) continue;
                seen.add(mp3);
                out.add(new Cand(mp3, ar, tr, dur, sc));
            }
            if (!out.isEmpty()) break;
        }
        if (!anyOk && lastErr != null) throw lastErr;
        Collections.sort(out, (x, y) -> Double.compare(y.score, x.score));
        return out.size() > 3 ? new ArrayList<>(out.subList(0, 3)) : out;
    }

    public static void download(Cand cand, File dst, Progress progress) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(cand.url).openConnection();
        c.setConnectTimeout(8000);
        c.setReadTimeout(15000);
        c.setInstanceFollowRedirects(true);
        c.setRequestProperty("User-Agent", UA);
        c.setRequestProperty("Referer", REFERER);
        try {
            int code = c.getResponseCode();
            if (code != 200) throw new IOException("HTTP " + code);
            long total = c.getContentLengthLong();
            if (total > MAX_DOWNLOAD_BYTES) throw new IOException("файл слишком большой (" + total + " байт)");
            long got = 0;
            int lastPct = -1;
            try (InputStream in = c.getInputStream(); FileOutputStream out = new FileOutputStream(dst)) {
                byte[] buf = new byte[32768];
                int n;
                while ((n = in.read(buf)) > 0) {
                    got += n;
                    if (got > MAX_DOWNLOAD_BYTES) throw new IOException("превышен лимит размера файла");
                    out.write(buf, 0, n);
                    if (progress != null && total > 0) {
                        int pct = (int) Math.min(100, got * 100 / total);
                        if (pct != lastPct) {
                            lastPct = pct;
                            progress.onProgress(pct);
                        }
                    }
                }
            }
            if (got < 50_000) throw new IOException("файл слишком маленький (" + got + " байт)");
            if (total > 0 && got < total) throw new IOException("загрузка оборвана (" + got + " из " + total + " байт)");
            Log.i(TAG, "mz download OK: " + cand.artist + " - " + cand.title + " -> " + got + " bytes");
        } finally {
            c.disconnect();
        }
    }

    // ------------------------------------------------------------------ cache для плеера

    private static File cacheDir(Context c) {
        File d = new File(LocalLibrary.baseDir(c), "mz_cache");
        if (!d.exists()) d.mkdirs();
        return d;
    }

    private static String cacheKey(Track t) {
        String id = (t == null || t.id == null) ? "" : t.id;
        return id.replaceAll("[^A-Za-z0-9_-]", "_");
    }

    public static File cachedFile(Context c, Track t) {
        if (c == null || t == null || t.id == null || t.id.isEmpty()) return null;
        synchronized (CACHE_LOCK) {
            File f = new File(cacheDir(c), cacheKey(t) + ".mp3");
            if (f.exists() && f.length() > 50_000) {
                f.setLastModified(System.currentTimeMillis());
                return f;
            }
            return null;
        }
    }

    private static void pruneCache(File dir, String keepKey) {
        File[] fs = dir.listFiles();
        if (fs == null) return;
        List<File> items = new ArrayList<>();
        long total = 0;
        for (File f : fs) {
            if (f.getName().endsWith(".mp3") && f.length() > 8192) {
                items.add(f);
                total += f.length();
            }
        }
        int remaining = items.size();
        if (remaining <= CACHE_MAX_FILES && total <= CACHE_MAX_BYTES) return;
        Collections.sort(items, (a, b) -> Long.compare(a.lastModified(), b.lastModified()));
        String keep = keepKey + ".mp3";
        for (File f : items) {
            if (remaining <= CACHE_MAX_FILES && total <= CACHE_MAX_BYTES) break;
            if (f.getName().equals(keep)) continue;
            long sz = f.length();
            if (f.delete()) {
                total -= sz;
                remaining--;
            }
        }
    }

    public static File ensureCachedFile(Context c, Track t) {
        if (c == null || t == null || t.id == null || t.id.isEmpty()) return null;
        File existing = cachedFile(c, t);
        if (existing != null) return existing;
        File dir = cacheDir(c);
        String key = cacheKey(t);
        File dst = new File(dir, key + ".mp3");
        // Уникальный .part — не держим CACHE_LOCK на время сети/загрузки
        File part = new File(dir, key + "_" + System.nanoTime() + ".mp3.part");
        try {
            List<Cand> cands = findCandidatesChecked(t.title, t.artists, t.durationMs);
            for (Cand cand : cands) {
                try {
                    if (part.exists()) part.delete();
                    download(cand, part, null);
                    synchronized (CACHE_LOCK) {
                        if (dst.exists() && dst.length() > 50_000) {
                            part.delete();
                            dst.setLastModified(System.currentTimeMillis());
                            return dst;
                        }
                        if (dst.exists()) dst.delete();
                        if (part.renameTo(dst)) {
                            pruneCache(dir, key);
                            return dst;
                        }
                    }
                } catch (Throwable e) {
                    Log.w(TAG, "mz cand failed (" + cand.title + "): " + e);
                    try { if (part.exists()) part.delete(); } catch (Throwable ignored) {}
                }
            }
        } catch (Throwable e) {
            Log.w(TAG, "mz search failed: " + e);
        } finally {
            try { if (part.exists()) part.delete(); } catch (Throwable ignored) {}
        }
        return null;
    }
}
