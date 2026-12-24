package dev.mrpauk.spicyplayer;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Кэш ленты рекомендаций: последние полки (чтобы главная открывалась сразу), время сборки и список
 * уже показанных треков — при обновлении они исключаются, поэтому песни в ленте меняются.
 */
final class RecsStore {

    private static final String PREFS = "sp_recs";
    private static final long TTL_MS = 30 * 60 * 1000L;
    private static final int MAX_SHOWN = 400;

    private RecsStore() {}

    private static SharedPreferences sp(Context c) {
        return c.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    static List<Recs.Shelf> load(Context c) {
        List<Recs.Shelf> out = new ArrayList<>();
        try {
            JSONArray a = new JSONArray(sp(c).getString("feed", "[]"));
            out = Recs.Shelf.listFromJson(a);
        } catch (Throwable ignored) {}
        return out;
    }

    static void save(Context c, List<Recs.Shelf> shelves) {
        try {
            sp(c).edit()
                    .putString("feed", Recs.Shelf.listToJson(shelves).toString())
                    .putLong("ts", System.currentTimeMillis())
                    .apply();
        } catch (Throwable ignored) {}
    }

    static long ageMs(Context c) {
        long ts = sp(c).getLong("ts", 0);
        return ts <= 0 ? Long.MAX_VALUE : System.currentTimeMillis() - ts;
    }

    static boolean isStale(Context c) {
        return ageMs(c) > TTL_MS;
    }

    /** id треков, которые уже показывались в ленте. */
    static Set<String> shownIds(Context c) {
        Set<String> out = new LinkedHashSet<>();
        try {
            JSONArray a = new JSONArray(sp(c).getString("shown", "[]"));
            for (int i = 0; i < a.length(); i++) {
                String s = a.optString(i, "");
                if (!s.isEmpty()) out.add(s);
            }
        } catch (Throwable ignored) {}
        return out;
    }

    static void addShown(Context c, Collection<String> ids) {
        if (ids == null || ids.isEmpty()) return;
        List<String> all = new ArrayList<>(shownIds(c));
        for (String id : ids) if (id != null && !id.isEmpty() && !all.contains(id)) all.add(id);
        while (all.size() > MAX_SHOWN) all.remove(0);
        JSONArray a = new JSONArray();
        for (String s : all) a.put(s);
        sp(c).edit().putString("shown", a.toString()).apply();
    }

    /** Исполнители из «Мне нравится» и «Недавних» — по ним строится радио в ленте. */
    static List<String> seedArtists(Context c) {
        Map<String, Integer> count = new HashMap<>();
        List<Track> liked = Store.getLiked(c);
        List<Track> recent = Store.getRecent(c);
        for (Track t : liked) if (t != null) bump(count, t);
        for (Track t : recent) if (t != null) bump(count, t);
        List<String> names = new ArrayList<>(count.keySet());
        Collections.sort(names, (x, y) -> count.get(y) - count.get(x));
        return names.size() > 5 ? new ArrayList<>(names.subList(0, 5)) : names;
    }

    private static void bump(Map<String, Integer> count, Track t) {
        String a = t.artistMain();
        if (a == null || a.trim().isEmpty()) return;
        String k = a.trim();
        count.put(k, count.containsKey(k) ? count.get(k) + 1 : 1);
    }
}
