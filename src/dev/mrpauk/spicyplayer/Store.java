package dev.mrpauk.spicyplayer;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;

import java.util.ArrayList;
import java.util.List;

/** Local persistence: liked tracks, recently played, recent searches. */
public final class Store {
    private static SharedPreferences sp(Context c) {
        return c.getApplicationContext().getSharedPreferences("sp_store", Context.MODE_PRIVATE);
    }

    private static JSONArray arr(SharedPreferences p, String key) {
        try {
            String s = p.getString(key, "[]");
            return new JSONArray(s == null ? "[]" : s);
        } catch (Throwable t) {
            return new JSONArray();
        }
    }

    public static List<Track> getLiked(Context c) {
        return Track.listFromJson(arr(sp(c), "liked"));
    }

    public static List<Track> getRecent(Context c) {
        return Track.listFromJson(arr(sp(c), "recent"));
    }

    public static boolean isLiked(Context c, String id) {
        if (id == null) return false;
        for (Track t : getLiked(c)) if (id.equals(t.id)) return true;
        return false;
    }

    public static boolean toggleLiked(Context c, Track t) {
        if (t == null || t.id == null || t.id.isEmpty()) return false;
        List<Track> liked = getLiked(c);
        boolean removed = false;
        for (int i = liked.size() - 1; i >= 0; i--) {
            Track cur = liked.get(i);
            if (cur != null && t.id.equals(cur.id)) {
                liked.remove(i);
                removed = true;
            }
        }
        if (!removed) liked.add(0, t);
        sp(c).edit().putString("liked", Track.listToJson(liked).toString()).apply();
        LocalLibrary.export(c);
        return !removed;
    }

    public static void addRecent(Context c, Track t) {
        if (t == null || t.id == null || t.id.isEmpty()) return;
        List<Track> recent = getRecent(c);
        for (int i = recent.size() - 1; i >= 0; i--) {
            Track cur = recent.get(i);
            if (cur != null && t.id.equals(cur.id)) recent.remove(i);
        }
        recent.add(0, t);
        while (recent.size() > 30) recent.remove(recent.size() - 1);
        sp(c).edit().putString("recent", Track.listToJson(recent).toString()).apply();
        LocalLibrary.export(c);
    }

    /** Треки, присланные друзьями (входящие): качаются как полные и доступны оффлайн. */
    public static List<Track> getShared(Context c) {
        return Track.listFromJson(arr(sp(c), "shared"));
    }

    public static void addShared(Context c, List<Track> tracks) {
        if (tracks == null || tracks.isEmpty()) return;
        List<Track> shared = getShared(c);
        boolean changed = false;
        for (int k = tracks.size() - 1; k >= 0; k--) {
            Track t = tracks.get(k);
            if (t == null || t.id == null || t.id.isEmpty()) continue;
            boolean dup = false;
            for (int i = shared.size() - 1; i >= 0; i--) {
                Track cur = shared.get(i);
                if (cur != null && t.id.equals(cur.id)) { shared.remove(i); dup = true; }
            }
            shared.add(0, t);
            if (!dup) changed = true;
        }
        while (shared.size() > 300) shared.remove(shared.size() - 1);
        sp(c).edit().putString("shared", Track.listToJson(shared).toString()).apply();
        LocalLibrary.export(c);
        if (changed) DeviceSync.get(c).kick();
    }

    public static List<String> getSearches(Context c) {
        List<String> out = new ArrayList<>();
        JSONArray a = arr(sp(c), "searches");
        for (int i = 0; i < a.length(); i++) {
            String s = a.optString(i, "");
            if (!s.isEmpty()) out.add(s);
        }
        return out;
    }

    public static void addSearch(Context c, String q) {
        q = q == null ? "" : q.trim();
        if (q.isEmpty()) return;
        List<String> list = getSearches(c);
        for (int i = list.size() - 1; i >= 0; i--) {
            if (list.get(i).equalsIgnoreCase(q)) list.remove(i);
        }
        list.add(0, q);
        while (list.size() > 10) list.remove(list.size() - 1);
        JSONArray a = new JSONArray();
        for (String s : list) a.put(s);
        sp(c).edit().putString("searches", a.toString()).apply();
    }
}
