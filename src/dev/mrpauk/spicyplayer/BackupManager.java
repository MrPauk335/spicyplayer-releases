package dev.mrpauk.spicyplayer;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Base64;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * Полный локальный бэкап и перенос профиля SpicyPlayer на другое устройство (без своего сервера):
 * сохраняет ID, никнейм, цвет/фото аватарки, приватность, друзей, «Мне нравится», «Недавние»,
 * все пользовательские плейлисты/Blend, недавние поиски и настройки темы.
 */
final class BackupManager {

    private static final String TAG = "SpicyPlayer";
    static final String FILE_NAME = "spicyplayer_backup.json";

    private BackupManager() {}

    static File backupFile(Context c) {
        return new File(LocalLibrary.baseDir(c), FILE_NAME);
    }

    static File writeBackup(Context c) throws Exception {
        Context app = c.getApplicationContext();
        JSONObject root = buildJson(app, false);
        File out = backupFile(app);
        try (FileOutputStream fo = new FileOutputStream(out)) {
            fo.write(root.toString(2).getBytes(StandardCharsets.UTF_8));
        }
        return out;
    }

    static JSONObject buildJson(Context c, boolean compact) throws Exception {
        Context app = c.getApplicationContext();
        JSONObject root = new JSONObject();
        root.put("spicy_backup", 1);
        root.put("createdAt", System.currentTimeMillis());
        root.put("appVersion", Updater.currentVersionName(app));

        // 1) Профиль, друзья, приватность, аватарка
        SharedPreferences soc = app.getSharedPreferences("sp_social", Context.MODE_PRIVATE);
        JSONObject sj = new JSONObject();
        sj.put("id", soc.getString("id", ""));
        sj.put("name", soc.getString("name", "Слушатель"));
        sj.put("avatar_color_idx", soc.getInt("avatar_color_idx", 0));
        sj.put("priv_playlists", soc.getBoolean("priv_playlists", true));
        sj.put("priv_taste", soc.getBoolean("priv_taste", true));
        sj.put("priv_now", soc.getBoolean("priv_now", true));
        sj.put("friends", new JSONArray(soc.getString("friends", "[]")));
        sj.put("outgoing", new JSONArray(soc.getString("outgoing", "[]")));
        File av = new File(app.getFilesDir(), "profile_avatar.jpg");
        int avCap = compact ? 48 * 1024 : 512 * 1024;
        if (av.exists() && av.length() > 0 && av.length() < avCap) {
            byte[] bytes = readBytes(av);
            sj.put("avatar_b64", Base64.encodeToString(bytes, Base64.NO_WRAP));
        }
        root.put("social", sj);

        // 2) Медиатека (лайки, недавние, поиски)
        SharedPreferences st = app.getSharedPreferences("sp_store", Context.MODE_PRIVATE);
        JSONObject stj = new JSONObject();
        stj.put("liked", trimArray(new JSONArray(st.getString("liked", "[]")), compact ? 80 : 1000));
        stj.put("recent", trimArray(new JSONArray(st.getString("recent", "[]")), compact ? 40 : 1000));
        stj.put("searches", trimArray(new JSONArray(st.getString("searches", "[]")), compact ? 20 : 200));
        root.put("store", stj);

        // 3) Свои плейлисты и Blend
        SharedPreferences pl = app.getSharedPreferences("sp_user_playlists", Context.MODE_PRIVATE);
        JSONArray pls = new JSONArray(pl.getString("playlists", "[]"));
        if (compact) {
            JSONArray cpls = new JSONArray();
            for (int i = 0; i < Math.min(20, pls.length()); i++) {
                JSONObject p = pls.optJSONObject(i);
                if (p == null) continue;
                JSONObject cp = new JSONObject(p.toString());
                JSONArray tr = cp.optJSONArray("tracks");
                if (tr != null) cp.put("tracks", trimArray(tr, 40));
                cpls.put(cp);
            }
            pls = cpls;
        }
        root.put("playlists", pls);

        // 4) Выбранная тема и настройки конструктора UI
        SharedPreferences th = app.getSharedPreferences("sp_themes", Context.MODE_PRIVATE);
        JSONObject thj = new JSONObject();
        for (String k : new String[]{"active_theme", "ov_player", "ov_nav", "ov_mini", "ov_home"}) {
            if (th.contains(k)) thj.put(k, th.getString(k, ""));
        }
        if (th.contains("custom_themes")) thj.put("custom_themes", th.getString("custom_themes", "[]"));
        root.put("themes", thj);
        return root;
    }

    private static JSONArray trimArray(JSONArray src, int max) {
        if (src == null || src.length() <= max) return src == null ? new JSONArray() : src;
        JSONArray out = new JSONArray();
        for (int i = 0; i < max; i++) out.put(src.opt(i));
        return out;
    }

    /** Непрозрачный ключ MQTT-топика для облачной привязки к аккаунту Spotify (SHA-256). */
    static String cloudKey(String spotifyUserId) throws Exception {
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        byte[] d = md.digest(("spicyplayer-acct-v1:" + spotifyUserId.trim()).getBytes(StandardCharsets.UTF_8));
        StringBuilder sb = new StringBuilder(32);
        for (int i = 0; i < 16; i++) sb.append(String.format(java.util.Locale.US, "%02x", d[i]));
        return sb.toString();
    }

    private static SecretKeySpec cloudAesKey(String spotifyUserId) throws Exception {
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        byte[] key = md.digest(("spicyplayer-enc-v1:" + spotifyUserId.trim()).getBytes(StandardCharsets.UTF_8));
        return new SecretKeySpec(key, "AES");
    }

    /** GZIP + AES-256-GCM упаковка бэкапа для retained-топика привязки к Spotify. */
    static String encryptCloud(String json, String spotifyUserId) throws Exception {
        ByteArrayOutputStream gz = new ByteArrayOutputStream();
        try (GZIPOutputStream go = new GZIPOutputStream(gz)) {
            go.write(json.getBytes(StandardCharsets.UTF_8));
        }
        byte[] iv = new byte[12];
        new SecureRandom().nextBytes(iv);
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE, cloudAesKey(spotifyUserId), new GCMParameterSpec(128, iv));
        byte[] ct = cipher.doFinal(gz.toByteArray());
        byte[] pack = new byte[iv.length + ct.length];
        System.arraycopy(iv, 0, pack, 0, iv.length);
        System.arraycopy(ct, 0, pack, iv.length, ct.length);
        return "SP1:" + Base64.encodeToString(pack, Base64.NO_WRAP);
    }

    static String decryptCloud(String payload, String spotifyUserId) throws Exception {
        if (payload == null || !payload.startsWith("SP1:")) throw new IllegalArgumentException("bad cloud payload");
        byte[] pack = Base64.decode(payload.substring(4), Base64.DEFAULT);
        if (pack.length < 16) throw new IllegalArgumentException("truncated cloud payload");
        byte[] iv = new byte[12];
        byte[] ct = new byte[pack.length - 12];
        System.arraycopy(pack, 0, iv, 0, 12);
        System.arraycopy(pack, 12, ct, 0, ct.length);
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.DECRYPT_MODE, cloudAesKey(spotifyUserId), new GCMParameterSpec(128, iv));
        byte[] gzBytes = cipher.doFinal(ct);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (GZIPInputStream gi = new GZIPInputStream(new ByteArrayInputStream(gzBytes))) {
            byte[] buf = new byte[8192];
            int n;
            while ((n = gi.read(buf)) > 0) out.write(buf, 0, n);
        }
        return new String(out.toByteArray(), StandardCharsets.UTF_8);
    }

    static final class RestoreResult {
        int friends;
        int liked;
        int recent;
        int playlists;
        String name = "";
        String id = "";
    }

    static RestoreResult restoreFromJson(Context c, String raw) throws Exception {
        if (raw == null || raw.trim().isEmpty()) throw new IllegalArgumentException("Пустой файл бэкапа");
        JSONObject root = new JSONObject(raw.trim());
        if (root.optInt("spicy_backup", 0) < 1) {
            throw new IllegalArgumentException("Это не файл бэкапа SpicyPlayer");
        }
        Context app = c.getApplicationContext();
        RestoreResult res = new RestoreResult();

        // 1) Профиль и друзья
        JSONObject sj = root.optJSONObject("social");
        if (sj != null) {
            SharedPreferences soc = app.getSharedPreferences("sp_social", Context.MODE_PRIVATE);
            SharedPreferences.Editor ed = soc.edit();
            String id = Social.normalizeId(sj.optString("id", ""));
            if (id.length() == 8) { ed.putString("id", id); res.id = id; }
            String nm = sj.optString("name", "").trim();
            if (!nm.isEmpty()) { ed.putString("name", nm); res.name = nm; }
            ed.putInt("avatar_color_idx", sj.optInt("avatar_color_idx", 0));
            ed.putBoolean("priv_playlists", sj.optBoolean("priv_playlists", true));
            ed.putBoolean("priv_taste", sj.optBoolean("priv_taste", true));
            ed.putBoolean("priv_now", sj.optBoolean("priv_now", true));
            JSONArray fr = sj.optJSONArray("friends");
            if (fr != null) {
                ed.putString("friends", fr.toString());
                res.friends = fr.length();
            }
            JSONArray og = sj.optJSONArray("outgoing");
            if (og != null) ed.putString("outgoing", og.toString());
            ed.apply();

            String avB64 = sj.optString("avatar_b64", "");
            File avFile = new File(app.getFilesDir(), "profile_avatar.jpg");
            if (!avB64.isEmpty()) {
                try {
                    byte[] bytes = Base64.decode(avB64, Base64.DEFAULT);
                    if (bytes.length > 0 && bytes.length < 1024 * 1024) {
                        try (FileOutputStream fo = new FileOutputStream(avFile)) {
                            fo.write(bytes);
                        }
                    }
                } catch (Throwable e) {
                    Log.w(TAG, "backup avatar decode: " + e);
                }
            } else if (avFile.exists()) {
                avFile.delete();
            }
        }

        // 2) Медиатека
        JSONObject stj = root.optJSONObject("store");
        if (stj != null) {
            SharedPreferences st = app.getSharedPreferences("sp_store", Context.MODE_PRIVATE);
            SharedPreferences.Editor ed = st.edit();
            JSONArray lk = stj.optJSONArray("liked");
            if (lk != null) { ed.putString("liked", lk.toString()); res.liked = lk.length(); }
            JSONArray rc = stj.optJSONArray("recent");
            if (rc != null) { ed.putString("recent", rc.toString()); res.recent = rc.length(); }
            JSONArray sr = stj.optJSONArray("searches");
            if (sr != null) ed.putString("searches", sr.toString());
            ed.apply();
        }

        // 3) Свои плейлисты и Blend
        JSONArray pls = root.optJSONArray("playlists");
        if (pls != null) {
            app.getSharedPreferences("sp_user_playlists", Context.MODE_PRIVATE)
                    .edit().putString("playlists", pls.toString()).apply();
            res.playlists = pls.length();
        }

        // 4) Тема и конструктор UI (если были в бэкапе)
        JSONObject thj = root.optJSONObject("themes");
        if (thj != null) {
            SharedPreferences.Editor ed = app.getSharedPreferences("sp_themes", Context.MODE_PRIVATE).edit();
            for (String k : new String[]{"active_theme", "ov_player", "ov_nav", "ov_mini", "ov_home", "custom_themes"}) {
                if (thj.has(k)) ed.putString(k, thj.optString(k, ""));
            }
            ed.apply();
        }

        LocalLibrary.export(app);
        Social.get(app).reloadAfterRestore();
        return res;
    }

    private static byte[] readBytes(File f) throws Exception {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        try (FileInputStream fi = new FileInputStream(f)) {
            byte[] buf = new byte[16384];
            int n;
            while ((n = fi.read(buf)) > 0) bos.write(buf, 0, n);
        }
        return bos.toByteArray();
    }
}
