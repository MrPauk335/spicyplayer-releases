package dev.mrpauk.spicyplayer;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/** A track from Spotify's catalog (metadata + 30s preview URL). */
public final class Track {
    public String id = "";
    public String uri = "";
    public String title = "";
    public String artists = "";
    /** spotify:artist:… первого исполнителя (чтобы открыть профиль артиста из трека). */
    public String artistUri = "";
    public String album = "";
    /** spotify:album:… или deezer:album:… (чтобы открывать весь альбом, а не 1 локальный трек). */
    public String albumUri = "";
    public String art = "";
    public String preview = "";
    public long durationMs = 0;

    public Track() {}

    public String artistMain() {
        int i = artists.indexOf(", ");
        return i > 0 ? artists.substring(0, i) : artists;
    }

    public JSONObject toJson() {
        JSONObject o = new JSONObject();
        try {
            o.put("id", id);
            o.put("uri", uri);
            o.put("title", title);
            o.put("artists", artists);
            o.put("artistUri", artistUri);
            o.put("album", album);
            o.put("albumUri", albumUri);
            o.put("art", art);
            o.put("preview", preview);
            o.put("durationMs", durationMs);
        } catch (Throwable ignored) {}
        return o;
    }

    public static Track fromJson(JSONObject o) {
        Track t = new Track();
        if (o == null) return t;
        t.id = o.optString("id", "");
        t.uri = o.optString("uri", "");
        t.title = o.optString("title", "");
        t.artists = o.optString("artists", "");
        t.artistUri = o.optString("artistUri", "");
        t.album = o.optString("album", "");
        t.albumUri = o.optString("albumUri", "");
        t.art = o.optString("art", "");
        t.preview = o.optString("preview", "");
        t.durationMs = o.optLong("durationMs", 0);
        return t;
    }

    public static JSONArray listToJson(List<Track> list) {
        JSONArray a = new JSONArray();
        for (Track t : list) a.put(t.toJson());
        return a;
    }

    public static List<Track> listFromJson(JSONArray a) {
        List<Track> out = new ArrayList<>();
        if (a == null) return out;
        for (int i = 0; i < a.length(); i++) {
            JSONObject o = a.optJSONObject(i);
            if (o != null) out.add(fromJson(o));
        }
        return out;
    }
}
