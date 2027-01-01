package dev.mrpauk.spicyplayer;

import android.util.Log;

import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Последний запасной вариант: 30-секундное превью трека из публичной embed-страницы Spotify.
 * Нужен для треков, которых нет ни на YouTube, ни на SoundCloud (они есть только в каталоге Spotify:
 * «She can't see it», «Numb Life» и т.п.). Страница https://open.spotify.com/embed/track/&lt;id&gt;
 * отдаётся без авторизации и содержит ссылку на mp3-превью (p.scdn.co/mp3-preview/...).
 */
public final class SpotifyPreview {

    private static final String TAG = "SpicyPlayer";
    private static final Pattern PREVIEW = Pattern.compile("https://p\\.scdn\\.co/mp3-preview/[A-Za-z0-9]+");
    private static final String UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36";
    private static final Map<String, String> CACHE = new LinkedHashMap<String, String>(16, 0.75f, true) {
        @Override protected boolean removeEldestEntry(Map.Entry<String, String> e) { return size() > 24; }
    };

    private SpotifyPreview() {}

    /** URL mp3-превью (30 с) или null, если превью нет / сеть недоступна. Блокирующий вызов — не из main-потока. */
    public static String resolveUrl(String trackId) {
        if (trackId == null || trackId.length() < 10 || trackId.startsWith("dz") || trackId.startsWith("it")) {
            return null;
        }
        synchronized (CACHE) {
            if (CACHE.containsKey(trackId)) return CACHE.get(trackId);
        }
        String url = null;
        boolean definitive = false;
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL("https://open.spotify.com/embed/track/" + trackId).openConnection();
            c.setConnectTimeout(6000);
            c.setReadTimeout(8000);
            c.setRequestProperty("User-Agent", UA);
            c.setRequestProperty("Accept-Language", "en");
            int code = c.getResponseCode();
            if (code == 200) {
                definitive = true;
                StringBuilder sb = new StringBuilder();
                try (InputStream in = c.getInputStream()) {
                    byte[] buf = new byte[8192];
                    int n;
                    while ((n = in.read(buf)) > 0 && sb.length() < 700000) {
                        sb.append(new String(buf, 0, n, StandardCharsets.UTF_8));
                    }
                }
                Matcher m = PREVIEW.matcher(sb);
                if (m.find()) url = m.group();
            } else if (code == 404) {
                definitive = true;
            }
        } catch (Throwable e) {
            Log.w(TAG, "preview lookup: " + e);
        } finally {
            if (c != null) c.disconnect();
        }
        // Кэшируем только окончательный ответ (200/404): временные сетевые ошибки и 429/5xx не «залипают» как null
        if (definitive) {
            synchronized (CACHE) { CACHE.put(trackId, url); }
        }
        Log.i(TAG, "preview " + trackId + " -> " + (url == null ? (definitive ? "нет" : "ошибка") : "ok"));
        return url;
    }
}
