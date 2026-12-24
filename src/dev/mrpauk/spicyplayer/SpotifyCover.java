package dev.mrpauk.spicyplayer;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import org.json.JSONObject;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Обложка трека официального Spotify по его trackId.
 *
 * MediaSession Spotify не отдаёт artwork URI (METADATA_KEY_ALBUM_ART_URI / ART_URI пустые),
 * поэтому в режиме пульта у трека нет обложки: в Now Playing и на экране текста — серая заглушка
 * и чёрный фон вместо размытой обложки. Берём картинку из публичного oEmbed (без токена и квот):
 *   GET https://open.spotify.com/oembed?url=https://open.spotify.com/track/&lt;id&gt;  →  thumbnail_url
 * Результат кэшируется в памяти и в SharedPreferences, чтобы не дёргать сеть на каждый тик.
 */
final class SpotifyCover {

    private static final String TAG = "SpicyPlayer";
    private static final String PREFS = "spotify_covers";
    private static final String UA = "SpicyPlayer/2.0 (Android)";

    /** trackId → url обложки; "" — спрашивали, обложки нет. */
    private static final Map<String, String> MEM = new ConcurrentHashMap<>();
    private static final ExecutorService POOL = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "spotify-cover");
        t.setDaemon(true);
        return t;
    });
    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    interface Cb {
        /** trackId — чей это результат; url — адрес обложки или "" если не нашли. Вызывается на главном потоке. */
        void onCover(String trackId, String url);
    }

    private SpotifyCover() {}

    static String oembedUrl(String trackId) {
        return "https://open.spotify.com/oembed?url=https://open.spotify.com/track/" + trackId;
    }

    /** Уже известный адрес обложки; null — ещё не спрашивали, "" — спрашивали, не нашли. */
    static String cached(Context c, String trackId) {
        if (trackId == null || trackId.isEmpty()) return null;
        String m = MEM.get(trackId);
        if (m != null) return m;
        try {
            SharedPreferences p = c.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
            if (p.contains(trackId)) {
                String v = p.getString(trackId, "");
                if (v == null) v = "";
                MEM.put(trackId, v);
                return v;
            }
        } catch (Throwable ignored) {}
        return null;
    }

    /** Асинхронно достаёт обложку (кэш → сеть). cb вызывается один раз на главном потоке. */
    static void resolve(final Context c, final String trackId, final Cb cb) {
        if (trackId == null || trackId.isEmpty()) return;
        final String known = cached(c, trackId);
        if (known != null) {
            if (cb != null) MAIN.post(() -> cb.onCover(trackId, known));
            return;
        }
        final Context app = c.getApplicationContext();
        POOL.execute(() -> {
            String url = "";
            boolean ok = false;
            try {
                String body = SpotifyApi.httpGet(oembedUrl(trackId), UA);
                if (body != null && !body.isEmpty()) {
                    JSONObject o = new JSONObject(body);
                    url = o.optString("thumbnail_url", "");
                    if (url == null) url = "";
                    ok = true;
                }
            } catch (Throwable t) {
                Log.w(TAG, "cover: " + trackId + ": " + t);
            }
            if (ok) {
                MEM.put(trackId, url);
                try {
                    app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(trackId, url).apply();
                } catch (Throwable ignored) {}
            }
            final String res = url;
            MAIN.post(() -> {
                if (cb != null) cb.onCover(trackId, res);
            });
        });
    }
}
