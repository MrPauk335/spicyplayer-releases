package dev.mrpauk.spicyplayer;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.UUID;

/**
 * Пользовательские плейлисты SpicyPlayer (включая Blend-миксы с друзьями):
 * создание, переименование, удаление, добавление/удаление треков,
 * экспорт (текст «Артист — Название», M3U8 для AIMP/VLC, JSON) и импорт из других приложений.
 */
public final class UserPlaylists {

    private static final String TAG = "SpicyPlayer";
    private static final String PREF = "sp_user_playlists";
    private static final String KEY_LIST = "playlists";

    public static final class Playlist {
        public String id = "";
        public String name = "";
        public String description = "";
        public boolean isBlend = false;
        public int blendMatchPct = 0;
        public long updatedAt = 0;
        public final List<Track> tracks = new ArrayList<>();

        public String coverArt() {
            for (Track t : tracks) {
                if (t != null && t.art != null && !t.art.isEmpty()) return t.art;
            }
            return "";
        }

        public JSONObject toJson() {
            JSONObject o = new JSONObject();
            try {
                o.put("id", id);
                o.put("name", name);
                o.put("desc", description);
                o.put("blend", isBlend);
                o.put("match", blendMatchPct);
                o.put("updated", updatedAt);
                o.put("tracks", Track.listToJson(tracks));
            } catch (Throwable ignored) {}
            return o;
        }

        public static Playlist fromJson(JSONObject o) {
            Playlist p = new Playlist();
            if (o == null) return p;
            p.id = o.optString("id", UUID.randomUUID().toString().substring(0, 8));
            p.name = o.optString("name", "Плейлист");
            p.description = o.optString("desc", "");
            p.isBlend = o.optBoolean("blend", false);
            p.blendMatchPct = o.optInt("match", 0);
            p.updatedAt = o.optLong("updated", 0);
            JSONArray a = o.optJSONArray("tracks");
            if (a != null) p.tracks.addAll(Track.listFromJson(a));
            return p;
        }
    }

    private UserPlaylists() {}

    private static SharedPreferences sp(Context c) {
        return c.getApplicationContext().getSharedPreferences(PREF, Context.MODE_PRIVATE);
    }

    public static synchronized List<Playlist> getAll(Context c) {
        List<Playlist> out = new ArrayList<>();
        if (c == null) return out;
        try {
            String raw = sp(c).getString(KEY_LIST, "");
            if (raw == null || raw.isEmpty()) return out;
            JSONArray a = new JSONArray(raw);
            for (int i = 0; i < a.length(); i++) {
                JSONObject o = a.optJSONObject(i);
                if (o != null) out.add(Playlist.fromJson(o));
            }
        } catch (Throwable e) {
            Log.w(TAG, "playlists load: " + e);
        }
        return out;
    }

    private static synchronized void saveAll(Context c, List<Playlist> list) {
        if (c == null) return;
        JSONArray a = new JSONArray();
        for (Playlist p : list) a.put(p.toJson());
        sp(c).edit().putString(KEY_LIST, a.toString()).apply();
        try { Social.get(c).scheduleCloudSync(); } catch (Throwable ignored) {}
    }

    public static synchronized Playlist getById(Context c, String id) {
        if (id == null) return null;
        for (Playlist p : getAll(c)) {
            if (id.equals(p.id)) return p;
        }
        return null;
    }

    public static synchronized Playlist create(Context c, String name, String desc) {
        Playlist p = new Playlist();
        p.id = "pl_" + UUID.randomUUID().toString().substring(0, 8);
        p.name = (name == null || name.trim().isEmpty()) ? "Новый плейлист" : name.trim();
        p.description = desc == null ? "" : desc.trim();
        p.updatedAt = System.currentTimeMillis();
        List<Playlist> all = getAll(c);
        all.add(0, p);
        saveAll(c, all);
        return p;
    }

    public static synchronized Playlist saveOrUpdate(Context c, Playlist p) {
        if (p == null) return null;
        if (p.id == null || p.id.isEmpty()) p.id = "pl_" + UUID.randomUUID().toString().substring(0, 8);
        p.updatedAt = System.currentTimeMillis();
        List<Playlist> all = getAll(c);
        boolean replaced = false;
        for (int i = 0; i < all.size(); i++) {
            if (p.id.equals(all.get(i).id)) {
                all.set(i, p);
                replaced = true;
                break;
            }
        }
        if (!replaced) all.add(0, p);
        saveAll(c, all);
        return p;
    }

    public static synchronized boolean delete(Context c, String playlistId) {
        List<Playlist> all = getAll(c);
        boolean removed = false;
        for (Iterator<Playlist> it = all.iterator(); it.hasNext(); ) {
            if (playlistId.equals(it.next().id)) {
                it.remove();
                removed = true;
            }
        }
        if (removed) saveAll(c, all);
        return removed;
    }

    public static synchronized boolean addTrack(Context c, String playlistId, Track t) {
        if (t == null || playlistId == null) return false;
        List<Playlist> all = getAll(c);
        for (Playlist p : all) {
            if (!playlistId.equals(p.id)) continue;
            for (Track existing : p.tracks) {
                if (existing.id != null && existing.id.equals(t.id)) return false;
            }
            p.tracks.add(t);
            p.updatedAt = System.currentTimeMillis();
            saveAll(c, all);
            return true;
        }
        return false;
    }

    public static synchronized boolean removeTrack(Context c, String playlistId, String trackId) {
        if (trackId == null || playlistId == null) return false;
        List<Playlist> all = getAll(c);
        for (Playlist p : all) {
            if (!playlistId.equals(p.id)) continue;
            boolean removed = false;
            for (Iterator<Track> it = p.tracks.iterator(); it.hasNext(); ) {
                Track x = it.next();
                if (trackId.equals(x.id)) {
                    it.remove();
                    removed = true;
                    break;
                }
            }
            if (removed) {
                p.updatedAt = System.currentTimeMillis();
                saveAll(c, all);
            }
            return removed;
        }
        return false;
    }

    // ------------------------------------------------------------ экспорт / импорт

    /** Экспорт в обычный текст («Артист — Название» построчно) — удобно переносить в Spotify/Яндекс/YouTube/Telegram. */
    public static String exportAsText(String title, List<Track> tracks) {
        StringBuilder sb = new StringBuilder();
        if (title != null && !title.isEmpty()) sb.append("# ").append(title).append("\n");
        if (tracks != null) {
            for (Track t : tracks) {
                if (t == null || t.title == null) continue;
                String a = t.artists == null ? "" : t.artists.trim();
                if (!a.isEmpty()) sb.append(a).append(" — ");
                sb.append(t.title.trim()).append("\n");
            }
        }
        return sb.toString();
    }

    /** Экспорт в стандартный M3U8 (для AIMP, Poweramp, VLC). */
    public static String exportAsM3u(String title, List<Track> tracks) {
        StringBuilder sb = new StringBuilder("#EXTM3U\n");
        if (title != null && !title.isEmpty()) sb.append("#PLAYLIST:").append(title).append("\n");
        if (tracks != null) {
            for (Track t : tracks) {
                if (t == null || t.title == null) continue;
                long sec = Math.max(0, t.durationMs / 1000);
                String a = LocalLibrary.sanitizeFileName(t.artists == null || t.artists.isEmpty() ? "Unknown" : t.artists.trim());
                String tt = LocalLibrary.sanitizeFileName(t.title == null || t.title.isEmpty() ? t.id : t.title.trim());
                sb.append("#EXTINF:").append(sec).append(",").append(a).append(" - ").append(tt).append("\n");
                sb.append(a).append(" - ").append(tt).append(".m4a\n");
            }
        }
        return sb.toString();
    }

    /** Экспорт в JSON SpicyPlayer (полная сохранность ID, обложек, длительностей). */
    public static String exportAsJson(String title, List<Track> tracks) {
        try {
            JSONObject o = new JSONObject();
            o.put("spicy_playlist", 1);
            o.put("name", title == null ? "Плейлист" : title);
            o.put("tracks", Track.listToJson(tracks == null ? new ArrayList<>() : tracks));
            return o.toString(2);
        } catch (Throwable e) {
            return "{}";
        }
    }

    /**
     * Импорт плейлиста из текста (поддерживает JSON SpicyPlayer, M3U/M3U8 и обычный список «Артист - Название»).
     * Вызывать с фонового потока: неизвестные треки ищутся через Deezer API (без токена Spotify).
     */
    public static Playlist importFromText(Context c, String defaultName, String raw, List<Track> localPool) {
        if (raw == null || raw.trim().isEmpty()) return null;
        String trimmed = raw.trim();

        // 1) JSON-формат SpicyPlayer
        if (trimmed.startsWith("{")) {
            try {
                JSONObject o = new JSONObject(trimmed);
                List<Track> list = Track.listFromJson(o.optJSONArray("tracks"));
                if (!list.isEmpty()) {
                    String name = o.optString("name", defaultName);
                    Playlist p = create(c, name, "Импортировано (JSON)");
                    p.tracks.addAll(list);
                    return saveOrUpdate(c, p);
                }
            } catch (Throwable ignored) {}
        }

        // 2) M3U / M3U8 или обычный список строк «Артист - Название»
        String name = (defaultName == null || defaultName.trim().isEmpty()) ? "Импортированный плейлист" : defaultName.trim();
        List<String> queries = new ArrayList<>();
        for (String rawLine : trimmed.split("\\r?\\n")) {
            String line = rawLine.trim();
            if (line.isEmpty()) continue;
            if (line.startsWith("#PLAYLIST:")) {
                String n = line.substring(10).trim();
                if (!n.isEmpty()) name = n;
                continue;
            }
            if (line.startsWith("#EXTINF:")) {
                int comma = line.indexOf(',');
                if (comma > 0 && comma + 1 < line.length()) {
                    queries.add(line.substring(comma + 1).trim());
                }
                continue;
            }
            if (line.startsWith("#")) {
                if (queries.isEmpty() && line.length() > 2 && defaultName == null) {
                    name = line.substring(1).trim();
                }
                continue;
            }
            // Если это строка пути файла из M3U, пропускаем, если уже взяли #EXTINF
            if (line.endsWith(".mp3") || line.endsWith(".m4a") || line.endsWith(".flac") || line.endsWith(".wav")) {
                if (!queries.isEmpty()) continue;
                line = line.replaceAll("^.*[/\\\\]", "").replaceAll("\\.[^.]+$", "");
            }
            // Убираем нумерацию вида "1. " или "12) "
            line = line.replaceFirst("^\\d+[.)\\s]+", "").trim();
            if (!line.isEmpty()) queries.add(line);
        }
        if (queries.isEmpty()) return null;

        Playlist p = new Playlist();
        p.id = "pl_" + UUID.randomUUID().toString().substring(0, 8);
        p.name = name;
        p.description = "Импортировано · " + queries.size() + " строк";
        for (int i = 0; i < Math.min(queries.size(), 60); i++) {
            String q = queries.get(i);
            Track hit = matchLocal(q, localPool);
            if (hit == null) {
                hit = Recs.searchFirstDeezer(q);
            }
            if (hit != null) {
                boolean dup = false;
                for (Track ex : p.tracks) if (ex.id.equals(hit.id)) { dup = true; break; }
                if (!dup) p.tracks.add(hit);
            }
        }
        if (p.tracks.isEmpty()) return null;
        p.description = p.tracks.size() < queries.size()
                ? ("Импортировано · " + p.tracks.size() + " из " + queries.size())
                : "Импортировано";
        return saveOrUpdate(c, p);
    }

    private static Track matchLocal(String query, List<Track> pool) {
        if (pool == null || query == null) return null;
        String q = query.toLowerCase().replace("—", "-").replace("–", "-");
        String[] parts = q.split("\\s*-\\s*", 2);
        String p0 = parts[0].trim();
        String p1 = parts.length > 1 ? parts[1].trim() : "";
        for (Track t : pool) {
            if (t == null || t.title == null) continue;
            String title = t.title.toLowerCase();
            String artist = t.artists == null ? "" : t.artists.toLowerCase();
            if (!p1.isEmpty() && !p0.isEmpty()) {
                if ((artist.contains(p0) && title.contains(p1)) || (artist.contains(p1) && title.contains(p0))) {
                    return t;
                }
            } else if (!p0.isEmpty() && (title.equals(p0) || (artist + " " + title).contains(p0))) {
                return t;
            }
        }
        return null;
    }
}
