package dev.mrpauk.spicyplayer;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Build;
import android.util.Base64;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;

/**
 * Spotify Connect «как это делает веб-плеер» — без Spicetify-плагина и без Premium-ограничений
 * официального Web API.
 *
 * <p>Как работает (всё снято с бандла open.spotify.com, модуль SocialConnect):
 * <ol>
 *   <li>Токен — тот же, что уже захвачен из скрытого WebView ({@code MainActivity.authToken}).</li>
 *   <li>{@code GET https://apresolve.spotify.com/?type=dealer-g2&type=spclient} — адреса dealer и spclient.</li>
 *   <li>{@code POST https://clienttoken.spotify.com/v1/clienttoken} — {@code client-token} (живёт ~14 дней).</li>
 *   <li>WebSocket {@code wss://<dealer>/?access_token=<token>} — в первом же сообщении сервер присылает
 *       {@code Spotify-Connection-Id}; дальше каждые 25 с шлём {@code {"type":"ping"}}.</li>
 *   <li>{@code PUT <spclient>/connect-state/v1/devices/hobs_<deviceId>} с {@code X-Spotify-Connection-Id} —
 *       регистрация скрытого наблюдателя; в ответе приходит cluster (список устройств и состояние плеера),
 *       дальше cluster прилетает push-сообщениями {@code hm://connect-state/v1/cluster}.</li>
 *   <li>Команды: {@code POST <spclient>/connect-state/v1/connect/transfer/from/<our>/to/<target>} и
 *       {@code POST <spclient>/connect-state/v1/player/command/from/<our>/to/<target>}.</li>
 * </ol>
 *
 * <p>Сервер не проверяет Premium для remote-управления (это делает только официальный Web API), поэтому
 * «продолжить на ПК» работает на бесплатном аккаунте.
 */
final class SpicyConnect {

    private static final String TAG = "SpicyPlayer";
    private static final String PREFS = "sp_connect";
    private static final String CLIENT_ID = "d8a5ed958d274c2e8ee717e6a4b0971d"; // веб-плеер
    private static final String APP_VERSION = "1.2.46.424.g0c1a3a4d";
    private static final String APP_PLATFORM = "WebPlayer";

    private static volatile SpicyConnect instance;

    static SpicyConnect get(Context c) {
        SpicyConnect s = instance;
        if (s == null) {
            synchronized (SpicyConnect.class) {
                s = instance;
                if (s == null) {
                    s = new SpicyConnect(c.getApplicationContext());
                    instance = s;
                }
            }
        }
        return s;
    }

    // ------------------------------------------------------------------ модели

    static final class Device {
        String id = "";
        String name = "";
        String type = "";
        String brand = "";
        String model = "";
        boolean active;
        boolean controllable;
        boolean observable;
        /** 0..65535, либо -1, если громкость не поддерживается. */
        int volume = -1;

        String title() {
            if (name != null && !name.isEmpty()) return name;
            if (model != null && !model.isEmpty()) return model;
            return type.isEmpty() ? id : type;
        }
    }

    static final class PlayerState {
        String deviceId = "";
        String trackUri = "";
        String contextUri = "";
        String sessionId = "";
        boolean paused = true;
        long position;
        long duration;
        long positionAsOf;
        boolean shuffling;
        boolean repeatingContext;
        boolean repeatingTrack;
    }

    interface Listener {
        void onCluster(List<Device> devices, PlayerState state);
        void onStatus(String status);
    }

    // ------------------------------------------------------------------ поля

    private final Context ctx;
    private final SharedPreferences prefs;
    private final SecureRandom rnd = new SecureRandom();

    /** Наш device id (40 hex) — подставляется в from/… команд. */
    final String deviceId;
    /** Скрытый наблюдатель: {@code hobs_<deviceId>}, обрезанный до 40 символов, как в веб-плеере. */
    final String observerId;

    private volatile String token = "";
    private volatile String clientToken = "";
    private volatile long clientTokenExp = 0;
    private volatile String connectionId = "";
    private volatile String dealerHost = "gew1-dealer.g2.spotify.com";
    private volatile String spclientHost = "gew1-spclient.spotify.com";
    private volatile long hostsExp = 0;
    private volatile boolean registered = false;
    private volatile boolean wantRun = false;
    private volatile String lastError = "";

    private volatile List<Device> devices = new ArrayList<>();
    private volatile PlayerState state = null;
    private volatile String activeDeviceId = "";

    private volatile Listener listener;
    private Ws ws;

    private SpicyConnect(Context c) {
        ctx = c;
        prefs = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        String id = prefs.getString("device_id", "");
        if (id == null || id.length() != 40) {
            StringBuilder b = new StringBuilder(40);
            byte[] raw = new byte[20];
            rnd.nextBytes(raw);
            for (byte v : raw) b.append(String.format(Locale.US, "%02x", v & 0xff));
            id = b.toString();
            prefs.edit().putString("device_id", id).apply();
        }
        deviceId = id;
        String obs = "hobs_" + id;
        observerId = obs.length() > 40 ? obs.substring(0, 40) : obs;
    }

    // ------------------------------------------------------------------ публичный API

    void setListener(Listener l) { listener = l; }

    /** Убирает префикс "Bearer " — WebSocket и заголовок Authorization требуют разный формат. */
    private static String stripBearer(String t) {
        if (t == null) return "";
        String s = t.trim();
        if (s.regionMatches(true, 0, "Bearer ", 0, 7)) s = s.substring(7).trim();
        return s;
    }

    /** Запускает (или перезапускает) соединение с указанным токеном веб-плеера. */
    void start(String rawToken) {
        String clean = stripBearer(rawToken);
        if (clean.length() < 20) return;
        boolean changed = !clean.equals(this.token);
        this.token = clean;
        wantRun = true;
        if (changed) {
            registered = false;
            connectionId = "";
        }
        Ws w = ws;
        if (w == null || !w.isAlive() || changed) {
            if (w != null) w.closeQuiet();
            Ws nw = new Ws();
            ws = nw;
            nw.start();
        }
    }

    void stop() {
        wantRun = false;
        Ws w = ws;
        if (w != null) w.closeQuiet();
    }

    boolean ready() { return registered && !connectionId.isEmpty(); }

    String lastError() { return lastError; }

    List<Device> devices() { return devices; }

    PlayerState state() { return state; }

    String activeDeviceId() { return activeDeviceId; }

    /** Выбранное устройство для «На ПК» (пусто — берём активное). */
    String target() { return prefs.getString("target", ""); }

    void setTarget(String deviceId) { prefs.edit().putString("target", deviceId == null ? "" : deviceId).apply(); }

    boolean autoSync() { return prefs.getBoolean("auto", true); }

    void setAutoSync(boolean on) { prefs.edit().putBoolean("auto", on).apply(); }

    /** Куда слать: выбранное устройство, иначе активное (если оно не наше). */
    String effectiveTarget() {
        String t = target();
        if (t != null && !t.isEmpty()) {
            for (Device d : devices) if (d.id.equals(t)) return t;
        }
        String a = activeDeviceId;
        if (a != null && !a.isEmpty() && !a.equals(deviceId) && !a.equals(observerId)) return a;
        return "";
    }

    /** Переносит воспроизведение на устройство. {@code restore}: restore | pause | resume. */
    boolean transfer(String to, String restore) {
        if (!ready() || to == null || to.isEmpty()) return false;
        try {
            JSONObject o = new JSONObject();
            JSONObject opt = new JSONObject();
            opt.put("restore_paused", restore == null ? "restore" : restore);
            o.put("transfer_options", opt);
            o.put("command_id", UUID.randomUUID().toString());
            int code = http("POST", spclientBase() + "/connect-state/v1/connect/transfer/from/" + deviceId + "/to/" + to,
                    o.toString(), false, null);
            Log.i(TAG, "connect transfer -> " + to + " http " + code);
            return code == 200 || code == 202 || code == 204;
        } catch (Throwable e) {
            Log.w(TAG, "connect transfer: " + e);
            lastError = "transfer: " + e;
            return false;
        }
    }

    /** Запускает трек на устройстве: context + skip_to + позиция. */
    boolean play(String to, String trackUri, String contextUri, long posMs) {
        if (!ready() || to == null || to.isEmpty()) return false;
        try {
            String c = (contextUri == null || contextUri.isEmpty()) ? trackUri : contextUri;
            JSONObject context = new JSONObject();
            context.put("uri", c);
            context.put("url", "context://" + c);
            JSONObject options = new JSONObject();
            options.put("license", "");
            if (trackUri != null && !trackUri.isEmpty()) {
                JSONObject skip = new JSONObject();
                skip.put("track_uri", trackUri);
                skip.put("track_index", 0);
                options.put("skip_to", skip);
            }
            if (posMs > 0) options.put("seek_to", posMs);
            JSONObject poo = new JSONObject();
            poo.put("shuffling_context", false);
            poo.put("repeating_context", false);
            poo.put("repeating_track", false);
            options.put("player_options_override", poo);
            JSONObject origin = new JSONObject();
            origin.put("feature_identifier", "");
            origin.put("referrer_identifier", "");
            origin.put("restriction_identifier", "");
            JSONObject extra = new JSONObject();
            extra.put("context", context);
            extra.put("play_origin", origin);
            extra.put("options", options);
            return command("play", to, extra);
        } catch (Throwable e) {
            Log.w(TAG, "connect play: " + e);
            lastError = "play: " + e;
            return false;
        }
    }

    boolean pause(String to) { return command("pause", to, null); }

    boolean resume(String to) { return command("resume", to, null); }

    boolean next(String to) { return command("skip_next", to, null); }

    boolean prev(String to) { return command("skip_prev", to, null); }

    boolean seek(String to, long ms) {
        try {
            JSONObject v = new JSONObject();
            v.put("value", Math.max(0, ms));
            return command("seek_to", to, v);
        } catch (Throwable e) {
            return false;
        }
    }

    boolean volume(String to, int v65535) {
        if (!ready() || to == null || to.isEmpty()) return false;
        try {
            JSONObject o = new JSONObject();
            o.put("volume", Math.max(0, Math.min(65535, v65535)));
            int code = http("PUT", spclientBase() + "/connect-state/v1/connect/volume/from/" + deviceId + "/to/" + to,
                    o.toString(), false, null);
            return code == 200 || code == 202 || code == 204;
        } catch (Throwable e) {
            Log.w(TAG, "connect volume: " + e);
            return false;
        }
    }

    /** Принудительно перечитать cluster (обычно он приходит push-ом). */
    void refreshCluster() {
        if (!ready()) return;
        new Thread(() -> {
            try {
                StringBuilder out = new StringBuilder();
                int code = http("GET", spclientBase() + "/connect-state/v1/cluster?device_id=" + observerId, null, false, out);
                if (code == 200 && out.length() > 0) parseCluster(new JSONObject(out.toString()));
            } catch (Throwable e) {
                Log.w(TAG, "connect cluster: " + e);
            }
        }, "sp-connect-cluster").start();
    }

    // ------------------------------------------------------------------ команды

    private boolean command(String endpoint, String to, JSONObject extra) {
        if (!ready() || to == null || to.isEmpty()) return false;
        try {
            JSONObject cmd = new JSONObject();
            cmd.put("endpoint", endpoint);
            if (extra != null) {
                Iterator<String> it = extra.keys();
                while (it.hasNext()) {
                    String k = it.next();
                    cmd.put(k, extra.get(k));
                }
            }
            JSONObject lp = new JSONObject();
            lp.put("command_id", UUID.randomUUID().toString());
            cmd.put("logging_params", lp);
            JSONObject wrap = new JSONObject();
            wrap.put("command", cmd);
            StringBuilder out = new StringBuilder();
            int code = http("POST", spclientBase() + "/connect-state/v1/player/command/from/" + deviceId + "/to/" + to,
                    wrap.toString(), false, out);
            boolean ok = code == 200 || code == 202 || code == 204;
            if (!ok) Log.w(TAG, "connect cmd " + endpoint + " http " + code + " " + shortOut(out));
            else Log.i(TAG, "connect cmd " + endpoint + " -> " + to + " ok");
            return ok;
        } catch (Throwable e) {
            Log.w(TAG, "connect cmd " + endpoint + ": " + e);
            lastError = endpoint + ": " + e;
            return false;
        }
    }

    private static String shortOut(StringBuilder b) {
        if (b == null || b.length() == 0) return "";
        String s = b.toString();
        return s.length() > 300 ? s.substring(0, 300) + "…" : s;
    }

    private String spclientBase() { return "https://" + spclientHost; }

    // ------------------------------------------------------------------ HTTP

    /** Возвращает HTTP-код; тело (если нужно) — в {@code out}. */
    private int http(String method, String url, String body, boolean withConnId, StringBuilder out) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setRequestMethod(method);
        c.setConnectTimeout(15000);
        c.setReadTimeout(20000);
        c.setInstanceFollowRedirects(true);
        c.setRequestProperty("Accept", "application/json");
        if (!"https://clienttoken.spotify.com".equals(baseOf(url)) && !url.startsWith("https://apresolve.")) {
            c.setRequestProperty("Authorization", "Bearer " + stripBearer(token));
            if (clientToken != null && !clientToken.isEmpty()) c.setRequestProperty("client-token", clientToken);
            c.setRequestProperty("App-Platform", APP_PLATFORM);
            c.setRequestProperty("Spotify-App-Version", APP_VERSION);
        }
        if (withConnId && connectionId != null && !connectionId.isEmpty()) {
            c.setRequestProperty("X-Spotify-Connection-Id", connectionId);
        }
        if (body != null) {
            c.setDoOutput(true);
            c.setRequestProperty("Content-Type", "application/json");
            byte[] data = body.getBytes(StandardCharsets.UTF_8);
            c.setFixedLengthStreamingMode(data.length);
            try (OutputStream os = c.getOutputStream()) { os.write(data); }
        }
        int code = c.getResponseCode();
        InputStream is = code >= 400 ? c.getErrorStream() : c.getInputStream();
        String text = "";
        if (is != null) {
            try (InputStream in = is) {
                ByteArrayOutputStream bo = new ByteArrayOutputStream();
                byte[] buf = new byte[4096];
                int n;
                while ((n = in.read(buf)) > 0) bo.write(buf, 0, n);
                text = new String(bo.toByteArray(), StandardCharsets.UTF_8);
            }
        }
        if (out != null) out.append(text);
        c.disconnect();
        return code;
    }

    private static String baseOf(String url) {
        int i = url.indexOf("://");
        if (i < 0) return url;
        int j = url.indexOf('/', i + 3);
        return j < 0 ? url : url.substring(0, j);
    }

    private void ensureHosts() {
        long now = System.currentTimeMillis();
        if (now < hostsExp) return;
        try {
            StringBuilder out = new StringBuilder();
            int code = http("GET", "https://apresolve.spotify.com/?type=dealer-g2&type=spclient", null, false, out);
            if (code == 200) {
                JSONObject o = new JSONObject(out.toString());
                JSONArray d = o.optJSONArray("dealer-g2");
                if (d != null && d.length() > 0) dealerHost = stripPort(d.getString(0));
                JSONArray s = o.optJSONArray("spclient");
                if (s != null && s.length() > 0) spclientHost = stripPort(s.getString(0));
                hostsExp = now + 3600_000L;
                Log.i(TAG, "connect hosts: " + dealerHost + " / " + spclientHost);
            }
        } catch (Throwable e) {
            Log.w(TAG, "connect apresolve: " + e);
        }
    }

    private static String stripPort(String host) {
        int i = host.indexOf(':');
        return i < 0 ? host : host.substring(0, i);
    }

    private void ensureClientToken() throws Exception {
        long now = System.currentTimeMillis();
        if (clientToken != null && !clientToken.isEmpty() && now < clientTokenExp - 300_000L) return;
        String cached = prefs.getString("client_token", "");
        long exp = prefs.getLong("client_token_exp", 0);
        if (cached != null && !cached.isEmpty() && now < exp - 300_000L) {
            clientToken = cached;
            clientTokenExp = exp;
            return;
        }
        JSONObject cd = new JSONObject();
        cd.put("client_version", APP_VERSION);
        cd.put("client_id", CLIENT_ID);
        JSONObject js = new JSONObject();
        js.put("device_brand", Build.MANUFACTURER == null ? "" : Build.MANUFACTURER);
        js.put("device_model", Build.MODEL == null ? "" : Build.MODEL);
        js.put("os", "Android");
        js.put("os_version", Build.VERSION.RELEASE == null ? "" : Build.VERSION.RELEASE);
        js.put("container_version", "1.0.0");
        js.put("device_id", deviceId);
        js.put("device_type", "computer");
        js.put("platform_identifier", "web");
        cd.put("js_sdk_data", js);
        JSONObject body = new JSONObject();
        body.put("client_data", cd);
        StringBuilder out = new StringBuilder();
        int code = http("POST", "https://clienttoken.spotify.com/v1/clienttoken", body.toString(), false, out);
        if (code != 200) throw new IOException("clienttoken http " + code + " " + shortOut(out));
        JSONObject o = new JSONObject(out.toString());
        JSONObject gt = o.optJSONObject("granted_token");
        if (gt == null) throw new IOException("clienttoken: no granted_token");
        clientToken = gt.optString("token", "");
        long ttl = gt.optLong("expires_after_seconds", 3600);
        clientTokenExp = now + ttl * 1000L;
        prefs.edit().putString("client_token", clientToken).putLong("client_token_exp", clientTokenExp).apply();
        Log.i(TAG, "connect client-token ok (" + clientToken.length() + " chars, ttl " + ttl + "s)");
    }

    // ------------------------------------------------------------------ регистрация наблюдателя

    private void registerAsync() {
        new Thread(() -> {
            try {
                JSONObject body = new JSONObject();
                body.put("member_type", "CONNECT_STATE");
                JSONObject dev = new JSONObject();
                JSONObject info = new JSONObject();
                JSONObject caps = new JSONObject();
                caps.put("can_be_player", false);
                caps.put("hidden", true);
                caps.put("needs_full_player_state", true);
                info.put("capabilities", caps);
                dev.put("device_info", info);
                body.put("device", dev);
                StringBuilder out = new StringBuilder();
                int code = http("PUT", spclientBase() + "/connect-state/v1/devices/" + observerId, body.toString(), true, out);
                if (code == 200) {
                    registered = true;
                    lastError = "";
                    Log.i(TAG, "connect registered as " + observerId);
                    if (out.length() > 0) {
                        try { parseCluster(new JSONObject(out.toString())); } catch (Throwable ignored) {}
                    }
                    status("подключено");
                } else {
                    registered = false;
                    lastError = "register http " + code;
                    Log.w(TAG, "connect register http " + code + " " + shortOut(out));
                    status("ошибка регистрации " + code);
                }
            } catch (Throwable e) {
                registered = false;
                lastError = "register: " + e;
                Log.w(TAG, "connect register: " + e);
                status("ошибка: " + e);
            }
        }, "sp-connect-register").start();
    }

    private void status(String s) {
        Listener l = listener;
        if (l != null) l.onStatus(s);
    }

    // ------------------------------------------------------------------ cluster

    private void parseCluster(JSONObject c) {
        if (c == null) return;
        try {
            activeDeviceId = c.optString("active_device_id", "");
            List<Device> list = new ArrayList<>();
            JSONObject devs = c.optJSONObject("devices");
            if (devs != null) {
                Iterator<String> it = devs.keys();
                while (it.hasNext()) {
                    String key = it.next();
                    JSONObject d = devs.optJSONObject(key);
                    if (d == null) continue;
                    String id = d.optString("device_id", key);
                    if (id.isEmpty() || id.equals(observerId) || id.equals(deviceId)) continue;
                    Device dv = new Device();
                    dv.id = id;
                    dv.name = d.optString("name", "");
                    dv.type = d.optString("device_type", "").toLowerCase(Locale.US);
                    dv.brand = d.optString("brand", "");
                    dv.model = d.optString("model", "");
                    dv.active = id.equals(activeDeviceId);
                    JSONObject cap = d.optJSONObject("capabilities");
                    if (cap != null) {
                        dv.controllable = cap.optBoolean("is_controllable");
                        dv.observable = cap.optBoolean("is_observable");
                        dv.volume = cap.optBoolean("disable_volume") ? -1 : cap.optInt("volume", -1);
                    }
                    list.add(dv);
                }
            }
            devices = list;

            PlayerState st = null;
            JSONObject ps = c.optJSONObject("player_state");
            if (ps != null) {
                st = new PlayerState();
                st.deviceId = activeDeviceId;
                JSONObject tr = ps.optJSONObject("track");
                st.trackUri = tr != null ? tr.optString("uri", "") : "";
                st.paused = ps.optBoolean("is_paused", true);
                st.position = ps.optLong("position", 0);
                st.duration = ps.optLong("duration", 0);
                st.positionAsOf = ps.optLong("position_as_of_timestamp", 0);
                JSONObject cx = ps.optJSONObject("context");
                st.contextUri = cx != null ? cx.optString("uri", "") : "";
                st.sessionId = ps.optString("session_id", "");
                JSONObject op = ps.optJSONObject("options");
                if (op != null) {
                    st.shuffling = op.optBoolean("shuffling_context");
                    st.repeatingContext = op.optBoolean("repeating_context");
                    st.repeatingTrack = op.optBoolean("repeating_track");
                }
            }
            state = st;
            dump();
            Listener l = listener;
            if (l != null) l.onCluster(list, st);
        } catch (Throwable e) {
            Log.w(TAG, "connect parseCluster: " + e);
        }
    }

    /** Диагностика: последний cluster в connect_state.txt (внешняя папка приложения). */
    private void dump() {
        try {
            StringBuilder b = new StringBuilder();
            b.append("connection=").append(connectionId.isEmpty() ? "—" : "ok")
                    .append(" registered=").append(registered)
                    .append(" active=").append(activeDeviceId).append('\n');
            for (Device d : devices) {
                b.append("device ").append(d.id).append(" | ").append(d.title()).append(" | ").append(d.type)
                        .append(" | active=").append(d.active).append(" controllable=").append(d.controllable).append('\n');
            }
            PlayerState s = state;
            if (s != null) {
                b.append("state track=").append(s.trackUri).append(" paused=").append(s.paused)
                        .append(" pos=").append(s.position).append('/').append(s.duration)
                        .append(" ctx=").append(s.contextUri).append('\n');
            }
            java.io.File f = new java.io.File(LocalLibrary.baseDir(ctx), "connect_state.txt");
            try (java.io.FileOutputStream fo = new java.io.FileOutputStream(f, false)) {
                fo.write(b.toString().getBytes(StandardCharsets.UTF_8));
            }
        } catch (Throwable ignored) {}
    }

    // ------------------------------------------------------------------ WebSocket

    private final class Ws extends Thread {
        private volatile SSLSocket sock;
        private volatile OutputStream out;
        private volatile boolean closing = false;
        private volatile Thread pinger;

        Ws() {
            super("sp-connect-ws");
            setDaemon(true);
        }

        void reconnect() { closeQuiet(); }

        void closeQuiet() {
            closing = true;
            SSLSocket s = sock;
            if (s != null) {
                try { s.close(); } catch (Throwable ignored) {}
            }
            sock = null;
        }

        @Override
        public void run() {
            int attempt = 0;
            while (wantRun && !closing && ws == this) {
                try {
                    open();
                    attempt = 0;
                    readLoop();
                } catch (Throwable e) {
                    if (!closing && ws == this) {
                        Log.w(TAG, "connect ws: " + e);
                        lastError = "ws: " + e;
                    }
                } finally {
                    if (ws == this) {
                        registered = false;
                        connectionId = "";
                    }
                    Thread p = pinger;
                    if (p != null) p.interrupt();
                    pinger = null;
                    SSLSocket s = sock;
                    if (s != null) { try { s.close(); } catch (Throwable ignored) {} }
                    sock = null;
                    out = null;
                }
                if (!wantRun || closing || ws != this) break;
                attempt++;
                try { Thread.sleep(Math.min(30_000L, 2000L * attempt)); } catch (InterruptedException ignored) {}
            }
            Log.i(TAG, "connect ws stopped");
        }

        private void open() throws Exception {
            String cleanTok = stripBearer(token);
            if (cleanTok.isEmpty()) throw new IOException("no token");
            ensureHosts();
            ensureClientToken();
            SSLSocketFactory f = (SSLSocketFactory) SSLSocketFactory.getDefault();
            java.net.Socket raw = new java.net.Socket();
            raw.connect(new java.net.InetSocketAddress(dealerHost, 443), 10_000);
            SSLSocket s = (SSLSocket) f.createSocket(raw, dealerHost, 443, true);
            s.setSoTimeout(70_000);
            s.startHandshake();
            sock = s;
            InputStream in = s.getInputStream();
            OutputStream o = s.getOutputStream();
            out = o;

            byte[] key = new byte[16];
            rnd.nextBytes(key);
            String req = "GET /?access_token=" + java.net.URLEncoder.encode(cleanTok, "UTF-8") + " HTTP/1.1\r\n"
                    + "Host: " + dealerHost + "\r\n"
                    + "Origin: https://open.spotify.com\r\n"
                    + "Upgrade: websocket\r\n"
                    + "Connection: Upgrade\r\n"
                    + "Sec-WebSocket-Key: " + Base64.encodeToString(key, Base64.NO_WRAP) + "\r\n"
                    + "Sec-WebSocket-Version: 13\r\n"
                    + "User-Agent: Mozilla/5.0 (Linux; Android 16) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36\r\n"
                    + "\r\n";
            o.write(req.getBytes(StandardCharsets.UTF_8));
            o.flush();

            StringBuilder head = new StringBuilder();
            int c;
            while ((c = in.read()) != -1) {
                head.append((char) c);
                int n = head.length();
                if (n >= 4 && head.charAt(n - 4) == '\r' && head.charAt(n - 3) == '\n'
                        && head.charAt(n - 2) == '\r' && head.charAt(n - 1) == '\n') break;
                if (n > 16384) throw new IOException("bad handshake (too long)");
            }
            String h = head.toString();
            if (!h.startsWith("HTTP/1.1 101")) throw new IOException("ws handshake: " + firstLine(h));
            for (String line : h.split("\r\n")) {
                String low = line.toLowerCase(Locale.US);
                if (low.startsWith("spotify-connection-id:")) {
                    connectionId = line.substring(line.indexOf(':') + 1).trim();
                }
            }
            Log.i(TAG, "connect ws open " + dealerHost + (connectionId.isEmpty() ? "" : " (connection-id from headers)"));
            startPing();
            if (!connectionId.isEmpty()) registerAsync();
        }

        private void startPing() {
            Thread p = new Thread(() -> {
                try {
                    while (!closing && sock != null) {
                        Thread.sleep(25_000L);
                        send("{\"type\":\"ping\"}");
                    }
                } catch (InterruptedException ignored) {
                } catch (Throwable e) {
                    Log.w(TAG, "connect ping: " + e);
                }
            }, "sp-connect-ping");
            p.setDaemon(true);
            pinger = p;
            p.start();
        }

        private void readLoop() throws Exception {
            InputStream in = sock.getInputStream();
            ByteArrayOutputStream frag = new ByteArrayOutputStream();
            while (!closing && sock != null) {
                int b0 = in.read();
                if (b0 < 0) throw new IOException("eof");
                int b1 = in.read();
                if (b1 < 0) throw new IOException("eof");
                boolean fin = (b0 & 0x80) != 0;
                int op = b0 & 0x0f;
                boolean masked = (b1 & 0x80) != 0;
                long len = b1 & 0x7f;
                if (len == 126) {
                    byte[] e = readFully(in, 2);
                    len = ((long) (e[0] & 0xff) << 8) | (e[1] & 0xff);
                } else if (len == 127) {
                    byte[] e = readFully(in, 8);
                    len = 0;
                    for (byte v : e) len = (len << 8) | (v & 0xff);
                }
                if (len > 8 * 1024 * 1024) throw new IOException("frame too big: " + len);
                byte[] mask = masked ? readFully(in, 4) : null;
                byte[] payload = readFully(in, (int) len);
                if (masked && payload != null) {
                    for (int i = 0; i < payload.length; i++) payload[i] = (byte) (payload[i] ^ mask[i % 4]);
                }
                if (op == 8) { // close
                    throw new IOException("server closed");
                } else if (op == 9) { // ping -> pong
                    sendFrame(0xA, payload == null ? new byte[0] : payload);
                } else if (op == 10) { // pong
                    // ignore
                } else if (op == 1 || op == 0) {
                    if (payload != null) frag.write(payload);
                    if (fin) {
                        String text = new String(frag.toByteArray(), StandardCharsets.UTF_8);
                        frag.reset();
                        onMessage(text);
                    }
                }
            }
        }

        private byte[] readFully(InputStream in, int n) throws IOException {
            byte[] b = new byte[n];
            int off = 0;
            while (off < n) {
                int r = in.read(b, off, n - off);
                if (r < 0) throw new IOException("eof");
                off += r;
            }
            return b;
        }

        void send(String text) throws IOException {
            sendFrame(0x1, text.getBytes(StandardCharsets.UTF_8));
        }

        private synchronized void sendFrame(int opcode, byte[] payload) throws IOException {
            OutputStream o = out;
            if (o == null) throw new IOException("not connected");
            byte[] data = payload == null ? new byte[0] : payload;
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            bo.write(0x80 | opcode);
            int n = data.length;
            if (n < 126) {
                bo.write(0x80 | n);
            } else if (n < 65536) {
                bo.write(0x80 | 126);
                bo.write((n >> 8) & 0xff);
                bo.write(n & 0xff);
            } else {
                bo.write(0x80 | 127);
                for (int i = 7; i >= 0; i--) bo.write((int) (((long) n >> (8 * i)) & 0xff));
            }
            byte[] mask = new byte[4];
            rnd.nextBytes(mask);
            bo.write(mask);
            for (int i = 0; i < n; i++) bo.write(data[i] ^ mask[i % 4]);
            o.write(bo.toByteArray());
            o.flush();
        }
    }

    private static String firstLine(String s) {
        int i = s.indexOf('\r');
        return i < 0 ? s : s.substring(0, i);
    }

    // ------------------------------------------------------------------ входящие сообщения dealer

    private void onMessage(String text) {
        try {
            JSONObject o = new JSONObject(text);
            String type = o.optString("type");
            if ("message".equals(type)) {
                String uri = o.optString("uri", "");
                if (connectionId.isEmpty() && uri.startsWith("hm://pusher/v1/connections")) {
                    String id = "";
                    JSONObject hs = o.optJSONObject("headers");
                    if (hs != null) id = hs.optString("Spotify-Connection-Id", "");
                    if (id.isEmpty()) {
                        int i = uri.lastIndexOf('/');
                        if (i >= 0) id = uri.substring(i + 1);
                    }
                    if (!id.isEmpty()) {
                        connectionId = id;
                        Log.i(TAG, "connect connection-id from dealer (" + id.length() + " chars)");
                        registerAsync();
                    }
                } else if (uri.endsWith("connect-state/v1/cluster")) {
                    JSONArray pl = o.optJSONArray("payloads");
                    if (pl != null && pl.length() > 0) {
                        JSONObject p0 = pl.optJSONObject(0);
                        if (p0 != null) parseCluster(p0.optJSONObject("cluster"));
                    }
                }
            } else if ("request".equals(type)) {
                Log.i(TAG, "connect dealer request: " + (text.length() > 200 ? text.substring(0, 200) + "…" : text));
            }
        } catch (Throwable e) {
            Log.w(TAG, "connect message: " + e);
        }
    }
}
