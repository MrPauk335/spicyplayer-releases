package dev.mrpauk.spicyplayer;

import android.app.NotificationManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.media.MediaMetadata;
import android.media.session.MediaController;
import android.media.session.MediaSessionManager;
import android.media.session.PlaybackState;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.Settings;
import android.util.Log;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * "Пульт" для официального Spotify (пакет com.spotify.music): читает метадату/позицию/состояние
 * его MediaSession и управляет воспроизведением (play/pause/next/prev/seek).
 *
 * Доступ к чужим MediaSession даёт только NotificationListenerService того же пакета
 * (см. {@link RemoteNotificationService}); без выданного доступа {@link #state()} всегда
 * возвращает available=false. Контракт для T4 (интеграции в UI) — в docs/AGENT_COORD.md.
 *
 * Все обращения к binder-объектам Spotify обёрнуты в try/catch: приложение не должно падать,
 * если Spotify не установлен, не запущен или доступ к уведомлениям отозван.
 */
public final class RemoteSpotify {

    public static final String SPOTIFY_PKG = "com.spotify.music";
    private static final String TAG = "SpicyPlayer";
    private static final long POLL_MS = 1000;
    private static final long NO_ACCESS_POLL_MS = 10000;
    private static final long POS_EPS_MS = 900;

    /** Снимок состояния удалённого Spotify. Никогда не null (см. {@link #state()}). */
    public static final class State {
        public String title = "";
        public String artist = "";
        public String album = "";
        public String artUri;      // content:// или https, может быть null
        public long positionMs;
        public long durationMs;
        public boolean playing;    // PLAYING/BUFFERING
        public boolean available;  // есть сессия Spotify в состоянии PLAYING/BUFFERING/PAUSED с метаданными

        // Дополнения сверх контракта T4 (не ломают его; можно игнорировать).
        public boolean ad;         // сейчас играет рекламная вставка Free-тарифа
        public String trackId;     // "чистый" Spotify id трека (без "spotify:track:"), может быть null
        public float speed = 1f;   // скорость воспроизведения снимка (для экстраполяции позиции)

        long snapshotAt;           // elapsedRealtime снимка

        State copy() {
            State c = new State();
            c.title = title;
            c.artist = artist;
            c.album = album;
            c.artUri = artUri;
            c.positionMs = positionMs;
            c.durationMs = durationMs;
            c.playing = playing;
            c.available = available;
            c.ad = ad;
            c.trackId = trackId;
            c.speed = speed;
            c.snapshotAt = snapshotAt;
            return c;
        }
    }

    public interface Listener {
        void onRemoteState(State s); // вызывается на главном потоке
    }

    private static volatile RemoteSpotify instance;

    private final Context app;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService worker = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "RemoteSpotify");
        t.setDaemon(true);
        return t;
    });
    private final CopyOnWriteArrayList<Listener> listeners = new CopyOnWriteArrayList<>();
    private final AtomicBoolean refreshing = new AtomicBoolean(false);

    private volatile State current = new State();
    private volatile boolean started = false;
    private long lastKickAt = 0;
    private String lastLoggedKey = "";

    private final Runnable tick = new Runnable() {
        @Override public void run() {
            if (!started) return;
            // Не спамим MediaSessionService ежесекундно, если доступ к уведомлениям не выдан
            if (!hasAccess(app)) {
                main.postDelayed(this, NO_ACCESS_POLL_MS);
                return;
            }
            refreshAsync();
            main.postDelayed(this, POLL_MS);
        }
    };

    private RemoteSpotify(Context ctx) {
        app = ctx.getApplicationContext();
    }

    public static RemoteSpotify get(Context ctx) {
        RemoteSpotify r = instance;
        if (r == null) {
            synchronized (RemoteSpotify.class) {
                r = instance;
                if (r == null) {
                    r = new RemoteSpotify(ctx);
                    instance = r;
                }
            }
        }
        return r;
    }

    // ---------------------------------------------------------------- статика

    /** Установлен ли официальный Spotify (com.spotify.music). */
    public static boolean isInstalled(Context ctx) {
        try {
            PackageManager pm = ctx.getApplicationContext().getPackageManager();
            return pm.getPackageInfo(SPOTIFY_PKG, 0) != null;
        } catch (Throwable t) {
            return false;
        }
    }

    /** Выдан ли нашему пакету доступ к уведомлениям (NotificationListenerService). */
    public static boolean hasAccess(Context ctx) {
        Context app = ctx.getApplicationContext();
        if (Build.VERSION.SDK_INT >= 27) {
            try {
                NotificationManager nm = (NotificationManager) app.getSystemService(Context.NOTIFICATION_SERVICE);
                if (nm != null && nm.isNotificationListenerAccessGranted(RemoteNotificationService.component(app))) {
                    return true;
                }
            } catch (Throwable ignored) {
            }
        }
        try {
            String flat = Settings.Secure.getString(app.getContentResolver(), "enabled_notification_listeners");
            return flat != null && flat.contains(RemoteNotificationService.component(app).flattenToString());
        } catch (Throwable t) {
            return false;
        }
    }

    /** Интент на системный экран «Доступ к уведомлениям» (там включить Spicy Player). */
    public static Intent accessSettingsIntent() {
        Intent i = new Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS);
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        return i;
    }

    // ---------------------------------------------------------------- жизненный цикл

    /** Идемпотентно: можно звать из onCreate Activity. */
    public void start() {
        if (started) return;
        started = true;
        Log.i(TAG, "remote: start (installed=" + isInstalled(app) + " access=" + hasAccess(app) + ")");
        try {
            if (hasAccess(app)) RemoteNotificationService.requestRebind(app);
        } catch (Throwable ignored) {
        }
        main.removeCallbacks(tick);
        main.post(tick);
    }

    /** Останавливает опрос. Слушателей снимай сам через {@link #removeListener}. */
    public void stop() {
        if (!started) return;
        started = false;
        main.removeCallbacks(tick);
        current = new State();
        Log.i(TAG, "remote: stop");
    }

    public void addListener(Listener l) {
        if (l != null && !listeners.contains(l)) listeners.add(l);
    }

    public void removeListener(Listener l) {
        if (l != null) listeners.remove(l);
    }

    /** Текущее состояние; никогда не null. Позиция экстраполируется на «сейчас». */
    public State state() {
        return liveSnapshot(current);
    }

    // ---------------------------------------------------------------- команды

    public void play() {
        MediaController c = controller();
        if (c == null) return;
        try {
            Log.i(TAG, "remote: play()");
            c.getTransportControls().play();
        } catch (Throwable t) {
            Log.w(TAG, "remote: play failed: " + t);
        }
        poke();
    }

    public void pause() {
        MediaController c = controller();
        if (c == null) return;
        try {
            Log.i(TAG, "remote: pause()");
            c.getTransportControls().pause();
        } catch (Throwable t) {
            Log.w(TAG, "remote: pause failed: " + t);
        }
        poke();
    }

    public void toggle() {
        State s = state();
        if (s.playing) pause();
        else play();
    }

    public void next() {
        MediaController c = controller();
        if (c == null) return;
        try {
            Log.i(TAG, "remote: next()");
            c.getTransportControls().skipToNext();
        } catch (Throwable t) {
            Log.w(TAG, "remote: next failed: " + t);
        }
        poke();
    }

    public void prev() {
        MediaController c = controller();
        if (c == null) return;
        try {
            Log.i(TAG, "remote: prev()");
            c.getTransportControls().skipToPrevious();
        } catch (Throwable t) {
            Log.w(TAG, "remote: prev failed: " + t);
        }
        poke();
    }

    public void seekTo(long ms) {
        MediaController c = controller();
        if (c == null) return;
        long target = Math.max(0, ms);
        try {
            Log.i(TAG, "remote: seekTo(" + target + ")");
            c.getTransportControls().seekTo(target);
        } catch (Throwable t) {
            Log.w(TAG, "remote: seek failed: " + t);
        }
        poke();
    }

    // ---------------------------------------------------------------- внутреннее

    /** Быстрый повторный опрос после команды/уведомления от Spotify (с дебаунсом). */
    void onListenerEvent() {
        if (!started) return;
        long now = SystemClock.elapsedRealtime();
        if (now - lastKickAt < 200) return;
        lastKickAt = now;
        refreshAsync();
    }

    private void poke() {
        main.removeCallbacks(pokeTick);
        main.postDelayed(pokeTick, 350);
        main.postDelayed(pokeTick, 1200);
    }

    private final Runnable pokeTick = new Runnable() {
        @Override public void run() {
            if (started) refreshAsync();
        }
    };

    private void refreshAsync() {
        if (!started) return;
        if (!refreshing.compareAndSet(false, true)) return;
        worker.execute(() -> {
            State s = null;
            try {
                s = readNow();
            } catch (Throwable t) {
                Log.w(TAG, "remote: read failed: " + t);
            }
            final State res = s == null ? new State() : s;
            main.post(() -> {
                refreshing.set(false);
                if (!started) return;
                publish(res);
            });
        });
    }

    private void publish(State s) {
        State prev = current;
        boolean keyChanged = prev.available != s.available
                || prev.playing != s.playing
                || prev.ad != s.ad
                || !eq(prev.title, s.title)
                || !eq(prev.artist, s.artist)
                || !eq(prev.album, s.album)
                || !eq(prev.artUri, s.artUri)
                || !eq(prev.trackId, s.trackId)
                || prev.durationMs != s.durationMs;
        if (!keyChanged) {
            // только позиция: дёргаем слушателей, если сдвинулась заметно или изменилась скорость
            if (!s.available) return;
            long drift = Math.abs(prev.positionMs - s.positionMs);
            if (drift < POS_EPS_MS && prev.playing == s.playing && prev.speed == s.speed) return;
        }
        current = s;
        String key = (s.available ? "A" : "-") + (s.playing ? "P" : (s.available ? "p" : "-"))
                + (s.ad ? "!" : "") + "|" + s.title + "|" + s.artist + "|" + s.trackId;
        if (!key.equals(lastLoggedKey)) {
            lastLoggedKey = key;
            Log.i(TAG, "remote state: available=" + s.available + " playing=" + s.playing
                    + " ad=" + s.ad + " title='" + s.title + "' artist='" + s.artist
                    + "' dur=" + s.durationMs + " pos=" + s.positionMs + " id=" + s.trackId
                    + " art=" + (s.artUri != null));
        }
        State snap = liveSnapshot(s);
        for (Listener l : listeners) {
            try {
                l.onRemoteState(snap);
            } catch (Throwable t) {
                Log.w(TAG, "remote listener: " + t);
            }
        }
    }

    private static State liveSnapshot(State s) {
        State c = s.copy();
        if (c.playing && c.snapshotAt > 0) {
            long dt = SystemClock.elapsedRealtime() - c.snapshotAt;
            if (dt > 0 && dt < 120000 && c.speed > 0f) {
                c.positionMs = c.positionMs + (long) (dt * c.speed);
                if (c.durationMs > 0 && c.positionMs > c.durationMs) c.positionMs = c.durationMs;
            }
        }
        return c;
    }

    /** Читает актуальное состояние с сессии Spotify (вызывается на worker-потоке). */
    private State readNow() {
        State s = new State();
        MediaController best = pickController();
        if (best == null) return s;
        PlaybackState st = null;
        MediaMetadata md = null;
        try { st = best.getPlaybackState(); } catch (Throwable ignored) {}
        try { md = best.getMetadata(); } catch (Throwable ignored) {}
        if (st == null && md == null) return s;

        int state = st == null ? PlaybackState.STATE_NONE : st.getState();
        String title = text(md, MediaMetadata.METADATA_KEY_TITLE);
        String artist = text(md, MediaMetadata.METADATA_KEY_ARTIST);
        if (artist.isEmpty()) artist = text(md, MediaMetadata.METADATA_KEY_ALBUM_ARTIST);
        String album = text(md, MediaMetadata.METADATA_KEY_ALBUM);
        String artUri = text(md, MediaMetadata.METADATA_KEY_ALBUM_ART_URI);
        if (artUri.isEmpty()) artUri = text(md, MediaMetadata.METADATA_KEY_ART_URI);
        String mediaUri = text(md, MediaMetadata.METADATA_KEY_MEDIA_URI);
        String mediaId = text(md, MediaMetadata.METADATA_KEY_MEDIA_ID);
        long duration = 0;
        if (md != null) {
            try { duration = md.getLong(MediaMetadata.METADATA_KEY_DURATION); } catch (Throwable ignored) {}
        }

        boolean playing = state == PlaybackState.STATE_PLAYING || state == PlaybackState.STATE_BUFFERING;
        boolean active = playing || state == PlaybackState.STATE_PAUSED
                || state == PlaybackState.STATE_CONNECTING || state == PlaybackState.STATE_SKIPPING_TO_NEXT
                || state == PlaybackState.STATE_SKIPPING_TO_PREVIOUS || state == PlaybackState.STATE_SKIPPING_TO_QUEUE_ITEM;
        boolean available = active && !title.isEmpty();

        long now = SystemClock.elapsedRealtime();
        long pos = 0;
        float speed = 0f;
        if (st != null) {
            pos = Math.max(0, st.getPosition());
            speed = st.getPlaybackSpeed();
            if (state == PlaybackState.STATE_PLAYING) {
                if (speed <= 0f || speed > 8f) speed = 1f;
                long dt = now - st.getLastPositionUpdateTime();
                if (dt > 0 && dt < 3600000L) pos += (long) (dt * speed);
            } else {
                speed = 0f;
            }
        }
        if (duration > 0 && pos > duration) pos = duration;

        s.title = title;
        s.artist = artist;
        s.album = album;
        s.artUri = artUri.isEmpty() ? null : artUri;
        s.positionMs = pos;
        s.durationMs = Math.max(0, duration);
        s.playing = playing;
        s.available = available;
        s.ad = isAd(title, artist);
        s.trackId = parseTrackId(mediaId, mediaUri);
        s.speed = speed;
        s.snapshotAt = now;
        return s;
    }

    /** Выбирает сессию Spotify: играющую > буферизующую > паузу > просто с метаданными. */
    private MediaController pickController() {
        try {
            MediaSessionManager msm = (MediaSessionManager) app.getSystemService(Context.MEDIA_SESSION_SERVICE);
            if (msm == null) return null;
            ComponentName cn = RemoteNotificationService.component(app);
            List<MediaController> list = msm.getActiveSessions(cn);
            MediaController best = null;
            int bestScore = -1;
            for (MediaController c : list) {
                if (c == null || !SPOTIFY_PKG.equals(c.getPackageName())) continue;
                PlaybackState st = null;
                MediaMetadata md = null;
                try { st = c.getPlaybackState(); } catch (Throwable ignored) {}
                try { md = c.getMetadata(); } catch (Throwable ignored) {}
                int state = st == null ? PlaybackState.STATE_NONE : st.getState();
                String title = text(md, MediaMetadata.METADATA_KEY_TITLE);
                int score = 0;
                if (state == PlaybackState.STATE_PLAYING) score = 5;
                else if (state == PlaybackState.STATE_BUFFERING || state == PlaybackState.STATE_CONNECTING) score = 4;
                else if (state == PlaybackState.STATE_PAUSED) score = 3;
                else if (!title.isEmpty()) score = 2;
                if (score > bestScore) {
                    bestScore = score;
                    best = c;
                }
            }
            return best;
        } catch (Throwable t) {
            // SecurityException, если доступ к уведомлениям не выдан
            return null;
        }
    }

    private MediaController controller() {
        return pickController();
    }

    private static String text(MediaMetadata md, String key) {
        if (md == null) return "";
        try {
            CharSequence cs = md.getText(key);
            if (cs != null) return cs.toString().trim();
            String s = md.getString(key);
            return s == null ? "" : s.trim();
        } catch (Throwable t) {
            return "";
        }
    }

    /** Spotify отдаёт "spotify:track:<id>" (или ссылку) — оставляем только id. */
    static String parseTrackId(String mediaId, String mediaUri) {
        String raw = (mediaId != null && !mediaId.isEmpty()) ? mediaId : mediaUri;
        if (raw == null || raw.isEmpty()) return null;
        int i = raw.lastIndexOf("track:");
        if (i >= 0) raw = raw.substring(i + 6);
        int j = raw.lastIndexOf("track/");
        if (j >= 0) raw = raw.substring(j + 6);
        int q = raw.indexOf('?');
        if (q >= 0) raw = raw.substring(0, q);
        raw = raw.trim();
        if (raw.startsWith("spotify:")) raw = raw.substring(raw.lastIndexOf(':') + 1);
        return raw.isEmpty() ? null : raw;
    }

    static boolean isAd(String title, String artist) {
        String t = title == null ? "" : title.trim().toLowerCase();
        String a = artist == null ? "" : artist.trim().toLowerCase();
        return t.contains("реклама") || t.contains("реклам") || t.contains("advertisement")
                || t.equals("ad") || a.contains("реклама") || a.contains("advertisement")
                || a.equals("ad");
    }

    private static boolean eq(String a, String b) {
        return a == null ? b == null : a.equals(b);
    }
}
