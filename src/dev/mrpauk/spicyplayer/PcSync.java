package dev.mrpauk.spicyplayer;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Log;

import org.json.JSONObject;

import java.util.concurrent.ThreadLocalRandom;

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

    /** Последний отправленный трек — чтобы не дублировать команду на каждый onPrepared. */
    private static volatile String lastSentId = "";
    private static volatile long lastSentAt = 0;
    private static volatile long lastSeekAt = 0;

    private PcSync() {}

    static boolean enabled(Context c) {
        return prefs(c).getBoolean("enabled", true);
    }

    static void setEnabled(Context c, boolean on) {
        prefs(c).edit().putBoolean("enabled", on).apply();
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
        lastSentId = t.id == null ? "" : t.id;
        send(c, t, posMs, "play");
    }

    /** Возобновление после паузы. */
    static void onResume(Context c, Track t, long posMs) {
        if (t == null || !enabled(c)) return;
        send(c, t, posMs, "play");
    }

    /** Пауза в Spicy — пауза на ПК. */
    static void onPause(Context c, Track t) {
        if (t == null || !enabled(c)) return;
        send(c, t, 0, "pause");
    }

    /** Перемотка во время воспроизведения (не чаще раза в секунду). */
    static void onSeek(Context c, Track t, long posMs) {
        if (t == null || !enabled(c)) return;
        long now = System.currentTimeMillis();
        if (now - lastSeekAt < 1000) return;
        lastSeekAt = now;
        send(c, t, posMs, "seek");
    }

    /** Кнопка «На ПК» в плеере: отправить текущий трек и позицию, даже если автосинк выключен. */
    static boolean sendNow(Context c, Track t, long posMs) {
        if (t == null) return false;
        return send(c, t, posMs, "play");
    }

    private static boolean send(Context c, Track t, long posMs, String action) {
        // 1) Spotify Connect (как веб-плеер): работает с обычным официальным Spotify на ПК, без плагина
        SpicyConnect sc = SpicyConnect.get(c);
        String uri = spotifyUri(t);
        String to = sc.effectiveTarget();
        if (sc.ready() && !to.isEmpty() && !uri.isEmpty()) {
            boolean ok;
            if ("seek".equals(action)) ok = sc.seek(to, posMs);
            else if ("pause".equals(action)) ok = sc.pause(to);
            else ok = sc.play(to, uri, "", posMs);
            lastSentAt = System.currentTimeMillis();
            Log.i(TAG, "pc sync (connect): " + action + " " + t.title + " pos=" + posMs + " -> " + to + " ok=" + ok);
            return ok;
        }

        // 2) запасной канал — MQTT + расширение Spicetify
        Social s = Social.get(c);
        if (!s.mqttConnected()) {
            Log.i(TAG, "pc sync: mqtt offline, skip " + t.title);
            return false;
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
            lastSentAt = System.currentTimeMillis();
            Log.i(TAG, "pc sync: " + action + " " + t.title + " pos=" + posMs + " ok=" + ok);
            return ok;
        } catch (Throwable e) {
            Log.w(TAG, "pc sync: " + e);
            return false;
        }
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
