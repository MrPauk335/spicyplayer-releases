package dev.mrpauk.spicyplayer;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Base64;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;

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
        if (av.exists() && av.length() > 0 && av.length() < 512 * 1024) {
            byte[] bytes = readBytes(av);
            sj.put("avatar_b64", Base64.encodeToString(bytes, Base64.NO_WRAP));
        }
        root.put("social", sj);

        // 2) Медиатека (лайки, недавние, поиски)
        SharedPreferences st = app.getSharedPreferences("sp_store", Context.MODE_PRIVATE);
        JSONObject stj = new JSONObject();
        stj.put("liked", new JSONArray(st.getString("liked", "[]")));
        stj.put("recent", new JSONArray(st.getString("recent", "[]")));
        stj.put("searches", new JSONArray(st.getString("searches", "[]")));
        root.put("store", stj);

        // 3) Свои плейлисты и Blend
        SharedPreferences pl = app.getSharedPreferences("sp_user_playlists", Context.MODE_PRIVATE);
        root.put("playlists", new JSONArray(pl.getString("playlists", "[]")));

        // 4) Выбранная тема и настройки конструктора UI
        SharedPreferences th = app.getSharedPreferences("sp_themes", Context.MODE_PRIVATE);
        JSONObject thj = new JSONObject();
        for (String k : new String[]{"active_theme", "ov_player", "ov_nav", "ov_mini", "ov_home"}) {
            if (th.contains(k)) thj.put(k, th.getString(k, ""));
        }
        if (th.contains("custom_themes")) thj.put("custom_themes", th.getString("custom_themes", "[]"));
        root.put("themes", thj);

        File out = backupFile(app);
        try (FileOutputStream fo = new FileOutputStream(out)) {
            fo.write(root.toString(2).getBytes(StandardCharsets.UTF_8));
        }
        return out;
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
