package dev.mrpauk.spicyplayer;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Iterator;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ThreadLocalRandom;

/**
 * Система друзей SpicyPlayer: профиль (id + имя), заявки, присутствие «кто что слушает»,
 * пересылка треков и плейлистов (лично другу) и группы — временные сессии совместного
 * прослушивания, в которые хост приглашает друзей из своего списка.
 *
 * Транспорт — публичный MQTT-брокер (TLS 8883) через {@link Mqtt}: своего сервера нет.
 * Топики (префикс spicyplayer/v1/):
 *   u/&lt;id&gt;/in   — входящие сообщения пользователя (заявки, треки, плейлисты, приглашения, join/left, команды группы)
 *   p/&lt;id&gt;      — присутствие (retained): имя, трек, играет/пауза, позиция, код группы
 *   r/&lt;code&gt;    — состояние группы (retained, публикует только хост): трек, играет/пауза, позиция, время, состав
 * Содержимое не шифруется на уровне приложения — брокер публичный, не для приватных данных.
 * Все данные (друзья, заявки, входящие, группа) хранятся локально в SharedPreferences.
 */
public final class Social {

    private static final String TAG = "SpicyPlayer";
    private static final String PREFIX = "spicyplayer/v1/";
    private static final String BROKER = "broker.hivemq.com";
    private static final int PORT = 8883;
    private static final String PREFS = "sp_social";
    private static final String ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789";
    private static final long ONLINE_MS = 30000;
    private static final int MAX_INBOX = 40;

    // ------------------------------------------------------------ models

    public static final class Friend {
        public String id = "";
        public String name = "";
        public long addedAt;
        public Presence presence;
        public FriendProfile profile;
    }

    public static final int[] AVATAR_COLORS = {
            0xFF5E5CE6, 0xFF38BDF8, 0xFFEC4899, 0xFFF59E0B, 0xFF2E6F5E, 0xFF6B2D2D, 0xFF1ED760
    };

    /** Публичный профиль друга (приходит из retained-топика spicyplayer/v1/prof/<id>). */
    public static final class FriendProfile {
        public String name = "";
        public int avatarColor = 0;
        public String avatarB64 = "";
        public android.graphics.Bitmap avatarBmp = null;
        public boolean showTaste = true;
        public boolean showPlaylists = true;
        public final List<String> topArtists = new ArrayList<>();
        public final List<UserPlaylists.Playlist> playlists = new ArrayList<>();
        public final List<Track> signatureTracks = new ArrayList<>();
        public long updatedAt;
    }

    public static final class Presence {
        public String name = "";
        public Track track;
        public boolean playing;
        public long posMs;
        public long ts;
        public String room = "";
        public long receivedAt;

        public boolean online() { return System.currentTimeMillis() - receivedAt < ONLINE_MS; }
    }

    /** Статус расширения Spicetify на ПК (что играет в официальном Spotify). */
    public static final class PcStatus {
        public boolean online = false;
        public boolean playing = false;
        public String uri = "";
        public String title = "";
        public String artist = "";
        public long posMs = 0;
        public long ts = 0;
        public long receivedAt = 0;

        public boolean live() { return online && System.currentTimeMillis() - receivedAt < 20000; }
    }

    public static final class Request {
        public String id = "";
        public String name = "";
        public long ts;
    }

    public static final class InboxItem {
        public String id = "";
        public String kind = "";      // track | playlist | room
        public String from = "";
        public String fromName = "";
        public long ts;
        public Track track;
        public String name = "";      // имя плейлиста / комнаты
        public List<Track> tracks;
        public String roomCode = "";
        public String hostId = "";
    }

    public static final class RoomInfo {
        public String code = "";
        public String hostId = "";
        public String hostName = "";
        public String role = "";      // host | guest
    }

    public static final class RoomState {
        public String hostId = "";
        public String hostName = "";
        public String code = "";
        public Track track;
        public boolean playing;
        public long posMs;
        public long ts;
        public long seq;
        public int queueIndex = -1;
        public long receivedAt;
        public List<Track> queue = new ArrayList<>();
        public List<Member> members = new ArrayList<>();
    }

    /** Участник группы (кто сейчас слушает вместе с хостом). */
    public static final class Member {
        public String id = "";
        public String name = "";
        public long lastSeen;

        public boolean online() { return System.currentTimeMillis() - lastSeen < ONLINE_MS; }
    }

    public interface Listener {
        void onSocialChanged();
        void onSocialToast(String msg);
    }

    // ------------------------------------------------------------ singleton

    private static Social inst;

    public static synchronized Social get(Context c) {
        if (inst == null) inst = new Social(c.getApplicationContext());
        return inst;
    }

    public static String normalizeId(String raw) {
        if (raw == null) return "";
        String trimmed = raw.trim();
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < trimmed.length(); i++) {
            char ch = Character.toUpperCase(trimmed.charAt(i));
            if (ALPHABET.indexOf(ch) >= 0) b.append(ch);
        }
        return b.toString();
    }

    public static String formatId(String id) {
        if (id == null) return "";
        if (id.length() == 8) return id.substring(0, 4) + "-" + id.substring(4);
        return id;
    }

    private final Context app;
    private final SharedPreferences sp;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final CopyOnWriteArrayList<Listener> listeners = new CopyOnWriteArrayList<>();
    private WeakReference<MainActivity> actRef = new WeakReference<>(null);

    private Mqtt mqtt;
    private boolean started = false;
    private boolean connected = false;

    private String myId = "";
    private String myName = "Слушатель";
    private String linkedSpotifyId = "";
    private String linkedSpotifyName = "";
    private String cloudTopic = "";
    private boolean cloudGotRetained = false;
    private boolean cloudChecked = false;
    private long lastCloudSyncMs = 0;
    private final Runnable cloudPushTask = this::pushCloudBackupNow;
    private final Runnable cloudCheckTimeoutTask = this::onCloudCheckTimeout;
    private final List<Friend> friends = new ArrayList<>();
    private final List<Request> requests = new ArrayList<>();
    private final List<String> outgoing = new ArrayList<>();
    private final List<InboxItem> inbox = new ArrayList<>();
    private final List<Member> members = new ArrayList<>();   // участники моей группы (только у хоста)
    private RoomInfo room;
    private RoomState roomState;
    private volatile PcStatus pcStatus = new PcStatus();

    // throttling / sync state (main thread)
    private String lastPresenceKey = "";
    private long lastPresenceAt = 0;
    private String lastRoomTrackId = "";
    private String lastRoomCode = "";
    private boolean lastRoomPlaying = false;
    private long lastRoomPos = 0;
    private long lastRoomAt = 0;
    private long roomSeq = 0;
    private boolean roomPubPending = false;
    private long clockOffsetMs = 0;
    private final long[] offsetSamples = new long[5];
    private int offsetCount = 0;
    private int offsetIdx = 0;
    private long lastGuestPlayAt = 0;
    private String lastGuestPlayId = "";
    private long lastGuestSeekAt = 0;
    private long lastJoinSentAt = 0;

    private Social(Context app) {
        this.app = app;
        this.sp = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        load();
    }

    public void attach(MainActivity a) {
        actRef = new WeakReference<>(a);
        if (a != null) {
            // приходит на главный поток после старта
            main.post(() -> { for (Listener l : listeners) { try { l.onSocialChanged(); } catch (Throwable ignored) {} } });
        }
    }

    public void addListener(Listener l) {
        if (l != null && !listeners.contains(l)) listeners.add(l);
    }

    public void removeListener(Listener l) {
        if (l != null) listeners.remove(l);
    }

    private void fireChanged() {
        main.post(() -> {
            for (Listener l : listeners) {
                try { l.onSocialChanged(); } catch (Throwable ignored) {}
            }
        });
    }

    private void fireToast(String msg) {
        main.post(() -> {
            for (Listener l : listeners) {
                try { l.onSocialToast(msg); } catch (Throwable ignored) {}
            }
        });
    }

    // ------------------------------------------------------------ lifecycle

    public void start() {
        if (started) return;
        started = true;
        String cid = "sp-" + myId + "-" + Integer.toHexString(ThreadLocalRandom.current().nextInt(0x10000));
        mqtt = new Mqtt(BROKER, PORT, cid, new Mqtt.Listener() {
            @Override public void onMqttMessage(String topic, String payload, boolean retained) {
                handleMessage(topic, payload);
            }
            @Override public void onMqttState(boolean ok) {
                connected = ok;
                if (ok) {
                    resubscribeAll();
                    publishProfile();
                }
                fireChanged();
            }
        });
        mqtt.subscribe(PREFIX + "u/" + myId + "/in");
        mqtt.subscribe(PREFIX + "req/" + myId + "/+");
        mqtt.subscribe(PREFIX + "acc/" + myId + "/+");
        mqtt.subscribe(PREFIX + "pc/" + myId + "/status");
        if (!cloudTopic.isEmpty()) mqtt.subscribe(cloudTopic);
        mqtt.start();
    }

    public void stop() {
        started = false;
        connected = false;
        if (mqtt != null) { try { mqtt.stop(); } catch (Throwable ignored) {} mqtt = null; }
    }

    /** Перезагрузить профиль/друзей/ID после восстановления из бэкапа. */
    public void reloadAfterRestore() {
        stop();
        synchronized (this) {
            friends.clear();
            requests.clear();
            outgoing.clear();
            inbox.clear();
            members.clear();
            room = null;
            roomState = null;
        }
        lastPresenceKey = "";
        load();
        start();
        fireChanged();
    }

    public boolean isConnected() { return connected; }

    /** MQTT-соединение прямо сейчас живое (нужно для отправки команд на ПК). */
    public boolean mqttConnected() {
        Mqtt m = mqtt;
        return m != null && m.isConnected();
    }

    /** Публикация в топик команд ПК: spicyplayer/v1/pc/<id>/cmd (non-retained). */
    public boolean pcPublish(String payload) {
        Mqtt m = mqtt;
        if (m == null || !m.isConnected()) return false;
        m.publish(PREFIX + "pc/" + myId + "/cmd", payload, false);
        return true;
    }

    /** Статус расширения Spicetify на ПК (последний полученный). */
    public PcStatus pcStatus() { return pcStatus; }

    private void resubscribeAll() {
        Mqtt m = mqtt;
        if (m == null) return;
        m.subscribe(PREFIX + "u/" + myId + "/in");
        m.subscribe(PREFIX + "req/" + myId + "/+");
        m.subscribe(PREFIX + "acc/" + myId + "/+");
        m.subscribe(PREFIX + "pc/" + myId + "/status");
        List<Friend> fs;
        List<String> outList;
        synchronized (this) {
            fs = new ArrayList<>(friends);
            outList = new ArrayList<>(outgoing);
        }
        for (Friend f : fs) {
            m.subscribe(PREFIX + "p/" + f.id);
            m.subscribe(PREFIX + "prof/" + f.id);
        }
        // Переотправляем висящие исходящие заявки (и retained для новых клиентов, и u/<id>/in для старых v2.0.0)
        for (String toId : outList) {
            if (toId != null && toId.length() == 8) sendFriendRequestPacket(toId);
        }
        RoomInfo r = room;
        if (r != null && "guest".equals(r.role)) m.subscribe(PREFIX + "r/" + r.code);
        if (!cloudTopic.isEmpty()) m.subscribe(cloudTopic);
    }

    // ------------------------------------------------------------ persistence

    private void load() {
        myId = sp.getString("id", "");
        if (myId.isEmpty()) {
            myId = genId();
            sp.edit().putString("id", myId).apply();
        }
        myName = sp.getString("name", "Слушатель");
        linkedSpotifyId = sp.getString("linked_sp_id", "");
        linkedSpotifyName = sp.getString("linked_sp_name", "");
        lastCloudSyncMs = sp.getLong("cloud_sync_ms", 0);
        if (!linkedSpotifyId.isEmpty()) {
            try { cloudTopic = PREFIX + "acct/" + BackupManager.cloudKey(linkedSpotifyId); } catch (Throwable ignored) { cloudTopic = ""; }
        } else {
            cloudTopic = "";
        }
        try {
            JSONArray a = new JSONArray(sp.getString("friends", "[]"));
            for (int i = 0; i < a.length(); i++) {
                JSONObject o = a.optJSONObject(i);
                if (o == null) continue;
                Friend f = new Friend();
                f.id = o.optString("id", "");
                f.name = o.optString("name", "");
                f.addedAt = o.optLong("addedAt", 0);
                if (!f.id.isEmpty()) friends.add(f);
            }
            JSONArray rq = new JSONArray(sp.getString("requests", "[]"));
            for (int i = 0; i < rq.length(); i++) {
                JSONObject o = rq.optJSONObject(i);
                if (o == null) continue;
                Request r = new Request();
                r.id = o.optString("id", "");
                r.name = o.optString("name", "");
                r.ts = o.optLong("ts", 0);
                if (!r.id.isEmpty()) requests.add(r);
            }
            JSONArray og = new JSONArray(sp.getString("outgoing", "[]"));
            for (int i = 0; i < og.length(); i++) outgoing.add(og.optString(i, ""));
            JSONArray ib = new JSONArray(sp.getString("inbox", "[]"));
            for (int i = 0; i < ib.length(); i++) {
                JSONObject o = ib.optJSONObject(i);
                if (o == null) continue;
                InboxItem it = new InboxItem();
                it.id = o.optString("id", "");
                it.kind = o.optString("kind", "");
                it.from = o.optString("from", "");
                it.fromName = o.optString("fromName", "");
                it.ts = o.optLong("ts", 0);
                JSONObject tj = o.optJSONObject("track");
                if (tj != null) it.track = Track.fromJson(tj);
                it.name = o.optString("name", "");
                JSONArray ta = o.optJSONArray("tracks");
                if (ta != null) it.tracks = Track.listFromJson(ta);
                it.roomCode = o.optString("roomCode", "");
                it.hostId = o.optString("hostId", "");
                inbox.add(it);
            }
            JSONObject rj = new JSONObject(sp.getString("room", "{}"));
            if (rj.length() > 0) {
                RoomInfo r = new RoomInfo();
                r.code = rj.optString("code", "");
                r.hostId = rj.optString("hostId", "");
                r.hostName = rj.optString("hostName", "");
                r.role = rj.optString("role", "");
                if (!r.code.isEmpty()) room = r;
            }
        } catch (Throwable t) {
            Log.w(TAG, "social load: " + t);
        }
    }

    private void save() {
        try {
            JSONArray a = new JSONArray();
            for (Friend f : friends) {
                JSONObject o = new JSONObject();
                o.put("id", f.id);
                o.put("name", f.name == null ? "" : f.name);
                o.put("addedAt", f.addedAt);
                a.put(o);
            }
            JSONArray rq = new JSONArray();
            for (Request r : requests) {
                JSONObject o = new JSONObject();
                o.put("id", r.id);
                o.put("name", r.name == null ? "" : r.name);
                o.put("ts", r.ts);
                rq.put(o);
            }
            JSONArray og = new JSONArray();
            for (String s : outgoing) og.put(s);
            JSONArray ib = new JSONArray();
            for (InboxItem it : inbox) {
                JSONObject o = new JSONObject();
                o.put("id", it.id);
                o.put("kind", it.kind);
                o.put("from", it.from);
                o.put("fromName", it.fromName == null ? "" : it.fromName);
                o.put("ts", it.ts);
                if (it.track != null) o.put("track", it.track.toJson());
                o.put("name", it.name == null ? "" : it.name);
                if (it.tracks != null) o.put("tracks", Track.listToJson(it.tracks));
                o.put("roomCode", it.roomCode == null ? "" : it.roomCode);
                o.put("hostId", it.hostId == null ? "" : it.hostId);
                ib.put(o);
            }
            JSONObject rj = new JSONObject();
            RoomInfo r = room;
            if (r != null) {
                rj.put("code", r.code);
                rj.put("hostId", r.hostId);
                rj.put("hostName", r.hostName == null ? "" : r.hostName);
                rj.put("role", r.role);
            }
            sp.edit().putString("friends", a.toString())
                    .putString("requests", rq.toString())
                    .putString("outgoing", og.toString())
                    .putString("inbox", ib.toString())
                    .putString("room", rj.toString())
                    .putString("name", myName == null ? "" : myName)
                    .apply();
        } catch (Throwable t) {
            Log.w(TAG, "social save: " + t);
        }
    }

    private static String genId() {
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < 8; i++) b.append(ALPHABET.charAt(ThreadLocalRandom.current().nextInt(ALPHABET.length())));
        return b.toString();
    }

    // ------------------------------------------------------------ getters

    public String myId() { return myId; }
    public String myName() { return myName == null || myName.isEmpty() ? "Слушатель" : myName; }

    public void setName(String name) {
        String n = name == null ? "" : name.trim();
        if (n.length() > 24) n = n.substring(0, 24);
        if (n.isEmpty()) return;
        myName = n;
        save();
        lastPresenceKey = "";
        if (room != null && "host".equals(room.role)) { room.hostName = myName; lastRoomCode = ""; }
        publishProfile();
        scheduleCloudSync();
        fireChanged();
    }

    // ------------------------------------------------------------ привязка аккаунта к Spotify (облако MQTT + AES)

    public boolean isSpotifyLinked() { return linkedSpotifyId != null && !linkedSpotifyId.isEmpty(); }
    public String linkedSpotifyId() { return linkedSpotifyId == null ? "" : linkedSpotifyId; }
    public String linkedSpotifyName() { return linkedSpotifyName == null ? "" : linkedSpotifyName; }
    public long lastCloudSyncMs() { return lastCloudSyncMs; }

    /** Привязать профиль SpicyPlayer к аккаунту Spotify и проверить облачный бэкап. */
    public void linkSpotifyAccount(String spId, String spName) {
        if (spId == null || spId.trim().isEmpty()) return;
        final String cleanId = spId.trim();
        final String cleanName = spName == null ? "" : spName.trim();
        boolean changed = !cleanId.equals(linkedSpotifyId) || (!cleanName.isEmpty() && !cleanName.equals(linkedSpotifyName));
        linkedSpotifyId = cleanId;
        if (!cleanName.isEmpty()) linkedSpotifyName = cleanName;
        sp.edit()
                .putString("linked_sp_id", linkedSpotifyId)
                .putString("linked_sp_name", linkedSpotifyName)
                .apply();
        try {
            cloudTopic = PREFIX + "acct/" + BackupManager.cloudKey(linkedSpotifyId);
        } catch (Throwable e) {
            Log.w(TAG, "cloudKey: " + e);
            return;
        }
        if (changed) {
            cloudGotRetained = false;
            cloudChecked = false;
            fireChanged();
        }
        if (!cloudChecked && mqtt != null) {
            mqtt.subscribe(cloudTopic);
            main.removeCallbacks(cloudCheckTimeoutTask);
            main.postDelayed(cloudCheckTimeoutTask, 6000);
        }
    }

    public void unlinkSpotifyAccount() {
        main.removeCallbacks(cloudPushTask);
        main.removeCallbacks(cloudCheckTimeoutTask);
        if (!cloudTopic.isEmpty() && mqtt != null) {
            try { mqtt.unsubscribe(cloudTopic); } catch (Throwable ignored) {}
        }
        linkedSpotifyId = "";
        linkedSpotifyName = "";
        cloudTopic = "";
        cloudGotRetained = false;
        cloudChecked = false;
        sp.edit().remove("linked_sp_id").remove("linked_sp_name").remove("cloud_prompted_id").apply();
        fireChanged();
    }

    public void syncCloudNow() {
        if (!isSpotifyLinked()) {
            fireToast("Сначала войди в Spotify");
            return;
        }
        main.removeCallbacks(cloudPushTask);
        pushCloudBackupNow();
        fireToast("Профиль сохранён в облако Spotify");
    }

    public void scheduleCloudSync() {
        if (!isSpotifyLinked()) return;
        main.removeCallbacks(cloudPushTask);
        main.postDelayed(cloudPushTask, 4500);
    }

    private void onCloudCheckTimeout() {
        if (cloudChecked || !isSpotifyLinked()) return;
        cloudChecked = true;
        if (!cloudGotRetained) {
            pushCloudBackupNow();
        }
    }

    private void pushCloudBackupNow() {
        if (!isSpotifyLinked() || cloudTopic.isEmpty() || !connected) return;
        final String spId = linkedSpotifyId;
        final String topic = cloudTopic;
        new Thread(() -> {
            try {
                String json = BackupManager.buildJson(app, true).toString();
                String enc = BackupManager.encryptCloud(json, spId);
                if (enc.length() > 220_000) {
                    Log.w(TAG, "cloud backup too large: " + enc.length());
                    return;
                }
                publish(topic, enc, true);
                lastCloudSyncMs = System.currentTimeMillis();
                sp.edit().putLong("cloud_sync_ms", lastCloudSyncMs).apply();
                Log.i(TAG, "cloud backup pushed: " + enc.length() + " bytes");
                fireChanged();
            } catch (Throwable e) {
                Log.w(TAG, "cloud backup push: " + e);
            }
        }, "sp-cloud-push").start();
    }

    private void handleCloudAccount(String payload) {
        if (!isSpotifyLinked() || payload == null || payload.isEmpty()) return;
        cloudGotRetained = true;
        cloudChecked = true;
        main.removeCallbacks(cloudCheckTimeoutTask);
        final String spId = linkedSpotifyId;
        new Thread(() -> {
            try {
                final String raw = BackupManager.decryptCloud(payload, spId);
                final JSONObject root = new JSONObject(raw);
                JSONObject sj = root.optJSONObject("social");
                final String cloudId = sj == null ? "" : normalizeId(sj.optString("id", ""));
                final String cloudName = sj == null ? "" : sj.optString("name", "Слушатель");
                final int cloudFriends = (sj != null && sj.optJSONArray("friends") != null) ? sj.optJSONArray("friends").length() : 0;
                final int cloudPls = root.optJSONArray("playlists") != null ? root.optJSONArray("playlists").length() : 0;
                final int cloudLiked = (root.optJSONObject("store") != null && root.optJSONObject("store").optJSONArray("liked") != null)
                        ? root.optJSONObject("store").optJSONArray("liked").length() : 0;
                if (cloudId.isEmpty() || cloudId.equals(myId)) return;

                boolean localFresh;
                synchronized (Social.this) {
                    localFresh = friends.isEmpty()
                            && UserPlaylists.getAll(app).isEmpty()
                            && Store.getLiked(app).isEmpty()
                            && "Слушатель".equals(myName());
                }
                if (localFresh && (cloudFriends > 0 || cloudPls > 0 || cloudLiked > 0 || !"Слушатель".equals(cloudName))) {
                    final BackupManager.RestoreResult res = BackupManager.restoreFromJson(app, raw);
                    main.post(() -> {
                        MainActivity a = actRef.get();
                        String msg = "Профиль восстановлен из Spotify: " + res.name
                                + " (" + res.friends + " др., " + res.playlists + " плейл.)";
                        fireToast(msg);
                        if (a != null && !a.isFinishing() && !a.isDestroyed()) a.recreate();
                    });
                    return;
                }
                if (cloudId.equals(sp.getString("cloud_prompted_id", ""))) return;
                sp.edit().putString("cloud_prompted_id", cloudId).apply();
                main.post(() -> {
                    MainActivity a = actRef.get();
                    if (a == null || a.isFinishing() || a.isDestroyed()) return;
                    new android.app.AlertDialog.Builder(a)
                            .setTitle("Найден профиль в Spotify")
                            .setMessage("К этому аккаунту Spotify уже привязан профиль SpicyPlayer:\n"
                                    + cloudName + " (" + formatId(cloudId) + ")\n"
                                    + "Друзей: " + cloudFriends + " · Плейлистов: " + cloudPls + " · Лайков: " + cloudLiked
                                    + "\n\nВосстановить его на этом устройстве?")
                            .setPositiveButton("Восстановить", (d, w) -> new Thread(() -> {
                                try {
                                    final BackupManager.RestoreResult res = BackupManager.restoreFromJson(app, raw);
                                    main.post(() -> {
                                        fireToast("Восстановлен профиль: " + res.name);
                                        if (!a.isFinishing() && !a.isDestroyed()) a.recreate();
                                    });
                                } catch (Throwable e) {
                                    fireToast("Ошибка восстановления: " + e.getMessage());
                                }
                            }, "sp-cloud-restore").start())
                            .setNegativeButton("Оставить текущий", (d, w) -> pushCloudBackupNow())
                            .show();
                });
            } catch (Throwable e) {
                Log.w(TAG, "cloud account handle: " + e);
            }
        }, "sp-cloud-pull").start();
    }

    public synchronized List<Friend> friends() { return new ArrayList<>(friends); }

    public synchronized List<Request> requests() { return new ArrayList<>(requests); }

    public synchronized List<InboxItem> inbox() { return new ArrayList<>(inbox); }

    public synchronized List<String> outgoing() { return new ArrayList<>(outgoing); }

    public synchronized boolean isOutgoing(String id) { return outgoing.contains(id); }

    public synchronized RoomInfo room() {
        if (room == null) return null;
        RoomInfo r = new RoomInfo();
        r.code = room.code; r.hostId = room.hostId; r.hostName = room.hostName; r.role = room.role;
        return r;
    }

    public synchronized RoomState roomState() { return roomState; }

    /** Участники моей группы (у хоста — живые, у гостя — из состояния хоста). */
    public synchronized List<Member> members() {
        RoomInfo r = room;
        if (r != null && "guest".equals(r.role) && roomState != null) return new ArrayList<>(roomState.members);
        return new ArrayList<>(members);
    }

    public boolean isHost() { RoomInfo r = room; return r != null && "host".equals(r.role); }
    public boolean isGuest() { RoomInfo r = room; return r != null && "guest".equals(r.role); }

    // ------------------------------------------------------------ friends

    private void sendFriendRequestPacket(String id) {
        try {
            JSONObject o = new JSONObject();
            o.put("type", "req");
            o.put("from", myId);
            o.put("name", myName());
            o.put("ts", System.currentTimeMillis());
            String json = o.toString();
            // Retained-ящик для доставки даже если друг сейчас оффлайн
            publish(PREFIX + "req/" + id + "/" + myId, json, true);
            // Обратная совместимость со старыми клиентами v2.0.0
            publish(PREFIX + "u/" + id + "/in", json, false);
        } catch (Throwable t) {
            Log.w(TAG, "sendFriendRequestPacket: " + t);
        }
    }

    public void addFriend(String rawId) {
        String id = normalizeId(rawId);
        if (id.length() != 8) { fireToast("ID друга — 8 символов, например ABCD-EFGH"); return; }
        if (id.equals(myId)) { fireToast("Это твой собственный ID"); return; }
        synchronized (this) {
            for (Friend f : friends) if (f.id.equals(id)) { fireToast("Уже в друзьях"); return; }
            if (!outgoing.contains(id)) outgoing.add(id);
        }
        save();
        if (connected) {
            sendFriendRequestPacket(id);
            fireToast("Заявка отправлена: " + formatId(id));
        } else {
            fireToast("Нет связи с сервером — заявка сохранена и уйдёт при подключении");
        }
        fireChanged();
    }

    public void resendOutgoing(String rawId) {
        String id = normalizeId(rawId);
        if (id.length() != 8) return;
        if (connected) {
            sendFriendRequestPacket(id);
            fireToast("Заявка отправлена повторно: " + formatId(id));
        } else {
            fireToast("Нет связи с сервером друзей — переподключение…");
        }
    }

    public void cancelOutgoing(String rawId) {
        String id = normalizeId(rawId);
        synchronized (this) { outgoing.remove(id); }
        save();
        publish(PREFIX + "req/" + id + "/" + myId, "", true);
        fireChanged();
    }

    public void accept(Request r) {
        if (r == null) return;
        synchronized (this) {
            requests.removeIf(x -> x.id.equals(r.id));
            outgoing.remove(r.id);
            boolean have = false;
            for (Friend f : friends) if (f.id.equals(r.id)) { have = true; f.name = r.name; break; }
            if (!have) {
                Friend f = new Friend();
                f.id = r.id;
                f.name = r.name;
                f.addedAt = System.currentTimeMillis();
                friends.add(f);
            }
        }
        save();
        subscribePresence(r.id);
        // Очищаем входящую retained-заявку и подтверждаем (и retained, и legacy)
        publish(PREFIX + "req/" + myId + "/" + r.id, "", true);
        try {
            JSONObject o = new JSONObject();
            o.put("type", "acc");
            o.put("from", myId);
            o.put("name", myName());
            o.put("ts", System.currentTimeMillis());
            String json = o.toString();
            publish(PREFIX + "acc/" + r.id + "/" + myId, json, true);
            publish(PREFIX + "u/" + r.id + "/in", json, false);
        } catch (Throwable ignored) {}
        fireToast("Теперь вы друзья: " + (r.name == null || r.name.isEmpty() ? formatId(r.id) : r.name));
        scheduleCloudSync();
        fireChanged();
    }

    public void decline(Request r) {
        if (r == null) return;
        synchronized (this) { requests.removeIf(x -> x.id.equals(r.id)); }
        save();
        publish(PREFIX + "req/" + myId + "/" + r.id, "", true);
        try {
            JSONObject o = new JSONObject();
            o.put("type", "decline");
            o.put("from", myId);
            publish(PREFIX + "u/" + r.id + "/in", o.toString(), false);
        } catch (Throwable ignored) {}
        fireChanged();
    }

    public void removeFriend(String id) {
        if (id == null) return;
        synchronized (this) { friends.removeIf(f -> f.id.equals(id)); }
        save();
        if (mqtt != null) {
            mqtt.unsubscribe(PREFIX + "p/" + id);
            mqtt.unsubscribe(PREFIX + "prof/" + id);
        }
        scheduleCloudSync();
        fireChanged();
    }

    private void subscribePresence(String id) {
        if (mqtt != null) {
            mqtt.subscribe(PREFIX + "p/" + id);
            mqtt.subscribe(PREFIX + "prof/" + id);
        }
    }

    // ------------------------------------------------------------ приватность, профиль и Blend

    public boolean isShowPlaylists() { return sp.getBoolean("priv_playlists", true); }
    public boolean isShowTaste() { return sp.getBoolean("priv_taste", true); }
    public boolean isShowNowPlaying() { return sp.getBoolean("priv_now", true); }

    public void setShowPlaylists(boolean v) {
        sp.edit().putBoolean("priv_playlists", v).apply();
        publishProfile();
        scheduleCloudSync();
        fireChanged();
    }

    public void setShowTaste(boolean v) {
        sp.edit().putBoolean("priv_taste", v).apply();
        publishProfile();
        scheduleCloudSync();
        fireChanged();
    }

    public void setShowNowPlaying(boolean v) {
        sp.edit().putBoolean("priv_now", v).apply();
        lastPresenceKey = "";
        scheduleCloudSync();
        fireChanged();
    }

    public int myAvatarColor() {
        int idx = sp.getInt("avatar_color_idx", 0);
        return AVATAR_COLORS[Math.abs(idx) % AVATAR_COLORS.length];
    }

    private static String encodeAvatarBase64(Context app) {
        try {
            java.io.File f = new java.io.File(app.getFilesDir(), "profile_avatar.jpg");
            if (!f.exists() || f.length() == 0) return "";
            android.graphics.Bitmap raw = android.graphics.BitmapFactory.decodeFile(f.getAbsolutePath());
            if (raw == null) return "";
            android.graphics.Bitmap small = android.graphics.Bitmap.createScaledBitmap(raw, 128, 128, true);
            java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
            small.compress(android.graphics.Bitmap.CompressFormat.JPEG, 65, bos);
            if (small != raw) small.recycle();
            raw.recycle();
            byte[] bytes = bos.toByteArray();
            if (bytes.length == 0 || bytes.length > 48000) return "";
            return android.util.Base64.encodeToString(bytes, android.util.Base64.NO_WRAP);
        } catch (Throwable ignored) {
            return "";
        }
    }

    /** Публикует профиль пользователя (аватарку, вкусы, публичные плейлисты и треки для Blend) с учётом приватности. */
    public void publishProfile() {
        try {
            JSONObject o = new JSONObject();
            o.put("n", myName());
            o.put("ts", System.currentTimeMillis());
            o.put("ac", myAvatarColor());
            o.put("av", encodeAvatarBase64(app));
            boolean st = isShowTaste();
            boolean spl = isShowPlaylists();
            o.put("st", st);
            o.put("spl", spl);
            JSONArray ta = new JSONArray();
            if (st) {
                for (String a : TasteProfile.topArtistNames(app, 8)) ta.put(a);
            }
            o.put("artists", ta);
            JSONArray pls = new JSONArray();
            if (spl) {
                int cnt = 0;
                for (UserPlaylists.Playlist p : UserPlaylists.getAll(app)) {
                    if (cnt >= 6) break;
                    JSONObject po = new JSONObject();
                    po.put("id", p.id);
                    po.put("name", p.name);
                    po.put("blend", p.isBlend);
                    List<Track> lim = p.tracks.size() > 25 ? new ArrayList<>(p.tracks.subList(0, 25)) : p.tracks;
                    po.put("tracks", Track.listToJson(lim));
                    pls.put(po);
                    cnt++;
                }
            }
            o.put("playlists", pls);
            // треки для Blend (если вкусы открыты)
            List<Track> sig = st ? TasteProfile.signatureTracks(app, 20) : new ArrayList<>();
            o.put("sig", Track.listToJson(sig));
            publish(PREFIX + "prof/" + myId, o.toString(), true);
        } catch (Throwable e) {
            Log.w(TAG, "publishProfile: " + e);
        }
    }

    /**
     * Создаёт Blend-микс («как в Spotify») между тобой и другом:
     * считает % музыкальной совместимости, ставит общих артистов/треки первыми, чередует ваши треки 50/50.
     */
    public UserPlaylists.Playlist buildBlend(Friend f) {
        if (f == null) return null;
        List<Track> mine = TasteProfile.signatureTracks(app, 25);
        List<Track> theirs = new ArrayList<>();
        if (f.profile != null && !f.profile.signatureTracks.isEmpty()) {
            theirs.addAll(f.profile.signatureTracks);
        } else if (f.profile != null) {
            for (UserPlaylists.Playlist p : f.profile.playlists) theirs.addAll(p.tracks);
        }
        if (f.presence != null && f.presence.track != null) {
            theirs.add(0, f.presence.track);
        }

        java.util.Set<String> myArtists = new java.util.HashSet<>();
        for (String a : TasteProfile.topArtistNames(app, 12)) myArtists.add(a.toLowerCase());
        for (Track t : mine) if (t.artistMain() != null) myArtists.add(t.artistMain().toLowerCase());

        java.util.Set<String> theirArtists = new java.util.HashSet<>();
        if (f.profile != null) {
            for (String a : f.profile.topArtists) theirArtists.add(a.toLowerCase());
        }
        for (Track t : theirs) if (t.artistMain() != null) theirArtists.add(t.artistMain().toLowerCase());

        int commonArt = 0;
        for (String a : myArtists) if (theirArtists.contains(a)) commonArt++;
        int denom = Math.max(1, Math.min(myArtists.size(), theirArtists.size()));
        int pct = theirArtists.isEmpty() ? 55 : Math.min(99, Math.max(25, 35 + Math.round(65f * commonArt / denom)));

        List<Track> mix = new ArrayList<>();
        java.util.Set<String> seen = new java.util.HashSet<>();
        // сначала общие треки / треки общих артистов
        for (Track t : theirs) {
            if (t == null || t.id == null || seen.contains(t.id)) continue;
            if (t.artistMain() != null && myArtists.contains(t.artistMain().toLowerCase())) {
                seen.add(t.id);
                mix.add(t);
            }
        }
        // чередуем 50/50
        int i = 0, j = 0;
        while (mix.size() < 30 && (i < mine.size() || j < theirs.size())) {
            while (i < mine.size()) {
                Track t = mine.get(i++);
                if (t != null && t.id != null && !seen.contains(t.id)) { seen.add(t.id); mix.add(t); break; }
            }
            while (j < theirs.size()) {
                Track t = theirs.get(j++);
                if (t != null && t.id != null && !seen.contains(t.id)) { seen.add(t.id); mix.add(t); break; }
            }
        }
        if (mix.isEmpty()) return null;

        String fName = (f.name == null || f.name.isEmpty()) ? formatId(f.id) : f.name;
        UserPlaylists.Playlist pl = new UserPlaylists.Playlist();
        pl.id = "blend_" + f.id.toLowerCase();
        pl.name = "Blend: " + myName() + " + " + fName;
        pl.description = "Совпадение вкусов " + pct + "% · микс для двоих";
        pl.isBlend = true;
        pl.blendMatchPct = pct;
        pl.tracks.addAll(mix);
        return UserPlaylists.saveOrUpdate(app, pl);
    }

    // ------------------------------------------------------------ sending

    public boolean sendTrack(String friendId, Track t) {
        if (friendId == null || t == null || t.id == null || t.id.isEmpty()) return false;
        try {
            JSONObject o = new JSONObject();
            o.put("type", "track");
            o.put("from", myId);
            o.put("name", myName());
            o.put("track", t.toJson());
            publish(PREFIX + "u/" + friendId + "/in", o.toString(), false);
            return true;
        } catch (Throwable e) {
            Log.w(TAG, "sendTrack: " + e);
            return false;
        }
    }

    public boolean sendPlaylist(String friendId, String name, List<Track> tracks) {
        if (friendId == null || tracks == null || tracks.isEmpty()) return false;
        try {
            JSONObject o = new JSONObject();
            o.put("type", "playlist");
            o.put("from", myId);
            o.put("name", myName());
            o.put("plName", name == null ? "Плейлист" : name);
            List<Track> lim = tracks.size() > 100 ? new ArrayList<>(tracks.subList(0, 100)) : tracks;
            o.put("tracks", Track.listToJson(lim));
            publish(PREFIX + "u/" + friendId + "/in", o.toString(), false);
            return true;
        } catch (Throwable e) {
            Log.w(TAG, "sendPlaylist: " + e);
            return false;
        }
    }

    /** Пригласить друга в группу. Если группы ещё нет — она создаётся автоматически. */
    public boolean inviteToGroup(String friendId) {
        if (friendId == null || friendId.isEmpty()) return false;
        RoomInfo r = room;
        if (r != null && "guest".equals(r.role)) {
            fireToast("Ты уже в группе — выйди из неё, чтобы приглашать друзей");
            return false;
        }
        if (r == null) startGroup();
        r = room;
        if (r == null || !"host".equals(r.role)) return false;
        try {
            JSONObject o = new JSONObject();
            o.put("type", "room");
            o.put("from", myId);
            o.put("name", myName());
            o.put("code", r.code);
            o.put("roomName", groupTitle());
            publish(PREFIX + "u/" + friendId + "/in", o.toString(), false);
            return true;
        } catch (Throwable e) {
            Log.w(TAG, "inviteToGroup: " + e);
            return false;
        }
    }

    public String groupTitle() { return myName() + " · слушаем вместе"; }

    /** Гость сообщает хосту, что он в группе (join — вход и heartbeat, left — выход). */
    private void sendJoin(String type) {
        RoomInfo r = room;
        if (r == null || !"guest".equals(r.role) || r.hostId.isEmpty()) return;
        try {
            JSONObject o = new JSONObject();
            o.put("type", type);
            o.put("from", myId);
            o.put("name", myName());
            o.put("code", r.code);
            publish(PREFIX + "u/" + r.hostId + "/in", o.toString(), false);
        } catch (Throwable e) {
            Log.w(TAG, "sendJoin: " + e);
        }
    }

    // ------------------------------------------------------------ group (временная сессия)

    public void startGroup() {
        RoomInfo r = new RoomInfo();
        r.code = genCode();
        r.hostId = myId;
        r.hostName = myName();
        r.role = "host";
        synchronized (this) {
            room = r;
            roomState = null;
            members.clear();
        }
        lastRoomCode = "";
        lastRoomTrackId = "";
        lastRoomAt = 0;
        save();
        PlayerService s = PlayerService.instance;
        publishRoom(s, s != null ? s.track : null, s != null && s.playing, s != null ? s.positionMs() : 0, System.currentTimeMillis());
        fireToast("Группа создана — пригласи друзей из списка");
        fireChanged();
    }

    /** Войти в группу по приглашению (код приходит от хоста, руками его вводить не нужно). */
    public void joinGroup(String rawCode, String hostId, String hostName) {
        String code = normalizeId(rawCode);
        if (code.length() < 4) { fireToast("Неверное приглашение"); return; }
        RoomInfo cur = room;
        if (cur != null) {
            if ("host".equals(cur.role)) { fireToast("Сначала закрой свою группу"); return; }
            if (cur.code.equals(code)) { fireToast("Ты уже в этой группе"); return; }
            leaveGroup(); // выходим из чужой группы, если были в ней
        }
        RoomInfo r = new RoomInfo();
        r.code = code;
        r.hostId = hostId == null ? "" : hostId;
        r.hostName = hostName == null ? "" : hostName;
        r.role = "guest";
        synchronized (this) {
            room = r;
            roomState = null;
            members.clear();
        }
        lastGuestPlayId = "";
        lastGuestPlayAt = 0;
        synchronized (offsetSamples) { offsetCount = 0; offsetIdx = 0; clockOffsetMs = 0; }
        save();
        if (mqtt != null) mqtt.subscribe(PREFIX + "r/" + code);
        lastJoinSentAt = System.currentTimeMillis();
        sendJoin("join");
        fireToast("Входим в группу…");
        fireChanged();
    }

    public void leaveGroup() {
        RoomInfo r;
        synchronized (this) { r = room; room = null; roomState = null; members.clear(); }
        if (r != null) {
            if ("host".equals(r.role)) {
                publish(PREFIX + "r/" + r.code, "", true); // очистить retained-состояние — гости выйдут сами
            } else {
                if (!r.hostId.isEmpty()) {
                    try {
                        JSONObject o = new JSONObject();
                        o.put("type", "left");
                        o.put("from", myId);
                        o.put("name", myName());
                        o.put("code", r.code);
                        publish(PREFIX + "u/" + r.hostId + "/in", o.toString(), false);
                    } catch (Throwable e) {
                        Log.w(TAG, "sendLeft: " + e);
                    }
                }
                if (mqtt != null) mqtt.unsubscribe(PREFIX + "r/" + r.code);
            }
        }
        lastRoomCode = "";
        lastRoomTrackId = "";
        lastPresenceKey = "";
        save();
        fireChanged();
    }

    private static String genCode() {
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < 5; i++) b.append(ALPHABET.charAt(ThreadLocalRandom.current().nextInt(ALPHABET.length())));
        return b.toString();
    }

    private String roomCodeNow() {
        RoomInfo r = room;
        return r == null ? "" : r.code;
    }

    public void sendCtl(String act, long pos) {
        RoomInfo r = room;
        if (r == null || !"guest".equals(r.role) || r.hostId.isEmpty()) return;
        try {
            JSONObject o = new JSONObject();
            o.put("type", "ctl");
            o.put("from", myId);
            o.put("name", myName());
            o.put("code", r.code);
            o.put("act", act);
            o.put("pos", pos);
            publish(PREFIX + "u/" + r.hostId + "/in", o.toString(), false);
        } catch (Throwable e) {
            Log.w(TAG, "sendCtl: " + e);
        }
    }

    // ------------------------------------------------------------ presence / room publish

    private void publish(String topic, String payload, boolean retain) {
        Mqtt m = mqtt;
        if (m != null) m.publish(topic, payload, retain);
    }

    private void publishPresence(Track t, boolean playing, long pos) {
        try {
            boolean showNow = isShowNowPlaying();
            JSONObject o = new JSONObject();
            o.put("n", myName());
            o.put("t", (!showNow || t == null) ? JSONObject.NULL : t.toJson());
            o.put("p", showNow && playing);
            o.put("pos", showNow ? pos : 0);
            o.put("ts", System.currentTimeMillis());
            o.put("room", roomCodeNow());
            publish(PREFIX + "p/" + myId, o.toString(), true);
        } catch (Throwable e) {
            Log.w(TAG, "presence: " + e);
        }
    }

    private void publishRoom(PlayerService s, Track t, boolean playing, long pos, long now) {
        RoomInfo r = room;
        if (r == null || !"host".equals(r.role)) return;
        try {
            roomSeq = Math.max(roomSeq + 1, now);
            JSONObject o = new JSONObject();
            o.put("h", myId);
            o.put("n", myName());
            o.put("code", r.code);
            o.put("seq", roomSeq);
            o.put("t", t == null ? JSONObject.NULL : t.toJson());
            o.put("p", playing);
            o.put("pos", pos);
            o.put("ts", now);
            // Передаём контекст очереди: до 5 предыдущих + текущий + до 14 следующих треков
            if (s != null && s.queue != null && !s.queue.isEmpty()) {
                int qn = s.queue.size();
                int curIdx = Math.max(0, Math.min(s.index, qn - 1));
                int back = Math.min(5, curIdx);
                int start = curIdx - back;
                int count = Math.min(20, qn - start);
                List<Track> slice = new ArrayList<>(count);
                for (int i = 0; i < count; i++) {
                    slice.add(s.queue.get(start + i));
                }
                o.put("q", Track.listToJson(slice));
                o.put("qi", back);
            }
            JSONArray ma = new JSONArray();
            List<Member> ms;
            synchronized (this) { ms = new ArrayList<>(members); }
            for (Member m : ms) {
                if (!m.online()) continue;
                JSONObject mo = new JSONObject();
                mo.put("id", m.id);
                mo.put("n", m.name == null ? "" : m.name);
                ma.put(mo);
            }
            o.put("m", ma);
            publish(PREFIX + "r/" + r.code, o.toString(), true);
            lastRoomTrackId = t == null ? "" : t.id;
            lastRoomCode = r.code;
            lastRoomPlaying = playing;
            lastRoomPos = pos;
            lastRoomAt = now;
        } catch (Throwable e) {
            Log.w(TAG, "publishRoom: " + e);
        }
    }

    /** Мгновенное уведомление от PlayerService: хост сразу пушит новое состояние комнаты (без ожидания 500мс тика). */
    public void onLocalPlayerEvent(PlayerService s) {
        if (!started || !isHost()) return;
        main.post(() -> {
            if (roomPubPending || !isHost()) return;
            roomPubPending = true;
            main.postDelayed(() -> {
                roomPubPending = false;
                if (!isHost()) return;
                PlayerService ps = s != null ? s : PlayerService.instance;
                long now = System.currentTimeMillis();
                publishRoom(ps, ps != null ? ps.track : null, ps != null && ps.playing,
                        ps != null ? ps.positionMs() : 0, now);
            }, 30);
        });
    }

    private void syncGuestNow() {
        if (!started || !isGuest()) return;
        PlayerService ps = PlayerService.instance;
        syncGuest(ps, ps != null ? ps.track : null, System.currentTimeMillis());
    }

    /** Вызывается из MainActivity.tick каждые 500 мс. */
    public void tick(PlayerService s) {
        if (!started) return;
        long now = System.currentTimeMillis();
        Track t = s != null ? s.track : null;
        boolean playing = s != null && s.playing;
        long pos = s != null ? s.positionMs() : 0;

        String key = (t == null ? "-" : t.id) + "|" + playing + "|" + roomCodeNow();
        if (!key.equals(lastPresenceKey) || now - lastPresenceAt > 4000) {
            lastPresenceKey = key;
            lastPresenceAt = now;
            publishPresence(t, playing, pos);
        }

        RoomInfo r = room;
        if (r != null && "host".equals(r.role)) {
            String tid = t == null ? "" : t.id;
            boolean changed = !tid.equals(lastRoomTrackId) || playing != lastRoomPlaying || !r.code.equals(lastRoomCode);
            boolean drift = false;
            if (!changed && playing && lastRoomAt > 0) {
                long expected = lastRoomPos + (now - lastRoomAt);
                if (Math.abs(pos - expected) > 1500) drift = true;
            }
            if (changed || drift || now - lastRoomAt > 2000) {
                publishRoom(s, t, playing, pos, now);
            }
            // выбывшие участники (закрыли приложение, вышли из группы)
            boolean pruned = false;
            synchronized (this) {
                for (Iterator<Member> it = members.iterator(); it.hasNext();) {
                    if (!it.next().online()) { it.remove(); pruned = true; }
                }
            }
            if (pruned) fireChanged();
        } else if (r != null && "guest".equals(r.role)) {
            if (now - lastJoinSentAt > 10000) {   // heartbeat: хост держит список участников
                lastJoinSentAt = now;
                sendJoin("join");
            }
            syncGuest(s, t, now);
        }
    }

    private void recordClockOffset(long hostTs, long receivedAt) {
        if (hostTs <= 0) return;
        long sample = hostTs - receivedAt;
        synchronized (offsetSamples) {
            offsetSamples[offsetIdx] = sample;
            offsetIdx = (offsetIdx + 1) % offsetSamples.length;
            if (offsetCount < offsetSamples.length) offsetCount++;
            long[] tmp = new long[offsetCount];
            System.arraycopy(offsetSamples, 0, tmp, 0, offsetCount);
            java.util.Arrays.sort(tmp);
            clockOffsetMs = tmp[tmp.length / 2];
        }
    }

    private void syncGuest(PlayerService s, Track t, long now) {
        RoomState st = roomState;
        if (st == null || st.track == null) return;
        MainActivity a = actRef.get();
        if (a == null) return;
        // Компенсируем разницу системных часов между устройствами
        long hostNow = now + clockOffsetMs;
        long expected = st.posMs + (st.playing ? Math.max(0, hostNow - st.ts) : 0);
        long dur = st.track.durationMs > 0 ? st.track.durationMs : (s != null ? s.duration() : 0);
        if (dur > 0 && expected > dur) expected = dur;
        boolean sameTrack = s != null && t != null && st.track.id.equals(t.id);
        if (!sameTrack) {
            if (st.track.id.equals(lastGuestPlayId) && now - lastGuestPlayAt < 2500) return;
            lastGuestPlayId = st.track.id;
            lastGuestPlayAt = now;
            a.roomPlay(st.track, st.queue, st.queueIndex, expected, st.playing);
            return;
        }
        // Если трек ещё грузится — обновляем целевое состояние (pendingStartPaused) без инверсии
        if (s.preparing) {
            s.setPlaying(st.playing);
            return;
        }
        // Идемпотентный Play/Pause: никогда не используем toggle(), чтобы быстрые нажатия не инвертировались
        if (s.playing != st.playing) {
            a.roomSetPlaying(st.playing);
            long driftNow = Math.abs(s.positionMs() - expected);
            if (driftNow > 500) {
                lastGuestSeekAt = now;
                a.roomSeek(expected);
            }
            return;
        }
        // Точная подгонка позиции (раньше был лаг 2.5с / 3.5с)
        long drift = s.positionMs() - expected;
        long seekCooldown = st.playing ? 900 : 350;
        long seekThreshold = st.playing ? 700 : 350;
        if (Math.abs(drift) > seekThreshold && now - lastGuestSeekAt > seekCooldown) {
            lastGuestSeekAt = now;
            a.roomSeek(expected);
        }
    }

    // ------------------------------------------------------------ incoming

    private void handleMessage(String topic, String payload) {
        if (topic == null) return;
        try {
            if (topic.equals(PREFIX + "u/" + myId + "/in")) {
                handleInbox(payload);
            } else if (topic.startsWith(PREFIX + "req/" + myId + "/")) {
                String fromId = topic.substring((PREFIX + "req/" + myId + "/").length());
                if (payload == null || payload.isEmpty()) {
                    boolean rm;
                    synchronized (this) { rm = requests.removeIf(x -> x.id.equals(fromId)); }
                    if (rm) { save(); fireChanged(); }
                } else {
                    handleInbox(payload);
                }
            } else if (topic.startsWith(PREFIX + "acc/" + myId + "/")) {
                String fromId = topic.substring((PREFIX + "acc/" + myId + "/").length());
                if (payload != null && !payload.isEmpty()) {
                    handleInbox(payload);
                    publish(topic, "", true);
                    publish(PREFIX + "req/" + fromId + "/" + myId, "", true);
                }
            } else if (topic.startsWith(PREFIX + "p/")) {
                String id = topic.substring((PREFIX + "p/").length());
                handlePresence(id, payload);
            } else if (topic.startsWith(PREFIX + "prof/")) {
                String id = topic.substring((PREFIX + "prof/").length());
                handleProfile(id, payload);
            } else if (topic.startsWith(PREFIX + "r/")) {
                String code = topic.substring((PREFIX + "r/").length());
                handleRoomState(code, payload);
            } else if (topic.equals(PREFIX + "pc/" + myId + "/status")) {
                handlePcStatus(payload);
            } else if (!cloudTopic.isEmpty() && topic.equals(cloudTopic)) {
                handleCloudAccount(payload);
            }
        } catch (Throwable e) {
            Log.w(TAG, "social msg: " + e);
        }
    }

    private void handlePcStatus(String payload) {
        if (payload == null || payload.isEmpty()) return;
        PcStatus s = new PcStatus();
        try {
            JSONObject o = new JSONObject(payload);
            s.online = o.optBoolean("online", true);
            s.playing = o.optBoolean("playing", false);
            s.uri = o.optString("uri", "");
            s.title = o.optString("title", "");
            s.artist = o.optString("artist", "");
            s.posMs = o.optLong("pos", 0);
            s.ts = o.optLong("ts", 0);
            s.receivedAt = System.currentTimeMillis();
        } catch (Throwable e) {
            return;
        }
        pcStatus = s;
        fireChanged();
    }

    private void handlePresence(String id, String payload) {
        if (payload == null || payload.isEmpty()) return;
        Presence p = new Presence();
        try {
            JSONObject o = new JSONObject(payload);
            p.name = o.optString("n", "");
            JSONObject tj = o.optJSONObject("t");
            if (tj != null) p.track = Track.fromJson(tj);
            p.playing = o.optBoolean("p", false);
            p.posMs = o.optLong("pos", 0);
            p.ts = o.optLong("ts", 0);
            p.room = o.optString("room", "");
            p.receivedAt = System.currentTimeMillis();
        } catch (Throwable e) {
            return;
        }
        boolean changed = false;
        synchronized (this) {
            for (Friend f : friends) {
                if (f.id.equals(id)) {
                    f.presence = p;
                    if (p.name != null && !p.name.isEmpty() && !p.name.equals(f.name)) { f.name = p.name; changed = true; }
                    break;
                }
            }
        }
        if (changed) save();
        fireChanged();
    }

    private void handleProfile(String id, String payload) {
        if (payload == null || payload.isEmpty()) return;
        FriendProfile fp = new FriendProfile();
        try {
            JSONObject o = new JSONObject(payload);
            fp.name = o.optString("n", "");
            fp.updatedAt = o.optLong("ts", 0);
            fp.avatarColor = o.optInt("ac", 0);
            fp.avatarB64 = o.optString("av", "");
            if (!fp.avatarB64.isEmpty() && fp.avatarB64.length() < 90000) {
                try {
                    byte[] bytes = android.util.Base64.decode(fp.avatarB64, android.util.Base64.DEFAULT);
                    fp.avatarBmp = android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.length);
                } catch (Throwable ignored) {
                    fp.avatarBmp = null;
                }
            }
            fp.showTaste = o.optBoolean("st", true);
            fp.showPlaylists = o.optBoolean("spl", true);
            JSONArray ta = o.optJSONArray("artists");
            if (ta != null) {
                for (int i = 0; i < ta.length(); i++) {
                    String s = ta.optString(i, "");
                    if (!s.isEmpty()) fp.topArtists.add(s);
                }
            }
            JSONArray pls = o.optJSONArray("playlists");
            if (pls != null) {
                for (int i = 0; i < pls.length(); i++) {
                    JSONObject po = pls.optJSONObject(i);
                    if (po == null) continue;
                    UserPlaylists.Playlist pl = UserPlaylists.Playlist.fromJson(po);
                    fp.playlists.add(pl);
                }
            }
            JSONArray sig = o.optJSONArray("sig");
            if (sig != null) fp.signatureTracks.addAll(Track.listFromJson(sig));
        } catch (Throwable e) {
            return;
        }
        synchronized (this) {
            for (Friend f : friends) {
                if (f.id.equals(id)) {
                    f.profile = fp;
                    break;
                }
            }
        }
        fireChanged();
    }

    private void handleRoomState(String code, String payload) {
        RoomInfo r = room;
        if (r == null || !"guest".equals(r.role) || !r.code.equals(code)) return;
        if (payload == null || payload.isEmpty()) {
            // хост закрыл группу (очистил retained-состояние) — выходим
            synchronized (this) { roomState = null; }
            leaveGroup();
            fireToast("Хост закрыл группу");
            return;
        }
        RoomState st = new RoomState();
        try {
            JSONObject o = new JSONObject(payload);
            st.hostId = o.optString("h", "");
            st.hostName = o.optString("n", "");
            st.code = o.optString("code", code);
            st.seq = o.optLong("seq", 0);
            JSONObject tj = o.optJSONObject("t");
            if (tj != null) st.track = Track.fromJson(tj);
            st.playing = o.optBoolean("p", false);
            st.posMs = o.optLong("pos", 0);
            st.ts = o.optLong("ts", System.currentTimeMillis());
            st.receivedAt = System.currentTimeMillis();
            JSONArray qa = o.optJSONArray("q");
            if (qa != null) st.queue = Track.listFromJson(qa);
            st.queueIndex = o.optInt("qi", -1);
            JSONArray ma = o.optJSONArray("m");
            if (ma != null) {
                for (int i = 0; i < ma.length(); i++) {
                    JSONObject mo = ma.optJSONObject(i);
                    if (mo == null) continue;
                    Member m = new Member();
                    m.id = mo.optString("id", "");
                    m.name = mo.optString("n", "");
                    m.lastSeen = st.receivedAt;
                    if (!m.id.isEmpty() && !m.id.equals(myId)) st.members.add(m);
                }
            }
        } catch (Throwable e) {
            return;
        }
        boolean sendInitialJoin = false;
        synchronized (this) {
            if (room == null || !"guest".equals(room.role) || !code.equals(room.code)) return;
            // Игнорируем устаревшие пакеты, пришедшие не по порядку
            if (roomState != null && st.seq > 0 && roomState.seq > 0
                    && st.hostId.equals(roomState.hostId) && st.seq < roomState.seq) {
                return;
            }
            recordClockOffset(st.ts, st.receivedAt);
            roomState = st;
            String prevHost = room.hostId == null ? "" : room.hostId;
            if (st.hostId != null && !st.hostId.isEmpty()) {
                room.hostId = st.hostId;
                if (prevHost.isEmpty()) sendInitialJoin = true;
            }
            if (st.hostName != null && !st.hostName.isEmpty()) room.hostName = st.hostName;
        }
        if (sendInitialJoin) {
            lastJoinSentAt = System.currentTimeMillis();
            sendJoin("join");
        }
        // Мгновенно синхронизируем плеер гостя (не ждём 500мс тика)
        main.post(this::syncGuestNow);
        fireChanged();
    }

    private void handleInbox(String payload) {
        if (payload == null || payload.isEmpty()) return;
        JSONObject o;
        try { o = new JSONObject(payload); } catch (Throwable e) { return; }
        String type = o.optString("type", "");
        String from = o.optString("from", "");
        String fromName = o.optString("name", "");
        if (from.isEmpty() || from.equals(myId)) return;
        switch (type) {
            case "req": {
                boolean already = false;
                synchronized (this) {
                    for (Friend f : friends) if (f.id.equals(from)) { already = true; break; }
                    if (!already) {
                        boolean dup = false;
                        for (Request r : requests) if (r.id.equals(from)) { r.name = fromName; r.ts = System.currentTimeMillis(); dup = true; break; }
                        if (!dup) {
                            Request r = new Request();
                            r.id = from; r.name = fromName; r.ts = System.currentTimeMillis();
                            requests.add(0, r);
                        }
                    }
                }
                if (already) {
                    // уже друзья — подтверждаем, чтобы у собеседника закрылась заявка
                    try {
                        JSONObject a = new JSONObject();
                        a.put("type", "acc"); a.put("from", myId); a.put("name", myName());
                        publish(PREFIX + "u/" + from + "/in", a.toString(), false);
                    } catch (Throwable ignored) {}
                } else {
                    save();
                    String who = fromName.isEmpty() ? formatId(from) : fromName;
                    fireToast("Заявка в друзья: " + who);
                    notifySocial("Заявка в друзья", who + " хочет добавить тебя в друзья");
                }
                fireChanged();
                break;
            }
            case "acc": {
                boolean added = false;
                synchronized (this) {
                    outgoing.remove(from);
                    boolean have = false;
                    for (Friend f : friends) if (f.id.equals(from)) { have = true; if (fromName != null && !fromName.isEmpty()) f.name = fromName; break; }
                    if (!have) {
                        Friend f = new Friend();
                        f.id = from;
                        f.name = fromName;
                        f.addedAt = System.currentTimeMillis();
                        friends.add(f);
                        added = true;
                    }
                }
                save();
                subscribePresence(from);
                fireToast((fromName.isEmpty() ? formatId(from) : fromName) + " принял(а) заявку — теперь вы друзья");
                if (added) {
                    scheduleCloudSync();
                    fireChanged();
                }
                break;
            }
            case "decline": {
                synchronized (this) { outgoing.remove(from); }
                save();
                fireChanged();
                break;
            }
            case "track": {
                JSONObject tj = o.optJSONObject("track");
                if (tj == null) return;
                Track t = Track.fromJson(tj);
                if (t.id.isEmpty()) return;
                InboxItem it = new InboxItem();
                it.id = "i" + System.currentTimeMillis() + ThreadLocalRandom.current().nextInt(1000);
                it.kind = "track";
                it.from = from;
                it.fromName = fromName;
                it.ts = System.currentTimeMillis();
                it.track = t;
                addInbox(it);
                Store.addShared(app, Collections.singletonList(t));
                fireToast((fromName.isEmpty() ? formatId(from) : fromName) + " прислал трек: " + t.title);
                break;
            }
            case "playlist": {
                JSONArray ta = o.optJSONArray("tracks");
                List<Track> tracks = Track.listFromJson(ta);
                if (tracks.isEmpty()) return;
                InboxItem it = new InboxItem();
                it.id = "i" + System.currentTimeMillis() + ThreadLocalRandom.current().nextInt(1000);
                it.kind = "playlist";
                it.from = from;
                it.fromName = fromName;
                it.ts = System.currentTimeMillis();
                it.name = o.optString("plName", "Плейлист");
                it.tracks = tracks;
                addInbox(it);
                Store.addShared(app, tracks);
                fireToast((fromName.isEmpty() ? formatId(from) : fromName) + " прислал плейлист «" + it.name + "» (" + tracks.size() + ")");
                main.post(() -> {
                    MainActivity a = actRef.get();
                    if (a != null) a.promptDownloadTracks("Плейлист от " + (fromName.isEmpty() ? formatId(from) : fromName) + " «" + it.name + "»", tracks, false);
                });
                break;
            }
            case "room": {
                String rCode = o.optString("code", "");
                if (rCode.isEmpty()) return;
                InboxItem it = new InboxItem();
                it.id = "i" + System.currentTimeMillis() + ThreadLocalRandom.current().nextInt(1000);
                String who = fromName.isEmpty() ? formatId(from) : fromName;
                notifySocial("Совместное прослушивание", who + " зовёт тебя слушать музыку вместе");
                it.kind = "room";
                it.from = from;
                it.fromName = fromName;
                it.ts = System.currentTimeMillis();
                it.roomCode = rCode;
                it.hostId = from;
                it.name = o.optString("roomName", "Слушаем вместе");
                addInbox(it);
                fireToast((fromName.isEmpty() ? formatId(from) : fromName) + " приглашает в группу");
                break;
            }
            case "join": {
                RoomInfo r = room;
                if (r == null || !"host".equals(r.role)) return;
                if (!r.code.equals(o.optString("code", ""))) return;
                boolean isNew = false;
                synchronized (this) {
                    Member g = null;
                    for (Member x : members) if (x.id.equals(from)) { g = x; break; }
                    if (g == null) { g = new Member(); g.id = from; members.add(g); isNew = true; }
                    g.name = fromName == null ? "" : fromName;
                    g.lastSeen = System.currentTimeMillis();
                }
                if (isNew) fireToast((fromName.isEmpty() ? formatId(from) : fromName) + " в группе");
                lastRoomAt = 0; // сразу публикуем обновлённый состав
                fireChanged();
                break;
            }
            case "left": {
                RoomInfo r = room;
                if (r == null || !"host".equals(r.role)) return;
                if (!r.code.equals(o.optString("code", ""))) return;
                boolean removed = false;
                synchronized (this) { removed = members.removeIf(x -> x.id.equals(from)); }
                if (removed) {
                    lastRoomAt = 0;
                    fireChanged();
                }
                break;
            }
            case "ctl": {
                RoomInfo r = room;
                if (r == null || !"host".equals(r.role)) return;
                String code = o.optString("code", "");
                if (!r.code.equals(code)) return;
                String act = o.optString("act", "");
                final long pos = o.optLong("pos", 0);
                main.post(() -> {
                    MainActivity a = actRef.get();
                    if (a == null) return;
                    switch (act) {
                        case "play": a.roomSetPlaying(true); break;
                        case "pause": a.roomSetPlaying(false); break;
                        case "toggle": a.roomToggle(); break;
                        case "next": a.roomNext(); break;
                        case "prev": a.roomPrev(); break;
                        case "seek": a.roomSeek(pos); break;
                    }
                    onLocalPlayerEvent(PlayerService.instance);
                });
                break;
            }
        }
    }

    private void addInbox(InboxItem it) {
        synchronized (this) {
            inbox.add(0, it);
            while (inbox.size() > MAX_INBOX) inbox.remove(inbox.size() - 1);
        }
        save();
        fireChanged();
    }

    public void removeInboxItem(String id) {
        if (id == null) return;
        synchronized (this) { inbox.removeIf(x -> id.equals(x.id)); }
        save();
        fireChanged();
    }

    public void clearInbox() {
        synchronized (this) { inbox.clear(); }
        save();
        fireChanged();
    }

    /** Создаёт (если ещё нет) сессию совместного прослушивания и возвращает ссылку-приглашение. */
    public String createInviteLink() {
        RoomInfo r = room;
        if (r == null || !"host".equals(r.role)) {
            startGroup();
            r = room;
        }
        return r == null ? "" : ("spicyplayer://join/" + r.code);
    }

    /** Подключиться к совместному прослушиванию по коду из ссылки spicyplayer://join/<CODE>. */
    public void joinByCode(String rawCode) {
        if (rawCode == null) return;
        String code = normalizeId(rawCode);
        if (code.length() < 4) return;
        RoomInfo cur = room;
        if (cur != null) {
            if ("guest".equals(cur.role) && code.equals(cur.code)) {
                fireToast("Ты уже в этой группе");
                return;
            }
            leaveGroup();
        }
        RoomInfo ri = new RoomInfo();
        ri.code = code;
        ri.role = "guest";
        synchronized (this) {
            room = ri;
            roomState = null;
            members.clear();
        }
        lastGuestPlayId = "";
        lastGuestPlayAt = 0;
        synchronized (offsetSamples) { offsetCount = 0; offsetIdx = 0; clockOffsetMs = 0; }
        if (mqtt != null) mqtt.subscribe(PREFIX + "r/" + code);
        lastJoinSentAt = 0;
        save();
        fireChanged();
    }

    /** Системное Android-уведомление о приглашении слушать вместе или заявке в друзья. */
    private void notifySocial(String title, String body) {
        try {
            android.app.NotificationManager nm = (android.app.NotificationManager) app.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm == null) return;
            String chId = "spicy_social";
            if (android.os.Build.VERSION.SDK_INT >= 26) {
                android.app.NotificationChannel ch = new android.app.NotificationChannel(
                        chId, "Друзья и приглашения", android.app.NotificationManager.IMPORTANCE_HIGH);
                nm.createNotificationChannel(ch);
            }
            android.content.Intent open = new android.content.Intent(app, MainActivity.class);
            open.putExtra("open_tab", 3);
            open.setFlags(android.content.Intent.FLAG_ACTIVITY_SINGLE_TOP | android.content.Intent.FLAG_ACTIVITY_CLEAR_TOP);
            android.app.PendingIntent pi = android.app.PendingIntent.getActivity(app, 77, open,
                    android.app.PendingIntent.FLAG_UPDATE_CURRENT | android.app.PendingIntent.FLAG_IMMUTABLE);
            android.app.Notification.Builder nb = android.os.Build.VERSION.SDK_INT >= 26
                    ? new android.app.Notification.Builder(app, chId)
                    : new android.app.Notification.Builder(app);
            nb.setSmallIcon(R.drawable.sp_ic_people)
                    .setContentTitle(title)
                    .setContentText(body)
                    .setAutoCancel(true)
                    .setContentIntent(pi);
            nm.notify((int) (System.currentTimeMillis() & 0x7FFF), nb.build());
        } catch (Throwable e) {
            Log.w(TAG, "notifySocial: " + e);
        }
    }
}
