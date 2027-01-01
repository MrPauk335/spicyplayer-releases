package dev.mrpauk.spicyplayer;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.util.Log;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.view.inputmethod.InputMethodManager;
import android.webkit.JavascriptInterface;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ThreadLocalRandom;

/**
 * SpicyPlayer 2.0 — свой Spotify-клиент:
 *  - UI в стиле Spotify Desktop (Encore): Главная с плитками и каруселями, Поиск, Медиатека,
 *    страницы плейлистов/альбомов/исполнителей, полноэкранный Now Playing, экран текста с активной строкой;
 *  - каталог: Spotify pathfinder (токен из скрытого WebView-логина);
 *  - звук: свой MediaPlayer (превью 30 с → автопереключение на полный файл), MediaSession + уведомление;
 *  - статус загрузки полных треков: files/sync_state.json (пишет DeviceSync — автозагрузка прямо на телефоне).
 */
public class MainActivity extends Activity {

    private static final String TAG = "SpicyPlayer";
    private static final int REQ_AVATAR = 707;
    private static final int REQ_BACKUP_RESTORE = 708;
    private static final String START_URL = "https://accounts.spotify.com/login?continue=https%3A%2F%2Fopen.spotify.com%2F";

    private FrameLayout root, contentView, contentHost, pageHost, friendHost;
    private FriendProfilePage openFriendPage;
    private LinearLayout mainColumn, navBar, miniBar, loginOverlay;
    private HomeScreen home;
    private SearchScreen search;
    private LibraryScreen library;
    private SpotifySyncScreen sync;
    FriendsScreen friends;
    private SettingsScreen settings;
    private CollectionPage openPage;
    /** Стек открытых страниц: исполнитель → альбом → «назад» возвращает на профиль. */
    private final java.util.ArrayDeque<CollectionPage> pageStack = new java.util.ArrayDeque<>();
    private PlayerOverlay player;
    private LyricsOverlay lyrics;
    Social social;

    private WebView authWeb;
    volatile String authToken = "";
    /** Токен веб-плеера (open.spotify.com/api/token) — для Spotify color-lyrics. */
    volatile String webToken = "";
    private SpotifySync.Entity pendingSpotifyPlaylist = null;
    private boolean autoSyncRunning = false;
    private boolean loginMode = false;
    private long lastAuthReloadMs = 0;
    /** Фоновое (без UI) обновление токена Spotify через скрытый WebView. */
    private volatile boolean tokenRefreshPending = false;
    private long lastSilentRefreshMs = 0;
    /** Скрытый WebView хотя бы раз догрузил страницу Spotify (чтобы не предлагать вход, пока токен ещё едет). */
    /** Последний гостевой токен из /api/token (отсеивается и в Bridge.onToken из заголовков Authorization). */
    private volatile String lastGuestToken = "";
    private volatile boolean authPageLoaded = false;
    private static final String SILENT_URL = "https://open.spotify.com/";
    private static final long TOKEN_FRESH_MS = 25 * 60_000L;

    private int tab = 0;
    private int initialSettingsTab = 0;
    private ImageView navHome, navSearch, navLib, navSync, navFriends;
    private TextView navHomeL, navSearchL, navLibL, navSyncL, navFriendsL;

    // мини-плеер (нижняя панель)
    private ImageView miniArt, miniPlay, miniNext;
    private TextView miniTitle, miniArtist, miniStatus;
    private ThinProgressView miniProgress;
    private String miniKey = "";

    // общее состояние
    SyncStatus.State syncState = new SyncStatus.State();
    final List<Runnable> homeBinders = new ArrayList<>();
    final List<Runnable> searchBinders = new ArrayList<>();
    final List<Runnable> libBinders = new ArrayList<>();
    final List<Runnable> pageBinders = new ArrayList<>();
    private String lastSyncSig = "";
    private int topInset = 0, bottomInset = 0;
    private int playerColor = 0xFF333333;
    boolean resumed = false;
    private String lastShownError = "";
    boolean scrubbing = false;
    final Handler ui = new Handler(Looper.getMainLooper());

    // пульт официального Spotify (T4)
    private RemoteSpotify remote;
    private volatile RemoteSpotify.State remoteState = new RemoteSpotify.State();
    private RemoteSpotify.Listener remoteListener;
    // обложка удалённого трека: MediaSession Spotify не отдаёт artwork URI — достаём по trackId (SpotifyCover)
    private volatile String remoteArtId = "", remoteArtUrl = "";
    private String remoteArtReqId = "";
    private long remoteArtReqAt = 0;
    /** Что играло последним: "local" или "remote" — чтобы при паузе не переключаться на чужую паузу. */
    private volatile String lastSource = "";

    private final PlayerService.Listener pListener = this::refreshPlayerUi;

    private final Runnable tick = new Runnable() {
        @Override public void run() {
            if (!resumed) return;
            syncState = SyncStatus.read(MainActivity.this);
            RemoteSpotify.State r = remote != null ? remote.state() : remoteState;
            PlayerService s = PlayerService.instance;
            if (r != null && r.available && r.playing) lastSource = "remote";
            else if (s != null && s.playing) lastSource = "local";
            boolean rem = isRemoteActive();

            updateMiniLive(rem, r, s);
            String sig = syncSig();
            if (!sig.equals(lastSyncSig)) {
                lastSyncSig = sig;
                if (player.isVisible()) player.updateControls(rem, r, s);
            }
            if (player.isVisible()) player.updateTick(rem, r, s, scrubbing);

            runAll(homeBinders);
            runAll(searchBinders);
            runAll(libBinders);
            runAll(pageBinders);
            if (sync != null) runAll(sync.binders);

            if (lyrics.isVisible()) {
                long pos = rem ? r.positionMs : (s != null && s.track != null ? s.positionMs() : 0);
                long dur = rem ? r.durationMs : (s != null && s.track != null ? s.duration() : 0);
                lyrics.setProgress(pos, dur);
                lyrics.setPlayIcon(rem ? r.playing : (s != null && s.playing));
                lyrics.updatePosition(pos);
                if (rem) syncLyricsTrack(remoteAsTrack(r));
                else if (s != null && s.track != null) syncLyricsTrack(s.track);
            }

            if (social != null) {
                try { social.tick(s); } catch (Throwable ignored) {}
            }
            if (!rem && s != null && s.track != null) {
                if (s.error != null && !s.error.equals(lastShownError)) {
                    lastShownError = s.error;
                    toast(s.error);
                }
                if (s.error == null) lastShownError = "";
            } else {
                lastShownError = "";
            }
            ui.postDelayed(this, 500);
        }
    };

    /** Быстрый тик только для экрана текста (караоке-заливка строки): ~20 Гц, пока текст открыт. */
    private final Runnable lyricsTick = new Runnable() {
        @Override public void run() {
            if (!resumed || lyrics == null || !lyrics.isVisible()) return;
            boolean rem = isRemoteActive();
            RemoteSpotify.State r = remote != null ? remote.state() : remoteState;
            PlayerService s = PlayerService.instance;
            long pos = rem ? r.positionMs : (s != null && s.track != null ? s.positionMs() : 0);
            long dur = rem ? r.durationMs : (s != null && s.track != null ? s.duration() : 0);
            lyrics.setProgress(pos, dur);
            lyrics.updatePosition(pos);
            lyrics.setPlayIcon(rem ? r.playing : (s != null && s.playing));
            ui.postDelayed(this, 50);
        }
    };

    private void runAll(List<Runnable> list) {
        for (int i = 0; i < list.size(); i++) {
            try { list.get(i).run(); } catch (Throwable ignored) {}
        }
    }

    private String syncSig() {
        SyncStatus.State st = syncState;
        return st.fresh + "|" + st.currentId + "|" + st.progress + "|" + st.stage + "|"
                + st.queuePos.size() + "|" + st.failed.size() + "|" + st.updatedMs + "|" + LocalLibrary.count(this);
    }

    // =================================================================== lifecycle

    @SuppressLint("SetJavaScriptEnabled")
    @Override protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        ThemeEngine.init(this);
        Fonts.init(this);
        if (Build.VERSION.SDK_INT >= 30) getWindow().setDecorFitsSystemWindows(false);
        getWindow().setStatusBarColor(Color.TRANSPARENT);
        getWindow().setNavigationBarColor(Color.TRANSPARENT);

        root = new FrameLayout(this);
        root.setBackgroundColor(UiKit.BG);
        initialSettingsTab = savedInstanceState != null ? savedInstanceState.getInt("settings_tab", 0) : 0;
        restoreCachedAuthToken();

        authWeb = buildAuthWeb();
        loginOverlay = buildLoginOverlay(authWeb);
        root.addView(loginOverlay, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        contentView = buildContent();
        root.addView(contentView, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        root.bringChildToFront(contentView);

        setContentView(root);
        applyInsets();
        syncState = SyncStatus.read(this);
        int startTab = savedInstanceState != null ? savedInstanceState.getInt("tab", 0) : 0;
        if (startTab < 0 || startTab > 4) startTab = 0;
        showTab(startTab);
        LocalLibrary.export(this);
        DeviceSync.get(this).start();

        remote = RemoteSpotify.get(this);
        remoteListener = s -> {
            remoteState = s == null ? new RemoteSpotify.State() : s;
            if (resumed) refreshPlayerUi();
        };
        remote.addListener(remoteListener);
        remote.start();

        social = Social.get(this);
        social.attach(this);
        social.addListener(friends);
        social.start();

        PluginManager.get(this).attach(this);

        if (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            try { requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 1); } catch (Throwable ignored) {}
        }
        // Не перекрываем приложение окном входа автоматически: без интернета или без токена
        // пользователь должен сразу попадать в свой плеер и слушать скачанные треки.

        // Debug/sync aid + deep links (spicyplayer://join/<CODE>)
        handleProbeUrl(getIntent());
        handleDeepLink(getIntent());
        // Тихая автопроверка обновлений в облаке (GitHub Releases, не чаще 1 раза в 6 часов)
        ui.postDelayed(() -> Updater.check(this, false), 5000);
        // Спрашиваем пользователя (1 раз на новый набор), нужно ли скачать треки из плейлистов и рекомендаций
        ui.postDelayed(this::checkDownloadPromptOnStart, 2800);
        // Один раз мягко предлагаем войти в Spotify (можно отказаться; вход всегда доступен в Настройках)
        ui.postDelayed(this::maybeOfferLoginOnStart, 4500);
        // Тихий присмотр за токеном Spotify: обновляем в фоне, не показывая экран входа
        ui.postDelayed(tokenKeeper, 5 * 60_000L);
    }

    /** Периодическая фоновая проверка свежести токена Spotify (раз в 10 минут, пока жив процесс). */
    private final Runnable tokenKeeper = new Runnable() {
        @Override public void run() {
            try {
                if (isOnline() && !loginMode && ((authToken == null || authToken.isEmpty()) || tokenAgeMs() > TOKEN_FRESH_MS)) {
                    silentRefreshToken(false);
                }
            } catch (Throwable ignored) {}
            ui.postDelayed(this, 10 * 60_000L);
        }
    };

    private void handleDeepLink(Intent intent) {
        if (intent == null) return;
        int openTab = intent.getIntExtra("open_tab", -1);
        if (openTab >= 0 && openTab <= 4) showTab(openTab);
        if (intent.getData() == null) return;
        android.net.Uri u = intent.getData();
        if ("spicyplayer".equals(u.getScheme()) && "join".equals(u.getHost())) {
            String code = u.getLastPathSegment();
            if (code != null && !code.trim().isEmpty() && social != null) {
                social.joinByCode(code.trim());
                showTab(3);
            }
        }
    }

    private void handleProbeUrl(Intent intent) {
        String probe = intent == null ? null : intent.getStringExtra("probe_url");
        if (probe == null || probe.isEmpty() || authWeb == null) return;
        final String u = probe;
        ui.postDelayed(() -> {
            try {
                Log.i(TAG, "probe url " + u);
                authWeb.loadUrl(u);
            } catch (Throwable ignored) {}
        }, 3500);
    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handleProbeUrl(intent);
        handleDeepLink(intent);
        // отладочный триггер: adb ... --ez refresh_token true — тихое обновление токена в фоне
        if (intent != null && intent.getBooleanExtra("refresh_token", false)) silentRefreshToken(true);
    }

    private void applyInsets() {
        root.setOnApplyWindowInsetsListener((v, insets) -> {
            int top, bottom = 0, ime = 0;
            if (Build.VERSION.SDK_INT >= 30) {
                android.graphics.Insets sb = insets.getInsets(WindowInsets.Type.systemBars());
                android.graphics.Insets im = insets.getInsets(WindowInsets.Type.ime());
                top = sb.top;
                bottom = sb.bottom;
                ime = im.bottom;
            } else {
                top = insets.getSystemWindowInsetTop();
                bottom = insets.getSystemWindowInsetBottom();
            }
            topInset = top;
            bottomInset = bottom;
            mainColumn.setPadding(0, top, 0, 0);
            if ("pill".equals(ThemeEngine.current().navStyle)) {
                navBar.setPadding(dp(8), dp(8), dp(8), dp(8));
                ViewGroup.LayoutParams rawLp = navBar.getLayoutParams();
                if (rawLp instanceof LinearLayout.LayoutParams) {
                    LinearLayout.LayoutParams nlp = (LinearLayout.LayoutParams) rawLp;
                    nlp.setMargins(dp(12), dp(4), dp(12), dp(8) + bottom);
                    navBar.setLayoutParams(nlp);
                }
            } else {
                navBar.setPadding(0, dp(6), 0, dp(6) + bottom);
            }
            contentHost.setPadding(0, 0, 0, ime);
            if (loginOverlay != null) loginOverlay.setPadding(0, top, 0, bottom);
            if (player != null) player.setInsets(top, bottom);
            if (lyrics != null) lyrics.setInsets(top, bottom);
            return insets;
        });
    }

    int getTopInset() { return topInset; }
    int getBottomInset() { return bottomInset; }

    @Override protected void onSaveInstanceState(Bundle outState) {
        super.onSaveInstanceState(outState);
        outState.putInt("tab", tab);
        if (settings != null) outState.putInt("settings_tab", settings.getCurTab());
    }

    @Override protected void onResume() {
        super.onResume();
        resumed = true;
        PlayerService s = PlayerService.instance;
        if (s != null) s.addListener(pListener);
        if (remote != null) {
            remote.addListener(remoteListener);
            remote.start();
        }
        if (social != null) { social.attach(this); social.start(); }
        ui.removeCallbacks(tick);
        ui.post(tick);
        if (lyrics != null && lyrics.isVisible()) {
            lyrics.resumeAnim();
            ui.removeCallbacks(lyricsTick);
            ui.post(lyricsTick);
        }
        refreshPlayerUi();
        refreshHome();
        if (tab == 2) library.refresh();
        if (tab == 3 && friends != null) friends.refresh();
        if (sync != null && sync.view.getVisibility() == View.VISIBLE) sync.refresh();
        // Если токена нет или он вот-вот истечёт — тихо обновляем его в фоне (без окна входа)
        if (isOnline() && ((authToken == null || authToken.isEmpty()) || tokenAgeMs() > TOKEN_FRESH_MS)) {
            silentRefreshToken(false);
        }
    }

    @Override protected void onPause() {
        super.onPause();
        resumed = false;
        ui.removeCallbacks(tick);
        ui.removeCallbacks(lyricsTick);
        if (lyrics != null) lyrics.pauseAnim();
        if (player != null) player.pauseAnim();
        PlayerService s = PlayerService.instance;
        if (s != null) s.removeListener(pListener);
    }

    @Override public void onBackPressed() {
        if (loginMode) { hideLogin(); return; }
        if (lyrics != null && lyrics.isVisible()) { closeLyrics(); return; }
        if (player != null && player.isVisible()) {
            if (player.isQueueOpen()) { player.hideQueue(); return; }
            hidePlayer();
            return;
        }
        if (sync != null && sync.view.getVisibility() == View.VISIBLE) { sync.view.setVisibility(View.GONE); return; }
        if (openPage != null) { closePage(); return; }
        if (openFriendPage != null) { closeFriendProfile(); return; }
        super.onBackPressed();
    }

    @Override protected void onDestroy() {
        ui.removeCallbacksAndMessages(null);
        if (remote != null) {
            try { remote.removeListener(remoteListener); remote.stop(); } catch (Throwable ignored) {}
        }
        if (social != null && friends != null) social.removeListener(friends);
        try { SpicyConnect.get(this).setTokenRefreshCallback(null); } catch (Throwable ignored) {}
        if (authWeb != null) {
            try { authWeb.loadUrl("about:blank"); authWeb.destroy(); } catch (Throwable ignored) {}
        }
        super.onDestroy();
    }

    // =================================================================== helpers

    boolean isOnline() {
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
            return false;
        }
    }

    void retryConnect() {
        if (!isOnline()) {
            toast(LocalLibrary.count(this) > 0
                    ? "Интернета всё ещё нет — можно слушать скачанные треки"
                    : "Интернета всё ещё нет и пока нет скачанных треков");
            refreshHome();
            return;
        }
        lastAuthReloadMs = android.os.SystemClock.uptimeMillis();
        silentRefreshToken(true);
        refreshHome();
    }

    int dp(float v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    void toast(String s) {
        try { Toast.makeText(this, s, Toast.LENGTH_SHORT).show(); } catch (Throwable ignored) {}
    }

    void pickProfileAvatar() {
        try {
            Intent i = new Intent(Intent.ACTION_GET_CONTENT);
            i.setType("image/*");
            startActivityForResult(Intent.createChooser(i, "Выбрать аватарку"), REQ_AVATAR);
        } catch (Throwable e) {
            toast("Не удалось открыть галерею");
        }
    }

    @Override protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_AVATAR && resultCode == RESULT_OK && data != null && data.getData() != null) {
            final android.net.Uri uri = data.getData();
            new Thread(() -> {
                boolean ok = false;
                try {
                    android.graphics.BitmapFactory.Options bo = new android.graphics.BitmapFactory.Options();
                    bo.inJustDecodeBounds = true;
                    try (java.io.InputStream in0 = getContentResolver().openInputStream(uri)) {
                        if (in0 != null) android.graphics.BitmapFactory.decodeStream(in0, null, bo);
                    }
                    int sample = 1;
                    int mx = Math.max(bo.outWidth, bo.outHeight);
                    while (mx / sample > 512) sample *= 2;
                    android.graphics.BitmapFactory.Options bo2 = new android.graphics.BitmapFactory.Options();
                    bo2.inSampleSize = sample;
                    android.graphics.Bitmap raw = null;
                    try (java.io.InputStream in = getContentResolver().openInputStream(uri)) {
                        if (in != null) raw = android.graphics.BitmapFactory.decodeStream(in, null, bo2);
                    }
                    if (raw != null) {
                        int sz = Math.min(raw.getWidth(), raw.getHeight());
                        int x = (raw.getWidth() - sz) / 2;
                        int y = (raw.getHeight() - sz) / 2;
                        android.graphics.Bitmap sq = android.graphics.Bitmap.createBitmap(raw, x, y, sz, sz);
                        android.graphics.Bitmap scaled = android.graphics.Bitmap.createScaledBitmap(sq, 256, 256, true);
                        java.io.File out = new java.io.File(getFilesDir(), "profile_avatar.jpg");
                        try (java.io.FileOutputStream fo = new java.io.FileOutputStream(out)) {
                            scaled.compress(android.graphics.Bitmap.CompressFormat.JPEG, 90, fo);
                        }
                        if (scaled != sq && scaled != raw) scaled.recycle();
                        if (sq != raw) sq.recycle();
                        raw.recycle();
                        ok = true;
                    }
                } catch (Throwable e) {
                    Log.w(TAG, "avatar pick: " + e);
                }
                final boolean saved = ok;
                runOnUiThread(() -> {
                    if (saved) {
                        toast("Аватарка обновлена");
                        if (social != null) { social.publishProfile(); social.scheduleCloudSync(); }
                        if (friends != null) friends.refresh();
                    } else {
                        toast("Не удалось загрузить фото");
                    }
                });
            }, "sp-avatar").start();
        } else if (requestCode == REQ_BACKUP_RESTORE && resultCode == RESULT_OK && data != null && data.getData() != null) {
            final android.net.Uri uri = data.getData();
            new Thread(() -> {
                try {
                    java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
                    try (java.io.InputStream in = getContentResolver().openInputStream(uri)) {
                        if (in == null) throw new java.io.IOException("не удалось открыть файл");
                        byte[] buf = new byte[16384];
                        int n;
                        while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
                    }
                    final String json = new String(bos.toByteArray(), java.nio.charset.StandardCharsets.UTF_8);
                    final BackupManager.RestoreResult res = BackupManager.restoreFromJson(this, json);
                    runOnUiThread(() -> {
                        toast("Восстановлено: " + res.friends + " " + UiKit.plural(res.friends, "друг", "друга", "друзей")
                                + ", " + res.playlists + " " + UiKit.plural(res.playlists, "плейлист", "плейлиста", "плейлистов")
                                + ", " + res.liked + " " + UiKit.plural(res.liked, "лайк", "лайка", "лайков"));
                        recreate();
                    });
                } catch (Throwable e) {
                    Log.w(TAG, "backup restore: " + e);
                    runOnUiThread(() -> toast("Ошибка восстановления: " + e.getMessage()));
                }
            }, "sp-restore").start();
        }
    }

    void exportBackup() {
        new Thread(() -> {
            try {
                BackupManager.writeBackup(this);
                final android.net.Uri uri = ApkProvider.backupUri();
                runOnUiThread(() -> {
                    Intent send = new Intent(Intent.ACTION_SEND);
                    send.setType("application/json");
                    send.putExtra(Intent.EXTRA_STREAM, uri);
                    send.putExtra(Intent.EXTRA_SUBJECT, "SpicyPlayer бэкап профиля");
                    send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                    try {
                        startActivity(Intent.createChooser(send, "Сохранить бэкап профиля"));
                    } catch (Throwable e) {
                        toast("Бэкап сохранён: " + BackupManager.backupFile(this).getAbsolutePath());
                    }
                });
            } catch (Throwable e) {
                Log.w(TAG, "backup export: " + e);
                runOnUiThread(() -> toast("Ошибка бэкапа: " + e.getMessage()));
            }
        }, "sp-backup").start();
    }

    void pickBackupFile() {
        try {
            Intent i = new Intent(Intent.ACTION_GET_CONTENT);
            i.setType("*/*");
            i.addCategory(Intent.CATEGORY_OPENABLE);
            startActivityForResult(Intent.createChooser(i, "Выбрать файл бэкапа (.json)"), REQ_BACKUP_RESTORE);
        } catch (Throwable e) {
            toast("Не удалось открыть выбор файла");
        }
    }

    void hideKeyboard() {
        try {
            InputMethodManager im = (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
            if (im != null && getCurrentFocus() != null) im.hideSoftInputFromWindow(getCurrentFocus().getWindowToken(), 0);
        } catch (Throwable ignored) {}
    }

    // =================================================================== auth webview

    private static final String HOOK_JS =
            "(function(){" +
            "  if (window.__spicyHook) return; window.__spicyHook = true;" +
            "  var of = window.fetch;" +
            "  window.fetch = function(input, init) {" +
            "    try {" +
            "      var url = (typeof input === 'string') ? input : ((input && input.url) || '');" +
            "      if (/api-partner\\.spotify\\.com|api\\.spotify\\.com|spclient\\.spotify\\.com/.test(url)) {" +
            "        var auth = '';" +
            "        try { var h = (init && init.headers) || (input && input.headers);" +
            "          if (h) { if (typeof h.get === 'function') auth = h.get('Authorization') || h.get('authorization') || '';" +
            "                   else if (Array.isArray(h)) { for (var hi = 0; hi < h.length; hi++) { if (String(h[hi][0]).toLowerCase() === 'authorization') auth = h[hi][1]; } }" +
            "                   else { for (var hk in h) { if (String(hk).toLowerCase() === 'authorization') auth = h[hk]; } } } } catch (e) {}" +
            "        if (auth && window.Spicy && window.Spicy.onToken && auth !== window.__spLastAuth) {" +
            "          window.__spLastAuth = auth; window.Spicy.onToken(auth);" +
            "          if (window.Spicy.onUrl) window.Spicy.onUrl('auth-capture ' + url.split('?')[0]);" +
            "        }" +
            "      }" +
            "      if (/pathfinder/.test(url)) {" +
            "        try { var b = init && init.body;" +
            "          if (typeof b === 'string' && window.Spicy && window.Spicy.onOp) {" +
            "            var j = JSON.parse(b); var op = j.operationName || '';" +
            "            var h = (j.extensions && j.extensions.persistedQuery && j.extensions.persistedQuery.sha256Hash) || '';" +
            "            if (op) window.Spicy.onOp(op, h, b);" +
            "          } } catch (e) {}" +
            "      }" +
            "      if (/spclient|presence-view|guc-spclient|api\\.spotify\\.com/.test(url) && window.Spicy && window.Spicy.onUrl) window.Spicy.onUrl(url);" +
            "      if (/api\\/token|get_access_token/.test(url) && window.Spicy && window.Spicy.onWebToken) {" +
            "        var p = of.apply(this, arguments);" +
            "        try { if (p && p.then) p.then(function(res){ try { res.clone().json().then(function(j){ var t = j && (j.accessToken || j.access_token); if (t) window.Spicy.onWebToken(t, !!(j && j.isAnonymous)); }); } catch (e) {} }); } catch (e) {}" +
            "        return p;" +
            "      }" +
            "    } catch (e) {}" +
            "    return of.apply(this, arguments);" +
            "  };" +
            "  try {" +
            "    var XO = XMLHttpRequest.prototype.open, XS = XMLHttpRequest.prototype.send, XH = XMLHttpRequest.prototype.setRequestHeader;" +
            "    XMLHttpRequest.prototype.open = function(m, u) { this.__u = u || ''; return XO.apply(this, arguments); };" +
            "    XMLHttpRequest.prototype.setRequestHeader = function(k, v) {" +
            "      try { if (/authorization/i.test(k) && /api-partner\\.spotify\\.com|api\\.spotify\\.com|spclient\\.spotify\\.com/.test(this.__u) && window.Spicy && window.Spicy.onToken) window.Spicy.onToken(v); } catch (e) {}" +
            "      return XH.apply(this, arguments);" +
            "    };" +
            "    XMLHttpRequest.prototype.send = function(body) {" +
            "      try { var u = this.__u || '';" +
            "        if (/pathfinder/.test(u) && typeof body === 'string' && window.Spicy && window.Spicy.onOp) {" +
            "          var j = JSON.parse(body); var op = j.operationName || '';" +
            "          var h = (j.extensions && j.extensions.persistedQuery && j.extensions.persistedQuery.sha256Hash) || '';" +
            "          if (op) window.Spicy.onOp(op, h, body);" +
            "        }" +
            "        if (/spclient|presence-view|api\\.spotify\\.com|api\\/token/.test(u) && window.Spicy && window.Spicy.onUrl) window.Spicy.onUrl(u);" +
            "        if (/api\\/token|get_access_token/.test(u)) {" +
            "          this.addEventListener('load', function(){ try { var j = JSON.parse(this.responseText); var t = j && (j.accessToken || j.access_token); if (t && window.Spicy && window.Spicy.onWebToken) window.Spicy.onWebToken(t, !!(j && j.isAnonymous)); } catch (e) {} });" +
            "        }" +
            "      } catch (e) {}" +
            "      return XS.apply(this, arguments);" +
            "    };" +
            "  } catch (e) {}" +
            "})();";

    /** Лог запросов веб-плеера к Spotify Connect (connect-state, dealer) — для реализации управления ПК без плагина. */
    private static final String CONNECT_JS =
            "(function(){" +
            "  if (window.__spicyConnect) return; window.__spicyConnect = true;" +
            "  var L = function(s){ try { if (window.Spicy && window.Spicy.onConnect) window.Spicy.onConnect(s); } catch (e) {} };" +
            "  var interesting = function(u){ return /spclient|dealer|apresolve|gew1|gue1|gae2|connect-state|player\\/command|connect\\/transfer|webgate\\/connect/i.test(u || '') && !/pathfinder/.test(u || ''); };" +
            "  var hdrs = function(h){ var o = {}; try { if (!h) return o;" +
            "    if (typeof h.forEach === 'function' && !Array.isArray(h)) { h.forEach(function(v, k){ o[k] = v; }); }" +
            "    else if (Array.isArray(h)) { for (var i = 0; i < h.length; i++) o[h[i][0]] = h[i][1]; }" +
            "    else { for (var k in h) o[k] = h[k]; } } catch (e) {} return o; };" +
            "  var keep = ['authorization','client-token','x-spotify-connection-id','content-type','app-platform','spotify-app-version'];" +
            "  var pick = function(h){ var o = hdrs(h), r = {}; for (var i = 0; i < keep.length; i++) { var k = keep[i];" +
            "    for (var n in o) { if (n.toLowerCase() === k) r[k] = String(o[n]).slice(0, 400); } } return r; };" +
            "  var body = function(b){ try { if (!b) return ''; if (typeof b === 'string') return b.slice(0, 3000);" +
            "    if (b instanceof ArrayBuffer) { var u = new Uint8Array(b), s = ''; for (var i = 0; i < Math.min(u.length, 96); i++) s += ('0' + u[i].toString(16)).slice(-2); return '[ab ' + b.byteLength + '] ' + s; }" +
            "    if (b instanceof Uint8Array) { var s2 = ''; for (var j = 0; j < Math.min(b.length, 96); j++) s2 += ('0' + b[j].toString(16)).slice(-2); return '[u8 ' + b.length + '] ' + s2; }" +
            "    return '[' + (b.constructor && b.constructor.name) + ']'; } catch (e) { return '[?]'; } };" +
            "  var of = window.fetch;" +
            "  window.fetch = function(input, init) {" +
            "    try { var url = (typeof input === 'string') ? input : ((input && input.url) || '');" +
            "      if (interesting(url)) L('FETCH ' + ((init && init.method) || (input && input.method) || 'GET') + ' ' + url +" +
            "        ' H=' + JSON.stringify(pick((init && init.headers) || (input && input.headers))) + ' B=' + body(init && init.body));" +
            "    } catch (e) {}" +
            "    return of.apply(this, arguments);" +
            "  };" +
            "  try {" +
            "    var XO = XMLHttpRequest.prototype.open, XS = XMLHttpRequest.prototype.send, XH = XMLHttpRequest.prototype.setRequestHeader;" +
            "    XMLHttpRequest.prototype.open = function(m, u) { this.__cu = u || ''; this.__cm = m || ''; this.__ch = {}; return XO.apply(this, arguments); };" +
            "    XMLHttpRequest.prototype.setRequestHeader = function(k, v) { try { this.__ch[k] = v; } catch (e) {} return XH.apply(this, arguments); };" +
            "    XMLHttpRequest.prototype.send = function(b) { try { if (interesting(this.__cu)) L('XHR ' + this.__cm + ' ' + this.__cu +" +
            "      ' H=' + JSON.stringify(pick(this.__ch)) + ' B=' + body(b)); } catch (e) {} return XS.apply(this, arguments); };" +
            "  } catch (e) {}" +
            "  try {" +
            "    var OW = window.WebSocket;" +
            "    window.WebSocket = function(u, p) {" +
            "      var ws = (p === undefined) ? new OW(u) : new OW(u, p);" +
            "      try { if (interesting(u)) { L('WS open ' + u);" +
            "        var os = ws.send;" +
            "        ws.send = function(d){ try { L('WS out ' + (typeof d === 'string' ? d.slice(0, 2000) : '[bin]')); } catch (e) {} return os.apply(this, arguments); };" +
            "        ws.addEventListener('message', function(ev){ try { var d = ev.data;" +
            "          if (typeof d === 'string') L('WS in ' + d.slice(0, 6000));" +
            "          else if (d instanceof ArrayBuffer) { var uu = new Uint8Array(d), s = ''; for (var i = 0; i < Math.min(uu.length, 200); i++) s += ('0' + uu[i].toString(16)).slice(-2); L('WS in bin ' + d.byteLength + ' ' + s); }" +
            "          else if (d && d.size) L('WS in blob ' + d.size);" +
            "        } catch (e) {} }); } } catch (e) {}" +
            "      return ws;" +
            "    };" +
            "    window.WebSocket.prototype = OW.prototype;" +
            "  } catch (e) {}" +
            "  try { L('GLOBALS spotify=' + JSON.stringify(Object.keys(window.Spotify || {})) + ' platform=' +" +
            "    (window.Spotify && window.Spotify.Platform ? Object.keys(window.Spotify.Platform).slice(0, 40).join(',') : 'none')); } catch (e) {}" +
            "  try {" +
            "    window.__spicyAuto = function(){" +
            "      var A = function(s){ L('AUTO ' + s); };" +
            "      var btns = Array.prototype.slice.call(document.querySelectorAll('button,[role=button],[data-testid]'));" +
            "      var found = btns.filter(function(b){ var a = ((b.getAttribute('aria-label')||'') + '|' + (b.getAttribute('data-testid')||'')); return /device|connect/i.test(a); });" +
            "      A('device buttons=' + found.length + ' :: ' + found.map(function(b){ return (b.getAttribute('aria-label')||'') + '/' + (b.getAttribute('data-testid')||''); }).join(' ; ').slice(0, 500));" +
            "      if (!found.length) return;" +
            "      found[0].click();" +
            "      setTimeout(function(){" +
            "        var dlg = document.querySelector('[role=dialog]') || document.body;" +
            "        var items = Array.prototype.slice.call(dlg.querySelectorAll('button,li,[role=option],[role=menuitem],a'));" +
            "        var texts = items.map(function(i){ return (i.innerText||'').trim().replace(/\\s+/g,' '); }).filter(function(t){ return t && t.length < 90; });" +
            "        A('dialog items=' + items.length + ' :: ' + texts.slice(0, 50).join(' | ').slice(0, 2500));" +
            "        window.__spicyItems = items;" +
            "      }, 3500);" +
            "    };" +
            "    window.__spicyClick = function(re){" +
            "      var items = window.__spicyItems || [];" +
            "      for (var i = 0; i < items.length; i++) { var t = (items[i].innerText || '').replace(/\\s+/g,' ');" +
            "        if (new RegExp(re, 'i').test(t)) { L('AUTO click: ' + t.slice(0, 90)); items[i].click(); return true; } }" +
            "      L('AUTO no match for ' + re); return false;" +
            "    };" +
            "  } catch (e) {}" +
            "})();";

    @SuppressLint("SetJavaScriptEnabled")
    private WebView buildAuthWeb() {
        WebView web = new WebView(this);
        web.setBackgroundColor(UiKit.BG);
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setDatabaseEnabled(true);
        s.setMediaPlaybackRequiresUserGesture(false);
        s.setUserAgentString("Mozilla/5.0 (Linux; Android 16; SM-A245F) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36");
        web.addJavascriptInterface(new Bridge(), "Spicy");
        web.setWebViewClient(new WebViewClient() {
            @Override public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                String host = request.getUrl().getHost();
                return host == null || !(host.endsWith("spotify.com") || host.endsWith("spotifycdn.com")
                        || host.endsWith("scdn.co") || host.endsWith("google.com") || host.endsWith("gstatic.com"));
            }
            @Override public void onPageStarted(WebView view, String url, android.graphics.Bitmap favicon) {
                web.evaluateJavascript(HOOK_JS, null);
                web.evaluateJavascript(CONNECT_JS, null);
            }
            @Override public void onPageFinished(WebView view, String url) {
                Log.i(TAG, "auth page " + url);
                if (url != null && (url.startsWith("https://open.spotify.com") || url.startsWith("https://accounts.spotify.com"))) {
                    authPageLoaded = true;
                }
                web.evaluateJavascript(HOOK_JS, null);
                web.evaluateJavascript(CONNECT_JS, null);
            }
            @Override public void onReceivedError(WebView view, WebResourceRequest request, android.webkit.WebResourceError error) {
                if (request != null && request.isForMainFrame()) {
                    Log.i(TAG, "auth web error: " + (error == null ? "?" : error.getDescription()));
                    if (loginMode) {
                        runOnUiThread(() -> {
                            hideLogin();
                            toast("Не удалось открыть страницу Spotify — проверь интернет или VPN");
                        });
                    }
                }
            }
        });
        web.setWebChromeClient(new WebChromeClient() {
            @Override public boolean onConsoleMessage(android.webkit.ConsoleMessage m) {
                Log.i(TAG, "console[" + m.messageLevel() + "] " + m.message() + " @" + m.sourceId() + ":" + m.lineNumber());
                return true;
            }
        });
        if (isOnline()) {
            lastAuthReloadMs = android.os.SystemClock.uptimeMillis();
            lastSilentRefreshMs = lastAuthReloadMs;
            web.loadUrl(START_URL);
        }
        return web;
    }

    /** Обёртка вокруг WebView логина: шапка с кнопкой «Назад / Оффлайн», чтобы никогда не застрять в сером экране. */
    private LinearLayout buildLoginOverlay(WebView web) {
        LinearLayout wrap = new LinearLayout(this);
        wrap.setOrientation(LinearLayout.VERTICAL);
        wrap.setBackgroundColor(UiKit.BG);

        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setBackgroundColor(UiKit.ELEV);
        header.setPadding(dp(8), dp(6), dp(12), dp(6));

        ImageView back = UiKit.tapIcon(this, R.drawable.encore_icon_chevron_down, UiKit.TEXT, 24, v -> hideLogin());
        header.addView(back);

        TextView title = UiKit.tv(this, "Вход в Spotify", 16f, UiKit.TEXT, Fonts.titleBold());
        title.setPadding(dp(6), 0, dp(8), 0);
        header.addView(title, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView offlineBtn = UiKit.tv(this, "Закрыть", 13f, UiKit.TEXT, Fonts.uiBold());
        offlineBtn.setBackground(UiKit.gd(this, UiKit.CARD, 16f));
        offlineBtn.setPadding(dp(12), dp(6), dp(12), dp(6));
        offlineBtn.setClickable(true);
        offlineBtn.setOnClickListener(v -> hideLogin());
        header.addView(offlineBtn);

        wrap.addView(header, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        wrap.addView(web, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        return wrap;
    }

    private class Bridge {
        @JavascriptInterface
        public void onToken(String auth) {
            if (auth == null || auth.length() < 20) return;
            String bearer = normalizeBearer(auth.trim());
            String guest = lastGuestToken;
            if (!guest.isEmpty() && bearer.equals(guest)) {
                return;
            }
            adoptAuthToken(bearer, "header");
        }
        @JavascriptInterface
        public void onOp(String op, String hash, String body) {
            if (SpotifyOps.save(MainActivity.this, op, hash, body)) {
                Log.i(TAG, "op captured: " + op + " hash=" + hash + " body=" + (body == null ? 0 : body.length()));
            }
        }
        @JavascriptInterface
        public void onUrl(String url) {
            if (url == null || url.isEmpty()) return;
            String key = url.replaceAll("\\?.*$", "");
            if (seenUrls.add(key)) Log.i(TAG, "url: " + key);
        }
        @JavascriptInterface
        public void onLog(String s) { Log.i(TAG, "js: " + s); }

        /** Лог запросов веб-плеера к Spotify Connect (пишется в connect_log.txt во внешней папке приложения). */
        @JavascriptInterface
        public void onConnect(String s) {
            if (s == null || s.isEmpty()) return;
            try {
                java.io.File flag = new java.io.File(LocalLibrary.baseDir(MainActivity.this), "debug_connect.flag");
                if (!flag.exists()) return;
                Log.i(TAG, "connect: " + (s.length() > 500 ? s.substring(0, 500) + "…" : s));
                java.io.File f = new java.io.File(LocalLibrary.baseDir(MainActivity.this), "connect_log.txt");
                boolean append = f.length() < 128 * 1024; // ротация: не даём логу расти бесконечно
                try (java.io.FileOutputStream fo = new java.io.FileOutputStream(f, append)) {
                    fo.write((System.currentTimeMillis() + " " + s + "\n").getBytes(java.nio.charset.StandardCharsets.UTF_8));
                }
            } catch (Throwable ignored) {}
        }

        /** Токен веб-плеера из open.spotify.com/api/token — им берём текст из Spotify color-lyrics и (при отсутствии) pathfinder. */
        @JavascriptInterface
        public void onWebToken(String t, boolean anonymous) {
            if (t == null || t.length() < 20) return;
            if (!t.equals(webToken)) {
                webToken = t;
                Log.i(TAG, "web token captured (" + t.length() + " chars" + (anonymous ? ", guest" : "") + ")");
            }
            if (anonymous) {
                // гостевой токен веб-плеера (без входа) не даёт доступа к аккаунту Spotify —
                // запоминаем его, чтобы хук Authorization в onToken() не принял тот же Bearer.
                lastGuestToken = normalizeBearer(t);
                tokenRefreshPending = false;
                return;
            }
            lastGuestToken = "";
            adoptAuthToken(normalizeBearer(t), "web");
        }
    }

    private static String normalizeBearer(String t) {
        if (t == null) return "";
        String s = t.trim();
        if (s.length() < 20) return "";
        if (!s.regionMatches(true, 0, "Bearer ", 0, 7)) s = "Bearer " + s;
        return s;
    }

    /**
     * Принять токен Spotify (из заголовка запросов веб-плеера или /api/token):
     * обновляем authToken, кэш и переподключаем сервисы (Connect, синк, поиск).
     */
    private synchronized void adoptAuthToken(String bearer, String source) {
        if (bearer == null || bearer.length() < 27) return;
        boolean changed = !bearer.equals(authToken);
        boolean wasPending = tokenRefreshPending;
        if (changed) {
            authToken = bearer;
            tokenRefreshPending = false;
            Log.i(TAG, "token adopted (" + source + ", " + bearer.length() + " chars)");
            cacheAuthToken(bearer);
            exportToken(bearer);
        } else if (wasPending) {
            // фоновое обновление подтвердило, что текущий токен ещё жив — продлеваем отметку свежести
            tokenRefreshPending = false;
            Log.i(TAG, "token refresh confirmed (" + source + ")");
            cacheAuthToken(bearer);
        } else {
            return;
        }
        runOnUiThread(MainActivity.this::onTokenReady);
    }

    private final java.util.Set<String> seenUrls = java.util.Collections.synchronizedSet(new java.util.HashSet<String>());

    /** Debug/sync aid: отключено по умолчанию в релизе, чтобы токен не лежал открытым во внешней папке. */
    private void exportToken(String auth) {
        // При необходимости локальной отладки создайте файл debug_connect.flag во внешней папке приложения.
        try {
            java.io.File flag = new java.io.File(LocalLibrary.baseDir(this), "debug_connect.flag");
            if (!flag.exists()) return;
            java.io.File f = new java.io.File(LocalLibrary.baseDir(this), "token.txt");
            try (java.io.FileOutputStream fo = new java.io.FileOutputStream(f)) {
                fo.write(auth.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            }
        } catch (Throwable ignored) {}
    }

    private void cacheAuthToken(String auth) {
        try {
            boolean has = auth != null && !auth.isEmpty();
            android.content.SharedPreferences.Editor ed = getSharedPreferences("sp_spotify_auth", Context.MODE_PRIVATE).edit()
                    .putString("token", has ? auth : "")
                    .putLong("at", System.currentTimeMillis());
            if (has) ed.putBoolean("ever", true);
            ed.apply();
        } catch (Throwable ignored) {}
    }

    /** Был ли вход в Spotify когда-либо (чтобы не дёргать скрытый WebView в фоне, если вход не использовался). */
    private boolean everHadToken() {
        try {
            return getSharedPreferences("sp_spotify_auth", Context.MODE_PRIVATE).getBoolean("ever", false);
        } catch (Throwable ignored) {
            return false;
        }
    }

    private void restoreCachedAuthToken() {
        try {
            SpicyConnect sc = SpicyConnect.get(this);
            sc.setTokenRefreshCallback(() -> runOnUiThread(() -> silentRefreshToken(true)));
            android.content.SharedPreferences sp = getSharedPreferences("sp_spotify_auth", Context.MODE_PRIVATE);
            String t = sp.getString("token", "");
            long at = sp.getLong("at", 0);
            if (!t.isEmpty() && System.currentTimeMillis() - at < 45 * 60_000L) {
                authToken = t;
                sc.start(t);
            }
        } catch (Throwable ignored) {}
    }

    private void onTokenReady() {
        if (loginMode) {
            hideLogin();
            toast("Spotify подключён");
        }
        if (home != null) home.refresh();
        if (search != null) search.onTokenReady();
        if (sync != null) sync.onTokenReady();
        if (settings != null) settings.refresh();
        // Если пользователь открывал плейлист/микс и его кинуло на вход — сразу открываем его!
        final SpotifySync.Entity pending = pendingSpotifyPlaylist;
        if (pending != null) {
            pendingSpotifyPlaylist = null;
            ui.post(() -> openSpotifyPlaylist(pending));
        }
        // Сразу узнаём Spotify userId для привязки/автовосстановления аккаунта + обновляем кэш если пустой/устарел
        final String tok = authToken;
        if (tok != null && !tok.isEmpty() && !autoSyncRunning) {
            autoSyncRunning = true;
            new Thread(() -> {
                try {
                    SpotifySync.Snapshot cached = SpotifySync.readCache(getApplicationContext());
                    boolean needSync = cached == null || cached.isEmpty()
                            || (cached.liked.isEmpty() && SpotifySync.savedTracks(getApplicationContext()).isEmpty())
                            || System.currentTimeMillis() - cached.updatedMs > 30 * 60_000L;
                    if (needSync) {
                        SpotifySync.Snapshot snap = SpotifySync.sync(getApplicationContext(), tok);
                        if (snap.isEmpty()) {
                            // Иногда первый запрос на свежей сессии Spotify отдаёт пусто — повторяем 1 раз
                            try { Thread.sleep(1500); } catch (InterruptedException ignored) {}
                            snap = SpotifySync.sync(getApplicationContext(), tok);
                        }
                        final SpotifySync.Snapshot fSnap = snap;
                        runOnUiThread(() -> refreshAfterSpotifySync(fSnap));
                    } else if (!Social.get(getApplicationContext()).isSpotifyLinked()) {
                        String[] me = SpotifySync.fetchMe(tok);
                        if (me[0] != null && !me[0].isEmpty()) {
                            Social.get(getApplicationContext()).linkSpotifyAccount(me[0], me[1]);
                        }
                    }
                } catch (SpotifyApi.AuthException ae) {
                    runOnUiThread(this::onTokenExpired);
                } catch (Throwable e) {
                    Log.w(TAG, "auto-sync on token: " + e);
                } finally {
                    autoSyncRunning = false;
                }
            }, "sp-token-init").start();
        }
        // Фоновая предзагрузка полных профилей и фото любимых артистов (чтобы открывались мгновенно)
        ArtistPreloader.prefetchTopArtists(this, authToken, () -> runOnUiThread(() -> {
            if (friends != null) friends.refresh();
        }));
        // Spotify Connect: держим соединение с dealer для автономной синхронизации на телефоне и управления ПК
        try {
            SpicyConnect sc = SpicyConnect.get(this);
            sc.setTokenRefreshCallback(() -> runOnUiThread(() -> silentRefreshToken(true)));
            sc.start(authToken);
        } catch (Throwable e) { Log.w(TAG, "connect start: " + e); }
    }

    void showLogin() {
        if (!isOnline()) {
            toast("Нет интернета — слушай треки с устройства");
            return;
        }
        if (loginMode) return;
        loginMode = true;
        tokenRefreshPending = false;
        try { authWeb.loadUrl(START_URL); } catch (Throwable ignored) {}
        root.bringChildToFront(loginOverlay);
    }

    void hideLogin() {
        if (!loginMode) return;
        loginMode = false;
        root.bringChildToFront(contentView);
        // после ручного входа/выхода из окна входа возвращаемся к тихому присмотру за токеном
        if (isOnline() && ((authToken == null || authToken.isEmpty()) || tokenAgeMs() > TOKEN_FRESH_MS)) {
            silentRefreshToken(false);
        }
    }

    void onTokenExpired() {
        authToken = "";
        cacheAuthToken("");
        try { SpicyConnect.get(this).stop(); } catch (Throwable ignored) {}
        tokenRefreshPending = false;
        if (isOnline()) silentRefreshToken(true);
    }

    /** Возраст токена Spotify по отметке времени в кэше (мс). */
    private long tokenAgeMs() {
        try {
            long at = getSharedPreferences("sp_spotify_auth", Context.MODE_PRIVATE).getLong("at", 0);
            return at <= 0 ? Long.MAX_VALUE : Math.max(0, System.currentTimeMillis() - at);
        } catch (Throwable ignored) {
            return Long.MAX_VALUE;
        }
    }

    /**
     * Тихое обновление токена Spotify в фоне: скрытый WebView (он и так лежит под контентом) открывает
     * open.spotify.com, веб-плеер по сохранённой сессии сам запрашивает /api/token, а хук onWebToken
     * принимает новый токен. Окно входа при этом не показывается.
     */
    private void silentRefreshToken(boolean force) {
        if (!isOnline() || loginMode || authWeb == null) return;
        long now = android.os.SystemClock.uptimeMillis();
        boolean empty = authToken == null || authToken.isEmpty();
        if (empty && !force && !everHadToken()) return;
        long minGap = empty ? (force ? 8000L : 180_000L) : (force ? 8000L : 45_000L);
        if (tokenRefreshPending && !force) return;
        if (now - lastSilentRefreshMs < minGap) return;
        lastSilentRefreshMs = now;
        tokenRefreshPending = true;
        try {
            Log.i(TAG, "silent token refresh (force=" + force + ", hasToken=" + !empty + ")");
            authWeb.loadUrl(SILENT_URL);
            ui.removeCallbacks(tokenRefreshTimeout);
            ui.postDelayed(tokenRefreshTimeout, 25_000L);
        } catch (Throwable e) {
            tokenRefreshPending = false;
        }
    }

    private final Runnable tokenRefreshTimeout = new Runnable() {
        @Override public void run() { tokenRefreshPending = false; }
    };

    /** Один раз мягко предлагаем войти в Spotify (отказ ничего не блокирует; вход остаётся в Настройках). */
    private int loginOfferTries = 0;

    private void maybeOfferLoginOnStart() {
        try {
            if (isFinishing() || isDestroyed() || loginMode) return;
            if (authToken != null && !authToken.isEmpty()) return;
            if (!isOnline()) return;
            if (!resumed) return;
            if (downloadPromptShowing) {
                if (++loginOfferTries <= 6) ui.postDelayed(this::maybeOfferLoginOnStart, 3000L);
                return;
            }
            if (!authPageLoaded) {
                // страница Spotify в скрытом WebView ещё грузится — токен может прийти через пару секунд
                if (++loginOfferTries <= 8) ui.postDelayed(this::maybeOfferLoginOnStart, 3000L);
                return;
            }
            android.content.SharedPreferences sp = getSharedPreferences("sp_offer", Context.MODE_PRIVATE);
            if (sp.getBoolean("login_offer_shown", false)) return;
            sp.edit().putBoolean("login_offer_shown", true).apply();
            new android.app.AlertDialog.Builder(this)
                    .setTitle("Войти в Spotify?")
                    .setMessage("Это необязательно: плеер, поиск, рекомендации и друзья работают и без входа.\n\n"
                            + "Со входом подтянутся твои плейлисты, лайки, профиль и заработает синхронизация со Spotify — автономно на телефоне без ПК и на компьютере. "
                            + "Войти или обновить вход можно в любой момент в Настройках.")
                    .setPositiveButton("Войти", (d, w) -> showLogin())
                    .setNegativeButton("Не сейчас", null)
                    .show();
        } catch (Throwable ignored) {}
    }

    // =================================================================== content

    private FrameLayout buildContent() {
        FrameLayout content = new FrameLayout(this);
        content.setBackgroundColor(UiKit.BG);

        mainColumn = new LinearLayout(this);
        mainColumn.setOrientation(LinearLayout.VERTICAL);

        contentHost = new FrameLayout(this);
        mainColumn.addView(contentHost, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        miniBar = buildMiniBar();
        LinearLayout.LayoutParams mlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        if ("docked".equals(ThemeEngine.current().miniPlayerStyle)) {
            mlp.setMargins(0, 0, 0, 0);
        } else if ("pill".equals(ThemeEngine.current().navStyle)) {
            mlp.setMargins(dp(12), 0, dp(12), dp(4));
        } else {
            mlp.setMargins(dp(8), 0, dp(8), dp(4));
        }
        mainColumn.addView(miniBar, mlp);
        miniBar.setVisibility(View.GONE);

        navBar = buildNavBar();
        LinearLayout.LayoutParams nlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        if ("pill".equals(ThemeEngine.current().navStyle)) {
            nlp.setMargins(dp(12), dp(4), dp(12), dp(8) + bottomInset);
        }
        mainColumn.addView(navBar, nlp);
        content.addView(mainColumn, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        home = new HomeScreen(this);
        search = new SearchScreen(this);
        library = new LibraryScreen(this);
        sync = new SpotifySyncScreen(this);
        friends = new FriendsScreen(this);
        settings = new SettingsScreen(this, initialSettingsTab);
        contentHost.addView(home.view, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        contentHost.addView(search.view, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        contentHost.addView(library.view, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        contentHost.addView(friends.view, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        contentHost.addView(settings.view, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        sync.view.setVisibility(View.GONE);
        contentHost.addView(sync.view, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        friendHost = new FrameLayout(this);
        friendHost.setVisibility(View.GONE);
        friendHost.setClickable(true);
        contentHost.addView(friendHost, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        pageHost = new FrameLayout(this);
        pageHost.setVisibility(View.GONE);
        pageHost.setClickable(true);
        contentHost.addView(pageHost, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        player = new PlayerOverlay(this);
        content.addView(player.root, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        player.setVisible(false);

        lyrics = new LyricsOverlay(this);
        content.addView(lyrics.root, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        lyrics.root.setVisibility(View.GONE);
        return content;
    }

    // ---------------------------------------------------------------- bottom nav

    private LinearLayout buildNavBar() {
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        if ("pill".equals(ThemeEngine.current().navStyle)) {
            bar.setBackground(UiKit.gd(this, UiKit.ELEV, 28f));
            bar.setElevation(dp(10));
            bar.setPadding(dp(8), dp(8), dp(8), dp(8));
        } else {
            bar.setBackgroundColor(UiKit.BG);
            bar.setPadding(0, dp(6), 0, dp(6));
        }
        bar.setGravity(Gravity.CENTER_VERTICAL);

        LinearLayout h = navItem(R.drawable.encore_icon_home, "Главная");
        LinearLayout s = navItem(R.drawable.encore_icon_search, "Поиск");
        LinearLayout l = navItem(R.drawable.encore_icon_library, "Медиатека");
        LinearLayout p = navItem(R.drawable.sp_ic_people, "Профиль");
        LinearLayout st = navItem(R.drawable.sp_ic_settings, "Настройки");
        navHome = (ImageView) h.getChildAt(0); navHomeL = (TextView) h.getChildAt(1);
        navSearch = (ImageView) s.getChildAt(0); navSearchL = (TextView) s.getChildAt(1);
        navLib = (ImageView) l.getChildAt(0); navLibL = (TextView) l.getChildAt(1);
        navFriends = (ImageView) p.getChildAt(0); navFriendsL = (TextView) p.getChildAt(1);
        navSync = (ImageView) st.getChildAt(0); navSyncL = (TextView) st.getChildAt(1);
        h.setOnClickListener(v -> showTab(0));
        s.setOnClickListener(v -> showTab(1));
        l.setOnClickListener(v -> showTab(2));
        p.setOnClickListener(v -> showTab(3));
        st.setOnClickListener(v -> showTab(4));
        bar.addView(h, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        bar.addView(s, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        bar.addView(l, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        bar.addView(p, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        bar.addView(st, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        return bar;
    }

    private LinearLayout navItem(int res, String label) {
        LinearLayout item = new LinearLayout(this);
        item.setOrientation(LinearLayout.VERTICAL);
        item.setGravity(Gravity.CENTER);
        boolean iconsOnly = "icons_only".equals(ThemeEngine.current().navStyle);
        item.setPadding(0, dp(iconsOnly ? 6 : 2), 0, dp(iconsOnly ? 6 : 2));
        ImageView ic = new ImageView(this);
        ic.setImageResource(res);
        ic.setColorFilter(UiKit.SUB);
        ic.setLayoutParams(new LinearLayout.LayoutParams(dp(iconsOnly ? 25 : 23), dp(iconsOnly ? 25 : 23)));
        TextView t = UiKit.tv(this, label, 11f, UiKit.SUB, Fonts.uiRegular());
        t.setPadding(0, dp(3), 0, 0);
        t.setGravity(Gravity.CENTER);
        if (iconsOnly) t.setVisibility(View.GONE);
        item.addView(ic);
        item.addView(t);
        item.setClickable(true);
        return item;
    }

    void showTab(int i) {
        if (openPage != null) closePageSilent();
        if (openFriendPage != null) closeFriendProfile();
        tab = i;
        home.view.setVisibility(i == 0 ? View.VISIBLE : View.GONE);
        search.view.setVisibility(i == 1 ? View.VISIBLE : View.GONE);
        library.view.setVisibility(i == 2 ? View.VISIBLE : View.GONE);
        if (friends != null) friends.view.setVisibility(i == 3 ? View.VISIBLE : View.GONE);
        if (settings != null) settings.view.setVisibility(i == 4 ? View.VISIBLE : View.GONE);
        if (sync != null) sync.view.setVisibility(View.GONE);
        setNavState(navHome, navHomeL, i == 0);
        setNavState(navSearch, navSearchL, i == 1);
        setNavState(navLib, navLibL, i == 2);
        setNavState(navFriends, navFriendsL, i == 3);
        setNavState(navSync, navSyncL, i == 4);
        if (i == 0) refreshHome();
        if (i == 1 && search.input.getText().length() == 0) search.showIdle();
        if (i == 2) library.refresh();
        if (i == 3 && friends != null) friends.refresh();
        if (i == 4 && settings != null) settings.refresh();
        if (i != 1) hideKeyboard();
    }

    private void setNavState(ImageView ic, TextView t, boolean active) {
        int c = active ? UiKit.TEXT : UiKit.SUB;
        ic.setColorFilter(c);
        t.setTextColor(c);
        t.setTypeface(active ? Fonts.uiBold() : Fonts.uiRegular());
    }

    void refreshHome() {
        if (home != null) home.refresh();
    }

    /** Перейти в Spotify-синк → «Плейлисты». */
    void openSpotifyPlaylistsTab() {
        openSpotifySyncOverlay();
        if (sync != null) sync.showTab(1);
    }

    void openSettings() {
        showTab(4);
    }

    void openSpotifySyncOverlay() {
        if (sync != null) {
            sync.refresh();
            sync.view.setVisibility(View.VISIBLE);
            sync.view.bringToFront();
        }
    }

    void closeSettings() {
        showTab(0);
    }

    void focusSearchInput() {
        if (search != null) search.focusInput();
    }

    // ---------------------------------------------------------------- mini player

    private LinearLayout buildMiniBar() {
        String mStyle = ThemeEngine.current().miniPlayerStyle;
        boolean docked = "docked".equals(mStyle);
        boolean compact = "compact".equals(mStyle);
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.VERTICAL);
        bar.setBackground(UiKit.gd(this, UiKit.ELEV, docked ? 0f : ThemeEngine.current().cardRadiusDp));
        bar.setElevation(dp(8));
        bar.setClickable(true);
        bar.setOnClickListener(v -> openPlayer());

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(8), dp(compact ? 4 : 7), dp(8), dp(compact ? 3 : 5));

        miniArt = new ImageView(this);
        miniArt.setScaleType(ImageView.ScaleType.CENTER_CROP);
        miniArt.setBackgroundColor(UiKit.ART_PLACEHOLDER);
        UiKit.round(this, miniArt, Math.min(ThemeEngine.current().coverRadiusDp, 6f));
        if (compact) miniArt.setVisibility(View.GONE);
        row.addView(miniArt, new LinearLayout.LayoutParams(dp(46), dp(46)));

        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(dp(11), 0, dp(8), 0);
        miniTitle = UiKit.tv(this, "", 14.5f, UiKit.TEXT, Fonts.uiBold());
        miniTitle.setSingleLine(true);
        miniTitle.setEllipsize(TextUtils.TruncateAt.END);
        miniArtist = UiKit.tv(this, "", 12f, UiKit.SUB, Fonts.uiRegular());
        miniArtist.setSingleLine(true);
        miniArtist.setEllipsize(TextUtils.TruncateAt.END);
        miniArtist.setPadding(0, dp(1), 0, 0);
        miniStatus = UiKit.tv(this, "", 11f, UiKit.SUB, Fonts.uiRegular());
        miniStatus.setSingleLine(true);
        miniStatus.setEllipsize(TextUtils.TruncateAt.END);
        miniStatus.setPadding(0, dp(2), 0, 0);
        col.addView(miniTitle);
        col.addView(miniArtist);
        col.addView(miniStatus);
        row.addView(col, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        miniPlay = UiKit.tapIcon(this, R.drawable.encore_icon_play, UiKit.TEXT, 26, v -> togglePlayback());
        row.addView(miniPlay);
        miniNext = UiKit.tapIcon(this, R.drawable.encore_icon_skip_next, UiKit.TEXT, 24, v -> nextTrack());
        row.addView(miniNext);
        bar.addView(row, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        miniProgress = new ThinProgressView(this);
        LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(3));
        if (docked) plp.setMargins(0, 0, 0, 0);
        else plp.setMargins(dp(8), 0, dp(8), dp(6));
        bar.addView(miniProgress, plp);
        return bar;
    }

    // ---------------------------------------------------------------- player state

    boolean isRemoteActive() {
        RemoteSpotify.State r = remoteState;
        if (r == null || !r.available) return false;
        if (r.playing) return true;                      // в Spotify реально играет — пульт главный
        PlayerService s = PlayerService.instance;
        if (s != null && s.playing) return false;        // локальный трек играет — он главный
        if (s == null || s.track == null) return true;   // локально ничего нет — показываем паузу Spotify
        // Оба на паузе: остаёмся на том, что играло последним. Иначе пауза локального трека
        // подменяла экран на старую паузу официального Spotify (другой трек, другой текст).
        return "remote".equals(lastSource);
    }

    private Track remoteAsTrack(RemoteSpotify.State r) {
        if (r == null) return null;
        RemoteSpotify.State a = withRemoteArt(r);
        Track t = new Track();
        t.id = a.trackId != null ? a.trackId : "";
        t.title = a.title != null ? a.title : "";
        t.artists = a.artist != null ? a.artist : "";
        t.album = a.album != null ? a.album : "";
        t.art = a.artUri != null ? a.artUri : "";
        t.durationMs = a.durationMs;
        return t;
    }

    /**
     * Состояние Spotify с обложкой: если сессия не отдала artwork URI (у официального Spotify он пуст),
     * подставляем адрес, найденный по trackId через oEmbed ({@link SpotifyCover}). Пока адреса нет —
     * запускаем фоновый запрос (не чаще раза в 15 с на один и тот же трек).
     */
    private RemoteSpotify.State withRemoteArt(RemoteSpotify.State r) {
        if (r == null) return null;
        if (r.artUri != null && !r.artUri.isEmpty()) return r;
        String id = r.trackId;
        if (id == null || id.isEmpty()) return r;
        String url = remoteArtUrl;
        if (!id.equals(remoteArtId)) {
            url = SpotifyCover.cached(this, id);
            if (url == null) url = "";
            if (!url.isEmpty()) {
                remoteArtId = id;
                remoteArtUrl = url;
            } else {
                requestRemoteArt(id);
            }
        }
        if (url.isEmpty()) return r;
        RemoteSpotify.State c = r.copy();
        c.artUri = url;
        return c;
    }

    private void requestRemoteArt(final String id) {
        long now = android.os.SystemClock.uptimeMillis();
        if (id.equals(remoteArtReqId) && now - remoteArtReqAt < 15000) return;
        remoteArtReqId = id;
        remoteArtReqAt = now;
        SpotifyCover.resolve(this, id, (tid, url) -> {
            if (!tid.equals(remoteArtReqId)) return;
            if (url == null || url.isEmpty()) return;
            remoteArtId = tid;
            remoteArtUrl = url;
            onRemoteArtResolved(tid, url);
        });
    }

    /** Пришла обложка удалённого трека: обновляем мини-плеер, Now Playing, цвет и фон экрана текста. */
    private void onRemoteArtResolved(String trackId, String url) {
        if (!isRemoteActive() || remoteState == null || !trackId.equals(remoteState.trackId)) return;
        miniKey = "";
        if (player.isVisible()) player.resetShownKey();
        refreshPlayerUi();
        Track t = currentTrack();
        if (t != null) {
            if (lyrics.isVisible()) lyrics.refreshArt(t);
            // цвет фона (если Now Playing скрыт и сам его не подхватит)
            new Thread(() -> {
                android.graphics.Bitmap b = ArtLoader.getSync(getApplicationContext(), url);
                if (b == null) return;
                final int c = ArtLoader.dominant(b);
                runOnUiThread(() -> {
                    if (!url.equals(remoteArtUrl) || !isRemoteActive()) return;
                    playerColor = c;
                    lyrics.setColor(c);
                    player.setBackground(c);
                });
            }, "remote-art-color").start();
        }
    }

    Track currentTrack() {
        if (isRemoteActive()) return remoteAsTrack(remoteState);
        PlayerService s = PlayerService.instance;
        return s != null ? s.track : null;
    }

    long currentPositionMs() {
        if (isRemoteActive()) return remoteState.positionMs;
        PlayerService s = PlayerService.instance;
        return s != null ? s.positionMs() : 0;
    }

    private void openPlayer() {
        PlayerService s = PlayerService.instance;
        if (!isRemoteActive() && (s == null || s.track == null)) return;
        hideKeyboard();
        player.resetShownKey();
        player.setVisible(true);
        refreshPlayerUi();
        player.root.setTranslationY(dp(90));
        player.root.setAlpha(0f);
        player.root.animate().translationY(0f).alpha(1f).setDuration(220).start();
    }

    void hidePlayer() {
        if (!player.isVisible()) return;
        player.root.animate().translationY(dp(90)).alpha(0f).setDuration(180)
                .withEndAction(() -> player.setVisible(false)).start();
    }

    void openLyricsFromPlayer() {
        Track t = currentTrack();
        if (t == null || t.title == null || t.title.isEmpty()) return;
        lyrics.setColor(playerColor);
        lyrics.open(t);
        boolean rem = isRemoteActive();
        lyrics.setPlayIcon(rem ? remoteState.playing : (PlayerService.instance != null && PlayerService.instance.playing));
        ui.removeCallbacks(lyricsTick);
        ui.post(lyricsTick);
    }

    void closeLyrics() {
        ui.removeCallbacks(lyricsTick);
        lyrics.close();
    }

    private void syncLyricsTrack(Track t) {
        if (t != null) lyrics.bind(t);
    }

    private void updateMiniLive(boolean rem, RemoteSpotify.State r, PlayerService s) {
        if (rem) {
            long dur = r.durationMs;
            long p = dur > 0 ? Math.min(r.positionMs, dur) : r.positionMs;
            miniProgress.setProgress(p, dur > 0 ? dur : 1);
            return;
        }
        if (s != null && s.track != null) {
            long dur = s.duration();
            miniProgress.setProgress(Math.min(s.positionMs(), dur), dur);
            updateMiniStatus(s, s.track);
        }
    }

    private void updateMiniStatus(PlayerService s, Track t) {
        // Ошибка воспроизведения (трек не найден / нет сети) — держим строкой в мини-плеере,
        // чтобы не зависеть от короткого тоста.
        if (s.error != null && !s.error.isEmpty() && !s.playing && !s.preparing) {
            String err = s.error;
            // название трека уже строкой выше — в мини-плеере не дублируем (иначе обрезается)
            if (err.startsWith("Не нашёл полную версию")) err = "Не нашёл полную версию трека";
            miniStatus.setVisibility(View.VISIBLE);
            miniStatus.setText(err);
            miniStatus.setTextColor(UiKit.RED);
            return;
        }
        if (s.preview) {
            miniStatus.setVisibility(View.VISIBLE);
            miniStatus.setText(s.durationMs > 0 ? ("Превью · " + UiKit.fmt(s.durationMs)) : "Короткий отрывок");
            miniStatus.setTextColor(UiKit.AMBER);
            return;
        }
        boolean local = s.local || LocalLibrary.has(this, t.id);
        if (local) {
            miniStatus.setVisibility(View.GONE);
            miniStatus.setText("");
            return;
        }
        int code = SyncStatus.codeFor(this, t, syncState);
        if (code == SyncStatus.ST_DOWNLOADING) {
            miniStatus.setVisibility(View.VISIBLE);
            miniStatus.setText(SyncStatus.trialText(this, t, syncState));
            miniStatus.setTextColor(UiKit.GREEN);
        } else {
            miniStatus.setVisibility(View.GONE);
            miniStatus.setText("");
        }
    }

    void refreshPlayerUi() {
        if (!resumed) return;
        boolean rem = isRemoteActive();
        RemoteSpotify.State r = remoteState;
        PlayerService s = PlayerService.instance;
        if (rem) {
            RemoteSpotify.State ra = withRemoteArt(r);
            miniBar.setVisibility(View.VISIBLE);
            String art = ra.artUri == null ? "" : ra.artUri;
            String key = "R:" + r.title + "|" + r.artist + "|" + art;
            if (!key.equals(miniKey)) {
                miniKey = key;
                miniTitle.setText(r.title);
                miniArtist.setText(r.artist);
                ArtLoader.load(this, miniArt, ra.artUri);
            }
            miniPlay.setImageResource(r.playing ? R.drawable.encore_icon_pause : R.drawable.encore_icon_play);
            miniStatus.setVisibility(View.VISIBLE);
            miniStatus.setText("Spotify");
            miniStatus.setTextColor(UiKit.GREEN);
            if (player.isVisible()) {
                player.bindRemote(ra);
                player.updateControls(true, r, null);
                player.updateTick(true, r, null, scrubbing);
            }
            return;
        }
        if (s == null || s.track == null) {
            if (player.isVisible()) hidePlayer();
            if (miniBar != null) miniBar.setVisibility(View.GONE);
            miniKey = "";
            return;
        }
        Track t = s.track;
        miniBar.setVisibility(View.VISIBLE);
        String key = "L:" + t.id;
        if (!key.equals(miniKey)) {
            miniKey = key;
            miniTitle.setText(t.title);
            miniArtist.setText(t.artists);
            ArtLoader.load(this, miniArt, t.art);
            PluginManager.get(this).emitTrackChange(t);
        }
        miniPlay.setImageResource(s.playing ? R.drawable.encore_icon_pause : R.drawable.encore_icon_play);
        updateMiniStatus(s, t);
        if (player.isVisible()) {
            player.bindLocal(t);
            player.updateControls(false, r, s);
            player.updateTick(false, r, s, scrubbing);
        }
        if (lyrics.isVisible()) lyrics.bind(t);
    }

    void applyPlayerColor(int color, String key) {
        playerColor = color;
        lyrics.setColor(color);
    }

    // ---------------------------------------------------------------- playback commands

    void togglePlayback() {
        if (social != null && social.isGuest()) {
            Social.RoomState st = social.roomState();
            PlayerService s = PlayerService.instance;
            boolean curPlaying = s != null && s.track != null ? s.playing : (st != null && st.playing);
            long pos = s != null ? s.positionMs() : (st != null ? st.posMs : 0);
            social.sendCtl(curPlaying ? "pause" : "play", pos);
            return;
        }
        if (isRemoteActive()) { if (remote != null) remote.toggle(); } else sendAction(PlayerService.ACTION_TOGGLE);
    }

    void nextTrack() {
        if (social != null && social.isGuest()) { social.sendCtl("next", 0); return; }
        if (isRemoteActive()) { if (remote != null) remote.next(); } else sendAction(PlayerService.ACTION_NEXT);
    }

    void prevTrack() {
        if (social != null && social.isGuest()) { social.sendCtl("prev", 0); return; }
        if (isRemoteActive()) { if (remote != null) remote.prev(); } else sendAction(PlayerService.ACTION_PREV);
    }

    void seekTo(long posMs) {
        if (social != null && social.isGuest()) { social.sendCtl("seek", posMs); return; }
        if (isRemoteActive()) { if (remote != null) remote.seekTo(posMs); } else sendSeek(posMs);
    }

    /** «На ПК»: отправить текущий трек и позицию в официальный Spotify (Connect), запасной путь — Spicetify. */
    void sendToPc() {
        PlayerService s = PlayerService.instance;
        Track t = (s != null && s.track != null) ? s.track : currentTrack();
        final Track ft = t;
        if (ft == null) { toast("Нечего отправлять — включи трек"); return; }
        long pos = (s != null && s.track != null) ? s.positionMs() : currentPositionMs();
        PcSync.sendNow(this, ft, pos, (ok, info) -> toast(ok
                ? "В Spotify (" + info + "): " + ft.title
                : "Spotify не принял: " + info));
    }

    // ---------------------------------------------------------------- комната «слушаем вместе» (Social)

    /** Гость комнаты: включить трек хоста с позиции и загрузить переданную очередь. */
    void roomPlay(Track t, List<Track> hostQueue, int hostIdx, long posMs, boolean play) {
        if (t == null) return;
        List<Track> q = (hostQueue != null && !hostQueue.isEmpty()) ? new ArrayList<>(hostQueue) : new ArrayList<>();
        if (q.isEmpty()) q.add(t);
        int idx = hostIdx;
        if (idx < 0 || idx >= q.size() || q.get(idx) == null || t.id == null || !t.id.equals(q.get(idx).id)) {
            idx = 0;
            for (int i = 0; i < q.size(); i++) {
                if (q.get(i) != null && t.id != null && t.id.equals(q.get(i).id)) { idx = i; break; }
            }
        }
        Store.addRecent(this, t);
        PlayerService s = PlayerService.instance;
        if (s != null) {
            s.playDirect(t, q, idx, Math.max(0, posMs), !play);
            s.addListener(pListener);
            refreshPlayerUi();
            return;
        }
        Intent i = new Intent(this, PlayerService.class).setAction(PlayerService.ACTION_PLAY)
                .putExtra("track", t.toJson().toString())
                .putExtra("queue", Track.listToJson(q).toString())
                .putExtra("index", idx)
                .putExtra("seekTo", Math.max(0, posMs))
                .putExtra("paused", !play);
        if (Build.VERSION.SDK_INT >= 26) startForegroundService(i); else startService(i);
        ui.postDelayed(() -> {
            PlayerService ps = PlayerService.instance;
            if (ps != null) ps.addListener(pListener);
            refreshPlayerUi();
        }, 150);
    }

    void roomSetPlaying(boolean want) {
        PlayerService s = PlayerService.instance;
        if (s != null) { s.setPlaying(want); return; }
        Intent i = new Intent(this, PlayerService.class).setAction(PlayerService.ACTION_SET_PLAYING)
                .putExtra("playing", want);
        try { startService(i); } catch (Throwable e) { Log.w(TAG, "roomSetPlaying: " + e); }
    }

    void roomToggle() {
        PlayerService s = PlayerService.instance;
        if (s != null) { s.toggle(); return; }
        sendAction(PlayerService.ACTION_TOGGLE);
    }

    void roomNext() {
        PlayerService s = PlayerService.instance;
        if (s != null) { s.next(false); return; }
        sendAction(PlayerService.ACTION_NEXT);
    }

    void roomPrev() {
        PlayerService s = PlayerService.instance;
        if (s != null) { s.prev(); return; }
        sendAction(PlayerService.ACTION_PREV);
    }

    void roomSeek(long pos) {
        PlayerService s = PlayerService.instance;
        if (s != null) { s.seek(pos); return; }
        sendSeek(pos);
    }

    void toggleShuffle() {
        if (!isRemoteActive()) sendAction(PlayerService.ACTION_SHUFFLE);
    }

    void cycleRepeat() {
        if (!isRemoteActive()) sendAction(PlayerService.ACTION_REPEAT);
    }

    void playShuffled(List<Track> list) {
        if (list == null || list.isEmpty()) return;
        int idx = ThreadLocalRandom.current().nextInt(list.size());
        playFromList(list, idx, Boolean.TRUE);
    }

    void playFromList(List<Track> list, int idx) {
        playFromList(list, idx, null);
    }

    void playFromList(List<Track> list, int idx, Boolean forceShuffle) {
        if (list == null || idx < 0 || idx >= list.size()) return;
        Track t = list.get(idx);
        Store.addRecent(this, t);
        Intent i = new Intent(this, PlayerService.class).setAction(PlayerService.ACTION_PLAY)
                .putExtra("track", t.toJson().toString())
                .putExtra("queue", Track.listToJson(list).toString())
                .putExtra("index", idx);
        if (forceShuffle != null) i.putExtra("shuffle", forceShuffle.booleanValue());
        if (Build.VERSION.SDK_INT >= 26) startForegroundService(i); else startService(i);
        ui.postDelayed(() -> {
            PlayerService s = PlayerService.instance;
            if (s != null) s.addListener(pListener);
            refreshPlayerUi();
            if (tab == 0) refreshHome();
            if (tab == 2) library.refresh();
        }, 350);
        if (tab == 0) ui.postDelayed(this::refreshHome, 500);
        if (!LocalLibrary.has(this, t.id) && DeviceSync.get(this).isAutoDownloadEnabled()) {
            DeviceSync.get(this).kick();
        }
    }

    private void sendAction(String action) {
        Intent i = new Intent(this, PlayerService.class).setAction(action);
        try { startService(i); } catch (Throwable e) { Log.w(TAG, "sendAction: " + e); }
    }

    private void sendSeek(long posMs) {
        Intent i = new Intent(this, PlayerService.class).setAction(PlayerService.ACTION_SEEK).putExtra("pos", posMs);
        try { startService(i); } catch (Throwable e) { Log.w(TAG, "sendSeek: " + e); }
    }

    // ---------------------------------------------------------------- likes / spotify

    boolean toggleLikeTrack(Track t) {
        if (t == null) return false;
        boolean nowLiked = Store.toggleLiked(this, t);
        if (openPage != null && (CollectionPage.KIND_LIKED.equals(openPage.kind) || CollectionPage.KIND_LOCAL.equals(openPage.kind))) {
            openPage.reload();
        }
        if (tab == 2 && library != null) library.refresh();
        if (home != null) home.refresh();
        return nowLiked;
    }

    void toggleLikeFromUi() {
        boolean rem = isRemoteActive();
        Track t;
        if (rem) {
            RemoteSpotify.State r = remoteState;
            if (r.trackId == null || r.trackId.isEmpty()) {
                toast("Трек ещё определяется — попробуй через секунду");
                return;
            }
            t = remoteAsTrack(r);
        } else {
            PlayerService s = PlayerService.instance;
            if (s == null || s.track == null) return;
            t = s.track;
        }
        boolean nowLiked = toggleLikeTrack(t);
        toast(nowLiked ? "Добавлено в «Мне нравится»" : "Удалено из «Мне нравится»");
        refreshPlayerUi();
    }

    void openInSpotify() {
        Track t = currentTrack();
        if (t == null) return;
        if (!RemoteLauncher.openSearch(this, t.title, t.artistMain())) toast("Spotify не установлен");
    }

    // ---------------------------------------------------------------- collections & pages

    List<Track> mergedLibrary() {
        List<Track> out = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        addUnique(out, seen, Store.getRecent(this));
        addUnique(out, seen, Store.getLiked(this));
        addUnique(out, seen, SpotifySync.savedTracks(this));
        addUnique(out, seen, Store.getShared(this));
        for (UserPlaylists.Playlist p : UserPlaylists.getAll(this)) {
            if (p != null) addUnique(out, seen, p.tracks);
        }
        return out;
    }

    private static void addUnique(List<Track> out, Set<String> seen, List<Track> src) {
        if (src == null) return;
        for (Track t : src) {
            if (t == null || t.id == null || t.id.isEmpty() || seen.contains(t.id)) continue;
            seen.add(t.id);
            out.add(t);
        }
    }

    List<Track> localTracks() {
        List<Track> out = new ArrayList<>();
        for (Track t : mergedLibrary()) if (LocalLibrary.has(this, t.id)) out.add(t);
        return out;
    }

    int pendingFullCount() {
        int n = 0;
        for (Track t : mergedLibrary()) if (!LocalLibrary.has(this, t.id)) n++;
        if (syncState.hasCurrent()) n = Math.max(0, n - 1);
        return n;
    }

    void openLikedPage() {
        List<Track> liked = Store.getLiked(this);
        String art = liked.isEmpty() ? "" : liked.get(0).art;
        openPage(new CollectionPage(this, CollectionPage.KIND_LIKED, "Мне нравится", "", art, liked, null, null));
    }

    void openRecentPage() {
        List<Track> recent = Store.getRecent(this);
        String art = recent.isEmpty() ? "" : recent.get(0).art;
        openPage(new CollectionPage(this, CollectionPage.KIND_RECENT, "Недавно прослушано", "", art, recent, null, null));
    }

    /** Открыть пользовательский плейлист или Blend-микс (с экспортом, скачкой и удалением). */
    void openUserPlaylist(final UserPlaylists.Playlist p) {
        if (p == null) return;
        String sub = p.description == null ? "" : p.description.trim();
        CollectionPage cp = new CollectionPage(this, CollectionPage.KIND_PLAYLIST, p.name, sub, p.coverArt(), p.tracks, null, null);
        cp.userPlaylistId = p.id;
        cp.refresh();
        openPage(cp);
    }

    /** Диалог создания нового плейлиста (+ опциональное добавление трека). */
    void openCreatePlaylistDialog(final Track initialTrack) {
        final android.widget.EditText et = new android.widget.EditText(this);
        et.setSingleLine(true);
        et.setHint("Название плейлиста");
        FrameLayout box = new FrameLayout(this);
        box.setPadding(dp(22), dp(10), dp(22), 0);
        box.addView(et, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        new android.app.AlertDialog.Builder(this)
                .setTitle("Новый плейлист")
                .setView(box)
                .setPositiveButton("Создать", (d, w) -> {
                    String name = et.getText().toString().trim();
                    if (name.isEmpty()) name = "Мой плейлист";
                    UserPlaylists.Playlist p = UserPlaylists.create(this, name, "");
                    if (initialTrack != null) UserPlaylists.addTrack(this, p.id, initialTrack);
                    if (social != null) social.publishProfile();
                    refreshHome();
                    if (library != null) library.refresh();
                    toast(initialTrack != null ? ("Добавлено в «" + p.name + "»") : ("Создан плейлист «" + p.name + "»"));
                })
                .setNegativeButton("Отмена", null)
                .show();
    }

    /** Единое обновление всех экранов и лайков после синхронизации Spotify. */
    void refreshAfterSpotifySync(SpotifySync.Snapshot snap) {
        if (snap == null) return;
        SpotifySync.addSavedTracks(getApplicationContext(), snap.liked);
        if (snap.userId != null && !snap.userId.isEmpty()) {
            Store.seedLikedFromSpotifyOnce(getApplicationContext(), snap.userId, snap.liked);
            if (social != null) social.linkSpotifyAccount(snap.userId, snap.userName);
        }
        refreshHome();
        if (library != null) library.refresh();
        if (friends != null) friends.refresh();
        if (sync != null && sync.view.getVisibility() == View.VISIBLE) sync.refresh();
        ui.postDelayed(this::checkDownloadPromptOnStart, 800);
    }

    /** Меню действий для одного трека (плейлист, лайк, удаление с устройства, выборочное удаление нескольких). */
    void openTrackActionsDialog(final Track t, final List<Track> sourceList, final String contextKind,
                                final String userPlaylistId, final Runnable onChanged) {
        if (t == null) return;
        final List<String> labels = new ArrayList<>();
        final List<Runnable> actions = new ArrayList<>();

        labels.add("Добавить в плейлист");
        actions.add(() -> openAddToPlaylistDialog(t));

        boolean liked = Store.isLiked(this, t.id);
        labels.add(liked ? "Убрать из «Мне нравится»" : "Добавить в «Мне нравится»");
        actions.add(() -> {
            boolean now = toggleLikeTrack(t);
            toast(now ? "Добавлено в «Мне нравится»" : "Удалено из «Мне нравится»");
            if (onChanged != null) onChanged.run();
        });

        if (t.artists != null && !t.artists.isEmpty()) {
            labels.add("Перейти к исполнителю");
            actions.add(() -> openArtistForTrack(t));
        }

        if (userPlaylistId != null && !userPlaylistId.isEmpty()) {
            labels.add("Убрать из этого плейлиста");
            actions.add(() -> {
                UserPlaylists.removeTrack(this, userPlaylistId, t.id);
                if (sourceList != null) sourceList.remove(t);
                if (social != null) social.publishProfile();
                refreshHome();
                if (library != null) library.refresh();
                toast("Трек убран из плейлиста");
                if (onChanged != null) onChanged.run();
            });
        }

        if (CollectionPage.KIND_RECENT.equals(contextKind)) {
            labels.add("Убрать из недавних");
            actions.add(() -> {
                Store.removeRecent(this, t.id);
                if (sourceList != null) sourceList.remove(t);
                refreshHome();
                if (library != null) library.refresh();
                toast("Убрано из недавних");
                if (onChanged != null) onChanged.run();
            });
        }

        long fSize = LocalLibrary.fileSize(this, t.id);
        if (fSize > 0) {
            String mb = String.format(java.util.Locale.US, "%.1f МБ", fSize / 1048576.0);
            labels.add("Удалить с устройства (" + mb + ")");
            actions.add(() -> {
                LocalLibrary.delete(this, t.id);
                DeviceSync.get(this).markDeleted(t.id);
                if (CollectionPage.KIND_LOCAL.equals(contextKind)) {
                    SpotifySync.removeSavedTrack(this, t.id);
                    if (sourceList != null) sourceList.remove(t);
                }
                refreshHome();
                if (library != null) library.refresh();
                toast("Удалено с устройства: " + t.title);
                if (onChanged != null) onChanged.run();
            });
        } else if (isOnline()) {
            labels.add("Скачать для оффлайна");
            actions.add(() -> {
                DeviceSync.DownloadResult r = DeviceSync.get(this).downloadTrackDetailed(t);
                if (r.queued > 0) {
                    toast(r.overLimit
                            ? ("В очереди (сверх лимита " + r.maxMb + " МБ): " + t.title)
                            : ("В очереди загрузки: " + t.title));
                } else if (r.alreadyQueued > 0) {
                    toast("Уже в очереди: " + t.title);
                } else {
                    toast("Уже на устройстве: " + t.title);
                }
            });
        }

        if (sourceList != null && sourceList.size() > 1) {
            labels.add("Выбрать и удалить несколько…");
            actions.add(() -> openDeleteTracksDialog("Удалить треки", sourceList, contextKind, userPlaylistId, onChanged));
        }

        new android.app.AlertDialog.Builder(this)
                .setTitle(t.title + (t.artists == null || t.artists.isEmpty() ? "" : " — " + t.artists))
                .setItems(labels.toArray(new String[0]), (d, which) -> actions.get(which).run())
                .setNegativeButton("Закрыть", null)
                .show();
    }

    /** Выборочное удаление нескольких треков (с устройства / из плейлиста / из лайков / из недавних). */
    void openDeleteTracksDialog(final String title, final List<Track> src, final String contextKind,
                                final String userPlaylistId, final Runnable onChanged) {
        if (src == null || src.isEmpty()) {
            toast("Нет треков для удаления");
            return;
        }
        final List<Track> items = new ArrayList<>();
        java.util.Set<String> seen = new java.util.HashSet<>();
        for (Track t : src) {
            if (t == null || t.id == null || t.id.isEmpty() || !seen.add(t.id)) continue;
            items.add(t);
        }
        if (items.isEmpty()) { toast("Нет треков для удаления"); return; }

        final boolean[] checked = new boolean[items.size()];
        final android.widget.CheckBox[] boxes = new android.widget.CheckBox[items.size()];

        LinearLayout wrap = new LinearLayout(this);
        wrap.setOrientation(LinearLayout.VERTICAL);
        wrap.setBackgroundColor(UiKit.ELEV);
        wrap.setPadding(dp(18), dp(16), dp(18), dp(14));

        TextView head = UiKit.tv(this, title, 18f, UiKit.TEXT, Fonts.titleBold());
        head.setSingleLine(true);
        head.setEllipsize(TextUtils.TruncateAt.END);
        wrap.addView(head);
        TextView hint = UiKit.tv(this, "Отметь треки для удаления", 12.5f, UiKit.SUB, Fonts.uiRegular());
        hint.setPadding(0, dp(2), 0, dp(10));
        wrap.addView(hint);

        final android.widget.ScrollView sv = new android.widget.ScrollView(this);
        LinearLayout listLayout = new LinearLayout(this);
        listLayout.setOrientation(LinearLayout.VERTICAL);

        final TextView delBtn = UiKit.tv(this, "Удалить (0)", 13f, UiKit.ACCENT_TEXT, Fonts.uiBold());
        delBtn.setBackground(UiKit.gd(this, UiKit.WHITE12, 18f));
        delBtn.setTextColor(UiKit.SUB);
        delBtn.setPadding(dp(14), dp(8), dp(14), dp(8));
        delBtn.setSingleLine(true);

        final TextView allBtn = UiKit.tv(this, "Все", 13f, UiKit.TEXT, Fonts.uiBold());
        allBtn.setBackground(UiKit.gd(this, UiKit.WHITE12, 18f));
        allBtn.setPadding(dp(12), dp(8), dp(12), dp(8));
        allBtn.setSingleLine(true);

        final Runnable updateCount = () -> {
            int sel = 0;
            for (boolean b : checked) if (b) sel++;
            delBtn.setText("Удалить (" + sel + ")");
            delBtn.setBackground(UiKit.gd(this, sel > 0 ? UiKit.GREEN : UiKit.WHITE12, 18f));
            delBtn.setTextColor(sel > 0 ? UiKit.ACCENT_TEXT : UiKit.SUB);
            allBtn.setText(sel == checked.length && checked.length > 0 ? "Снять" : "Все");
        };

        for (int i = 0; i < items.size(); i++) {
            final int idx = i;
            Track t = items.get(i);
            long sz = LocalLibrary.fileSize(this, t.id);
            String szTxt = sz > 0 ? String.format(java.util.Locale.US, " · %.1f МБ", sz / 1048576.0) : "";

            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(0, dp(6), 0, dp(6));
            row.setClickable(true);

            android.widget.CheckBox cb = new android.widget.CheckBox(this);
            cb.setButtonTintList(android.content.res.ColorStateList.valueOf(UiKit.GREEN));
            cb.setClickable(false);
            boxes[i] = cb;
            row.addView(cb, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

            LinearLayout col = new LinearLayout(this);
            col.setOrientation(LinearLayout.VERTICAL);
            col.setPadding(dp(8), 0, 0, 0);
            TextView tv1 = UiKit.tv(this, t.title, 14f, UiKit.TEXT, Fonts.uiBold());
            tv1.setSingleLine(true);
            tv1.setEllipsize(TextUtils.TruncateAt.END);
            col.addView(tv1);
            String sub = (t.artists == null ? "" : t.artists) + szTxt;
            TextView tv2 = UiKit.tv(this, sub, 11.5f, UiKit.SUB, Fonts.uiRegular());
            tv2.setSingleLine(true);
            tv2.setEllipsize(TextUtils.TruncateAt.END);
            col.addView(tv2);
            row.addView(col, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

            row.setOnClickListener(v -> {
                checked[idx] = !checked[idx];
                cb.setChecked(checked[idx]);
                updateCount.run();
            });
            listLayout.addView(row);
        }
        sv.addView(listLayout);
        int maxH = Math.round(getResources().getDisplayMetrics().heightPixels * 0.48f);
        wrap.addView(sv, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, maxH));

        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(0, dp(12), 0, 0);

        final TextView cancelBtn = UiKit.tv(this, "Отмена", 13f, UiKit.SUB, Fonts.uiBold());
        cancelBtn.setPadding(dp(10), dp(8), dp(12), dp(8));
        cancelBtn.setSingleLine(true);

        bar.addView(allBtn);
        bar.addView(new View(this), new LinearLayout.LayoutParams(0, 1, 1f));
        bar.addView(cancelBtn);
        LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        dlp.setMargins(dp(4), 0, 0, 0);
        bar.addView(delBtn, dlp);
        wrap.addView(bar);

        final android.app.AlertDialog dlg = new android.app.AlertDialog.Builder(this).setView(wrap).create();
        allBtn.setOnClickListener(v -> {
            boolean anyUnchecked = false;
            for (boolean b : checked) if (!b) { anyUnchecked = true; break; }
            for (int i = 0; i < checked.length; i++) {
                checked[i] = anyUnchecked;
                if (boxes[i] != null) boxes[i].setChecked(anyUnchecked);
            }
            updateCount.run();
        });
        cancelBtn.setOnClickListener(v -> dlg.dismiss());
        delBtn.setOnClickListener(v -> {
            int deleted = 0;
            long freed = 0;
            for (int i = 0; i < items.size(); i++) {
                if (!checked[i]) continue;
                Track t = items.get(i);
                long sz = LocalLibrary.fileSize(this, t.id);
                if (userPlaylistId != null && !userPlaylistId.isEmpty()) {
                    UserPlaylists.removeTrack(this, userPlaylistId, t.id);
                    src.remove(t);
                } else if (CollectionPage.KIND_LIKED.equals(contextKind)) {
                    Store.removeLiked(this, t.id);
                    src.remove(t);
                } else if (CollectionPage.KIND_RECENT.equals(contextKind)) {
                    Store.removeRecent(this, t.id);
                    src.remove(t);
                }
                if (sz > 0 && LocalLibrary.delete(this, t.id)) {
                    freed += sz;
                    DeviceSync.get(this).markDeleted(t.id);
                    if (CollectionPage.KIND_LOCAL.equals(contextKind)) {
                        SpotifySync.removeSavedTrack(this, t.id);
                        src.remove(t);
                    }
                }
                deleted++;
            }
            if (deleted == 0) {
                toast("Ничего не выбрано");
                return;
            }
            dlg.dismiss();
            if (userPlaylistId != null && social != null) social.publishProfile();
            refreshHome();
            if (library != null) library.refresh();
            if (onChanged != null) onChanged.run();
            String mb = freed > 0 ? String.format(java.util.Locale.US, " · освобождено %.1f МБ", freed / 1048576.0) : "";
            toast("Удалено: " + deleted + " " + UiKit.tracksWord(deleted) + mb);
        });
        dlg.show();
        if (dlg.getWindow() != null) {
            dlg.getWindow().setBackgroundDrawable(UiKit.gd(this, UiKit.ELEV, 18f));
        }
    }

    /** Диалог добавления трека в любой свой плейлист. */
    void openAddToPlaylistDialog(final Track t) {
        if (t == null) { toast("Сначала включи трек"); return; }
        final List<UserPlaylists.Playlist> pls = UserPlaylists.getAll(this);
        String[] items = new String[pls.size() + 1];
        items[0] = "+ Создать новый плейлист";
        for (int i = 0; i < pls.size(); i++) {
            UserPlaylists.Playlist p = pls.get(i);
            items[i + 1] = p.name + " (" + p.tracks.size() + ")";
        }
        new android.app.AlertDialog.Builder(this)
                .setTitle("Добавить «" + t.title + "»")
                .setItems(items, (d, which) -> {
                    if (which == 0) {
                        openCreatePlaylistDialog(t);
                    } else {
                        UserPlaylists.Playlist p = pls.get(which - 1);
                        boolean added = UserPlaylists.addTrack(this, p.id, t);
                        if (social != null) social.publishProfile();
                        refreshHome();
                        if (library != null) library.refresh();
                        toast(added ? ("Добавлено в «" + p.name + "»") : ("Уже есть в «" + p.name + "»"));
                    }
                })
                .show();
    }

    /** Импорт плейлиста из других приложений (список «Артист - Название», M3U8 или JSON). */
    void openImportPlaylistDialog() {
        final android.widget.EditText nameEt = new android.widget.EditText(this);
        nameEt.setSingleLine(true);
        nameEt.setHint("Название (необязательно)");
        final android.widget.EditText textEt = new android.widget.EditText(this);
        textEt.setMinLines(4);
        textEt.setMaxLines(8);
        textEt.setHint("Вставь список треков:\nНервы - Батареи\nNoize MC - Грабли\n(поддерживаются текст, M3U8 и JSON)");
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(22), dp(10), dp(22), 0);
        box.addView(nameEt);
        box.addView(textEt);
        new android.app.AlertDialog.Builder(this)
                .setTitle("Импорт плейлиста")
                .setView(box)
                .setPositiveButton("Импортировать", (d, w) -> {
                    final String nm = nameEt.getText().toString().trim();
                    final String raw = textEt.getText().toString().trim();
                    if (raw.isEmpty()) { toast("Вставь список треков"); return; }
                    final List<Track> pool = mergedLibrary();
                    new Thread(() -> {
                        final UserPlaylists.Playlist pl = UserPlaylists.importFromText(this, nm.isEmpty() ? null : nm, raw, pool);
                        runOnUiThread(() -> {
                            if (pl == null || pl.tracks.isEmpty()) {
                                toast("Не удалось распознать треки");
                                return;
                            }
                            if (social != null) social.publishProfile();
                            refreshHome();
                            if (library != null) library.refresh();
                            toast("Импортировано: " + pl.name + " (" + pl.tracks.size() + " " + UiKit.tracksWord(pl.tracks.size()) + ")");
                            openUserPlaylist(pl);
                        });
                    }, "sp-import-pl").start();
                })
                .setNegativeButton("Отмена", null)
                .show();
    }

    /** Экспорт плейлиста в другие приложения (Текст, M3U8 для AIMP/VLC или JSON). */
    void openExportPlaylistDialog(final String title, final List<Track> tracks) {
        if (tracks == null || tracks.isEmpty()) { toast("Плейлист пуст"); return; }
        String[] opts = {
                "Текст «Артист — Название» (для Spotify / Яндекс / Telegram)",
                "Формат M3U8 (для AIMP / Poweramp / VLC)",
                "JSON SpicyPlayer (полная копия)"
        };
        new android.app.AlertDialog.Builder(this)
                .setTitle("Экспорт: " + title)
                .setItems(opts, (d, which) -> {
                    String data = which == 0 ? UserPlaylists.exportAsText(title, tracks)
                            : (which == 1 ? UserPlaylists.exportAsM3u(title, tracks)
                            : UserPlaylists.exportAsJson(title, tracks));
                    Intent send = new Intent(Intent.ACTION_SEND);
                    send.setType("text/plain");
                    send.putExtra(Intent.EXTRA_SUBJECT, title);
                    send.putExtra(Intent.EXTRA_TEXT, data);
                    try {
                        startActivity(Intent.createChooser(send, "Экспортировать плейлист"));
                    } catch (Throwable e) {
                        android.content.ClipboardManager cm = (android.content.ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
                        if (cm != null) cm.setPrimaryClip(android.content.ClipData.newPlainText(title, data));
                        toast("Скопировано в буфер обмена");
                    }
                })
                .show();
    }

    /** Диалог подтверждения: спрашивает пользователя перед скачиванием треков для оффлайна. */
    private boolean downloadPromptShowing = false;

    void checkDownloadPromptOnStart() {
        if (isFinishing() || isDestroyed() || downloadPromptShowing) return;
        DeviceSync ds = DeviceSync.get(this);
        if (!ds.isAskBeforeDownload()) return;
        List<Track> pending = ds.pendingPreferredTracks();
        if (pending.isEmpty()) return;
        String sig = ds.getDownloadScope() + ":" + pending.size() + ":" + pending.get(0).id;
        if (!ds.shouldPromptSig(sig)) return;
        ds.markPromptedSig(sig);
        promptDownloadTracks("Из твоих плейлистов, рекомендаций и их артистов", pending, true);
    }

    void promptDownloadTracks(String sourceLabel, List<Track> tracks, boolean forceShow) {
        if (isFinishing() || isDestroyed() || tracks == null || tracks.isEmpty()) return;
        DeviceSync ds = DeviceSync.get(this);
        if (!forceShow && !ds.isAskBeforeDownload()) return;
        List<Track> missing = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (Track t : tracks) {
            if (t == null || t.id == null || t.id.isEmpty() || seen.contains(t.id)) continue;
            seen.add(t.id);
            if (!LocalLibrary.has(this, t.id)) missing.add(t);
        }
        if (missing.isEmpty() || downloadPromptShowing) return;
        int approxMb = Math.max(1, Math.round(missing.size() * 3.2f));
        downloadPromptShowing = true;
        new android.app.AlertDialog.Builder(this)
                .setTitle("Скачать треки для оффлайна?")
                .setMessage(sourceLabel + "\n\nНовых треков: " + missing.size() + " " + UiKit.tracksWord(missing.size())
                        + " (~" + approxMb + " МБ).\nБез скачки они всё равно играют онлайн (стриминг).")
                .setPositiveButton("Скачать", (d, w) -> {
                    DeviceSync.DownloadResult r = ds.downloadTracksDetailed(missing, true);
                    if (r.queued > 0) {
                        String msg = "В очереди загрузки: " + r.queued + " " + UiKit.tracksWord(r.queued);
                        if (r.overLimit) msg += " (сверх лимита " + r.maxMb + " МБ)";
                        toast(msg);
                    } else if (r.alreadyQueued > 0) {
                        toast("Уже в очереди загрузки: " + r.alreadyQueued);
                    } else {
                        toast("Все треки уже на устройстве");
                    }
                })
                .setNegativeButton("Не сейчас", null)
                .setNeutralButton("Не спрашивать", (d, w) -> {
                    ds.setAskBeforeDownload(false);
                    toast("Запросы отключены (можно включить в Настройках)");
                })
                .setOnDismissListener(d -> downloadPromptShowing = false)
                .show();
    }

    void openAutoDownloadDialog(Runnable afterChange) {
        DeviceSync ds = DeviceSync.get(this);
        String[] items = {
                "Вкл: рекомендации + плейлисты + их артисты",
                "Вкл: только плейлисты + лайки + их артисты",
                "Выкл: только стриминг (спрашивать перед скачкой)"
        };
        int cur = !ds.isAutoDownloadEnabled() ? 2
                : (ds.getDownloadScope() == DeviceSync.SCOPE_PLAYLISTS_ONLY ? 1 : 0);
        new android.app.AlertDialog.Builder(this)
                .setTitle("Автоскачка для оффлайна")
                .setSingleChoiceItems(items, cur, (d, which) -> {
                    if (which == 0) {
                        ds.setDownloadScope(DeviceSync.SCOPE_RECS_PLAYLISTS);
                        ds.setAutoDownloadEnabled(true);
                        ds.setAskBeforeDownload(true);
                        toast("Автоскачка: рекомендации + плейлисты + их артисты");
                    } else if (which == 1) {
                        ds.setDownloadScope(DeviceSync.SCOPE_PLAYLISTS_ONLY);
                        ds.setAutoDownloadEnabled(true);
                        ds.setAskBeforeDownload(true);
                        toast("Автоскачка: только плейлисты + лайки + их артисты");
                    } else {
                        ds.setAutoDownloadEnabled(false);
                        toast("Автоскачка выключена — треки стримятся");
                    }
                    d.dismiss();
                    if (afterChange != null) afterChange.run();
                })
                .setNegativeButton("Отмена", null)
                .show();
    }

    /** Показать выезжающую снизу шторку очереди. */
    void openQueueDialog() {
        if (player != null) player.showQueue();
    }

    /** Кнопка «Скачать / В Music» в плеере: качает оффлайн или экспортирует в Music/SpicyPlayer для AIMP. */
    void downloadOrExportCurrentTrack() {
        Track t = currentTrack();
        if (t == null) return;
        if (!LocalLibrary.has(this, t.id)) {
            if (!isOnline()) { toast("Нет интернета для загрузки"); return; }
            DeviceSync.DownloadResult r = DeviceSync.get(this).downloadTrackDetailed(t);
            if (r.queued > 0) {
                toast(r.overLimit
                        ? ("В очереди (сверх лимита " + r.maxMb + " МБ): " + t.title)
                        : ("В очереди загрузки: " + t.title));
            } else if (r.alreadyQueued > 0) {
                toast("Уже в очереди: " + t.title);
            } else {
                toast("Уже на устройстве: " + t.title);
            }
            return;
        }
        new Thread(() -> {
            final boolean ok = LocalLibrary.exportToPublicMusic(this, t);
            runOnUiThread(() -> toast(ok
                    ? "Сохранено в Music/SpicyPlayer (видно в AIMP)"
                    : "Не удалось сохранить в Music"));
        }, "sp-export-music").start();
    }

    void openLocalPage() {
        List<Track> loc = localTracks();
        String art = loc.isEmpty() ? "" : loc.get(0).art;
        openPage(new CollectionPage(this, CollectionPage.KIND_LOCAL, "На устройстве", "", art, loc, null, null));
    }

    void openAlbumPage(String album, String artist, String art, List<Track> known) {
        openAlbumPage(album, artist, art, known, "");
    }

    void openAlbumPage(String album, String artist, String art, List<Track> known, String albumUri) {
        String q = (album + " " + (artist == null ? "" : artist)).trim();
        openPage(new CollectionPage(this, CollectionPage.KIND_ALBUM, album, artist == null ? "" : artist, art, known, q, album,
                "", albumUri == null ? "" : albumUri));
    }

    void openArtistPage(String name, String art, List<Track> known) {
        openArtistPage(name, art, known, artistUriFromCache(name));
    }

    /** Страница исполнителя: полный профиль из Spotify (топ-треки, альбомы, синглы) по uri артиста. */
    void openArtistPage(String name, String art, List<Track> known, String artistUri) {
        openPage(new CollectionPage(this, CollectionPage.KIND_ARTIST, name, "", art, known, name, name,
                artistUri == null ? "" : artistUri, ""));
    }

    /** Открыть профиль исполнителя из трека (Now Playing, строка трека). */
    void openArtistForTrack(Track t) {
        if (t == null) return;
        String name = t.artistMain();
        if (name == null || name.isEmpty()) return;
        String uri = t.artistUri == null ? "" : t.artistUri;
        if (!uri.startsWith("spotify:artist:")) {
            String cachedUri = artistUriFromCache(name);
            if (!cachedUri.isEmpty()) uri = cachedUri;
        }
        List<Track> known = new ArrayList<>();
        for (Track x : mergedLibrary()) {
            if (x != null && name.equalsIgnoreCase(x.artistMain())) known.add(x);
        }
        openArtistPage(name, t.art, known, uri);
    }

    /** Открыть профиль исполнителя из полноэкранного плеера. */
    void openArtistFromPlayer() {
        Track t = currentTrack();
        if (t == null) return;
        hidePlayer();
        openArtistForTrack(t);
    }

    private String artistUriFromCache(String name) {
        if (name == null || name.isEmpty()) return "";
        try {
            SpotifySync.Snapshot s = SpotifySync.readCache(this);
            if (s != null && s.artists != null) {
                for (SpotifySync.Entity e : s.artists) {
                    if (e != null && e.uri != null && e.uri.startsWith("spotify:artist:") && name.equalsIgnoreCase(e.name)) {
                        return e.uri;
                    }
                }
            }
        } catch (Throwable ignored) {}
        return "";
    }

    /** Открыть плейлист из синхронизированной медиатеки Spotify (полки на главной, вкладка Spotify). */
    void openSpotifyPlaylist(final SpotifySync.Entity e) {
        if (e == null) return;
        final String token = authToken;
        if (token == null || token.isEmpty()) {
            if (!isOnline()) { toast("Нет интернета — плейлист Spotify недоступен оффлайн"); return; }
            if (loginMode) { pendingSpotifyPlaylist = e; return; }
            new android.app.AlertDialog.Builder(this)
                    .setTitle("Войти в Spotify?")
                    .setMessage("Плейлист «" + e.name + "» откроется после входа.\n\n"
                            + "Вход необязателен: без него работают поиск, рекомендации и треки на устройстве.")
                    .setPositiveButton("Войти", (d, w) -> { pendingSpotifyPlaylist = e; showLogin(); })
                    .setNegativeButton("Не сейчас", null)
                    .show();
            return;
        }
        new Thread(() -> {
            SpotifySync.PlaylistResult pl = null;
            String err = null;
            boolean expired = false;
            try {
                pl = SpotifySync.playlistTracksFull(e.uri, token, 500);
                // треки открытого плейлиста отдаём на докачку полных версий
                SpotifySync.addSavedTracks(getApplicationContext(), pl.tracks);
            } catch (SpotifyApi.AuthException ae) {
                expired = true;
                err = "Токен Spotify истёк";
            } catch (Throwable t) {
                Log.w(TAG, "playlist: " + t);
                err = "Не удалось загрузить плейлист";
            }
            final SpotifySync.PlaylistResult res = pl;
            final String e2 = err;
            final boolean exp = expired;
            runOnUiThread(() -> {
                if (exp) {
                    // токен истёк — обновляем его в фоне и повторяем открытие плейлиста, когда придёт новый
                    pendingSpotifyPlaylist = e;
                    onTokenExpired();
                    ui.postDelayed(() -> {
                        if (pendingSpotifyPlaylist == e) {
                            pendingSpotifyPlaylist = null;
                            toast(e2 != null ? (e2 + " — войди заново в Настройках") : "Не удалось загрузить плейлист");
                        }
                    }, 15_000L);
                    return;
                }
                if (res == null || res.tracks.isEmpty()) {
                    toast(e2 == null ? "В плейлисте нет доступных треков" : e2);
                    return;
                }
                if (res.total > 0 || !res.tracks.isEmpty()) {
                    SpotifySync.updatePlaylistCount(getApplicationContext(), e.uri, res.total > 0 ? res.total : res.tracks.size());
                }
                String sub = e.owner.isEmpty() ? "Плейлист Spotify" : e.owner;
                int shown = res.tracks.size();
                if (res.skipped > 0) toast("Недоступно в этом регионе/аккаунте: " + res.skipped);
                CollectionPage cp = new CollectionPage(this, CollectionPage.KIND_PLAYLIST, e.name, sub, e.art, res.tracks, null, null);
                if (res.total > shown) {
                    cp.totalCountOverride = res.total;
                    cp.refresh();
                }
                openPage(cp);
            });
        }, "sp-playlist").start();
    }

    void fetchTracks(final String query, final String mustContain, final java.util.function.Consumer<List<Track>> cb) {
        final String token = authToken;
        if (token == null || token.isEmpty()) {
            new Thread(() -> {
                List<Track> out = new ArrayList<>();
                try {
                    out.addAll(Recs.searchDeezer(query, 20));
                } catch (Throwable e) {
                    Log.w(TAG, "fetchTracks deezer: " + e);
                }
                final List<Track> res = out;
                runOnUiThread(() -> cb.accept(res));
            }, "sp-tracks-dz").start();
            return;
        }
        new Thread(() -> {
            List<Track> out = new ArrayList<>();
            try {
                SpotifyApi.Results r = SpotifyApi.search(query, token);
                String needle = mustContain == null ? "" : mustContain.toLowerCase();
                if (!needle.isEmpty()) {
                    for (Track t : r.tracks) {
                        String hay = ((t.title == null ? "" : t.title) + " " + (t.artists == null ? "" : t.artists)
                                + " " + (t.album == null ? "" : t.album)).toLowerCase();
                        if (hay.contains(needle)) out.add(t);
                    }
                }
                if (out.isEmpty()) out.addAll(r.tracks);
            } catch (SpotifyApi.AuthException ae) {
                runOnUiThread(this::onTokenExpired);
            } catch (Throwable e) {
                Log.w(TAG, "fetchTracks: " + e);
            }
            final List<Track> res = out;
            runOnUiThread(() -> cb.accept(res));
        }, "sp-tracks").start();
    }

    void openFriendProfile(Social.Friend f) {
        if (f == null || f.id == null || f.id.isEmpty()) return;
        hideKeyboard();
        openFriendPage = new FriendProfilePage(this, f.id);
        friendHost.removeAllViews();
        friendHost.addView(openFriendPage.root, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        friendHost.setVisibility(View.VISIBLE);
        friendHost.setAlpha(0f);
        friendHost.setTranslationX(dp(26));
        friendHost.animate().alpha(1f).translationX(0f).setDuration(200).start();
    }

    void refreshFriendProfile() {
        if (openFriendPage != null) openFriendPage.refresh(false);
    }

    void closeFriendProfile() {
        openFriendPage = null;
        if (friendHost != null) {
            friendHost.setVisibility(View.GONE);
            friendHost.removeAllViews();
        }
    }

    void openPage(CollectionPage p) {
        if (p == null) return;
        if (openPage != null && openPage != p) {
            pageStack.push(openPage);
            while (pageStack.size() > 8) pageStack.removeLast();
        }
        showPage(p, false);
    }

    private void showPage(CollectionPage p, boolean back) {
        hideKeyboard();
        openPage = p;
        pageHost.removeAllViews();
        pageHost.addView(p.root, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        pageHost.setVisibility(View.VISIBLE);
        if (back) {
            pageHost.setAlpha(1f);
            pageHost.setTranslationX(0f);
            p.refresh();
        } else {
            pageHost.setAlpha(0f);
            pageHost.setTranslationX(dp(26));
            pageHost.animate().alpha(1f).translationX(0f).setDuration(200).start();
        }
    }

    boolean isPageOpen(CollectionPage p) {
        return p != null && openPage == p && pageHost.getVisibility() == View.VISIBLE;
    }

    void closePage() {
        if (!pageStack.isEmpty()) {
            showPage(pageStack.pop(), true);
            return;
        }
        if (openPage == null && pageHost.getVisibility() != View.VISIBLE) return;
        closePageSilent();
        if (tab == 0) refreshHome();
        if (tab == 2) library.refresh();
    }

    private void closePageSilent() {
        openPage = null;
        pageStack.clear();
        pageBinders.clear();
        pageHost.setVisibility(View.GONE);
        pageHost.removeAllViews();
    }
}
