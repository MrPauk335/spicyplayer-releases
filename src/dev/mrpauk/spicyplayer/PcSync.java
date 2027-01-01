package dev.mrpauk.spicyplayer;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;

import org.json.JSONObject;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.AtomicLong;

/**
 * «Продолжить на ПК»: зеркалит запуск трека из SpicyPlayer в официальный Spotify на компьютере.
 *
 * Основной канал — {@link SpicyConnect} (Spotify Connect так же, как это делает веб-плеер): команды
 * play/pause/seek уходят прямо в официальный Spotify на ПК, без плагинов и без Premium.
 *
 * Запасной канал — тот же публичный MQTT-брокер, что и у друзей ({@link Social}): приложение публикует JSON
 * в топик {@code spicyplayer/v1/pc/<id>/cmd}, а расширение Spicetify {@code pc/spicy-pc-sync.js}
 * на ПК его слушает и вызывает {@code Spicetify.Player.playUri()} + {@code seek()}.
 * Обратно расширение шлёт статус в {@code .../status} — {@link Social#pcStatus()}.
 *
 * В сообщении: ключ подключения (общий с расширением), действие (play/pause), spotify-uri (если
 * трек из каталога Spotify; для треков ленты dz/it — пусто, расширение ищет по названию),
 * название, исполнитель, позиция в мс и метка времени (старые команды расширение игнорирует).
 */
final class PcSync {

    private static final String TAG = "SpicyPlayer";
    private static final String PREFS = "sp_pc_sync";
    private static final String KEY_ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789";

    private static volatile long lastSeekAt = 0;
    /** Номер последней команды: старый play-ретрай бросает ожидание, если пользователь уже нажал паузу/другой трек. */
    private static final AtomicLong SEQ = new AtomicLong();
    /** Сколько ждём холодный старт SpicyConnect (WS + регистрация + cluster), прежде чем отдать команду в MQTT. */
    private static final long CONNECT_PLAY_WAIT_MS = 9_000L;
    private static final long CONNECT_CTRL_WAIT_MS = 1_500L;
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final Map<String, String> URI_CACHE = Collections.synchronizedMap(
            new LinkedHashMap<String, String>(32, 0.75f, true) {
                @Override protected boolean removeEldestEntry(Map.Entry<String, String> e) { return size() > 200; }
            });
    private static final ExecutorService IO = Executors.newSingleThreadExecutor(r -> {
        Thread th = new Thread(r, "sp-pcsync");
        th.setDaemon(true);
        return th;
    });

    private PcSync() {}

    interface Callback {
        void onResult(boolean ok, String info);
    }

    private static final class SendResult {
        final boolean ok;
        final String info;
        SendResult(boolean ok, String info) { this.ok = ok; this.info = info; }
    }

    static boolean enabled(Context c) {
        return prefs(c).getBoolean("enabled", true);
    }

    static void setEnabled(Context c, boolean on) {
        prefs(c).edit().putBoolean("enabled", on).apply();
    }

    /** Не отдавать AudioFocus, если зеркалим в официальный Spotify на том же телефоне. */
    static boolean ignoreFocus(Context c) {
        return prefs(c).getBoolean("ignore_focus", false);
    }

    static void setIgnoreFocus(Context c, boolean on) {
        prefs(c).edit().putBoolean("ignore_focus", on).apply();
    }

    /** Ключ подключения: генерируется один раз, его же вписывают в расширение Spicetify. */
    static String key(Context c) {
        SharedPreferences sp = prefs(c);
        String k = sp.getString("key", "");
        if (k == null || k.length() < 4) {
            k = randomKey(6);
            sp.edit().putString("key", k).apply();
        }
        return k;
    }

    private static SharedPreferences prefs(Context c) {
        return c.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    private static String randomKey(int n) {
        StringBuilder b = new StringBuilder(n);
        ThreadLocalRandom r = ThreadLocalRandom.current();
        for (int i = 0; i < n; i++) b.append(KEY_ALPHABET.charAt(r.nextInt(KEY_ALPHABET.length())));
        return b.toString();
    }

    /** Топик команд для этого устройства (для экрана «Синхронизация с ПК»). */
    static String topic(Context c) {
        return "spicyplayer/v1/pc/" + Social.get(c).myId() + "/cmd";
    }

    /** Новый трек в {@code PlayerService.play()} (включая next/prev/повторный выбор того же трека). */
    static void onTrackStart(Context c, Track t, long posMs) {
        if (t == null || !enabled(c)) return;
        send(c, t, posMs, "play", null);
    }

    /** Возобновление после паузы. */
    static void onResume(Context c, Track t, long posMs) {
        if (t == null || !enabled(c)) return;
        send(c, t, posMs, "resume", null);
    }

    /** Пауза в Spicy — пауза на ПК/в Spotify. */
    static void onPause(Context c, Track t) {
        onPause(c, t, 0);
    }

    static void onPause(Context c, Track t, long posMs) {
        if (t == null || !enabled(c)) return;
        send(c, t, posMs, "pause", null);
    }

    /** Перемотка во время воспроизведения (не чаще раза в секунду). */
    static void onSeek(Context c, Track t, long posMs) {
        if (t == null || !enabled(c)) return;
        long now = System.currentTimeMillis();
        if (now - lastSeekAt < 1000) return;
        lastSeekAt = now;
        send(c, t, posMs, "seek", null);
    }

    /** Остановка сервиса плеера — снимаем статус активного автономного устройства. */
    static void onStop(Context c) {
        final Context app = c.getApplicationContext();
        SEQ.incrementAndGet();
        IO.execute(() -> {
            try { SpicyConnect.get(app).deactivateLocal(); } catch (Throwable ignored) {}
        });
    }

    /** Кнопка «На ПК» в плеере: отправить текущий трек и позицию, даже если автосинк выключен. */
    static boolean sendNow(Context c, Track t, long posMs) {
        return sendNow(c, t, posMs, null);
    }

    static boolean sendNow(Context c, Track t, long posMs, Callback cb) {
        if (t == null) {
            postResult(cb, false, "нет трека");
            return false;
        }
        return send(c, t, posMs, "play", cb);
    }

    private static void postResult(Callback cb, boolean ok, String info) {
        if (cb == null) return;
        MAIN.post(() -> cb.onResult(ok, info));
    }

    private static boolean send(Context c, Track t, long posMs, String action, Callback cb) {
        final Context app = c.getApplicationContext();
        final Track ft = t;
        final long fPos = Math.max(0, posMs);
        final String fAct = action;
        final long seq = SEQ.incrementAndGet();
        IO.execute(() -> {
            boolean ok = false;
            String info = "";
            try {
                SendResult r = sendBlocking(app, ft, fPos, fAct, seq);
                ok = r.ok;
                info = r.info;
            } catch (Throwable e) {
                info = e.toString();
                Log.w(TAG, "pc sync: " + e);
            }
            postResult(cb, ok, info);
        });
        return true;
    }

    /** Если MainActivity ещё не запустила Connect (например, плеер поднят из уведомления), стартуем с кэшем токена. */
    private static void ensureConnectStarted(Context c, SpicyConnect sc) {
        if (sc.ready()) return;
        try {
            SharedPreferences sp = c.getSharedPreferences("sp_spotify_auth", Context.MODE_PRIVATE);
            String tok = sp.getString("token", "");
            long at = sp.getLong("at", 0);
            long age = at <= 0 ? Long.MAX_VALUE : Math.max(0L, System.currentTimeMillis() - at);
            if (tok != null && !tok.isEmpty() && age < 45 * 60_000L) {
                sc.start(tok);
            } else {
                // Токен отсутствует или близок к истечению — просим скрытый WebView тихо обновить его на телефоне
                sc.requestTokenRefresh();
                if (tok != null && !tok.isEmpty() && age < 58 * 60_000L) {
                    sc.start(tok);
                }
            }
        } catch (Throwable ignored) {}
    }

    private static SendResult sendBlocking(Context c, Track t, long posMs, String action, long seq) {
        if (SEQ.get() != seq) return new SendResult(false, "отменено новым действием");
        // 1) Spotify Connect: работает с ПК/внешним устройством ИЛИ автономно прямо с телефона (без ПК!)
        SpicyConnect sc = SpicyConnect.get(c);
        if (!sc.ready()) ensureConnectStarted(c, sc);
        String uri = resolveSpotifyUri(c, t);
        if (SEQ.get() != seq) return new SendResult(false, "отменено новым действием");

        String prefTarget = sc.target();
        boolean selfOnly = SpicyConnect.TARGET_SELF.equals(prefTarget);

        // Ждём готовности Connect (при холодном старте WS+регистрация занимают пару секунд).
        // Как только sc.ready() и selfPlayerSupported, в авто-режиме не ждём 9 с ПК — даём 500 мс на cluster и пушим с телефона.
        long waitMs = "play".equals(action) ? CONNECT_PLAY_WAIT_MS : CONNECT_CTRL_WAIT_MS;
        long start = SystemClock.elapsedRealtime();
        long readyAt = 0L;
        long nextRefresh = start + 1200;
        String to = "";
        while (true) {
            if (SEQ.get() != seq) return new SendResult(false, "отменено новым действием");
            to = selfOnly ? "" : sc.effectiveTarget();
            if (sc.ready()) {
                if (selfOnly) break;
                if (!to.isEmpty()) break;
                if (readyAt == 0L) readyAt = SystemClock.elapsedRealtime();
                // Если автономный режим телефона доступен, не задерживаем синхронизацию ради отсутствующего ПК
                if (sc.isSelfPlayerSupported() && (SystemClock.elapsedRealtime() - readyAt >= 500L)) break;
            }
            long now = SystemClock.elapsedRealtime();
            if (now - start >= waitMs) break;
            if (sc.ready() && !selfOnly && to.isEmpty() && now >= nextRefresh) {
                nextRefresh = now + 2500;
                sc.refreshCluster();
            }
            try { Thread.sleep(200); } catch (InterruptedException e) { break; }
        }
        // Токен мог появиться уже во время ожидания (холодный старт): пробуем резолв ещё раз.
        if (uri.isEmpty() && sc.ready()) uri = resolveSpotifyUri(c, t);

        PlayerService ps = PlayerService.instance;
        long durMs = t.durationMs;
        if (durMs <= 0 && ps != null && ps.track != null && t.id != null && t.id.equals(ps.track.id)) {
            durMs = ps.duration();
        }
        boolean shuf = ps != null && ps.shuffle;
        int rep = ps != null ? ps.repeat : 0;

        String connectFail = "";
        // 1a) Внешнее устройство (ПК / колонка / официальный Spotify), если не включён режим «только этот телефон»
        if (sc.ready() && !selfOnly && !to.isEmpty() && !uri.isEmpty()) {
            if (sc.isSelfActive()) sc.deactivateLocal();
            boolean ok;
            if ("seek".equals(action)) ok = sc.seek(to, posMs);
            else if ("pause".equals(action)) ok = sc.pause(to);
            else if ("resume".equals(action)) {
                SpicyConnect.PlayerState st = sc.state();
                // Та же песня стоит на паузе на целевом устройстве — продолжаем с места паузы.
                if (st != null && uri.equals(st.trackUri) && st.paused) ok = sc.resume(to);
                else ok = sc.play(to, uri, "", posMs);
            } else ok = sc.play(to, uri, "", posMs);
            Log.i(TAG, "pc sync (connect remote): " + action + " " + t.title + " pos=" + posMs
                    + " uri=" + uri + " -> " + to + " ok=" + ok
                    + " (" + (SystemClock.elapsedRealtime() - start) + " ms)");
            if (ok) return new SendResult(true, "Spotify Connect");
            connectFail = "Spotify Connect отклонил команду";
            // В авто-режиме при отказе внешнего устройства пробуем автономную публикацию с телефона
            if ((prefTarget == null || prefTarget.isEmpty()) && sc.isSelfPlayerSupported()) {
                boolean paused = "pause".equals(action);
                if (sc.publishLocalState(t, uri, posMs, durMs, paused, shuf, rep)) {
                    return new SendResult(true, "Этот телефон (Spotify Connect)");
                }
            }
        } else if (sc.ready() && sc.isSelfPlayerSupported() && !uri.isEmpty()) {
            // 1b) Автономный режим на самом телефоне без ПК (виртуальное устройство Spotify Connect)
            boolean paused = "pause".equals(action);
            boolean ok = sc.publishLocalState(t, uri, posMs, durMs, paused, shuf, rep);
            Log.i(TAG, "pc sync (connect phone-self): " + action + " " + t.title + " pos=" + posMs
                    + " uri=" + uri + " ok=" + ok
                    + " (" + (SystemClock.elapsedRealtime() - start) + " ms)");
            if (ok) return new SendResult(true, "Этот телефон (Spotify Connect)");
            connectFail = "телефон не смог отправить статус в Spotify (" + sc.selfError() + ")";
        } else {
            Log.i(TAG, "pc sync: connect skip (" + action + " " + t.title + "): ready=" + sc.ready()
                    + " selfSupported=" + sc.isSelfPlayerSupported()
                    + " target='" + to + "' uri='" + uri + "' devices=" + sc.devices().size()
                    + " err='" + sc.lastError() + "'");
            if (!sc.ready()) connectFail = "войди в Spotify в Настройках для синхронизации";
            else if (uri.isEmpty()) connectFail = "не удалось найти этот трек в Spotify";
            else if (!sc.isSelfPlayerSupported() && to.isEmpty()) {
                connectFail = "автономный режим недоступен (" + sc.selfError() + "), открой Spotify";
            } else {
                connectFail = "устройство Spotify не найдено";
            }
        }

        if (SEQ.get() != seq) return new SendResult(false, "отменено новым действием");
        if (selfOnly) return new SendResult(false, connectFail);
        // 2) запасной канал — MQTT + расширение Spicetify (только если не выбран режим «только телефон»)
        Social s = Social.get(c);
        if (!s.mqttConnected()) {
            Log.i(TAG, "pc sync: offline/no target, skip " + t.title);
            return new SendResult(false, connectFail);
        }
        try {
            JSONObject o = new JSONObject();
            o.put("key", key(c));
            o.put("action", action);
            o.put("uri", uri);
            o.put("title", t.title == null ? "" : t.title);
            o.put("artist", t.artists == null ? "" : t.artists);
            o.put("pos", Math.max(0, posMs));
            o.put("ts", System.currentTimeMillis());
            o.put("from", s.myId());
            boolean ok = s.pcPublish(o.toString());
            Log.i(TAG, "pc sync: " + action + " " + t.title + " pos=" + posMs + " ok=" + ok);
            return new SendResult(ok, ok ? "Spicetify (MQTT)" : "не удалось опубликовать команду");
        } catch (Throwable e) {
            Log.w(TAG, "pc sync: " + e);
            return new SendResult(false, e.toString());
        }
    }

    /** Возвращает spotify:track:<id>; для треков Deezer/iTunes ищет совпадение в каталоге Spotify (с кэшем). */
    private static String resolveSpotifyUri(Context c, Track t) {
        String direct = spotifyUri(t);
        if (!direct.isEmpty()) return direct;
        if (t == null || t.id == null || t.title == null || t.title.trim().isEmpty()) return "";
        String cached = URI_CACHE.get(t.id);
        if (cached != null) return cached;
        try {
            String tok = c.getSharedPreferences("sp_spotify_auth", Context.MODE_PRIVATE).getString("token", "");
            if (tok == null || tok.isEmpty()) return "";
            tok = tok.trim();
            if (!tok.regionMatches(true, 0, "Bearer ", 0, 7)) tok = "Bearer " + tok;
            String q = ((t.artistMain() == null ? "" : t.artistMain()) + " " + t.title).trim();
            SpotifyApi.Results r = SpotifyApi.search(q, tok);
            if (r != null && r.tracks != null && !r.tracks.isEmpty()) {
                Track best = null;
                double bestScore = -1;
                for (Track cand : r.tracks) {
                    if (cand == null || cand.id == null || cand.id.length() != 22) continue;
                    String ct = YouTubeAudio.normFull(cand.title);
                    String tt = YouTubeAudio.normFull(t.title);
                    if (ct.isEmpty() || tt.isEmpty()) continue;
                    double tr = ct.contains(tt) || tt.contains(ct) ? 1.0 : 0.0;
                    if (tr == 0.0) {
                        java.util.Set<String> tw = YouTubeAudio.words(tt);
                        if (!tw.isEmpty()) tr = (double) YouTubeAudio.common(tw, YouTubeAudio.words(ct)) / tw.size();
                    }
                    if (tr < 0.5) continue;
                    double am = YouTubeAudio.artistMatchScore(ct, YouTubeAudio.norm(cand.artists), t.artists);
                    if (t.artists != null && !t.artists.trim().isEmpty() && am <= 0.0) continue;
                    double sc = 6.0 * tr + 4.0 * am;
                    if (t.durationMs > 0 && cand.durationMs > 0) {
                        double diff = Math.abs(cand.durationMs - t.durationMs) / 1000.0;
                        if (diff <= 3.0) sc += 5.0;
                        else if (diff > Math.max(15.0, t.durationMs / 1000.0 * 0.08)) continue;
                    }
                    if (sc > bestScore) {
                        bestScore = sc;
                        best = cand;
                    }
                }
                if (best != null) {
                    String found = "spotify:track:" + best.id;
                    URI_CACHE.put(t.id, found);
                    Log.i(TAG, "pc sync resolved " + t.title + " -> " + found + " (" + best.artists + " - " + best.title + ")");
                    return found;
                }
            }
        } catch (Throwable e) {
            Log.w(TAG, "pc sync uri resolve: " + e);
        }
        // Пустой результат не кэшируем: токен/сеть могли быть ещё не готовы, при следующем запуске попробуем снова.
        return "";
    }

    /** {@code spotify:track:<id>} для треков каталога Spotify; для dz/it-треков пусто (поиск на ПК). */
    static String spotifyUri(Track t) {
        if (t == null || t.id == null) return "";
        String id = t.id;
        if (id.startsWith("spotify:track:")) return id;
        if (Recs.isDeezerId(id) || Recs.isItunesId(id)) return "";
        if (id.length() == 22) return "spotify:track:" + id;
        return "";
    }
}
