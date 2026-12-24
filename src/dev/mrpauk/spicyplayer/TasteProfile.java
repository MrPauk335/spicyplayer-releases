package dev.mrpauk.spicyplayer;

import android.content.Context;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Профиль музыкальных предпочтений пользователя (без сервера, считается локально):
 * анализирует «Мне нравится» (вес 4), свои плейлисты (вес 3), «Недавние» (вес 3, с убыванием по давности)
 * и синхронизированную медиатеку Spotify (вес 1.5).
 *
 * Используется в:
 *  - {@link Recs} — для подбора релевантных и популярных рекомендаций;
 *  - {@link FriendsScreen} — для отображения твоих предпочтений в профиле и публикации друзьям (если не скрыто);
 *  - Blend-миксах — для расчёта % музыкальной совместимости и составления микса 50/50.
 */
public final class TasteProfile {

    public static final class ArtistScore {
        public final String name;
        public final double score;
        public final int trackCount;
        public final String art;

        ArtistScore(String name, double score, int trackCount, String art) {
            this.name = name;
            this.score = score;
            this.trackCount = trackCount;
            this.art = art == null ? "" : art;
        }
    }

    private TasteProfile() {}

    /** Топ исполнителей пользователя по весу предпочтений. */
    public static List<ArtistScore> topArtists(Context c, int max) {
        Map<String, Double> scoreMap = new LinkedHashMap<>();
        Map<String, String> canonName = new LinkedHashMap<>();
        Map<String, Integer> countMap = new LinkedHashMap<>();
        Map<String, String> artMap = new LinkedHashMap<>();

        List<Track> liked = Store.getLiked(c);
        for (Track t : liked) addWeight(t, 4.0, scoreMap, canonName, countMap, artMap);

        for (UserPlaylists.Playlist p : UserPlaylists.getAll(c)) {
            if (p.isBlend) continue;
            for (Track t : p.tracks) addWeight(t, 3.0, scoreMap, canonName, countMap, artMap);
        }

        List<Track> recent = Store.getRecent(c);
        for (int i = 0; i < recent.size(); i++) {
            double decay = Math.max(1.0, 3.5 - i * 0.08);
            addWeight(recent.get(i), decay, scoreMap, canonName, countMap, artMap);
        }

        List<Track> spot = SpotifySync.savedTracks(c);
        for (Track t : spot) addWeight(t, 1.5, scoreMap, canonName, countMap, artMap);

        List<ArtistScore> list = new ArrayList<>();
        for (Map.Entry<String, Double> e : scoreMap.entrySet()) {
            String k = e.getKey();
            list.add(new ArtistScore(canonName.get(k), e.getValue(), countMap.get(k), artMap.get(k)));
        }
        Collections.sort(list, (a, b) -> Double.compare(b.score, a.score));
        if (list.size() > max) return new ArrayList<>(list.subList(0, max));
        return list;
    }

    /** Просто имена топ-артистов для сидов рекомендаций и публикации профиля. */
    public static List<String> topArtistNames(Context c, int max) {
        List<ArtistScore> scores = topArtists(c, max);
        List<String> out = new ArrayList<>(scores.size());
        for (ArtistScore s : scores) out.add(s.name);
        return out;
    }

    /** Лучшие треки пользователя для Blend-микса (лайки → недавние → свои плейлисты → Spotify). */
    public static List<Track> signatureTracks(Context c, int max) {
        List<Track> out = new ArrayList<>();
        java.util.Set<String> seen = new java.util.HashSet<>();
        addTracks(out, seen, Store.getLiked(c), max);
        addTracks(out, seen, Store.getRecent(c), max);
        for (UserPlaylists.Playlist p : UserPlaylists.getAll(c)) {
            if (!p.isBlend) addTracks(out, seen, p.tracks, max);
        }
        addTracks(out, seen, SpotifySync.savedTracks(c), max);
        return out;
    }

    private static void addTracks(List<Track> out, java.util.Set<String> seen, List<Track> src, int max) {
        if (src == null) return;
        for (Track t : src) {
            if (out.size() >= max) return;
            if (t == null || t.id == null || t.id.isEmpty() || seen.contains(t.id)) continue;
            seen.add(t.id);
            out.add(t);
        }
    }

    private static void addWeight(Track t, double w,
                                  Map<String, Double> scoreMap,
                                  Map<String, String> canonName,
                                  Map<String, Integer> countMap,
                                  Map<String, String> artMap) {
        if (t == null) return;
        String name = t.artistMain();
        if (name == null || name.trim().isEmpty()) return;
        String key = name.trim().toLowerCase();
        scoreMap.put(key, (scoreMap.containsKey(key) ? scoreMap.get(key) : 0.0) + w);
        if (!canonName.containsKey(key)) canonName.put(key, name.trim());
        countMap.put(key, (countMap.containsKey(key) ? countMap.get(key) : 0) + 1);
        if ((!artMap.containsKey(key) || artMap.get(key).isEmpty()) && t.art != null && !t.art.isEmpty()) {
            artMap.put(key, t.art);
        }
    }
}
