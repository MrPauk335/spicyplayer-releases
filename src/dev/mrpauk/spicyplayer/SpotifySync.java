package dev.mrpauk.spicyplayer;

import android.content.Context;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.TimeZone;

/**
 * Синхронизация с оригинальным Spotify (рекомендации, плейлисты, друзья).
 *
 * Веб-токен из скрытого WebView (MainActivity.authToken) умеет ходить в pathfinder
 * (api-partner.spotify.com/pathfinder/v2/query) и в spclient (spclient.wg.spotify.com).
 * Обычный api.spotify.com/v1/* с этим токеном отдаёт 429 QUOTA_EXCEEDED, поэтому его не используем.
 *
 * Проверено с ПК 22.12 (все ответы 200):
 *  - home                → 31 секция рекомендаций (плейлисты/альбомы/исполнители)
 *  - libraryV3           → плейлисты и подписки пользователя
 *  - fetchPlaylist       → треки плейлиста
 *  - fetchLibraryTracks  → лайкнутые треки
 *  - spclient presence-view/v1/buddylist                      → активность друзей
 *  - spclient user-profile-view/v3/profile/{id}/following     → список подписок
 */
public final class SpotifySync {

    private static final String TAG = "SpicySync";
    private static final String PF = "https://api-partner.spotify.com/pathfinder/v2/query";
    private static final String SPCLIENT = "https://spclient.wg.spotify.com";
    private static final String UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36";

    static final String HASH_HOME = "b15801631eddd11480e2ffff75f2e7e68678c3f2fa4e9893829ee6b7dff1ff0b";
    static final String HASH_LIBRARY = "83c39c86ce0bd2f045ba068154ef1bf7a75483951fa1c7f1bf28a77b9540f38c";
    static final String HASH_PLAYLIST = "5c94045b048151be305a86df3e5c339309cbe07082e2f7975dbf14b055b06e6b";
    static final String HASH_LIB_TRACKS = "087278b20b743578a6262c2b0b4bcd20d879c503cc359a2285baf083ef944240";
    static final String HASH_PROFILE = "08ffb4730af3746e04a8301396f20875dbbce10c75243803091a9274eacc8ac0";

    private SpotifySync() {}

    // =================================================================== models

    /** Плейлист/альбом/исполнитель/пользователь из Spotify. */
    public static final class Entity {
        public String kind = "";      // playlist | album | artist | user
        public String uri = "";
        public String name = "";
        public String subtitle = "";
        public String art = "";
        public String owner = "";
        public int count = 0;         // треков / подписчиков, если известно

        public boolean isPlaylist() { return "playlist".equals(kind); }
        public boolean isAlbum() { return "album".equals(kind); }
        public boolean isArtist() { return "artist".equals(kind); }
        public boolean isUser() { return "user".equals(kind); }

        JSONObject toJson() {
            JSONObject o = new JSONObject();
            try {
                o.put("kind", kind);
                o.put("uri", uri);
                o.put("name", name);
                o.put("subtitle", subtitle);
                o.put("art", art);
                o.put("owner", owner);
                o.put("count", count);
            } catch (Throwable ignored) {}
            return o;
        }

        static Entity fromJson(JSONObject o) {
            Entity e = new Entity();
            if (o == null) return e;
            e.kind = o.optString("kind", "");
            e.uri = o.optString("uri", "");
            e.name = o.optString("name", "");
            e.subtitle = o.optString("subtitle", "");
            e.art = o.optString("art", "");
            e.owner = o.optString("owner", "");
            e.count = o.optInt("count", 0);
            return e;
        }
    }

    /** Секция рекомендаций главной страницы Spotify. */
    public static final class Section {
        public String title = "";
        public String typename = "";
        public final List<Entity> items = new ArrayList<>();

        JSONObject toJson() {
            JSONObject o = new JSONObject();
            try {
                o.put("title", title);
                o.put("typename", typename);
                JSONArray a = new JSONArray();
                for (Entity e : items) a.put(e.toJson());
                o.put("items", a);
            } catch (Throwable ignored) {}
            return o;
        }

        static Section fromJson(JSONObject o) {
            Section s = new Section();
            if (o == null) return s;
            s.title = o.optString("title", "");
            s.typename = o.optString("typename", "");
            JSONArray a = o.optJSONArray("items");
            if (a != null) {
                for (int i = 0; i < a.length(); i++) {
                    JSONObject it = a.optJSONObject(i);
                    if (it != null) s.items.add(Entity.fromJson(it));
                }
            }
            return s;
        }
    }

    /** Друг из buddylist: что слушает прямо сейчас. */
    public static final class Friend {
        public String name = "";
        public String uri = "";
        public String art = "";
        public String trackId = "";
        public String trackTitle = "";
        public String trackArtists = "";
        public String trackArt = "";
        public long timestamp = 0;

        JSONObject toJson() {
            JSONObject o = new JSONObject();
            try {
                o.put("name", name);
                o.put("uri", uri);
                o.put("art", art);
                o.put("trackId", trackId);
                o.put("trackTitle", trackTitle);
                o.put("trackArtists", trackArtists);
                o.put("trackArt", trackArt);
                o.put("timestamp", timestamp);
            } catch (Throwable ignored) {}
            return o;
        }

        static Friend fromJson(JSONObject o) {
            Friend f = new Friend();
            if (o == null) return f;
            f.name = o.optString("name", "");
            f.uri = o.optString("uri", "");
            f.art = o.optString("art", "");
            f.trackId = o.optString("trackId", "");
            f.trackTitle = o.optString("trackTitle", "");
            f.trackArtists = o.optString("trackArtists", "");
            f.trackArt = o.optString("trackArt", "");
            f.timestamp = o.optLong("timestamp", 0);
            return f;
        }
    }

    /** Собранный снимок синхронизации (кэшируется на диск). */
    public static final class Snapshot {
        public String userId = "";
        public String userName = "";
        public long updatedMs = 0;
        public final List<Section> sections = new ArrayList<>();
        public final List<Entity> playlists = new ArrayList<>();
        public final List<Entity> artists = new ArrayList<>();
        public final List<Track> liked = new ArrayList<>();
        public final List<Entity> following = new ArrayList<>();
        public final List<Friend> friends = new ArrayList<>();

        public boolean isEmpty() {
            return sections.isEmpty() && playlists.isEmpty() && liked.isEmpty()
                    && following.isEmpty() && friends.isEmpty();
        }

        JSONObject toJson() {
            JSONObject o = new JSONObject();
            try {
                o.put("userId", userId);
                o.put("userName", userName);
                o.put("updatedMs", updatedMs);
                JSONArray s = new JSONArray();
                for (Section x : sections) s.put(x.toJson());
                o.put("sections", s);
                JSONArray p = new JSONArray();
                for (Entity e : playlists) p.put(e.toJson());
                o.put("playlists", p);
                JSONArray ar = new JSONArray();
                for (Entity e : artists) ar.put(e.toJson());
                o.put("artists", ar);
                o.put("liked", Track.listToJson(liked));
                JSONArray f = new JSONArray();
                for (Entity e : following) f.put(e.toJson());
                o.put("following", f);
                JSONArray fr = new JSONArray();
                for (Friend x : friends) fr.put(x.toJson());
                o.put("friends", fr);
            } catch (Throwable ignored) {}
            return o;
        }

        static Snapshot fromJson(JSONObject o) {
            Snapshot s = new Snapshot();
            if (o == null) return s;
            s.userId = o.optString("userId", "");
            s.userName = o.optString("userName", "");
            s.updatedMs = o.optLong("updatedMs", 0);
            JSONArray a = o.optJSONArray("sections");
            if (a != null) {
                for (int i = 0; i < a.length(); i++) {
                    JSONObject it = a.optJSONObject(i);
                    if (it != null) s.sections.add(Section.fromJson(it));
                }
            }
            a = o.optJSONArray("playlists");
            if (a != null) {
                for (int i = 0; i < a.length(); i++) {
                    JSONObject it = a.optJSONObject(i);
                    if (it != null) s.playlists.add(Entity.fromJson(it));
                }
            }
            a = o.optJSONArray("artists");
            if (a != null) {
                for (int i = 0; i < a.length(); i++) {
                    JSONObject it = a.optJSONObject(i);
                    if (it != null) s.artists.add(Entity.fromJson(it));
                }
            }
            s.liked.addAll(Track.listFromJson(o.optJSONArray("liked")));
            a = o.optJSONArray("following");
            if (a != null) {
                for (int i = 0; i < a.length(); i++) {
                    JSONObject it = a.optJSONObject(i);
                    if (it != null) s.following.add(Entity.fromJson(it));
                }
            }
            a = o.optJSONArray("friends");
            if (a != null) {
                for (int i = 0; i < a.length(); i++) {
                    JSONObject it = a.optJSONObject(i);
                    if (it != null) s.friends.add(Friend.fromJson(it));
                }
            }
            return s;
        }
    }

    // =================================================================== cache

    private static File cacheFile(Context c) {
        return new File(LocalLibrary.baseDir(c), "spotify_sync.json");
    }

    public static Snapshot readCache(Context c) {
        try {
            File f = cacheFile(c);
            if (!f.exists()) return null;
            String s = readAll(new java.io.FileInputStream(f));
            return Snapshot.fromJson(new JSONObject(s));
        } catch (Throwable t) {
            Log.w(TAG, "readCache: " + t);
            return null;
        }
    }

    private static void writeCache(Context c, Snapshot s) {
        try {
            File tmp = new File(LocalLibrary.baseDir(c), "spotify_sync.json.tmp");
            try (FileOutputStream fo = new FileOutputStream(tmp)) {
                fo.write(s.toJson().toString().getBytes(StandardCharsets.UTF_8));
            }
            File dst = cacheFile(c);
            if (!tmp.renameTo(dst)) {
                try (FileOutputStream fo = new FileOutputStream(dst)) {
                    fo.write(s.toJson().toString().getBytes(StandardCharsets.UTF_8));
                }
                tmp.delete();
            }
        } catch (Throwable t) {
            Log.w(TAG, "writeCache: " + t);
        }
    }

    /** Сохранить реальное число треков плейлиста в кэш после открытия. */
    public static void updatePlaylistCount(Context c, String uri, int count) {
        if (c == null || uri == null || uri.isEmpty() || count <= 0) return;
        try {
            Snapshot s = readCache(c);
            if (s == null || s.playlists == null) return;
            boolean changed = false;
            for (Entity e : s.playlists) {
                if (e != null && uri.equals(e.uri) && e.count != count) {
                    e.count = count;
                    changed = true;
                }
            }
            if (changed) writeCache(c, s);
        } catch (Throwable t) {
            Log.w(TAG, "updatePlaylistCount: " + t);
        }
    }

    // =================================================================== saved tracks (for full-length download)

    /**
     * Треки, пришедшие из синхронизации Spotify (лайки + открытые плейлисты). Пишутся в library.json
     * под ключом "spotify", чтобы DeviceSync качал для них полные файлы на телефон.
     */
    private static File savedFile(Context c) {
        return new File(LocalLibrary.baseDir(c), "spotify_tracks.json");
    }

    public static List<Track> savedTracks(Context c) {
        List<Track> out = new ArrayList<>();
        try {
            File f = savedFile(c);
            if (!f.exists()) return out;
            String s = readAll(new java.io.FileInputStream(f));
            out.addAll(Track.listFromJson(new JSONObject(s).optJSONArray("tracks")));
        } catch (Throwable t) {
            Log.w(TAG, "savedTracks: " + t);
        }
        return out;
    }

    /** Дописать треки в bucket "spotify" (без дублей, с ограничением по размеру). */
    public static void addSavedTracks(Context c, List<Track> tracks) {
        if (tracks == null || tracks.isEmpty()) return;
        try {
            List<Track> cur = savedTracks(c);
            java.util.LinkedHashMap<String, Track> map = new java.util.LinkedHashMap<>();
            for (Track t : cur) {
                if (t != null && t.id != null && !t.id.isEmpty()) map.put(t.id, t);
            }
            boolean changed = false;
            for (Track t : tracks) {
                if (t == null || t.id == null || t.id.isEmpty() || t.title == null || t.title.isEmpty()) continue;
                if (!map.containsKey(t.id)) { map.put(t.id, t); changed = true; }
            }
            if (!changed) return;
            List<Track> out = new ArrayList<>(map.values());
            while (out.size() > MAX_SAVED) out.remove(out.size() - 1);
            JSONObject o = new JSONObject();
            o.put("tracks", Track.listToJson(out));
            o.put("updated", System.currentTimeMillis());
            File tmp = new File(LocalLibrary.baseDir(c), "spotify_tracks.json.tmp");
            try (FileOutputStream fo = new FileOutputStream(tmp)) {
                fo.write(o.toString().getBytes(StandardCharsets.UTF_8));
            }
            File dst = savedFile(c);
            if (!tmp.renameTo(dst)) {
                try (FileOutputStream fo = new FileOutputStream(dst)) {
                    fo.write(o.toString().getBytes(StandardCharsets.UTF_8));
                }
                tmp.delete();
            }
            Log.i(TAG, "saved spotify tracks: " + out.size());
            LocalLibrary.export(c);
        } catch (Throwable t) {
            Log.w(TAG, "addSavedTracks: " + t);
        }
    }

    public static boolean removeSavedTrack(Context c, String id) {
        if (c == null || id == null || id.isEmpty()) return false;
        try {
            List<Track> cur = savedTracks(c);
            boolean removed = false;
            for (int i = cur.size() - 1; i >= 0; i--) {
                Track t = cur.get(i);
                if (t != null && id.equals(t.id)) {
                    cur.remove(i);
                    removed = true;
                }
            }
            if (!removed) return false;
            JSONObject o = new JSONObject();
            o.put("tracks", Track.listToJson(cur));
            o.put("updated", System.currentTimeMillis());
            File tmp = new File(LocalLibrary.baseDir(c), "spotify_tracks.json.tmp");
            try (FileOutputStream fo = new FileOutputStream(tmp)) {
                fo.write(o.toString().getBytes(StandardCharsets.UTF_8));
            }
            File dst = savedFile(c);
            if (!tmp.renameTo(dst)) {
                try (FileOutputStream fo = new FileOutputStream(dst)) {
                    fo.write(o.toString().getBytes(StandardCharsets.UTF_8));
                }
                tmp.delete();
            }
            LocalLibrary.export(c);
            return true;
        } catch (Throwable t) {
            Log.w(TAG, "removeSavedTrack: " + t);
            return false;
        }
    }

    private static final int MAX_SAVED = 200;

    // =================================================================== sync

    /** Быстрое получение текущего профиля Spotify (id, name) без полной синхронизации. */
    public static String[] fetchMe(String auth) throws Exception {
        if (auth == null || auth.isEmpty()) throw new SpotifyApi.AuthException("no token");
        JSONObject resp = pathfinder("profileAttributes", HASH_PROFILE, new JSONObject(), auth);
        JSONObject data = resp.optJSONObject("data");
        JSONObject me = data == null ? null : data.optJSONObject("me");
        JSONObject pr = me == null ? null : me.optJSONObject("profile");
        if (pr == null) return new String[]{"", ""};
        return new String[]{idOf(pr.optString("uri", "")), pr.optString("name", "")};
    }

    /**
     * Полная синхронизация. Бросает {@link SpotifyApi.AuthException}, если токен протух.
     * Частичный сбой одной секции не роняет остальные.
     */
    public static Snapshot sync(Context c, String auth) throws Exception {
        if (auth == null || auth.isEmpty()) throw new SpotifyApi.AuthException("no token");
        Snapshot s = new Snapshot();
        s.updatedMs = System.currentTimeMillis();

        // 1) кто мы — profileAttributes отдаёт data.me.profile (uri/name/username).
        //    spclient /user-profile-view/v3/profile/me не годится: "me" там резолвится в чужой
        //    legacy-аккаунт с юзернеймом "me" (проверено 22.12 — вернул не наш профиль).
        try {
            JSONObject resp = pathfinder("profileAttributes", HASH_PROFILE, new JSONObject(), auth);
            JSONObject data = resp.optJSONObject("data");
            JSONObject me = data == null ? null : data.optJSONObject("me");
            JSONObject pr = me == null ? null : me.optJSONObject("profile");
            if (pr != null) {
                s.userId = idOf(pr.optString("uri", ""));
                s.userName = pr.optString("name", "");
            }
        } catch (SpotifyApi.AuthException ae) {
            throw ae;
        } catch (Throwable t) {
            Log.w(TAG, "profile: " + t);
        }

        // 2) рекомендации (главная Spotify)
        try {
            s.sections.addAll(home(auth));
        } catch (SpotifyApi.AuthException ae) {
            throw ae;
        } catch (Throwable t) {
            Log.w(TAG, "home: " + t);
        }

        // 3) медиатека: плейлисты + исполнители
        try {
            library(auth, s);
        } catch (SpotifyApi.AuthException ae) {
            throw ae;
        } catch (Throwable t) {
            Log.w(TAG, "library: " + t);
        }

        // 4) лайкнутые треки
        try {
            s.liked.addAll(likedTracks(auth, 100));
        } catch (SpotifyApi.AuthException ae) {
            throw ae;
        } catch (Throwable t) {
            Log.w(TAG, "liked: " + t);
        }

        // 5) подписки + активность друзей
        if (!s.userId.isEmpty()) {
            try {
                s.following.addAll(following(auth, s.userId));
            } catch (Throwable t) {
                Log.w(TAG, "following: " + t);
            }
        }
        try {
            s.friends.addAll(friends(auth));
        } catch (Throwable t) {
            Log.w(TAG, "friends: " + t);
        }

        writeCache(c, s);
        Log.i(TAG, "synced: sections=" + s.sections.size() + " playlists=" + s.playlists.size()
                + " artists=" + s.artists.size() + " liked=" + s.liked.size()
                + " following=" + s.following.size() + " friends=" + s.friends.size());
        return s;
    }

    // ------------------------------------------------------------------- home

    public static List<Section> home(String auth) throws Exception {
        JSONObject v = new JSONObject();
        v.put("includeHomeChapterVideoCards", false);
        v.put("homeEndUserIntegration", "INTEGRATION_WEB_PLAYER");
        v.put("timeZone", TimeZone.getDefault().getID());
        v.put("sp_t", "");
        v.put("facet", "");
        v.put("sectionItemsLimit", 10);
        v.put("includeEpisodeContentRatingsV2", true);

        JSONObject resp = pathfinder("home", HASH_HOME, v, auth);
        List<Section> out = new ArrayList<>();
        JSONObject data = resp.optJSONObject("data");
        if (data == null) return out;
        JSONObject h = data.optJSONObject("home");
        if (h == null) return out;
        JSONObject sc = h.optJSONObject("sectionContainer");
        if (sc == null) return out;
        JSONObject secs = sc.optJSONObject("sections");
        if (secs == null) return out;
        JSONArray items = secs.optJSONArray("items");
        if (items == null) return out;

        for (int i = 0; i < items.length(); i++) {
            JSONObject s = items.optJSONObject(i);
            if (s == null) continue;
            JSONObject sd = s.optJSONObject("data");
            Section sec = new Section();
            sec.typename = sd == null ? "" : sd.optString("__typename", "");
            if (sd != null) {
                JSONObject t = sd.optJSONObject("title");
                if (t != null) sec.title = t.optString("transformedLabel", t.optString("translatedBaseText", ""));
                if (sec.title.isEmpty()) sec.title = sd.optString("name", "");
            }
            JSONObject si = s.optJSONObject("sectionItems");
            JSONArray arr = si == null ? null : si.optJSONArray("items");
            if (arr != null) {
                for (int k = 0; k < arr.length(); k++) {
                    JSONObject it = arr.optJSONObject(k);
                    if (it == null) continue;
                    Entity e = entityFromWrapper(it.optJSONObject("content"));
                    if (e != null && !e.name.isEmpty()) sec.items.add(e);
                }
            }
            if (!sec.items.isEmpty()) out.add(sec);
        }
        return out;
    }

    // ------------------------------------------------------------------- library

    private static void library(String auth, Snapshot s) throws Exception {
        JSONObject resp = pathfinder("libraryV3", HASH_LIBRARY, new JSONObject(), auth);
        JSONObject data = resp.optJSONObject("data");
        if (data == null) return;
        JSONObject me = data.optJSONObject("me");
        if (me == null) return;
        JSONObject lib = me.optJSONObject("libraryV3");
        if (lib == null) return;
        JSONArray items = lib.optJSONArray("items");
        if (items == null) return;
        for (int i = 0; i < items.length(); i++) {
            JSONObject it = items.optJSONObject(i);
            if (it == null) continue;
            Entity e = entityFromWrapper(it.optJSONObject("item"));
            if (e == null || e.name.isEmpty()) continue;
            if (e.isPlaylist()) s.playlists.add(e);
            else if (e.isArtist()) s.artists.add(e);
        }
    }

    // ------------------------------------------------------------------- playlist tracks

    /** Результат загрузки плейлиста: треки + сколько их всего и сколько пропущено (недоступны). */
    public static final class PlaylistResult {
        public final List<Track> tracks = new ArrayList<>();
        public int total = 0;
        public int skipped = 0;
    }

    /** Треки плейлиста Spotify (первые {@code limit}) — с пагинацией по offset. */
    public static List<Track> playlistTracks(String uri, String auth, int limit) throws Exception {
        return playlistTracksFull(uri, auth, limit).tracks;
    }

    /**
     * Все треки плейлиста (до {@code limit}). Раньше читалась только первая страница ответа
     * (≈50 треков), из-за чего плейлисты на 60+ песен обрезались.
     * Пагинация осторожная: первая страница идёт как раньше, дальше передаём {@code offset};
     * если сервер его не поддерживает (страница повторилась или пришла ошибка) — отдаём то, что есть.
     */
    public static PlaylistResult playlistTracksFull(String uri, String auth, int limit) throws Exception {
        PlaylistResult res = new PlaylistResult();
        int offset = 0;
        java.util.List<String> prevUids = new ArrayList<>();
        boolean withLimit = true; // limit=100 проверен на этом запросе: сервер отдаёт до 100 треков за раз
        for (int page = 0; page < 40 && res.tracks.size() < limit; page++) {
            JSONObject pl = playlistPage(uri, offset, withLimit, auth);
            if (pl == null && page == 0 && withLimit) {
                // сервер не принял limit — откатываемся на запрос без него (как было раньше)
                withLimit = false;
                pl = playlistPage(uri, offset, false, auth);
            }
            if (pl == null) break;
            JSONObject content = pl.optJSONObject("content");
            if (content == null) break;
            int total = content.optInt("totalCount", 0);
            if (total > res.total) res.total = total;
            JSONArray items = content.optJSONArray("items");
            if (items == null || items.length() == 0) break;

            java.util.List<String> uids = new ArrayList<>();
            for (int i = 0; i < items.length(); i++) {
                JSONObject it = items.optJSONObject(i);
                if (it != null) uids.add(it.optString("uid", ""));
            }
            if (page > 0 && uids.equals(prevUids)) break; // страница не сдвинулась — offset не поддержан
            prevUids = uids;

            for (int i = 0; i < items.length(); i++) {
                if (res.tracks.size() >= limit) break;
                JSONObject it = items.optJSONObject(i);
                if (it == null) continue;
                JSONObject w = it.optJSONObject("itemV2");
                if (w == null) w = it.optJSONObject("item");
                Track t = trackFromWrapper(w, it.optString("uid", ""));
                if (t == null) { res.skipped++; continue; }
                res.tracks.add(t); // дубликаты в плейлисте сохраняем как в оригинале
            }

            int next = offset + items.length();
            JSONObject pi = content.optJSONObject("pagingInfo");
            if (pi != null) {
                int no = pi.optInt("nextOffset", -1);
                if (no > next) next = no;
            }
            if (next <= offset) break;
            if (res.total > 0 && next >= res.total) break;
            offset = next;
        }
        return res;
    }

    private static final int PAGE_SIZE = 100;

    /** Одна страница плейлиста; {@code null}, если ответ пустой или с ошибкой (кроме истёкшего токена). */
    private static JSONObject playlistPage(String uri, int offset, boolean withLimit, String auth) throws Exception {
        JSONObject v = new JSONObject();
        v.put("uri", uri);
        v.put("enableWatchFeedEntrypoint", false);
        if (offset > 0) v.put("offset", offset);
        if (withLimit) v.put("limit", PAGE_SIZE);
        JSONObject resp;
        try {
            resp = pathfinder("fetchPlaylist", HASH_PLAYLIST, v, auth);
        } catch (SpotifyApi.AuthException e) {
            throw e; // токен истёк — вызывающий покажет перелогин
        } catch (IllegalStateException | org.json.JSONException e) {
            return null; // запрос не прошёл — вызывающий откатится на вариант без limit или остановится
        }
        JSONObject data = resp == null ? null : resp.optJSONObject("data");
        return data == null ? null : data.optJSONObject("playlistV2");
    }

    /** Метаданные плейлиста (название/обложка/описание) — для шапки страницы. */
    public static Entity playlistInfo(String uri, String auth) throws Exception {
        JSONObject v = new JSONObject();
        v.put("uri", uri);
        v.put("enableWatchFeedEntrypoint", false);
        JSONObject resp = pathfinder("fetchPlaylistMetadata", HASH_PLAYLIST, v, auth);
        JSONObject data = resp.optJSONObject("data");
        if (data == null) return null;
        JSONObject pl = data.optJSONObject("playlistV2");
        if (pl == null) return null;
        Entity e = new Entity();
        e.kind = "playlist";
        e.uri = pl.optString("uri", uri);
        e.name = pl.optString("name", "");
        e.subtitle = pl.optString("description", "");
        e.art = artFromImages(pl.optJSONObject("images"));
        if (e.art.isEmpty()) e.art = artFromVisualIdentity(pl.optJSONObject("visualIdentity"));
        JSONObject ow = pl.optJSONObject("ownerV2");
        if (ow != null) {
            JSONObject od = ow.optJSONObject("data");
            if (od != null) e.owner = od.optString("name", "");
        }
        JSONObject c = pl.optJSONObject("content");
        if (c != null) e.count = c.optInt("totalCount", 0);
        return e;
    }

    // ------------------------------------------------------------------- liked

    public static List<Track> likedTracks(String auth, int limit) throws Exception {
        List<Track> out = new ArrayList<>();
        int offset = 0;
        while (out.size() < limit) {
            JSONObject v = new JSONObject();
            v.put("offset", offset);
            v.put("limit", 50);
            JSONObject resp = pathfinder("fetchLibraryTracks", HASH_LIB_TRACKS, v, auth);
            JSONObject data = resp.optJSONObject("data");
            if (data == null) break;
            JSONObject me = data.optJSONObject("me");
            if (me == null) break;
            JSONObject lib = me.optJSONObject("library");
            if (lib == null) break;
            JSONObject tr = lib.optJSONObject("tracks");
            if (tr == null) break;
            JSONArray items = tr.optJSONArray("items");
            if (items == null || items.length() == 0) break;
            for (int i = 0; i < items.length(); i++) {
                JSONObject it = items.optJSONObject(i);
                if (it == null) continue;
                JSONObject w = it.optJSONObject("track");
                if (w == null) continue;
                Track t = trackFromWrapper(w, "");
                if (t != null) out.add(t);
            }
            JSONObject pi = tr.optJSONObject("pagingInfo");
            int total = tr.optInt("totalCount", 0);
            offset += items.length();
            if (pi != null && pi.optInt("limit", 0) <= 0) break;
            if (total > 0 && offset >= total) break;
        }
        return out;
    }

    // ------------------------------------------------------------------- friends

    /** Активность друзей: кто что слушает прямо сейчас. */
    public static List<Friend> friends(String auth) throws Exception {
        List<Friend> out = new ArrayList<>();
        JSONObject o = spclientGet(SPCLIENT + "/presence-view/v1/buddylist", auth);
        if (o == null) return out;
        JSONArray arr = o.optJSONArray("friends");
        if (arr == null) return out;
        for (int i = 0; i < arr.length(); i++) {
            JSONObject f = arr.optJSONObject(i);
            if (f == null) continue;
            Friend fr = new Friend();
            fr.timestamp = f.optLong("timestamp", 0);
            JSONObject u = f.optJSONObject("user");
            if (u != null) {
                fr.name = u.optString("name", "");
                fr.uri = u.optString("uri", "");
                fr.art = firstNonEmpty(u.optString("imageUrl", ""), u.optString("image_url", ""));
            }
            JSONObject t = f.optJSONObject("track");
            if (t != null) {
                fr.trackId = idOf(t.optString("uri", ""));
                fr.trackTitle = t.optString("name", "");
                fr.trackArt = firstNonEmpty(t.optString("imageUrl", ""), t.optString("image_url", ""));
                JSONObject ar = t.optJSONObject("artist");
                if (ar != null) {
                    fr.trackArtists = ar.optString("name", "");
                } else {
                    fr.trackArtists = t.optString("artistName", "");
                }
            }
            if (!fr.name.isEmpty()) out.add(fr);
        }
        return out;
    }

    /** На кого подписан пользователь (исполнители и пользователи). */
    public static List<Entity> following(String auth, String userId) throws Exception {
        List<Entity> out = new ArrayList<>();
        if (userId == null || userId.isEmpty()) return out;
        JSONObject o = spclientGet(SPCLIENT + "/user-profile-view/v3/profile/" + userId + "/following", auth);
        if (o == null) return out;
        JSONArray arr = o.optJSONArray("profiles");
        if (arr == null) return out;
        for (int i = 0; i < arr.length(); i++) {
            JSONObject p = arr.optJSONObject(i);
            if (p == null) continue;
            Entity e = new Entity();
            e.uri = p.optString("uri", "");
            e.name = p.optString("name", "");
            e.art = p.optString("image_url", "");
            e.count = p.optInt("followers_count", 0);
            e.kind = e.uri.startsWith("spotify:artist:") ? "artist" : "user";
            e.subtitle = e.isArtist() ? "Исполнитель" : "Пользователь";
            if (!e.name.isEmpty()) out.add(e);
        }
        return out;
    }

    // =================================================================== parsing helpers

    private static Entity entityFromWrapper(JSONObject wrapper) {
        if (wrapper == null) return null;
        String type = wrapper.optString("__typename", "");
        JSONObject d = wrapper.optJSONObject("data");
        if (d == null) return null;
        Entity e = new Entity();
        e.uri = firstNonEmpty(d.optString("uri", ""), wrapper.optString("_uri", ""));
        if ("PlaylistResponseWrapper".equals(type) || "Playlist".equals(d.optString("__typename", ""))) {
            e.kind = "playlist";
            e.name = d.optString("name", "");
            e.art = artFromImages(d.optJSONObject("images"));
            if (e.art.isEmpty()) e.art = artFromVisualIdentity(d.optJSONObject("visualIdentity"));
            e.subtitle = "Плейлист";
            JSONObject ow = d.optJSONObject("ownerV2");
            if (ow != null) {
                JSONObject od = ow.optJSONObject("data");
                if (od != null) e.owner = od.optString("name", "");
            }
            if (!e.owner.isEmpty()) e.subtitle = "Плейлист · " + e.owner;
            JSONObject c = d.optJSONObject("content");
            if (c != null) e.count = c.optInt("totalCount", 0);
        } else if ("AlbumResponseWrapper".equals(type)) {
            e.kind = "album";
            e.name = d.optString("name", "");
            e.art = bestArt(d.optJSONObject("coverArt"));
            if (e.art.isEmpty()) e.art = artFromVisualIdentity(d.optJSONObject("visualIdentity"));
            e.subtitle = "Альбом";
            String ar = artistsOf(d);
            if (!ar.isEmpty()) e.subtitle = "Альбом · " + ar;
        } else if ("ArtistResponseWrapper".equals(type)) {
            e.kind = "artist";
            JSONObject pr = d.optJSONObject("profile");
            e.name = pr == null ? "" : pr.optString("name", "");
            if (e.name.isEmpty()) e.name = d.optString("name", "");
            JSONObject vis = d.optJSONObject("visuals");
            if (vis != null) e.art = firstSource(vis.optJSONObject("avatarImage"));
            if (e.art.isEmpty()) e.art = artFromVisualIdentity(d.optJSONObject("visualIdentity"));
            e.subtitle = "Исполнитель";
        } else {
            return null;
        }
        return e;
    }

    /** Трек из обёртки pathfinder ({data:{...}} либо {_uri, data:{...}}). */
    private static Track trackFromWrapper(JSONObject wrapper, String fallbackUri) {
        if (wrapper == null) return null;
        JSONObject d = wrapper.optJSONObject("data");
        if (d == null) return null;
        if (!"Track".equals(d.optString("__typename", "Track"))) return null;
        JSONObject play = d.optJSONObject("playability");
        if (play != null && !play.optBoolean("playable", true)) return null;

        Track t = new Track();
        t.uri = firstNonEmpty(d.optString("uri", ""), wrapper.optString("_uri", ""), fallbackUri);
        t.id = idOf(t.uri);
        t.title = d.optString("name", "");
        if (t.id.isEmpty() || t.title.isEmpty()) return null;
        t.artists = artistsOf(d);
        t.artistUri = firstArtistUri(d);
        JSONObject alb = d.optJSONObject("albumOfTrack");
        if (alb != null) {
            t.album = alb.optString("name", "");
            t.albumUri = alb.optString("uri", "");
            t.art = bestArt(alb.optJSONObject("coverArt"));
        }
        JSONObject dur = d.optJSONObject("trackDuration");
        if (dur == null) dur = d.optJSONObject("duration");
        t.durationMs = dur == null ? 0 : dur.optLong("totalMilliseconds", 0);
        return t;
    }

    private static String firstArtistUri(JSONObject d) {
        JSONObject ars = d.optJSONObject("artists");
        JSONArray ai = ars == null ? null : ars.optJSONArray("items");
        if (ai == null) return "";
        for (int k = 0; k < ai.length(); k++) {
            JSONObject a = ai.optJSONObject(k);
            if (a == null) continue;
            String u = a.optString("uri", "");
            if (u.startsWith("spotify:artist:")) return u;
        }
        return "";
    }

    private static String artistsOf(JSONObject d) {
        JSONObject ars = d.optJSONObject("artists");
        if (ars == null) return "";
        JSONArray ai = ars.optJSONArray("items");
        if (ai == null) return "";
        StringBuilder sb = new StringBuilder();
        for (int k = 0; k < ai.length(); k++) {
            JSONObject a = ai.optJSONObject(k);
            if (a == null) continue;
            JSONObject pr = a.optJSONObject("profile");
            String nm = pr == null ? a.optString("name", "") : pr.optString("name", "");
            if (nm.isEmpty()) continue;
            if (sb.length() > 0) sb.append(", ");
            sb.append(nm);
        }
        return sb.toString();
    }

    static String idOf(String uri) {
        if (uri == null) return "";
        int i = uri.lastIndexOf(':');
        return i >= 0 && i < uri.length() - 1 ? uri.substring(i + 1) : uri;
    }

    private static String firstNonEmpty(String... vals) {
        for (String v : vals) {
            if (v != null && !v.isEmpty()) return v;
        }
        return "";
    }

    private static String bestArt(JSONObject coverArt) {
        if (coverArt == null) return "";
        JSONArray src = coverArt.optJSONArray("sources");
        if (src == null) return "";
        String best = "";
        int bestH = -1;
        for (int i = 0; i < src.length(); i++) {
            JSONObject s = src.optJSONObject(i);
            if (s == null) continue;
            int h = s.optInt("height", 0);
            String u = s.optString("url", "");
            if (u.isEmpty()) continue;
            if (h >= bestH) { bestH = h; best = u; }
        }
        return best;
    }

    private static String artFromImages(JSONObject images) {
        if (images == null) return "";
        JSONArray ii = images.optJSONArray("items");
        if (ii == null || ii.length() == 0) return "";
        return firstSource(ii.optJSONObject(0));
    }

    private static String firstSource(JSONObject img) {
        if (img == null) return "";
        JSONArray src = img.optJSONArray("sources");
        if (src == null || src.length() == 0) return "";
        String best = "";
        int bestH = -1;
        for (int i = 0; i < src.length(); i++) {
            JSONObject s = src.optJSONObject(i);
            if (s == null) continue;
            int h = s.optInt("height", 0);
            String u = s.optString("url", "");
            if (u.isEmpty()) continue;
            if (h > bestH) { bestH = h; best = u; }
        }
        return best;
    }

    private static String artFromVisualIdentity(JSONObject vi) {
        if (vi == null) return "";
        JSONObject sq = vi.optJSONObject("squareCoverImage");
        if (sq == null) return "";
        String u = firstSource(sq);
        if (!u.isEmpty()) return u;
        JSONArray src = sq.optJSONArray("sources");
        if (src != null && src.length() > 0) {
            JSONObject s = src.optJSONObject(0);
            if (s != null) return s.optString("url", "");
        }
        return "";
    }

    // =================================================================== HTTP

    private static JSONObject pathfinder(String op, String hash, JSONObject variables, String auth) throws Exception {
        JSONObject ext = new JSONObject();
        JSONObject pq = new JSONObject();
        pq.put("version", 1);
        pq.put("sha256Hash", hash);
        ext.put("persistedQuery", pq);

        JSONObject body = new JSONObject();
        body.put("variables", variables);
        body.put("operationName", op);
        body.put("extensions", ext);

        String resp = httpPost(PF, body.toString(), auth);
        return new JSONObject(resp);
    }

    private static JSONObject spclientGet(String url, String auth) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(10000);
        c.setReadTimeout(20000);
        c.setRequestProperty("Authorization", auth);
        c.setRequestProperty("Accept", "application/json");
        c.setRequestProperty("App-Platform", "WebPlayer");
        c.setRequestProperty("Origin", "https://open.spotify.com");
        c.setRequestProperty("Referer", "https://open.spotify.com/");
        c.setRequestProperty("User-Agent", UA);
        int code = c.getResponseCode();
        InputStream in = code >= 400 ? c.getErrorStream() : c.getInputStream();
        String resp = readAll(in);
        c.disconnect();
        if (code == 401 || code == 403) throw new SpotifyApi.AuthException("HTTP " + code);
        if (code >= 400) throw new IllegalStateException("HTTP " + code + ": " + cut(resp, 160));
        return new JSONObject(resp);
    }

    private static String httpPost(String urlStr, String body, String auth) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(urlStr).openConnection();
        c.setRequestMethod("POST");
        c.setConnectTimeout(10000);
        c.setReadTimeout(25000);
        c.setDoOutput(true);
        c.setRequestProperty("Authorization", auth);
        c.setRequestProperty("Content-Type", "application/json;charset=UTF-8");
        c.setRequestProperty("Accept", "application/json");
        c.setRequestProperty("App-Platform", "WebPlayer");
        c.setRequestProperty("Origin", "https://open.spotify.com");
        c.setRequestProperty("Referer", "https://open.spotify.com/");
        c.setRequestProperty("User-Agent", UA);
        byte[] out = body.getBytes(StandardCharsets.UTF_8);
        c.setFixedLengthStreamingMode(out.length);
        try (OutputStream os = c.getOutputStream()) {
            os.write(out);
        }
        int code = c.getResponseCode();
        InputStream in = code >= 400 ? c.getErrorStream() : c.getInputStream();
        String resp = readAll(in);
        c.disconnect();
        if (code == 401 || code == 403) throw new SpotifyApi.AuthException("HTTP " + code);
        if (code >= 400) throw new IllegalStateException("HTTP " + code + ": " + cut(resp, 160));
        return resp;
    }

    private static String readAll(InputStream in) throws Exception {
        if (in == null) return "";
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) > 0) bo.write(buf, 0, n);
        in.close();
        return new String(bo.toByteArray(), StandardCharsets.UTF_8);
    }

    private static String cut(String s, int n) {
        if (s == null) return "";
        return s.length() <= n ? s : s.substring(0, n);
    }
}
