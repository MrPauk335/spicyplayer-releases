package dev.mrpauk.spicyplayer;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ServiceInfo;
import android.graphics.Bitmap;
import android.graphics.drawable.Icon;
import android.media.AudioAttributes;
import android.media.AudioFocusRequest;
import android.media.AudioManager;
import android.media.MediaMetadata;
import android.media.MediaPlayer;
import android.media.session.MediaSession;
import android.media.session.PlaybackState;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadLocalRandom;

/**
 * Свой аудиодвижок: локальные файлы (music / sc_cache / mz_cache) → YouTube (StreamProxy) →
 * SoundCloud → Muzofond → 30-секундное превью Spotify. MediaSession + MediaStyle уведомление.
 */
public class PlayerService extends Service implements MediaPlayer.OnPreparedListener,
        MediaPlayer.OnCompletionListener, MediaPlayer.OnErrorListener {

    private static final String TAG = "SpicyPlayer";
    private static final String CHANNEL = "playback";
    private static final int NOTIF_ID = 42;

    public static final String ACTION_PLAY = "dev.mrpauk.spicyplayer.action.PLAY";
    public static final String ACTION_TOGGLE = "dev.mrpauk.spicyplayer.action.TOGGLE";
    public static final String ACTION_SET_PLAYING = "dev.mrpauk.spicyplayer.action.SET_PLAYING";
    public static final String ACTION_NEXT = "dev.mrpauk.spicyplayer.action.NEXT";
    public static final String ACTION_PREV = "dev.mrpauk.spicyplayer.action.PREV";
    public static final String ACTION_SEEK = "dev.mrpauk.spicyplayer.action.SEEK";
    public static final String ACTION_REPEAT = "dev.mrpauk.spicyplayer.action.REPEAT";
    public static final String ACTION_SHUFFLE = "dev.mrpauk.spicyplayer.action.SHUFFLE";
    public static final String ACTION_STOP = "dev.mrpauk.spicyplayer.action.STOP";

    public interface Listener { void onPlayerChanged(); }

    public static volatile PlayerService instance;

    private final CopyOnWriteArrayList<Listener> listeners = new CopyOnWriteArrayList<>();
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService io = Executors.newSingleThreadExecutor();
    /** Отдельный поток для обложек, чтобы загрузка обложки никогда не ждала цепочку поиска аудио. */
    private final ExecutorService artIo = Executors.newSingleThreadExecutor();
    /** Низкоприоритетная предзагрузка следующего трека очереди (чтобы Next/автопереход стартовали мгновенно). */
    private final ExecutorService prefetchIo = Executors.newSingleThreadExecutor();
    private volatile String prefetchedId = "";

    public Track track;
    public final List<Track> queue = new ArrayList<>();
    public int index = -1;
    public boolean playing = false;
    public boolean preparing = false;
    public boolean shuffle = false;
    public int repeat = 0; // 0 = off, 1 = all, 2 = one
    public long durationMs = 0;
    public String error = null;
    /** True when the current track is played from a full-length local file (not a 15–30 s preview). */
    public boolean local = false;
    /** True when играет только 30-секундное превью Spotify (полной версии нет ни на YouTube, ни на SoundCloud). */
    public boolean preview = false;

    private MediaPlayer mp;
    private MediaSession session;
    private Bitmap artBitmap;
    private int playToken = 0;
    private boolean foregroundStarted = false;
    private int noPreviewStreak = 0;
    private int nextShuffledIdx = -1;
    private final ArrayDeque<Track> history = new ArrayDeque<>();
    private int lastNavDir = 1; // +1 = вперёд, -1 = назад (чтобы при ошибке стрима после «Назад» не прыгало вперёд)
    private boolean retriedStream = false;
    private long pendingSeekMs = 0;
    private boolean pendingStartPaused = false;
    private String lastNotifStatus = "";

    /**
     * While a short preview is playing, watch for the full-length file to appear (PC sync tool pushes it)
     * and seamlessly switch to it at the same position.
     */
    private final Runnable upgradeCheck = new Runnable() {
        @Override public void run() {
            if (!playing || local || track == null || mp == null) return;
            File lf = LocalLibrary.fileFor(PlayerService.this, track.id);
            if (lf != null) {
                long pos = positionMs();
                Log.i(TAG, "full track arrived, switching " + track.id + " (" + track.title + ") at " + pos + " ms");
                pendingSeekMs = pos;
                boolean prevLocal = local;
                boolean prevPreview = preview;
                preparing = true;
                playing = false;
                local = true;
                preview = false;
                lastNotifStatus = "";
                if (!startPlayback(lf.getAbsolutePath(), playToken)) {
                    local = prevLocal;
                    preview = prevPreview;
                }
                return;
            }
            // статус в уведомлении: обновляем только если реально идёт загрузка полного файла
            if (DeviceSync.get(PlayerService.this).isAutoDownloadEnabled()) {
                SyncStatus.State st = SyncStatus.read(PlayerService.this);
                String ns = SyncStatus.notificationText(PlayerService.this, track, false, st);
                if (!ns.equals(lastNotifStatus)) {
                    lastNotifStatus = ns;
                    Log.i(TAG, "download status: " + ns);
                    updateNotification();
                }
                main.postDelayed(this, 1500);
            } else {
                main.postDelayed(this, 4000);
            }
        }
    };
    private AudioManager am;
    private AudioFocusRequest focusRequest;
    private boolean hasFocus = false;
    private boolean pausedByFocus = false;
    private boolean duckedByFocus = false;
    private boolean noisyRegistered = false;

    private final BroadcastReceiver noisyReceiver = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) {
            if (intent != null && AudioManager.ACTION_AUDIO_BECOMING_NOISY.equals(intent.getAction())) {
                if (playing || preparing) {
                    Log.i(TAG, "audio becoming noisy — pausing playback");
                    pausedByFocus = false;
                    setPlaying(false);
                }
            }
        }
    };

    private boolean shouldIgnoreFocusLoss() {
        if (!PcSync.enabled(this) || !PcSync.ignoreFocus(this)) return false;
        // Входящий звонок/VoIP никогда не игнорируем
        try {
            if (am != null && am.getMode() != AudioManager.MODE_NORMAL) return false;
        } catch (Throwable ignored) {}
        return true;
    }

    private final AudioManager.OnAudioFocusChangeListener focusListener = change -> {
        switch (change) {
            case AudioManager.AUDIOFOCUS_LOSS:
                if (shouldIgnoreFocusLoss()) break;
                // Another app (e.g. official Spotify) took over for good: pause and stay paused.
                pausedByFocus = false;
                hasFocus = false;
                if (playing || preparing) pauseForFocus(false);
                break;
            case AudioManager.AUDIOFOCUS_LOSS_TRANSIENT:
                // Временная потеря (звонок, будильник) — ставим на паузу с возвратом
                if (playing) {
                    pausedByFocus = true;
                    pauseForFocus(true);
                }
                break;
            case AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK:
                // Навигатор/уведомление — приглушаем громкость вместо жёсткой паузы
                if (mp != null && playing) {
                    duckedByFocus = true;
                    try { mp.setVolume(0.22f, 0.22f); } catch (Throwable ignored) {}
                }
                break;
            case AudioManager.AUDIOFOCUS_GAIN:
                hasFocus = true;
                if (duckedByFocus && mp != null) {
                    duckedByFocus = false;
                    try { mp.setVolume(1f, 1f); } catch (Throwable ignored) {}
                }
                if (pausedByFocus && mp != null && !playing && !preparing) {
                    pausedByFocus = false;
                    try {
                        mp.setVolume(1f, 1f);
                        mp.start();
                        playing = true;
                        try { PcSync.onResume(this, track, positionMs()); } catch (Throwable ignored) {}
                        updateSessionState();
                        updateNotification();
                        notifyListeners();
                    } catch (Throwable e) {
                        Log.w(TAG, "focus resume: " + e);
                    }
                }
                break;
        }
    };

    // ------------------------------------------------------------ lifecycle

    @Override public void onCreate() {
        super.onCreate();
        instance = this;
        Fonts.init(this);
        DeviceSync.get(this).start();
        try { Social.get(this).start(); } catch (Throwable ignored) {}
        am = (AudioManager) getSystemService(AUDIO_SERVICE);
        if (Build.VERSION.SDK_INT >= 26) {
            focusRequest = new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                    .setAudioAttributes(new AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_MEDIA)
                            .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
                    .setAcceptsDelayedFocusGain(false)
                    .setWillPauseWhenDucked(false)
                    .setOnAudioFocusChangeListener(focusListener, main)
                    .build();
        }
        createChannel();
        session = new MediaSession(this, "SpicyPlayer");
        session.setFlags(MediaSession.FLAG_HANDLES_MEDIA_BUTTONS | MediaSession.FLAG_HANDLES_TRANSPORT_CONTROLS);
        session.setCallback(new MediaSession.Callback() {
            @Override public void onPlay() { setPlaying(true); }
            @Override public void onPause() { setPlaying(false); }
            @Override public void onSkipToNext() { next(false); }
            @Override public void onSkipToPrevious() { prev(); }
            @Override public void onSeekTo(long pos) { seek(pos); }
            @Override public void onStop() { setPlaying(false); }
        });
        try {
            Intent open = new Intent(this, MainActivity.class);
            open.setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
            session.setSessionActivity(PendingIntent.getActivity(this, 1, open,
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE));
        } catch (Throwable ignored) {}
        session.setActive(true);
        try {
            IntentFilter f = new IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY);
            if (Build.VERSION.SDK_INT >= 33) registerReceiver(noisyReceiver, f, Context.RECEIVER_NOT_EXPORTED);
            else registerReceiver(noisyReceiver, f);
            noisyRegistered = true;
        } catch (Throwable e) {
            Log.w(TAG, "noisyReceiver register: " + e);
        }
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        String a = intent == null ? null : intent.getAction();
        if (ACTION_PLAY.equals(a)) {
            // Started via startForegroundService: must go foreground within 5 seconds.
            startForegroundSafe(buildNotification());
            try {
                String tj = intent.getStringExtra("track");
                Track t = Track.fromJson(tj == null ? null : new JSONObject(tj));
                String qj = intent.getStringExtra("queue");
                List<Track> q = Track.listFromJson(qj == null ? null : new JSONArray(qj));
                int idx = intent.getIntExtra("index", 0);
                long startMs = intent.getLongExtra("seekTo", 0);
                boolean startPaused = intent.getBooleanExtra("paused", false);
                if (!t.id.isEmpty() || !t.title.isEmpty()) {
                    if (intent.hasExtra("shuffle")) shuffle = intent.getBooleanExtra("shuffle", shuffle);
                    play(t, q, idx);
                    // «включить с позиции» (синхронизация комнаты «слушаем вместе»): play() сбрасывает
                    // pendingSeekMs, поэтому ставим позицию и паузу после него — onPrepared придёт позже.
                    if (startMs > 0) pendingSeekMs = startMs;
                    if (startPaused) pendingStartPaused = true;
                }
            } catch (Throwable e) {
                Log.w(TAG, "play intent: " + e);
            }
        } else if (ACTION_TOGGLE.equals(a)) {
            toggle();
        } else if (ACTION_SET_PLAYING.equals(a)) {
            setPlaying(intent != null && intent.getBooleanExtra("playing", true));
        } else if (ACTION_NEXT.equals(a)) {
            next(false);
        } else if (ACTION_PREV.equals(a)) {
            prev();
        } else if (ACTION_SEEK.equals(a)) {
            if (intent != null) seek(intent.getLongExtra("pos", 0));
        } else if (ACTION_REPEAT.equals(a)) {
            cycleRepeat();
        } else if (ACTION_SHUFFLE.equals(a)) {
            toggleShuffle();
        } else if (ACTION_STOP.equals(a)) {
            stopSelf();
        }
        return START_NOT_STICKY;
    }

    @Override public IBinder onBind(Intent intent) { return null; }

    @Override public void onDestroy() {
        playToken++;
        main.removeCallbacks(upgradeCheck);
        try { PcSync.onStop(this); } catch (Throwable ignored) {}
        releasePlayer();
        if (session != null) {
            try { session.setActive(false); session.release(); } catch (Throwable ignored) {}
            session = null;
        }
        if (noisyRegistered) {
            try { unregisterReceiver(noisyReceiver); } catch (Throwable ignored) {}
            noisyRegistered = false;
        }
        try { io.shutdownNow(); } catch (Throwable ignored) {}
        try { artIo.shutdownNow(); } catch (Throwable ignored) {}
        try { prefetchIo.shutdownNow(); } catch (Throwable ignored) {}
        foregroundStarted = false;
        instance = null;
        super.onDestroy();
    }

    // ------------------------------------------------------------ listeners

    public void addListener(Listener l) {
        if (l != null && !listeners.contains(l)) listeners.add(l);
    }

    public void removeListener(Listener l) {
        listeners.remove(l);
    }

    private void notifyListeners() {
        main.post(() -> {
            for (Listener l : listeners) {
                try { l.onPlayerChanged(); } catch (Throwable ignored) {}
            }
        });
    }

    // ------------------------------------------------------------ audio focus

    @SuppressWarnings("deprecation")
    private boolean requestFocus() {
        if (am == null) return true;
        int r;
        if (Build.VERSION.SDK_INT >= 26 && focusRequest != null) {
            r = am.requestAudioFocus(focusRequest);
        } else {
            r = am.requestAudioFocus(focusListener, AudioManager.STREAM_MUSIC, AudioManager.AUDIOFOCUS_GAIN);
        }
        hasFocus = (r == AudioManager.AUDIOFOCUS_REQUEST_GRANTED);
        if (hasFocus) pausedByFocus = false;
        return hasFocus;
    }

    @SuppressWarnings("deprecation")
    private void abandonFocus() {
        if (am == null || !hasFocus) return;
        try {
            if (Build.VERSION.SDK_INT >= 26 && focusRequest != null) am.abandonAudioFocusRequest(focusRequest);
            else am.abandonAudioFocus(focusListener);
        } catch (Throwable ignored) {}
        hasFocus = false;
        pausedByFocus = false;
    }

    private void pauseForFocus(boolean transientLoss) {
        try {
            if (mp != null && mp.isPlaying()) mp.pause();
        } catch (Throwable ignored) {}
        playing = false;
        preparing = false;
        if (!transientLoss) abandonFocus();
        try { PcSync.onPause(this, track, positionMs()); } catch (Throwable ignored) {}
        updateSessionState();
        updateNotification();
        notifyListeners();
    }

    // ------------------------------------------------------------ playback API

    public void playDirect(Track t, List<Track> q, int idx, long startMs, boolean startPaused) {
        if (t == null) return;
        play(t, q, idx, true, 1);
        if (startMs > 0) pendingSeekMs = startMs;
        if (startPaused) pendingStartPaused = true;
    }

    public void play(Track t, List<Track> q, int idx) {
        play(t, q, idx, true, 1);
    }

    private void play(Track t, List<Track> q, int idx, boolean pushHistory, int dir) {
        if (t == null) return;
        if (pushHistory && track != null && track.id != null && !track.id.isEmpty()
                && !track.id.equals(t.id)) {
            Track top = history.peekLast();
            if (top == null || top.id == null || !top.id.equals(track.id)) {
                history.addLast(track);
                while (history.size() > 50) history.removeFirst();
            }
        }
        lastNavDir = dir < 0 ? -1 : 1;
        List<Track> copy = q == null ? new ArrayList<>() : new ArrayList<>(q);
        track = t;
        queue.clear();
        queue.addAll(copy);
        if (queue.isEmpty()) queue.add(t);
        index = (idx >= 0 && idx < queue.size()) ? idx : 0;
        error = null;
        durationMs = t.durationMs;
        artBitmap = null;
        preparing = true;
        playing = false;
        pendingSeekMs = 0;
        pendingStartPaused = false;
        retriedStream = false;
        lastNotifStatus = "";
        rollNextShuffle();
        main.removeCallbacks(upgradeCheck);
        // Гасим старый MediaPlayer сразу: если новый трек не найдётся или мы офлайн, старый не продолжит играть
        releasePlayer();
        final int token = ++playToken;
        Store.addRecent(this, t);

        File localFile = LocalLibrary.fileFor(this, t.id);
        File scCached = localFile == null ? SoundCloudAudio.cachedFile(this, t) : null;
        File mzCached = (localFile == null && scCached == null) ? MuzofondAudio.cachedFile(this, t) : null;
        local = localFile != null || scCached != null || mzCached != null;
        preview = false;

        updateSessionMetadata();
        updateSessionState();
        updateNotification();
        notifyListeners();
        loadArtAsync(t, token);

        if (local) {
            File use = localFile != null ? localFile : (scCached != null ? scCached : mzCached);
            Log.i(TAG, "full track " + t.id + " (" + t.title + ") -> " + use.length() + " bytes"
                    + (localFile != null ? "" : (scCached != null ? " (SoundCloud cache)" : " (Muzofond cache)")));
            startPlayback(use.getAbsolutePath(), token);
        } else if (!isOnline()) {
            // Офлайн: не дёргаем сеть (YouTube/SoundCloud) — сразу ищем следующий трек, который есть на устройстве.
            preparing = false;
            playing = false;
            Log.i(TAG, "offline: " + t.id + " (" + t.title + ") not cached");
            int n = queue.size();
            int navDir = dir < 0 ? -1 : 1;
            for (int step = 1; step < n; step++) {
                int ni = ((index + navDir * step) % n + n) % n;
                Track c = queue.get(ni);
                if (c == null || c.id == null) continue;
                File cf = LocalLibrary.fileFor(this, c.id);
                File sf = cf == null ? SoundCloudAudio.cachedFile(this, c) : null;
                File mf = (cf == null && sf == null) ? MuzofondAudio.cachedFile(this, c) : null;
                if (cf == null && sf == null && mf == null) continue;
                Log.i(TAG, "offline: skip to cached " + c.id + " (" + c.title + ")");
                index = ni;
                play(c, queue, ni, false, navDir);
                return;
            }
            error = "Нет интернета — трек не скачан";
            updateSessionState();
            updateNotification();
            notifyListeners();
        } else {
            // Прямой стриминг полного трека через локальный Range-прокси (без обязательной скачки на диск).
            // Фолбэк-цепочка: YouTube → SoundCloud → Muzofond → 30с превью Spotify.
            // Между этапами проверяем playToken, чтобы быстрый скип не держал поток на старом треке.
            io.execute(() -> {
                if (token != playToken) return;
                String url = null;
                File scFile = null;
                File mzFile = null;
                String prevUrl = null;
                try {
                    url = StreamProxy.get().resolveTrackUrl(t);
                } catch (Throwable e) {
                    Log.w(TAG, "stream resolve: " + e);
                }
                if (token != playToken) return;
                if (url == null || url.isEmpty()) {
                    try {
                        scFile = SoundCloudAudio.ensureCachedFile(getApplicationContext(), t);
                    } catch (Throwable e) {
                        Log.w(TAG, "soundcloud fallback: " + e);
                    }
                }
                if (token != playToken) return;
                if ((url == null || url.isEmpty()) && scFile == null) {
                    try {
                        mzFile = MuzofondAudio.ensureCachedFile(getApplicationContext(), t);
                    } catch (Throwable e) {
                        Log.w(TAG, "muzofond fallback: " + e);
                    }
                }
                if (token != playToken) return;
                if ((url == null || url.isEmpty()) && scFile == null && mzFile == null) {
                    try {
                        prevUrl = SpotifyPreview.resolveUrl(t.id);
                    } catch (Throwable e) {
                        Log.w(TAG, "preview fallback: " + e);
                    }
                }
                if (token != playToken) return;
                final String u = url;
                final File sc = scFile;
                final File mz = mzFile;
                final String pu = prevUrl;
                main.post(() -> {
                    if (token != playToken) return;
                    if (u != null && !u.isEmpty()) {
                        Log.i(TAG, "streaming full track " + t.id + " (" + t.title + ") via " + u);
                        startPlayback(u, token);
                        return;
                    }
                    if (sc != null && sc.length() > 0) {
                        local = true;
                        Log.i(TAG, "streaming full track " + t.id + " (" + t.title + ") via SoundCloud cache (" + sc.length() + " bytes)");
                        startPlayback(sc.getAbsolutePath(), token);
                        return;
                    }
                    if (mz != null && mz.length() > 0) {
                        local = true;
                        Log.i(TAG, "streaming full track " + t.id + " (" + t.title + ") via Muzofond cache (" + mz.length() + " bytes)");
                        startPlayback(mz.getAbsolutePath(), token);
                        return;
                    }
                    if (pu != null && !pu.isEmpty()) {
                        preview = true;
                        local = false;
                        Log.i(TAG, "streaming preview " + t.id + " (" + t.title + ") via " + pu);
                        startPlayback(pu, token);
                        return;
                    }
                    preparing = false;
                    playing = false;
                    Log.i(TAG, "no stream for " + t.id + " (" + t.title + ")");
                    if (queue.size() > 1 && noPreviewStreak < queue.size() - 1) {
                        noPreviewStreak++;
                        error = "Не нашёл полную версию: " + t.title + " — пропускаю";
                        if (lastNavDir < 0) prevSkip();
                        else next(true);
                        return;
                    }
                    error = "Не нашёл полную версию: " + t.title;
                    updateSessionState();
                    updateNotification();
                    notifyListeners();
                });
            });
        }
    }

    private void loadArtAsync(Track t, final int token) {
        if (t.art == null || t.art.isEmpty()) return;
        artIo.execute(() -> {
            final Bitmap b = ArtLoader.getSync(this, t.art);
            if (b == null) return;
            main.post(() -> {
                if (token != playToken) return;
                artBitmap = b;
                updateSessionMetadata();
                updateNotification();
            });
        });
    }

    private boolean isOnline() {
        try {
            android.net.ConnectivityManager cm = (android.net.ConnectivityManager) getSystemService(Context.CONNECTIVITY_SERVICE);
            if (cm == null) return false;
            if (Build.VERSION.SDK_INT >= 23) {
                android.net.Network nw = cm.getActiveNetwork();
                if (nw == null) return false;
                android.net.NetworkCapabilities caps = cm.getNetworkCapabilities(nw);
                return caps != null && caps.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET);
            }
            @SuppressWarnings("deprecation")
            android.net.NetworkInfo ni = cm.getActiveNetworkInfo();
            return ni != null && ni.isConnected();
        } catch (Throwable ignored) {
            return true; // при сомнениях не блокируем воспроизведение
        }
    }

    private boolean startPlayback(String url, int token) {
        releasePlayer();
        preparing = true;
        playing = false;
        try {
            mp = new MediaPlayer();
            try {
                mp.setWakeMode(getApplicationContext(), android.os.PowerManager.PARTIAL_WAKE_LOCK);
            } catch (Throwable ignored) {}
            mp.setAudioAttributes(new AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build());
            mp.setOnPreparedListener(this);
            mp.setOnCompletionListener(this);
            mp.setOnErrorListener(this);
            mp.setDataSource(url);
            mp.prepareAsync();
            return true;
        } catch (Throwable e) {
            Log.w(TAG, "startPlayback: " + e);
            mp = null;
            preparing = false;
            playing = false;
            error = "Не удалось воспроизвести трек";
            updateSessionState();
            updateNotification();
            notifyListeners();
            return false;
        }
    }

    @Override public void onPrepared(MediaPlayer m) {
        if (m != mp) return;
        preparing = false;
        noPreviewStreak = 0;
        if (!requestFocus() && !shouldIgnoreFocusLoss()) {
            playing = false;
            error = "Звук занят другим приложением";
            updateSessionState();
            updateNotification();
            notifyListeners();
            return;
        }
        try {
            int md = m.getDuration();
            if (md > 0) durationMs = md;
            else if (track != null && track.durationMs > 0) durationMs = track.durationMs;
            else durationMs = 30000;
            boolean startPaused = pendingStartPaused;
            pendingStartPaused = false;
            if (pendingSeekMs > 0) {
                long seek = Math.min(pendingSeekMs, Math.max(0, durationMs - 1000));
                pendingSeekMs = 0;
                try { m.seekTo((int) seek); } catch (Throwable ignored) {}
            }
            if (startPaused) {
                playing = false;
                abandonFocus();
                try { PcSync.onPause(this, track, positionMs()); } catch (Throwable ignored) {}
            } else {
                m.start();
                playing = true;
                try { PcSync.onTrackStart(this, track, positionMs()); } catch (Throwable ignored) {}
            }
            error = null;
        } catch (Throwable e) {
            playing = false;
            error = local ? "Не удалось воспроизвести файл" : "Ошибка воспроизведения";
        }
        if (!local && playing) main.postDelayed(upgradeCheck, 1500);
        if (playing) main.postDelayed(this::prefetchNext, 1800);
        updateSessionMetadata();
        updateSessionState();
        updateNotification();
        notifyListeners();
        try { Social.get(this).onLocalPlayerEvent(this); } catch (Throwable ignored) {}
    }

    @Override public void onCompletion(MediaPlayer m) {
        if (m != mp) return;
        if (repeat == 2) {
            try { m.seekTo(0); m.start(); playing = true; } catch (Throwable ignored) {}
            try { PcSync.onTrackStart(this, track, 0); } catch (Throwable ignored) {}
            updateSessionState();
            notifyListeners();
            return;
        }
        next(true);
    }

    @Override public boolean onError(MediaPlayer m, int what, int extra) {
        if (m != mp) return true;
        Log.w(TAG, "media error " + what + "/" + extra);
        if (!local && !retriedStream && track != null) {
            retriedStream = true;
            preparing = true;
            playing = false;
            final int tok = playToken;
            final Track ft = track;
            Log.i(TAG, "retrying stream for " + ft.id + " (" + ft.title + ")");
            updateSessionState();
            updateNotification();
            notifyListeners();
            io.execute(() -> {
                if (tok != playToken) return;
                String url = null;
                File scFile = null;
                File mzFile = null;
                String prevUrl = null;
                if (isOnline()) {
                    try {
                        StreamProxy.get().invalidate(ft);
                        YouTubeAudio.refreshVisitor();
                        url = StreamProxy.get().resolveTrackUrl(ft);
                    } catch (Throwable e) {
                        Log.w(TAG, "stream retry resolve: " + e);
                    }
                    if (tok != playToken) return;
                    if (url == null || url.isEmpty()) {
                        try { scFile = SoundCloudAudio.ensureCachedFile(getApplicationContext(), ft); } catch (Throwable ignored) {}
                    }
                    if (tok != playToken) return;
                    if ((url == null || url.isEmpty()) && scFile == null) {
                        try { mzFile = MuzofondAudio.ensureCachedFile(getApplicationContext(), ft); } catch (Throwable ignored) {}
                    }
                    if (tok != playToken) return;
                    if ((url == null || url.isEmpty()) && scFile == null && mzFile == null) {
                        try { prevUrl = SpotifyPreview.resolveUrl(ft.id); } catch (Throwable ignored) {}
                    }
                }
                if (tok != playToken) return;
                final String u = url;
                final File sc = scFile;
                final File mz = mzFile;
                final String pu = prevUrl;
                main.post(() -> {
                    if (tok != playToken) return;
                    if (u != null && !u.isEmpty()) {
                        preview = false;
                        startPlayback(u, tok);
                    } else if (sc != null && sc.length() > 0) {
                        local = true;
                        preview = false;
                        startPlayback(sc.getAbsolutePath(), tok);
                    } else if (mz != null && mz.length() > 0) {
                        local = true;
                        preview = false;
                        startPlayback(mz.getAbsolutePath(), tok);
                    } else if (pu != null && !pu.isEmpty()) {
                        preview = true;
                        local = false;
                        startPlayback(pu, tok);
                    } else if (!isOnline()) {
                        preparing = false;
                        playing = false;
                        preview = false;
                        error = "Нет интернета — трек не скачан";
                        updateSessionState();
                        updateNotification();
                        notifyListeners();
                    } else if (queue.size() > 1 && noPreviewStreak < queue.size() - 1) {
                        noPreviewStreak++;
                        preview = false;
                        if (lastNavDir < 0) prevSkip();
                        else if (repeat == 0 && index >= queue.size() - 1) {
                            preparing = false;
                            playing = false;
                            error = "Не удалось воспроизвести трек";
                            try { PcSync.onPause(this, track, 0); } catch (Throwable ignored) {}
                            updateSessionState();
                            updateNotification();
                            notifyListeners();
                        } else {
                            next(true);
                        }
                    } else {
                        preparing = false;
                        playing = false;
                        preview = false;
                        error = "Не удалось воспроизвести трек";
                        updateSessionState();
                        updateNotification();
                        notifyListeners();
                    }
                });
            });
            return true;
        }
        preparing = false;
        playing = false;
        preview = false;
        error = local ? "Не удалось воспроизвести файл" : "Не удалось воспроизвести трек";
        updateSessionState();
        updateNotification();
        notifyListeners();
        return true;
    }

    /** Идемпотентный Play/Pause (для синхронизации в группах без инверсий при быстром спаме). */
    public void setPlaying(boolean want) {
        if (mp == null) {
            if (want && track != null) play(track, queue, index, false, 1);
            else {
                playing = false;
                pendingStartPaused = !want;
                updateSessionState();
                updateNotification();
                notifyListeners();
            }
            return;
        }
        if (preparing) {
            pendingStartPaused = !want;
            return;
        }
        try {
            boolean actuallyPlaying = mp.isPlaying();
            if (want && !actuallyPlaying) {
                if (!requestFocus() && !shouldIgnoreFocusLoss()) {
                    error = "Звук занят другим приложением";
                    notifyListeners();
                    return;
                }
                mp.start();
                playing = true;
                try { PcSync.onResume(this, track, positionMs()); } catch (Throwable ignored) {}
                if (!local) {
                    main.removeCallbacks(upgradeCheck);
                    main.postDelayed(upgradeCheck, 700);
                }
            } else if (!want && actuallyPlaying) {
                mp.pause();
                playing = false;
                abandonFocus();
                try { PcSync.onPause(this, track, positionMs()); } catch (Throwable ignored) {}
            } else {
                playing = actuallyPlaying;
                return;
            }
        } catch (Throwable e) {
            Log.w(TAG, "setPlaying: " + e);
        }
        updateSessionState();
        updateNotification();
        notifyListeners();
        try { Social.get(this).onLocalPlayerEvent(this); } catch (Throwable ignored) {}
    }

    public void toggle() {
        if (mp == null) {
            if (track != null) play(track, queue, index, false, 1);
            return;
        }
        if (preparing) {
            pendingStartPaused = !pendingStartPaused;
            return;
        }
        setPlaying(!mp.isPlaying());
    }

    private void rollNextShuffle() {
        int n = queue.size();
        if (shuffle && n > 1) {
            int ni;
            do { ni = ThreadLocalRandom.current().nextInt(n); } while (ni == index);
            nextShuffledIdx = ni;
        } else {
            nextShuffledIdx = -1;
        }
    }

    /** Предзагрузить URL/кэш следующего трека очереди в фоне, пока играет текущий. */
    private void prefetchNext() {
        if (!playing || !isOnline()) return;
        final Track nextT = peekNext();
        if (nextT == null || nextT.id == null || nextT.id.isEmpty()) return;
        if (nextT.id.equals(prefetchedId)) return;
        if (LocalLibrary.fileFor(this, nextT.id) != null
                || SoundCloudAudio.cachedFile(this, nextT) != null
                || MuzofondAudio.cachedFile(this, nextT) != null) {
            prefetchedId = nextT.id;
            return;
        }
        prefetchedId = nextT.id;
        final int tok = playToken;
        prefetchIo.execute(() -> {
            if (tok != playToken || !isOnline()) return;
            try {
                String url = StreamProxy.get().resolveTrackUrl(nextT);
                if (url != null && !url.isEmpty()) {
                    Log.i(TAG, "prefetch ready (YT): " + nextT.id + " (" + nextT.title + ")");
                    return;
                }
                if (tok != playToken) return;
                File sc = SoundCloudAudio.ensureCachedFile(getApplicationContext(), nextT);
                if (sc != null) {
                    Log.i(TAG, "prefetch ready (SC): " + nextT.id + " (" + nextT.title + ")");
                    return;
                }
                if (tok != playToken) return;
                File mz = MuzofondAudio.ensureCachedFile(getApplicationContext(), nextT);
                if (mz != null) {
                    Log.i(TAG, "prefetch ready (MZ): " + nextT.id + " (" + nextT.title + ")");
                    return;
                }
                if (tok != playToken) return;
                SpotifyPreview.resolveUrl(nextT.id);
            } catch (Throwable ignored) {}
        });
    }

    /** Трек, который реально включится при следующем нажатии Next (с учётом shuffle). */
    public Track peekNext() {
        int n = queue.size();
        if (n <= 1) return null;
        if (shuffle) {
            if (nextShuffledIdx < 0 || nextShuffledIdx >= n || nextShuffledIdx == index) rollNextShuffle();
            return (nextShuffledIdx >= 0 && nextShuffledIdx < n) ? queue.get(nextShuffledIdx) : null;
        }
        if (repeat == 0 && index + 1 >= n) return null;
        return queue.get((index + 1) % n);
    }

    public void next(boolean auto) {
        if (queue.isEmpty()) return;
        if (!auto) noPreviewStreak = 0;
        int n = queue.size();
        int ni;
        if (shuffle && n > 1) {
            if (nextShuffledIdx >= 0 && nextShuffledIdx < n && nextShuffledIdx != index) {
                ni = nextShuffledIdx;
            } else {
                do { ni = ThreadLocalRandom.current().nextInt(n); } while (ni == index);
            }
        } else {
            ni = index + 1;
            if (ni >= n) {
                if (auto && repeat == 0) {
                    // end of queue: stop, rewind
                    playing = false;
                    preparing = false;
                    abandonFocus();
                    if (mp != null) {
                        try { mp.pause(); mp.seekTo(0); } catch (Throwable ignored) {}
                    }
                    try { PcSync.onPause(this, track, 0); } catch (Throwable ignored) {}
                    updateSessionState();
                    updateNotification();
                    notifyListeners();
                    try { Social.get(this).onLocalPlayerEvent(this); } catch (Throwable ignored) {}
                    return;
                }
                ni = 0;
            }
        }
        index = ni;
        play(queue.get(index), queue, index, true, 1);
    }

    public void prev() {
        if (queue.isEmpty() && history.isEmpty()) return;
        noPreviewStreak = 0;
        if (positionMs() > 3000 && mp != null) {
            seek(0);
            return;
        }
        prevSkip();
    }

    private void prevSkip() {
        if (!history.isEmpty()) {
            Track prevT = history.removeLast();
            if (prevT != null) {
                int found = -1;
                for (int i = 0; i < queue.size(); i++) {
                    Track q = queue.get(i);
                    if (q != null && prevT.id != null && prevT.id.equals(q.id)) {
                        found = i;
                        break;
                    }
                }
                if (found >= 0) {
                    index = found;
                    play(queue.get(found), queue, found, false, -1);
                } else {
                    play(prevT, queue, index, false, -1);
                }
                return;
            }
        }
        if (queue.isEmpty()) return;
        int n = queue.size();
        int ni = index - 1;
        if (ni < 0) ni = n - 1;
        index = ni;
        play(queue.get(index), queue, index, false, -1);
    }

    public void seek(long ms) {
        if (mp == null) return;
        try {
            mp.seekTo((int) Math.max(0, Math.min(ms, duration())));
        } catch (Throwable ignored) {}
        if (playing) { try { PcSync.onSeek(this, track, ms); } catch (Throwable ignored) {} }
        updateSessionState();
        notifyListeners();
        try { Social.get(this).onLocalPlayerEvent(this); } catch (Throwable ignored) {}
    }

    public void cycleRepeat() {
        repeat = (repeat + 1) % 3;
        notifyListeners();
    }

    public void toggleShuffle() {
        shuffle = !shuffle;
        rollNextShuffle();
        notifyListeners();
    }

    public long positionMs() {
        try {
            if (mp != null && !preparing) {
                long p = mp.getCurrentPosition();
                if (p >= 0) return p;
            }
        } catch (Throwable ignored) {}
        return 0;
    }

    public long duration() {
        return durationMs > 0 ? durationMs : 30000;
    }

    private void releasePlayer() {
        abandonFocus();
        if (mp != null) {
            try {
                mp.reset();
                mp.release();
            } catch (Throwable ignored) {}
            mp = null;
        }
    }

    // ------------------------------------------------------------ session + notification

    private void updateSessionMetadata() {
        if (session == null) return;
        Track t = track;
        if (t == null) {
            session.setMetadata(null);
            return;
        }
        MediaMetadata.Builder b = new MediaMetadata.Builder()
                .putString(MediaMetadata.METADATA_KEY_TITLE, t.title)
                .putString(MediaMetadata.METADATA_KEY_ARTIST, t.artists)
                .putString(MediaMetadata.METADATA_KEY_ALBUM, t.album)
                .putLong(MediaMetadata.METADATA_KEY_DURATION, duration());
        // id/URI Spotify-трека и обложка: по ним наш плеер узнают система, «пульт» и внешние интеграции
        if (t.id != null && !t.id.isEmpty()) {
            b.putString(MediaMetadata.METADATA_KEY_MEDIA_ID, t.id);
            if (!t.id.startsWith("dz") && !t.id.startsWith("it") && t.id.length() == 22) {
                b.putString(MediaMetadata.METADATA_KEY_MEDIA_URI, "spotify:track:" + t.id);
            }
        }
        if (t.art != null && !t.art.isEmpty()) {
            b.putString(MediaMetadata.METADATA_KEY_ALBUM_ART_URI, t.art);
            b.putString(MediaMetadata.METADATA_KEY_ART_URI, t.art);
        }
        if (artBitmap != null) b.putBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART, artBitmap);
        session.setMetadata(b.build());
    }

    private void updateSessionState() {
        if (session == null) return;
        int state;
        if (preparing) state = PlaybackState.STATE_BUFFERING;
        else if (playing) state = PlaybackState.STATE_PLAYING;
        else state = PlaybackState.STATE_PAUSED;
        PlaybackState.Builder b = new PlaybackState.Builder()
                .setActions(PlaybackState.ACTION_PLAY | PlaybackState.ACTION_PAUSE
                        | PlaybackState.ACTION_PLAY_PAUSE | PlaybackState.ACTION_SKIP_TO_NEXT
                        | PlaybackState.ACTION_SKIP_TO_PREVIOUS | PlaybackState.ACTION_SEEK_TO
                        | PlaybackState.ACTION_STOP)
                .setState(state, positionMs(), playing ? 1f : 0f);
        session.setPlaybackState(b.build());
    }

    private void createChannel() {
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationManager nm = getSystemService(NotificationManager.class);
            if (nm == null) return;
            NotificationChannel ch = new NotificationChannel(CHANNEL, "Воспроизведение", NotificationManager.IMPORTANCE_LOW);
            ch.setDescription("Плеер Spicy Player");
            ch.setShowBadge(false);
            ch.setLockscreenVisibility(Notification.VISIBILITY_PUBLIC);
            nm.createNotificationChannel(ch);
        }
    }

    private PendingIntent serviceIntent(String action) {
        Intent i = new Intent(this, PlayerService.class).setAction(action);
        return PendingIntent.getService(this, action.hashCode(), i,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    private Notification buildNotification() {
        Intent open = new Intent(this, MainActivity.class);
        open.setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        PendingIntent pi = PendingIntent.getActivity(this, 0, open,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

        Track t = track;
        boolean fullLocal = t != null && (local || LocalLibrary.has(this, t.id));
        SyncStatus.State st = t != null ? SyncStatus.read(this) : null;
        String contentText;
        if (t == null) contentText = "Ничего не играет";
        else if (preparing) contentText = "Загрузка трека…";
        else contentText = SyncStatus.notificationText(this, t, fullLocal, st);
        Notification.Builder b = new Notification.Builder(this, CHANNEL)
                .setSmallIcon(R.drawable.ic_stat_logo)
                .setContentTitle(t != null ? t.title : "Spicy Player")
                .setContentText(contentText)
                .setContentIntent(pi)
                .setVisibility(Notification.VISIBILITY_PUBLIC)
                .setShowWhen(false)
                .setOngoing(playing)
                .setOnlyAlertOnce(true);
        if (artBitmap != null) b.setLargeIcon(artBitmap);
        if (preparing) b.setProgress(0, 0, true);
        else if (t != null && !fullLocal && SyncStatus.codeFor(this, t, st) == SyncStatus.ST_DOWNLOADING) {
            b.setProgress(100, SyncStatus.trialProgress(this, t, st), false);
        }

        b.addAction(new Notification.Action.Builder(
                Icon.createWithResource(this, R.drawable.encore_icon_skip_back), "Назад", serviceIntent(ACTION_PREV)).build());
        b.addAction(new Notification.Action.Builder(
                Icon.createWithResource(this, playing ? R.drawable.encore_icon_pause : R.drawable.encore_icon_play),
                playing ? "Пауза" : "Плей", serviceIntent(ACTION_TOGGLE)).build());
        b.addAction(new Notification.Action.Builder(
                Icon.createWithResource(this, R.drawable.encore_icon_skip_next), "Вперёд", serviceIntent(ACTION_NEXT)).build());

        if (session != null) {
            b.setStyle(new Notification.MediaStyle()
                    .setMediaSession(session.getSessionToken())
                    .setShowActionsInCompactView(0, 1, 2));
        }
        return b.build();
    }

    private void startForegroundSafe(Notification n) {
        try {
            if (Build.VERSION.SDK_INT >= 29) {
                startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK);
            } else {
                startForeground(NOTIF_ID, n);
            }
            foregroundStarted = true;
        } catch (Throwable e) {
            Log.w(TAG, "startForeground: " + e);
        }
    }

    private void updateNotification() {
        try {
            Notification n = buildNotification();
            if (!foregroundStarted) {
                startForegroundSafe(n);
            } else {
                NotificationManager nm = getSystemService(NotificationManager.class);
                if (nm != null) nm.notify(NOTIF_ID, n);
            }
        } catch (Throwable e) {
            Log.w(TAG, "notify: " + e);
        }
    }
}
