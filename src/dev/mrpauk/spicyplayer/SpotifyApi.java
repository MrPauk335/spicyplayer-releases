package dev.mrpauk.spicyplayer;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Spotify catalog access:
 *  - search: api-partner.spotify.com pathfinder (same persisted query the web player uses),
 *    authorized by the session token captured from our hidden WebView login;
 *  - preview: open.spotify.com/embed page carries the 30s preview mp3 URL (DRM-free, works on Free accounts).
 */
public final class SpotifyApi {

    private static final String PF = "https://api-partner.spotify.com/pathfinder/v2/query";
    private static final String SEARCH_OP = "searchSuggestions";
    private static final String SEARCH_HASH = "384b40abf8539c17d0627bc004f87b92b98bead65ff7173f68895633c66b1c06";
    /** Полный профиль исполнителя: топ-треки, альбомы/синглы/сборники, аватар, слушатели. */
    private static final String ARTIST_OP = "queryArtistOverview";
    private static final String ARTIST_HASH = "eafb1620d783ece118e72fbfede2b0064483e029d3c1aafafa1c2de0e25a89e7";
    /** Все треки альбома (постранично, по 50). */
    private static final String ALBUM_OP = "queryAlbumTracks";
    private static final String ALBUM_HASH = "0b6ce3511e1b02e4a40fa95440f992acbe85080eb308af9194322d708fc1914f";
    private static final String UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36";
    private static final Pattern PREVIEW = Pattern.compile("\"audioPreview\"\\s*:\\s*\\{\\s*\"url\"\\s*:\\s*\"([^\"]+)\"");

    private SpotifyApi() {}

    public static final class Item {
        public String title = "";
        public String subtitle = "";
        public String art = "";
        public String uri = "";
    }

    public static final class Results {
        public final List<Track> tracks = new ArrayList<>();
        public final List<Item> artists = new ArrayList<>();
        public final List<Item> albums = new ArrayList<>();
        public final List<Item> playlists = new ArrayList<>();
    }

    /** Альбом / сингл / сборник из дискографии исполнителя. */
    public static final class Release {
        public String name = "";
        public String uri = "";
        public String id = "";
        public String art = "";
        public String type = ""; // ALBUM | SINGLE | COMPILATION
        public int year = 0;
        public int trackCount = 0;
    }

    /** Профиль исполнителя из queryArtistOverview. */
    public static final class ArtistOverview {
        public String id = "";
        public String name = "";
        public String avatar = "";
        public String header = "";
        public long monthlyListeners = 0;
        public long followers = 0;
        public final List<Track> topTracks = new ArrayList<>();
        public final List<Release> albums = new ArrayList<>();
        public final List<Release> singles = new ArrayList<>();
        public final List<Release> compilations = new ArrayList<>();
    }

    /** Thrown when the web session token is missing/expired. */
    public static final class AuthException extends Exception {
        public AuthException(String m) { super(m); }
    }

    // ---------------------------------------------------------------- pathfinder ops

    private static String pfQuery(String op, String hash, JSONObject variables, String auth) throws Exception {
        if (auth == null || auth.isEmpty()) throw new AuthException("no token");
        JSONObject pq = new JSONObject();
        pq.put("version", 1);
        pq.put("sha256Hash", hash);
        JSONObject ext = new JSONObject();
        ext.put("persistedQuery", pq);
        JSONObject body = new JSONObject();
        body.put("variables", variables);
        body.put("operationName", op);
        body.put("extensions", ext);
        return httpPost(PF, body.toString(), auth);
    }

    /**
     * Полный профиль исполнителя (queryArtistOverview): топ-10 треков, до 10 альбомов, 10 синглов,
     * сборники, аватар, шапка, слушатели в месяц и подписчики. Раньше страница артиста показывала только
     * треки из библиотеки (у Noize MC — 8 штук).
     */
    public static ArtistOverview artistOverview(String artistIdOrUri, String auth) throws Exception {
        if (auth == null || auth.isEmpty()) throw new AuthException("no token");
        String uri = artistIdOrUri == null ? "" : artistIdOrUri.trim();
        if (!uri.startsWith("spotify:artist:")) uri = "spotify:artist:" + uri;
        JSONObject v = new JSONObject();
        v.put("uri", uri);
        v.put("locale", "");
        v.put("preReleaseV2", false);
        v.put("includeMusicVideoPreviews", false);
        String resp = pfQuery(ARTIST_OP, ARTIST_HASH, v, auth);
        ArtistOverview o = new ArtistOverview();
        JSONObject root = new JSONObject(resp).optJSONObject("data");
        JSONObject au = root == null ? null : root.optJSONObject("artistUnion");
        if (au == null) throw new IllegalStateException("no artistUnion");
        o.id = au.optString("id", "");
        JSONObject pr = au.optJSONObject("profile");
        o.name = pr == null ? "" : pr.optString("name", "");
        JSONObject st = au.optJSONObject("stats");
        if (st != null) {
            o.monthlyListeners = st.optLong("monthlyListeners", 0);
            o.followers = st.optLong("followers", 0);
        }
        JSONObject vis = au.optJSONObject("visuals");
        if (vis != null) o.avatar = bestArt(vis.optJSONObject("avatarImage"));
        if (o.avatar.isEmpty()) o.avatar = artFromVisualIdentity(au.optJSONObject("visualIdentity"));
        JSONObject hi = au.optJSONObject("headerImage");
        if (hi != null) {
            JSONObject hd = hi.optJSONObject("data");
            if (hd != null) o.header = bestArt(hd);
        }
        JSONObject disc = au.optJSONObject("discography");
        if (disc != null) {
            JSONObject tt = disc.optJSONObject("topTracks");
            JSONArray ti = tt == null ? null : tt.optJSONArray("items");
            if (ti != null) {
                for (int i = 0; i < ti.length(); i++) {
                    JSONObject it = ti.optJSONObject(i);
                    if (it == null) continue;
                    Track t = parseTrack(it.optJSONObject("track"));
                    if (t != null) o.topTracks.add(t);
                }
            }
            parseReleases(disc.optJSONObject("albums"), o.albums);
            parseReleases(disc.optJSONObject("singles"), o.singles);
            parseReleases(disc.optJSONObject("compilations"), o.compilations);
        }
        return o;
    }

    /** Все треки альбома по его uri/id (queryAlbumTracks, страницами по 50). */
    public static List<Track> albumTracks(String albumIdOrUri, String auth, String fallbackArt) throws Exception {
        return albumTracks(albumIdOrUri, auth, fallbackArt, "");
    }

    /** Все треки альбома по его uri/id (queryAlbumTracks, страницами по 50) с фолбэком названия и обложки. */
    public static List<Track> albumTracks(String albumIdOrUri, String auth, String fallbackArt, String fallbackAlbum) throws Exception {
        if (auth == null || auth.isEmpty()) throw new AuthException("no token");
        String uri = albumIdOrUri == null ? "" : albumIdOrUri.trim();
        if (!uri.startsWith("spotify:album:")) uri = "spotify:album:" + uri;
        List<Track> out = new ArrayList<>();
        int offset = 0;
        int total = Integer.MAX_VALUE;
        while (offset < total && offset < 500) {
            JSONObject v = new JSONObject();
            v.put("uri", uri);
            v.put("locale", "");
            v.put("offset", offset);
            v.put("limit", 50);
            String resp = pfQuery(ALBUM_OP, ALBUM_HASH, v, auth);
            JSONObject root = new JSONObject(resp).optJSONObject("data");
            JSONObject au = root == null ? null : root.optJSONObject("albumUnion");
            JSONObject tv = au == null ? null : au.optJSONObject("tracksV2");
            if (tv == null) break;
            total = tv.optInt("totalCount", 0);
            JSONArray items = tv.optJSONArray("items");
            if (items == null || items.length() == 0) break;
            int added = 0;
            for (int i = 0; i < items.length(); i++) {
                JSONObject it = items.optJSONObject(i);
                if (it == null) continue;
                Track t = parseTrack(it.optJSONObject("track"));
                if (t == null) continue;
                if (t.art.isEmpty() && fallbackArt != null) t.art = fallbackArt;
                if (t.album.isEmpty() && fallbackAlbum != null) t.album = fallbackAlbum;
                if (t.albumUri.isEmpty()) t.albumUri = uri;
                out.add(t);
                added++;
            }
            if (added == 0) break;
            offset += items.length();
            if (items.length() < 50) break;
        }
        return out;
    }

    private static Track parseTrack(JSONObject tr) {
        if (tr == null) return null;
        JSONObject play = tr.optJSONObject("playability");
        if (play != null && !play.optBoolean("playable", true)) return null;
        Track t = new Track();
        t.id = tr.optString("id", "");
        t.uri = tr.optString("uri", "");
        if (t.id.isEmpty() && t.uri.startsWith("spotify:track:")) t.id = t.uri.substring("spotify:track:".length());
        t.title = tr.optString("name", "");
        if (t.id.isEmpty() || t.title.isEmpty()) return null;
        JSONObject alb = tr.optJSONObject("albumOfTrack");
        if (alb != null) {
            t.album = alb.optString("name", "");
            t.albumUri = alb.optString("uri", "");
            t.art = bestArt(alb.optJSONObject("coverArt"));
        }
        JSONObject ars = tr.optJSONObject("artists");
        StringBuilder sb = new StringBuilder();
        if (ars != null) {
            JSONArray ai = ars.optJSONArray("items");
            if (ai != null) {
                for (int k = 0; k < ai.length(); k++) {
                    JSONObject a = ai.optJSONObject(k);
                    if (a == null) continue;
                    JSONObject pr = a.optJSONObject("profile");
                    String nm = pr == null ? "" : pr.optString("name", "");
                    if (nm.isEmpty()) continue;
                    if (sb.length() > 0) sb.append(", ");
                    sb.append(nm);
                    if (t.artistUri.isEmpty()) {
                        String u = a.optString("uri", "");
                        if (u.startsWith("spotify:artist:")) t.artistUri = u;
                    }
                }
            }
        }
        t.artists = sb.toString();
        JSONObject dur = tr.optJSONObject("duration");
        if (dur == null) dur = tr.optJSONObject("trackDuration");
        t.durationMs = dur == null ? 0 : dur.optLong("totalMilliseconds", 0);
        return t;
    }

    private static void parseReleases(JSONObject group, List<Release> out) {
        if (group == null) return;
        JSONArray items = group.optJSONArray("items");
        if (items == null) return;
        for (int i = 0; i < items.length(); i++) {
            JSONObject it = items.optJSONObject(i);
            if (it == null) continue;
            JSONObject rel = it.optJSONObject("releases");
            JSONArray ri = rel == null ? null : rel.optJSONArray("items");
            if (ri == null) continue;
            for (int k = 0; k < ri.length(); k++) {
                JSONObject r = ri.optJSONObject(k);
                if (r == null) continue;
                Release x = new Release();
                x.name = r.optString("name", "");
                x.uri = r.optString("uri", "");
                x.id = r.optString("id", "");
                x.type = r.optString("type", "");
                x.art = bestArt(r.optJSONObject("coverArt"));
                JSONObject dt = r.optJSONObject("date");
                if (dt != null) x.year = dt.optInt("year", 0);
                JSONObject trk = r.optJSONObject("tracks");
                if (trk != null) x.trackCount = trk.optInt("totalCount", 0);
                if (!x.name.isEmpty()) out.add(x);
            }
        }
    }

    /**
     * Поиск по каталогу Spotify. Раньше стоял limit 30 — поиск отдавал только «верхушку» (на «Noize MC»
     * 23 трека из 86), и половины песен в выдаче не было. Spotify принимает limit до 100 (150+ отдаёт пусто),
     * поэтому просим 100, а если ответ пустой — откатываемся на 30.
     */
    public static Results search(String query, String auth) throws Exception {
        if (auth == null || auth.isEmpty()) throw new AuthException("no token");
        Results r = searchLimit(query, auth, 100);
        if (r.tracks.isEmpty() && r.artists.isEmpty() && r.albums.isEmpty() && r.playlists.isEmpty()) {
            r = searchLimit(query, auth, 30);
        }
        return r;
    }

    private static Results searchLimit(String query, String auth, int limit) throws Exception {
        if (auth == null || auth.isEmpty()) throw new AuthException("no token");
        JSONObject variables = new JSONObject();
        variables.put("query", query);
        variables.put("limit", limit);
        variables.put("numberOfTopResults", limit);
        variables.put("offset", 0);
        variables.put("includeAuthors", true);
        variables.put("includeAlbumPreReleases", true);
        variables.put("includeEpisodeContentRatingsV2", true);

        String resp = pfQuery(SEARCH_OP, SEARCH_HASH, variables, auth);
        Results r = new Results();
        JSONObject o = new JSONObject(resp);
        JSONObject sv = o.optJSONObject("data");
        if (sv == null) sv = o;
        sv = sv.optJSONObject("searchV2");
        if (sv == null) return r;
        JSONObject top = sv.optJSONObject("topResultsV2");
        if (top == null) return r;
        JSONArray items = top.optJSONArray("itemsV2");
        if (items == null) return r;

        for (int i = 0; i < items.length(); i++) {
            JSONObject it = items.optJSONObject(i);
            if (it == null) continue;
            JSONObject item = it.optJSONObject("item");
            if (item == null) continue;
            String type = item.optString("__typename", "");
            JSONObject d = item.optJSONObject("data");
            if (d == null) continue;
            try {
                if ("TrackResponseWrapper".equals(type)) {
                    Track t = new Track();
                    t.id = d.optString("id", "");
                    t.uri = d.optString("uri", "");
                    t.title = d.optString("name", "");
                    JSONObject alb = d.optJSONObject("albumOfTrack");
                    if (alb != null) {
                        t.album = alb.optString("name", "");
                        t.albumUri = alb.optString("uri", "");
                        t.art = bestArt(alb.optJSONObject("coverArt"));
                    }
                    JSONObject ars = d.optJSONObject("artists");
                    StringBuilder sb = new StringBuilder();
                    if (ars != null) {
                        JSONArray ai = ars.optJSONArray("items");
                        if (ai != null) {
                            for (int k = 0; k < ai.length(); k++) {
                                JSONObject a = ai.optJSONObject(k);
                                if (a == null) continue;
                                JSONObject pr = a.optJSONObject("profile");
                                String nm = pr == null ? "" : pr.optString("name", "");
                                if (nm.isEmpty()) continue;
                                if (sb.length() > 0) sb.append(", ");
                                sb.append(nm);
                                if (t.artistUri.isEmpty()) {
                                    String u = a.optString("uri", "");
                                    if (u.startsWith("spotify:artist:")) t.artistUri = u;
                                }
                            }
                        }
                    }
                    t.artists = sb.toString();
                    JSONObject dur = d.optJSONObject("duration");
                    t.durationMs = dur == null ? 0 : dur.optLong("totalMilliseconds", 0);
                    if (!t.id.isEmpty() && !t.title.isEmpty()) r.tracks.add(t);
                } else if ("ArtistResponseWrapper".equals(type)) {
                    Item a = new Item();
                    JSONObject pr = d.optJSONObject("profile");
                    a.title = pr == null ? "" : pr.optString("name", "");
                    a.subtitle = "Исполнитель";
                    a.uri = d.optString("uri", "");
                    JSONObject vis = d.optJSONObject("visuals");
                    if (vis != null) a.art = firstSource(vis.optJSONObject("avatarImage"));
                    if (a.art.isEmpty()) a.art = artFromVisualIdentity(d.optJSONObject("visualIdentity"));
                    if (!a.title.isEmpty()) r.artists.add(a);
                } else if ("AlbumResponseWrapper".equals(type)) {
                    Item a = new Item();
                    a.title = d.optString("name", "");
                    a.uri = d.optString("uri", "");
                    a.art = bestArt(d.optJSONObject("coverArt"));
                    if (a.art.isEmpty()) a.art = artFromVisualIdentity(d.optJSONObject("visualIdentity"));
                    StringBuilder sb = new StringBuilder();
                    JSONObject ars = d.optJSONObject("artists");
                    if (ars != null) {
                        JSONArray ai = ars.optJSONArray("items");
                        if (ai != null) {
                            for (int k = 0; k < ai.length(); k++) {
                                JSONObject ar = ai.optJSONObject(k);
                                if (ar == null) continue;
                                JSONObject pr = ar.optJSONObject("profile");
                                String nm = pr == null ? "" : pr.optString("name", "");
                                if (nm.isEmpty()) continue;
                                if (sb.length() > 0) sb.append(", ");
                                sb.append(nm);
                            }
                        }
                    }
                    a.subtitle = sb.length() > 0 ? "Альбом · " + sb : "Альбом";
                    if (!a.title.isEmpty()) r.albums.add(a);
                } else if ("PlaylistResponseWrapper".equals(type)) {
                    Item a = new Item();
                    a.title = d.optString("name", "");
                    a.uri = d.optString("uri", "");
                    JSONObject imgs = d.optJSONObject("images");
                    if (imgs != null) {
                        JSONArray ii = imgs.optJSONArray("items");
                        if (ii != null && ii.length() > 0) a.art = firstSource(ii.optJSONObject(0));
                    }
                    if (a.art.isEmpty()) a.art = artFromVisualIdentity(d.optJSONObject("visualIdentity"));
                    a.subtitle = "Плейлист";
                    if (!a.title.isEmpty()) r.playlists.add(a);
                }
            } catch (Throwable ignored) {}
        }
        return r;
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
            int h = s.optInt("height", s.optInt("maxHeight", 0));
            String u = s.optString("url", "");
            if (u.isEmpty()) continue;
            if (h >= bestH) { bestH = h; best = u; }
        }
        return best;
    }

    private static String firstSource(JSONObject img) {
        if (img == null) return "";
        JSONArray src = img.optJSONArray("sources");
        if (src == null || src.length() == 0) return "";
        JSONObject s = src.optJSONObject(0);
        return s == null ? "" : s.optString("url", "");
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

    /** 30-second preview URL from the public embed page (DRM-free). Returns null when unavailable. */
    public static String previewUrl(String trackId) throws Exception {
        String url = "https://open.spotify.com/embed/track/" + trackId;
        String html = httpGet(url, UA);
        if (html == null) return null;
        Matcher m = PREVIEW.matcher(html);
        if (m.find()) return m.group(1).replace("\\u002F", "/").replace("\\/", "/");
        int i = html.indexOf("mp3-preview/");
        if (i > 0) {
            int start = html.lastIndexOf("https://p.scdn.co/mp3-preview/", i);
            if (start >= 0) {
                int end = i + "mp3-preview/".length();
                while (end < html.length() && isHex(html.charAt(end))) end++;
                if (end > i + "mp3-preview/".length()) return html.substring(start, end);
            }
        }
        return null;
    }

    private static boolean isHex(char c) {
        return (c >= '0' && c <= '9') || (c >= 'a' && c <= 'f') || (c >= 'A' && c <= 'F');
    }

    // ---------------------------------------------------------------- HTTP

    private static String httpPost(String urlStr, String body, String auth) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(urlStr).openConnection();
        c.setRequestMethod("POST");
        c.setConnectTimeout(10000);
        c.setReadTimeout(20000);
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
        if (code == 401 || code == 403) throw new AuthException("HTTP " + code);
        if (code >= 400) throw new IllegalStateException("HTTP " + code + ": " + cut(resp, 160));
        return resp;
    }

    public static String httpGet(String urlStr, String ua) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(urlStr).openConnection();
        c.setConnectTimeout(10000);
        c.setReadTimeout(20000);
        c.setRequestProperty("User-Agent", ua == null ? UA : ua);
        c.setRequestProperty("Accept", "text/html,application/json,*/*");
        c.setRequestProperty("Accept-Language", "ru-RU,ru;q=0.9,en;q=0.8,uk;q=0.7");
        int code = c.getResponseCode();
        InputStream in = code >= 400 ? c.getErrorStream() : c.getInputStream();
        String resp = in == null ? null : readAll(in);
        c.disconnect();
        if (code >= 400) return null;
        return resp;
    }

    public static byte[] httpGetBytes(String urlStr, String ua) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(urlStr).openConnection();
        c.setConnectTimeout(10000);
        c.setReadTimeout(25000);
        c.setRequestProperty("User-Agent", ua == null ? UA : ua);
        int code = c.getResponseCode();
        if (code >= 400) {
            c.disconnect();
            return null;
        }
        InputStream in = c.getInputStream();
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        byte[] buf = new byte[16384];
        int n;
        while ((n = in.read(buf)) > 0) bo.write(buf, 0, n);
        in.close();
        c.disconnect();
        return bo.toByteArray();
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

    static String enc(String s) {
        try {
            return URLEncoder.encode(s == null ? "" : s, "UTF-8");
        } catch (Exception e) {
            return "";
        }
    }
}
