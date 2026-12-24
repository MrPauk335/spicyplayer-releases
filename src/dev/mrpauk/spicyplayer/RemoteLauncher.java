package dev.mrpauk.spicyplayer;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.media.session.MediaController;
import android.media.session.MediaSessionManager;
import android.net.Uri;
import android.util.Log;

import java.util.List;

/**
 * T3: запуск конкретного трека / поиска в официальном Spotify из SpicyPlayer.
 *
 * Что проверено на SM-A245F (Android 16, переподписанный Spotify 9.1.80.2221, Free):
 *  - {@link #openSearchQuery} (spotify:search:<title artist>) — РАБОТАЕТ: открывает экран поиска Spotify с запросом;
 *  - {@link #openTrack} (spotify:track:<id>) — НЕ работает на переподписанном APK: «Сталася помилка»/шторм перезапусков;
 *  - {@link #openTrackWeb} (https://open.spotify.com/track/<id>) — то же самое (Spotify перехватывает ссылку);
 *  - playFromSearch / playFromMediaId / playFromUri через MediaSession — Spotify молча игнорирует;
 *  - ACTION_MEDIA_PLAY_FROM_SEARCH — Spotify не заявляет обработчик (resolve-activity пуст).
 * На стоковом Spotify с оригинальной подписью deep-link может работать — не проверено (нужна замена APK, см. доску).
 */
public final class RemoteLauncher {

    private static final String TAG = "SpicyPlayer";

    private RemoteLauncher() {}

    // ------------------------------------------------------------ интенты

    /** spotify:search:<query> — открывает поиск Spotify. Проверено: работает на моде и стоке. */
    public static boolean openSearchQuery(Context ctx, String query) {
        String q = query == null ? "" : query.trim();
        if (q.isEmpty()) return false;
        return openUri(ctx, Uri.parse("spotify:search:" + Uri.encode(q)));
    }

    /** spotify:search:<title artist> для трека. */
    public static boolean openSearch(Context ctx, String title, String artist) {
        String t = title == null ? "" : title.trim();
        String a = artist == null ? "" : artist.trim();
        String q = (t + " " + a).trim();
        return !q.isEmpty() && openSearchQuery(ctx, q);
    }

    /** spotify:track:<id>. На переподписанном APK сломан; на стоковом — не проверено. */
    public static boolean openTrack(Context ctx, String trackId) {
        if (trackId == null || trackId.isEmpty()) return false;
        return openUri(ctx, Uri.parse("spotify:track:" + trackId));
    }

    /** https://open.spotify.com/track/<id> (Spotify сам перехватывает ссылку). */
    public static boolean openTrackWeb(Context ctx, String trackId) {
        if (trackId == null || trackId.isEmpty()) return false;
        try {
            Uri u = Uri.parse("https://open.spotify.com/track/" + Uri.encode(trackId));
            Intent i = new Intent(Intent.ACTION_VIEW, u);
            i.setPackage(RemoteSpotify.SPOTIFY_PKG);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            ctx.startActivity(i);
            Log.i(TAG, "remote: openTrackWeb " + trackId);
            return true;
        } catch (Throwable t) {
            Log.w(TAG, "remote: openTrackWeb failed: " + t);
            return false;
        }
    }

    /** Открыть произвольный spotify:/-URI в Spotify. */
    public static boolean openUri(Context ctx, Uri uri) {
        if (ctx == null || uri == null) return false;
        // 1) явно в пакет Spotify, 2) без пакета — на случай, если резолвер не любит setPackage
        for (int attempt = 0; attempt < 2; attempt++) {
            try {
                Intent i = new Intent(Intent.ACTION_VIEW, uri);
                if (attempt == 0) i.setPackage(RemoteSpotify.SPOTIFY_PKG);
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                ctx.startActivity(i);
                Log.i(TAG, "remote: openUri " + uri + " (pkg=" + (attempt == 0) + ")");
                return true;
            } catch (Throwable t) {
                if (attempt == 1) {
                    Log.w(TAG, "remote: openUri failed " + uri + ": " + t);
                    return false;
                }
            }
        }
        return false;
    }

    // ------------------------------------------------------------ MediaSession-попытки (тихий путь)

    public static boolean playFromSearch(Context ctx, String query) {
        MediaController c = spotifyController(ctx);
        if (c == null) return false;
        try {
            Log.i(TAG, "remote: playFromSearch('" + query + "')");
            c.getTransportControls().playFromSearch(query, null);
            return true;
        } catch (Throwable t) {
            Log.w(TAG, "remote: playFromSearch failed: " + t);
            return false;
        }
    }

    public static boolean playFromMediaId(Context ctx, String trackId) {
        MediaController c = spotifyController(ctx);
        if (c == null || trackId == null || trackId.isEmpty()) return false;
        try {
            Log.i(TAG, "remote: playFromMediaId spotify:track:" + trackId);
            c.getTransportControls().playFromMediaId("spotify:track:" + trackId, null);
            return true;
        } catch (Throwable t) {
            Log.w(TAG, "remote: playFromMediaId failed: " + t);
            return false;
        }
    }

    public static boolean playFromUri(Context ctx, String trackId) {
        MediaController c = spotifyController(ctx);
        if (c == null || trackId == null || trackId.isEmpty()) return false;
        try {
            Log.i(TAG, "remote: playFromUri spotify:track:" + trackId);
            c.getTransportControls().playFromUri(Uri.parse("spotify:track:" + trackId), null);
            return true;
        } catch (Throwable t) {
            Log.w(TAG, "remote: playFromUri failed: " + t);
            return false;
        }
    }

    /**
     * Системный интент голосового/ассистентского запуска: android.media.action.MEDIA_PLAY_FROM_SEARCH.
     * Возвращает true, только если какой-то Activity Spotify его вообще зарезолвил и запустился.
     */
    public static boolean mediaPlayFromSearchIntent(Context ctx, String query) {
        try {
            Intent i = new Intent("android.media.action.MEDIA_PLAY_FROM_SEARCH");
            i.putExtra(android.app.SearchManager.QUERY, query);
            i.putExtra("query", query);
            i.setPackage(RemoteSpotify.SPOTIFY_PKG);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            ctx.startActivity(i);
            Log.i(TAG, "remote: MEDIA_PLAY_FROM_SEARCH intent sent");
            return true;
        } catch (Throwable t) {
            Log.w(TAG, "remote: MEDIA_PLAY_FROM_SEARCH not handled: " + t);
            return false;
        }
    }

    private static MediaController spotifyController(Context ctx) {
        if (ctx == null) return null;
        try {
            Context app = ctx.getApplicationContext();
            MediaSessionManager msm = (MediaSessionManager) app.getSystemService(Context.MEDIA_SESSION_SERVICE);
            if (msm == null) return null;
            List<MediaController> list = msm.getActiveSessions(RemoteNotificationService.component(app));
            MediaController best = null;
            int bestScore = -1;
            for (MediaController c : list) {
                if (c == null || !RemoteSpotify.SPOTIFY_PKG.equals(c.getPackageName())) continue;
                int state = -1;
                try {
                    state = c.getPlaybackState() == null ? -1 : c.getPlaybackState().getState();
                } catch (Throwable ignored) {}
                int score = state == android.media.session.PlaybackState.STATE_PLAYING ? 3
                        : (state == android.media.session.PlaybackState.STATE_PAUSED ? 2 : 1);
                if (score > bestScore) {
                    bestScore = score;
                    best = c;
                }
            }
            return best;
        } catch (Throwable t) {
            Log.w(TAG, "remote: spotifyController failed: " + t);
            return null;
        }
    }
}
