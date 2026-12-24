package dev.mrpauk.spicyplayer;

import android.content.Context;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Фоновый предзагрузчик и дисковый кэш профилей исполнителей (Spotify ArtistOverview):
 * сразу при старте приложения в фоне загружает аватары, слушателей, топ-треки и альбомы
 * любимых артистов пользователя, чтобы при открытии любого артиста вся информация
 * появлялась мгновенно (0 мс) и работала даже оффлайн.
 */
public final class ArtistPreloader {

    private static final String TAG = "SpicyPlayer";
    private static final long TTL_MS = 24L * 3600 * 1000L;
    private static final Map<String, SpotifyApi.ArtistOverview> MEM = new ConcurrentHashMap<>();
    private static final ExecutorService IO = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "SpicyArtistPrefetch");
        t.setDaemon(true);
        return t;
    });
    private static volatile boolean prefetched = false;

    private ArtistPreloader() {}

    private static File dir(Context c) {
        File d = new File(c.getApplicationContext().getFilesDir(), "artists");
        if (!d.exists()) d.mkdirs();
        return d;
    }

    private static String key(String nameOrUri) {
        String s = (nameOrUri == null ? "" : nameOrUri.trim().toLowerCase());
        try {
            MessageDigest md = MessageDigest.getInstance("MD5");
            byte[] d = md.digest(s.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            for (byte b : d) sb.append(String.format("%02x", b));
            return sb.toString();
        } catch (Throwable t) {
            return Integer.toHexString(s.hashCode());
        }
    }

    /** Мгновенно достать профиль артиста из памяти или с диска (без сети). */
    public static SpotifyApi.ArtistOverview getCached(Context c, String artistName) {
        if (artistName == null || artistName.trim().isEmpty()) return null;
        String k = key(artistName);
        SpotifyApi.ArtistOverview m = MEM.get(k);
        if (m != null) return m;
        if (c == null) return null;
        try {
            File f = new File(dir(c), k + ".json");
            if (!f.exists() || f.length() == 0) return null;
            byte[] buf = new byte[(int) f.length()];
            try (FileInputStream fi = new FileInputStream(f)) {
                int off = 0, n;
                while (off < buf.length && (n = fi.read(buf, off, buf.length - off)) > 0) off += n;
            }
            JSONObject o = new JSONObject(new String(buf, StandardCharsets.UTF_8));
            SpotifyApi.ArtistOverview ov = fromJson(o);
            if (ov != null) MEM.put(k, ov);
            return ov;
        } catch (Throwable ignored) {
            return null;
        }
    }

    public static void putCache(Context c, String artistName, SpotifyApi.ArtistOverview ov) {
        if (c == null || artistName == null || ov == null) return;
        final String k = key(artistName);
        MEM.put(k, ov);
        final Context app = c.getApplicationContext();
        IO.execute(() -> {
            try {
                File f = new File(dir(app), k + ".json");
                try (FileOutputStream fo = new FileOutputStream(f)) {
                    fo.write(toJson(ov).toString().getBytes(StandardCharsets.UTF_8));
                }
            } catch (Throwable ignored) {}
        });
    }

    /** Запустить фоновую предзагрузку топ-8 любимых артистов пользователя (вызывается при получении токена). */
    public static void prefetchTopArtists(final Context c, final String token, final Runnable onUpdated) {
        if (c == null || token == null || token.isEmpty() || prefetched) return;
        prefetched = true;
        final Context app = c.getApplicationContext();
        IO.execute(() -> {
            List<String> names = TasteProfile.topArtistNames(app, 8);
            int loaded = 0;
            for (String name : names) {
                if (name == null || name.isEmpty()) continue;
                File f = new File(dir(app), key(name) + ".json");
                if (f.exists() && System.currentTimeMillis() - f.lastModified() < TTL_MS) {
                    getCached(app, name);
                    continue;
                }
                try {
                    SpotifyApi.Results r = SpotifyApi.search(name, token);
                    String uri = "";
                    String want = name.trim().toLowerCase();
                    for (SpotifyApi.Item it : r.artists) {
                        if (it.uri != null && it.uri.startsWith("spotify:artist:")) {
                            if (it.title != null && it.title.trim().equalsIgnoreCase(want)) { uri = it.uri; break; }
                            if (uri.isEmpty()) uri = it.uri;
                        }
                    }
                    if (!uri.isEmpty()) {
                        SpotifyApi.ArtistOverview ov = SpotifyApi.artistOverview(uri, token);
                        if (ov != null) {
                            putCache(app, name, ov);
                            if (ov.avatar != null && !ov.avatar.isEmpty()) ArtLoader.getSync(app, ov.avatar);
                            loaded++;
                        }
                    }
                } catch (Throwable e) {
                    Log.w(TAG, "artist prefetch " + name + ": " + e);
                }
            }
            if (loaded > 0) {
                Log.i(TAG, "artist prefetch done: " + loaded + " profiles cached");
                if (onUpdated != null) onUpdated.run();
            }
        });
    }

    private static JSONObject toJson(SpotifyApi.ArtistOverview ov) throws Exception {
        JSONObject o = new JSONObject();
        o.put("id", ov.id);
        o.put("name", ov.name);
        o.put("avatar", ov.avatar);
        o.put("header", ov.header);
        o.put("listeners", ov.monthlyListeners);
        o.put("followers", ov.followers);
        o.put("top", Track.listToJson(ov.topTracks));
        o.put("albums", relToJson(ov.albums));
        o.put("singles", relToJson(ov.singles));
        o.put("compilations", relToJson(ov.compilations));
        return o;
    }

    private static SpotifyApi.ArtistOverview fromJson(JSONObject o) {
        if (o == null) return null;
        SpotifyApi.ArtistOverview ov = new SpotifyApi.ArtistOverview();
        ov.id = o.optString("id", "");
        ov.name = o.optString("name", "");
        ov.avatar = o.optString("avatar", "");
        ov.header = o.optString("header", "");
        ov.monthlyListeners = o.optLong("listeners", 0);
        ov.followers = o.optLong("followers", 0);
        ov.topTracks.addAll(Track.listFromJson(o.optJSONArray("top")));
        relFromJson(o.optJSONArray("albums"), ov.albums);
        relFromJson(o.optJSONArray("singles"), ov.singles);
        relFromJson(o.optJSONArray("compilations"), ov.compilations);
        return ov;
    }

    private static JSONArray relToJson(List<SpotifyApi.Release> list) throws Exception {
        JSONArray a = new JSONArray();
        for (SpotifyApi.Release r : list) {
            JSONObject o = new JSONObject();
            o.put("id", r.id);
            o.put("uri", r.uri);
            o.put("name", r.name);
            o.put("art", r.art);
            o.put("type", r.type);
            o.put("year", r.year);
            o.put("trackCount", r.trackCount);
            a.put(o);
        }
        return a;
    }

    private static void relFromJson(JSONArray a, List<SpotifyApi.Release> out) {
        if (a == null) return;
        for (int i = 0; i < a.length(); i++) {
            JSONObject o = a.optJSONObject(i);
            if (o == null) continue;
            SpotifyApi.Release r = new SpotifyApi.Release();
            r.id = o.optString("id", "");
            r.uri = o.optString("uri", "");
            r.name = o.optString("name", "");
            r.art = o.optString("art", "");
            r.type = o.optString("type", "");
            r.year = o.optInt("year", 0);
            r.trackCount = o.optInt("trackCount", 0);
            out.add(r);
        }
    }
}
