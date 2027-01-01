package dev.mrpauk.spicyplayer;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ThreadLocalRandom;

/**
 * Лента рекомендаций («как в Spotify»): полки с треками из публичных каталогов без авторизации.
 *
 * Источники:
 *   Deezer API (api.deezer.com, без ключа): радио по исполнителю ({@code artist/<id>/radio} — «похоже на»),
 *     похожие исполнители ({@code artist/<id>/related}) и их топ ({@code artist/<id>/top}),
 *     общий чарт ({@code chart/0/tracks}), поиск исполнителя ({@code search/artist}).
 *   iTunes RSS (itunes.apple.com/<store>/rss/topsongs): жанровые чарты — дают разнообразие между обновлениями.
 *
 * Треки получают не-Spotify идентификаторы ({@code dz<id>} / {@code it<id>}), чтобы их не путать с
 * каталогом Spotify: превью резолвится в момент игры ({@link #previewFor}), полный трек качается
 * через YouTube по названию и исполнителю, текст — через LRCLIB.
 *
 * Класс не зависит от Android (только org.json + HttpURLConnection), поэтому его можно гонять на ПК.
 */
public final class Recs {

    private static final String DZ = "https://api.deezer.com/";
    private static final String IT_RSS = "https://itunes.apple.com/%s/rss/topsongs/limit=%d/genre=%d/json";
    private static final String IT_LOOKUP = "https://itunes.apple.com/lookup?id=%s&entity=song";
    private static final String UA = "Mozilla/5.0 (Linux; Android 14) SpicyPlayer/1.0";
    private static final String STORE = "ru";

    /** Жанры iTunes (id → название), проверено на витрине ru. */
    private static final String[][] GENRES = {
            {"14", "Поп"}, {"15", "R&B и соул"}, {"17", "Танцевальная"}, {"18", "Хип-хоп"},
            {"20", "Альтернатива"}, {"21", "Рок"}, {"24", "Регги"}, {"7", "Электроника"},
            {"11", "Джаз"}, {"2", "Блюз"}, {"6", "Кантри"}, {"10", "Фолк-рок"},
            {"51", "K-Pop"}, {"27", "J-Pop"}, {"53", "Инструментальная"}, {"19", "Со всего мира"},
            {"25", "Лаунж"}, {"16", "Саундтреки"}
    };

    private Recs() {}

    // ------------------------------------------------------------------ курируемый граф «кто с кем сочетается»

    /**
     * Ручной граф пар исполнителей: по нему «Похоже на X» и «Рекомендации для тебя» дотягиваются до
     * артистов, которых Deezer сам не связывает (digicore-сцена, эмо-рэп, плм и т.п.).
     * Ключ — нормализованное имя ({@link #norm}), значения — имена для поиска в Deezer.
     * Источники пар: совместные релизы/фиты, матрицы похожести Last.fm/подобных баз и related-списки Deezer.
     */
    private static final java.util.Map<String, String[]> PAIRS = new java.util.LinkedHashMap<>();

    private static void pair(String from, String... to) {
        PAIRS.put(norm(from), to);
    }

    static {
        // digicore / hyperpop
        pair("madk1d", "CUPSIZE", "тёмный принц", "Kai Angel", "9mice", "greyrock", "tewiq");
        pair("cupsize", "madk1d", "тёмный принц", "Sqwore", "dope17", "GreyRock", "KRISTIEE", "fallen777angel");
        pair("тёмный принц", "madk1d", "CUPSIZE", "FORTUNA 812", "tewiq", "9mice");
        pair("kai angel", "9mice", "madk1d", "CUPSIZE");
        pair("9mice", "Kai Angel", "madk1d", "тёмный принц");
        pair("sqwore", "huzzy b", "gussyyk", "W0RLD0WN3R", "madk1d");
        pair("huzzy b", "Sqwore", "gussyyk", "W0RLD0WN3R");
        pair("gussyyk", "Sqwore", "huzzy b");
        pair("w0rld0wn3r", "Sqwore", "huzzy b");
        pair("kristiee", "madk1d", "CUPSIZE");
        pair("fallen777angel", "madk1d", "CUPSIZE");
        pair("рэйчи", "madk1d", "CUPSIZE");
        pair("королевский xvii", "madk1d");
        pair("xxxmanera", "madk1d");
        pair("greyrock", "madk1d", "tewiq", "тёмный принц");
        pair("tewiq", "madk1d", "greyrock", "тёмный принц");
        // эмо-рэп / новая волна
        pair("toxi$", "OG Buda", "MAYOT", "Aarne");
        pair("og buda", "Toxi$", "MAYOT", "Aarne");
        pair("mayot", "Toxi$", "OG Buda", "Aarne");
        pair("aarne", "Toxi$", "OG Buda", "MAYOT");
        pair("fortuna 812", "тёмный принц", "zhanulka", "madk1d");
        pair("zhanulka", "FORTUNA 812", "тёмный принц", "семьсот семь");
        // инди / пост-панк
        pair("источник", "ОТВААЛ", "Acid Racer", "ssshhhiiittt!", "CUPSIZE", "nesudimov");
        pair("ssshhhiiittt!", "источник", "Увула", "Электрофорез", "Ploho", "ЩЕНКИ");
        pair("электрофорез", "ssshhhiiittt!", "Увула", "источник", "Ploho", "ЩЕНКИ");
        pair("увула", "ssshhhiiittt!", "Электрофорез", "Ploho", "Перемотка");
        pair("molchat doma", "Ploho", "Motorama", "Nürnberg", "Vollny", "Buerak");
        pair("ploho", "Molchat Doma", "Motorama", "Увула", "Nürnberg");
        pair("motorama", "Molchat Doma", "Ploho", "Buerak", "Перемотка");
        pair("nürnberg", "Molchat Doma", "Ploho", "Vollny");
        pair("buerak", "Molchat Doma", "Motorama", "Перемотка");
        // альтернатива / «комедийный» рок — соседи плм (бывшие ПОЛМАТЕРИ)
        pair("плм", "нексюша", "Lida", "KSB muzic", "мzlff", "Пошлая Молли", "ЩЕНКИ", "Электрофорез");
        pair("полматери", "нексюша", "Lida", "KSB muzic", "мzlff", "Пошлая Молли", "ЩЕНКИ", "Электрофорез");
        pair("нексюша", "плм", "Lida", "Гречка", "МЭЙБИ БЭЙБИ");
        pair("lida", "плм", "нексюша", "KSB muzic");
        pair("ksb muzic", "плм", "Lida", "мzlff", "ЩЕНКИ");
        pair("мzlff", "плм", "KSB muzic", "нексюша");
        pair("пошлая молли", "плм", "i61", "Kaguya", "Молодой Платон", "CMH", "HOFMANNITA", "кис-кис", "CUPSIZE");
        pair("i61", "Пошлая Молли", "Kaguya");
        pair("kaguya", "Пошлая Молли", "i61");
        pair("молодой платон", "Пошлая Молли", "CMH");
        pair("cmh", "Пошлая Молли", "Молодой Платон");
        pair("hofmannita", "Пошлая Молли");
        // артисты из библиотеки пользователя — по related-спискам Deezer
        pair("щенки", "Электрофорез", "плм", "ssshhhiiittt!", "KSB muzic", "конец солнечных дней", "Макулатура");
        pair("дайте танк (!)", "Электрофорез", "ЩЕНКИ", "ssshhhiiittt!", "плм", "Нервы", "ПОРНОФИЛЬМЫ", "алёна швец.");
        pair("кис-кис", "Пошлая Молли", "Noize MC", "Anacondaz", "Нервы", "Папин Олимпос", "алёна швец.", "Pyrokinesis");
        pair("noize mc", "Нервы", "Anacondaz", "Монеточка", "ПОРНОФИЛЬМЫ", "кис-кис", "Дайте танк (!)", "алёна швец.");
        pair("руслан утюг", "МУККА", "Soltwine", "Pyrokinesis", "алёна швец.", "Папин Олимпос", "МЭЙБИ БЭЙБИ");
        pair("milkovskyi", "Нервы", "алёна швец.", "Папин Олимпос", "Pyrokinesis", "Джизус", "Элли на маковом поле");
        pair("свидание", "МЫ", "Сироткин", "Элли на маковом поле", "Гречка", "Луна", "zhanulka", "лампабикт");
        pair("laskx3i", "КАКАЯ РАЗНИЦА", "ssshhhiiittt!", "ЩЕНКИ", "плм", "Электрофорез", "конец солнечных дней");
        // соседи по related-списку Deezer (artist/64515572/related): пост-панк/инди-сцена
        pair("конец солнечных дней", "ssshhhiiittt!", "Электрофорез", "ЩЕНКИ", "Дайте танк (!)", "Перемотка", "Буерак", "Пасош", "Где Фантом?");
        pair("наутилус помпилиус", "Агата Кристи", "ДДТ", "Сплин", "Би-2", "Чайф", "Пикник", "Танцы минус");
    }

    /** Имена, которые поиск Deezer резолвит неправильно: подменяем на канонические. */
    private static final String[][] ALIASES = {
            {"полматери", "плм"}, {"polmateri", "плм"}
    };

    private static String norm(String s) {
        if (s == null) return "";
        String low = s.toLowerCase().trim();
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < low.length(); i++) {
            char c = low.charAt(i);
            if (c == 'ё') c = 'е';
            if (Character.isLetterOrDigit(c)) b.append(c);
        }
        return b.toString();
    }

    private static String alias(String name) {
        String n = norm(name);
        for (String[] a : ALIASES) if (a[0].equals(n)) return a[1];
        return name;
    }

    private static String[] pairsFor(String name) {
        return PAIRS.get(norm(name));
    }

    public static final class Shelf {
        public String id = "";
        public String title = "";
        public String subtitle = "";
        public final List<Track> tracks = new ArrayList<>();

        public JSONObject toJson() {
            JSONObject o = new JSONObject();
            try {
                o.put("id", id);
                o.put("title", title);
                o.put("subtitle", subtitle);
                o.put("tracks", Track.listToJson(tracks));
            } catch (Throwable ignored) {}
            return o;
        }

        public static Shelf fromJson(JSONObject o) {
            Shelf s = new Shelf();
            if (o == null) return s;
            s.id = o.optString("id", "");
            s.title = o.optString("title", "");
            s.subtitle = o.optString("subtitle", "");
            JSONArray a = o.optJSONArray("tracks");
            if (a != null) s.tracks.addAll(Track.listFromJson(a));
            return s;
        }

        public static JSONArray listToJson(List<Shelf> list) {
            JSONArray a = new JSONArray();
            for (Shelf s : list) a.put(s.toJson());
            return a;
        }

        public static List<Shelf> listFromJson(JSONArray a) {
            List<Shelf> out = new ArrayList<>();
            if (a == null) return out;
            for (int i = 0; i < a.length(); i++) {
                JSONObject o = a.optJSONObject(i);
                if (o != null) out.add(fromJson(o));
            }
            return out;
        }
    }

    // ------------------------------------------------------------------ ids

    public static boolean isDeezerId(String id) {
        return hasNumericPrefix(id, "dz");
    }

    public static boolean isItunesId(String id) {
        return hasNumericPrefix(id, "it");
    }

    /** Spotify-идентификатор трека: 22 символа base62. */
    public static boolean isSpotifyId(String id) {
        if (id == null || id.length() != 22) return false;
        for (int i = 0; i < 22; i++) {
            char c = id.charAt(i);
            boolean ok = (c >= '0' && c <= '9') || (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z');
            if (!ok) return false;
        }
        return true;
    }

    private static boolean hasNumericPrefix(String id, String prefix) {
        if (id == null || !id.startsWith(prefix) || id.length() <= prefix.length()) return false;
        for (int i = prefix.length(); i < id.length(); i++) {
            char c = id.charAt(i);
            if (c < '0' || c > '9') return false;
        }
        return true;
    }

    /** Ключ для дедупликации одной и той же песни из разных источников. */
    public static String keyOf(Track t) {
        if (t == null) return "";
        String a = t.artists == null ? "" : t.artists.toLowerCase().trim();
        String n = t.title == null ? "" : t.title.toLowerCase().trim();
        return a + "\u0001" + n;
    }

    // ------------------------------------------------------------------ build

    /**
     * Собрать ленту. {@code seedArtists} — исполнители из библиотеки пользователя (до 3 берётся в работу),
     * {@code excludeIds} — id треков, которые уже показывались (чтобы при обновлении песни менялись),
     * {@code perShelf} — сколько треков класть в полку.
     */
    public static List<Shelf> build(List<String> seedArtists, Set<String> excludeIds, int perShelf) {
        List<Shelf> out = new ArrayList<>();
        Set<String> softExclude = new LinkedHashSet<>();
        if (excludeIds != null) softExclude.addAll(excludeIds);
        Set<String> sessionIds = new LinkedHashSet<>();
        Set<String> sessionKeys = new LinkedHashSet<>();
        int limit = perShelf <= 0 ? 12 : perShelf;
        // общий потолок на сборку: на плохой сети отдаём то, что успели, а не висим минутами
        final long deadline = System.currentTimeMillis() + 30000;
        final StringBuilder dbg = new StringBuilder();

        List<Long> seedIds = new ArrayList<>();
        List<String> seedNames = new ArrayList<>();
        if (seedArtists != null) {
            int n = 0;
            for (String name : seedArtists) {
                if (n >= 5) break;
                if (name == null || name.trim().isEmpty()) continue;
                if (late(deadline)) break;
                long id = dzArtistId(name.trim());
                if (id <= 0 || seedIds.contains(id)) continue;
                seedIds.add(id);
                seedNames.add(name.trim());
                n++;
            }
        }

        // пары из курируемого графа: к каждому сиду дотягиваем до 3 связанных исполнителей
        List<Long> pairIds = new ArrayList<>();
        List<String> pairNames = new ArrayList<>();
        List<String> pairFrom = new ArrayList<>();
        dbg.append("seeds=").append(seedNames).append(" exclude=").append(softExclude.size()).append(" | ");
        for (int i = 0; i < seedNames.size() && pairIds.size() < 6; i++) {
            String[] ps = pairsFor(seedNames.get(i));
            if (ps == null) { dbg.append("нет пар у «").append(seedNames.get(i)).append("»; "); continue; }
            int taken = 0;
            for (String pn : ps) {
                if (taken >= 3 || pairIds.size() >= 6 || late(deadline)) break;
                if (pn == null || pn.trim().isEmpty()) continue;
                boolean dup = false;
                for (String have : pairNames) if (norm(have).equals(norm(pn))) { dup = true; break; }
                if (dup) continue;
                long pid = dzArtistId(pn.trim());
                if (pid <= 0) { dbg.append("не найден «").append(pn).append("»; "); continue; }
                if (seedIds.contains(pid) || pairIds.contains(pid)) continue;
                pairIds.add(pid);
                pairNames.add(pn.trim());
                pairFrom.add(seedNames.get(i));
                taken++;
            }
        }
        dbg.append("pairs=").append(pairNames).append(" | ");

        // 1) «Рекомендации для тебя» — хиты любимых артистов и их лучших пар (отсортировано по популярности)
        List<Track> forYou = new ArrayList<>();
        for (Long id : seedIds) {
            if (late(deadline)) break;
            forYou.addAll(dzArtistHits(id, 10));
        }
        for (Long id : pairIds) {
            if (late(deadline)) break;
            forYou.addAll(dzArtistHits(id, 8));
        }
        if (forYou.isEmpty() && !late(deadline)) forYou.addAll(dzTracks("chart/0/tracks?limit=40"));
        addShelfDbg(out, "for-you", "Рекомендации для тебя",
                seedIds.isEmpty() ? "популярное прямо сейчас" : "по твоему профилю вкусов",
                forYou, softExclude, sessionIds, sessionKeys, limit, false, dbg);

        // 2) «Похоже на X» — хиты похожих артистов + лучшие треки радио (до 3 сидов)
        for (int i = 0; i < Math.min(3, seedIds.size()); i++) {
            if (late(deadline)) break;
            List<Track> pool = new ArrayList<>();
            List<Long> rel = dzRelated(seedIds.get(i));
            int taken = 0;
            for (Long rid : rel) {
                if (taken >= 4 || late(deadline)) break;
                pool.addAll(dzTracks("artist/" + rid + "/top?limit=5"));
                taken++;
            }
            if (pool.size() < limit) pool.addAll(dzArtistTracks(seedIds.get(i)));
            addShelfDbg(out, "like-" + seedIds.get(i), "Похоже на " + seedNames.get(i),
                    "популярное в этом стиле", pool, softExclude, sessionIds, sessionKeys, limit, false, dbg);
        }

        // 2b) «В паре с X» — до двух полок по курируемому графу (берём хиты, а не случайный мусор)
        List<Integer> order = new ArrayList<>();
        for (int i = 0; i < pairIds.size(); i++) order.add(i);
        Collections.shuffle(order, ThreadLocalRandom.current());
        int pairShelves = 0;
        for (int i : order) {
            if (pairShelves >= 2 || late(deadline)) break;
            List<Track> hits = dzArtistHits(pairIds.get(i), 15);
            if (addShelfDbg(out, "pair-" + pairIds.get(i), "В паре с " + pairNames.get(i),
                    "связка: " + pairFrom.get(i), hits, softExclude, sessionIds, sessionKeys, limit, false, dbg)) {
                pairShelves++;
            }
        }

        // 3) «Открытия по вкусу» — топ-треки похожих исполнителей (без случайных чужих жанров)
        List<Long> src = new ArrayList<>(seedIds);
        for (Long id : pairIds) if (!src.contains(id)) src.add(id);
        if (src.isEmpty() && !late(deadline)) {
            for (long id : dzChartArtists(6)) src.add(id);
        }
        List<Track> fresh = new ArrayList<>();
        for (Long id : src) {
            if (late(deadline)) break;
            List<Long> rel = dzRelated(id);
            int taken = 0;
            for (Long rid : rel) {
                if (taken >= 3 || late(deadline)) break;
                fresh.addAll(dzTracks("artist/" + rid + "/top?limit=5"));
                taken++;
            }
        }
        addShelfDbg(out, "fresh", "Открытия по вкусу", "хиты похожих исполнителей", fresh, softExclude, sessionIds, sessionKeys, limit, false, dbg);

        // 4) «Популярное сейчас» — только если не набрали достаточно персональных полок
        if (out.size() < 4 && !late(deadline)) {
            addShelfDbg(out, "chart", "Популярное сейчас", "топ чартов",
                    dzTracks("chart/0/tracks?limit=40"), softExclude, sessionIds, sessionKeys, limit, out.isEmpty(), dbg);
        }

        dbg.append("| полок=").append(out.size()).append(" late=").append(late(deadline));
        debug = dbg.toString();
        return out;
    }

    /** Отладочная строка последней сборки (пишется в лог на устройстве). */
    public static volatile String debug = "";

    private static boolean addShelfDbg(List<Shelf> out, String id, String title, String subtitle,
                                       List<Track> pool, Set<String> softExclude, Set<String> sessionIds,
                                       Set<String> sessionKeys, int limit, boolean allowSmall, StringBuilder dbg) {
        boolean ok = addShelf(out, id, title, subtitle, pool, softExclude, sessionIds, sessionKeys, limit, allowSmall);
        dbg.append("[").append(id).append(" пул=").append(pool == null ? 0 : pool.size())
                .append(ok ? " ок" : " пусто").append("] ");
        return ok;
    }

    private static boolean late(long deadline) {
        return System.currentTimeMillis() > deadline;
    }

    /** Свежий 30-секундный превью-URL (ссылки Deezer живут ~15 минут, поэтому резолвим в момент игры). */
    public static String previewFor(String trackId) throws Exception {
        if (isDeezerId(trackId)) {
            JSONObject o = getJson(DZ + "track/" + trackId.substring(2));
            return o == null ? "" : o.optString("preview", "");
        }
        if (isItunesId(trackId)) {
            JSONObject o = getJson(String.format(IT_LOOKUP, trackId.substring(2)));
            if (o == null) return "";
            JSONArray r = o.optJSONArray("results");
            if (r == null || r.length() == 0) return "";
            JSONObject f = r.optJSONObject(0);
            return f == null ? "" : f.optString("previewUrl", "");
        }
        return "";
    }

    // ------------------------------------------------------------------ helpers

    private static boolean addShelf(List<Shelf> out, String id, String title, String subtitle,
                                    List<Track> pool, Set<String> softExclude, Set<String> sessionIds,
                                    Set<String> sessionKeys, int limit, boolean allowSmall) {
        if (pool == null || pool.isEmpty()) return false;
        List<Track> freshPick = new ArrayList<>();
        List<Track> fallbackPick = new ArrayList<>();
        Set<String> localIds = new LinkedHashSet<>();
        Set<String> localKeys = new LinkedHashSet<>();
        for (Track t : pool) {
            if (t == null || t.id == null || t.id.isEmpty() || t.title == null || t.title.isEmpty()) continue;
            String k = keyOf(t);
            if (sessionIds.contains(t.id) || sessionKeys.contains(k)) continue;
            if (localIds.contains(t.id) || localKeys.contains(k)) continue;
            localIds.add(t.id);
            localKeys.add(k);
            if (softExclude.contains(t.id)) fallbackPick.add(t);
            else freshPick.add(t);
        }
        Collections.shuffle(freshPick, ThreadLocalRandom.current());
        List<Track> pick = new ArrayList<>();
        for (Track t : freshPick) {
            if (pick.size() >= limit) break;
            pick.add(t);
        }
        if (pick.size() < 4 && !fallbackPick.isEmpty()) {
            Collections.shuffle(fallbackPick, ThreadLocalRandom.current());
            int target = Math.min(limit, 8);
            for (Track t : fallbackPick) {
                if (pick.size() >= target) break;
                pick.add(t);
            }
        }
        if (pick.isEmpty() || (pick.size() < 3 && !allowSmall)) return false;
        Shelf s = new Shelf();
        s.id = id;
        s.title = title;
        s.subtitle = subtitle;
        s.tracks.addAll(pick);
        for (Track t : pick) {
            sessionIds.add(t.id);
            sessionKeys.add(keyOf(t));
        }
        out.add(s);
        return true;
    }

    private static List<Track> dzTracks(String path) {
        List<Track> out = new ArrayList<>();
        JSONObject o = getJson(DZ + path);
        if (o == null) return out;
        JSONArray a = o.optJSONArray("data");
        if (a == null) return out;
        List<long[]> ranked = new ArrayList<>();
        List<Track> raw = new ArrayList<>();
        for (int i = 0; i < a.length(); i++) {
            JSONObject it = a.optJSONObject(i);
            if (it == null) continue;
            Track t = fromDeezer(it);
            if (t != null) {
                ranked.add(new long[]{it.optLong("rank", 0), raw.size()});
                raw.add(t);
            }
        }
        // Сортируем по популярности (rank в Deezer), чтобы отсеивать непопулярный мусор
        Collections.sort(ranked, (x, y) -> Long.compare(y[0], x[0]));
        for (long[] r : ranked) out.add(raw.get((int) r[1]));
        return out;
    }

    /** Поиск треков в Deezer (без токена Spotify — работает у всех пользователей). */
    public static List<Track> searchDeezer(String query, int limit) {
        if (query == null || query.trim().isEmpty()) return new ArrayList<>();
        return dzTracks("search?limit=" + Math.max(1, limit) + "&q=" + enc(query.trim()));
    }

    /** Первый лучший трек по строке запроса (для импорта плейлистов из других приложений). */
    public static Track searchFirstDeezer(String query) {
        List<Track> list = searchDeezer(query, 3);
        return list.isEmpty() ? null : list.get(0);
    }

    /** Полный поиск в Deezer (треки + исполнители + альбомы) без токена Spotify. */
    public static SpotifyApi.Results searchFullDeezer(String query) {
        SpotifyApi.Results r = new SpotifyApi.Results();
        if (query == null || query.trim().isEmpty()) return r;
        String q = query.trim();
        r.tracks.addAll(searchDeezer(q, 20));
        JSONObject arObj = getJson(DZ + "search/artist?limit=6&q=" + enc(q));
        if (arObj != null) {
            JSONArray a = arObj.optJSONArray("data");
            if (a != null) {
                for (int i = 0; i < a.length(); i++) {
                    JSONObject it = a.optJSONObject(i);
                    if (it == null) continue;
                    long id = it.optLong("id", 0);
                    String name = it.optString("name", "");
                    if (id <= 0 || name.isEmpty()) continue;
                    SpotifyApi.Item item = new SpotifyApi.Item();
                    item.uri = "deezer:artist:" + id;
                    item.title = name;
                    item.subtitle = "Исполнитель";
                    item.art = it.optString("picture_medium", "");
                    r.artists.add(item);
                }
            }
        }
        JSONObject alObj = getJson(DZ + "search/album?limit=8&q=" + enc(q));
        if (alObj != null) {
            JSONArray a = alObj.optJSONArray("data");
            if (a != null) {
                for (int i = 0; i < a.length(); i++) {
                    JSONObject it = a.optJSONObject(i);
                    if (it == null) continue;
                    long id = it.optLong("id", 0);
                    String title = it.optString("title", "");
                    if (id <= 0 || title.isEmpty()) continue;
                    JSONObject ar = it.optJSONObject("artist");
                    String arName = ar == null ? "" : ar.optString("name", "");
                    SpotifyApi.Item item = new SpotifyApi.Item();
                    item.uri = "deezer:album:" + id;
                    item.title = title;
                    item.subtitle = arName.isEmpty() ? "Альбом" : "Альбом · " + arName;
                    item.art = it.optString("cover_xl", "");
                    if (item.art.isEmpty()) item.art = it.optString("cover_big", "");
                    if (item.art.isEmpty()) item.art = it.optString("cover_medium", "");
                    r.albums.add(item);
                }
            }
        }
        return r;
    }

    /** Все треки альбома из Deezer по его ID. */
    public static List<Track> albumTracksDeezer(long albumId, String fallbackAlbum, String fallbackArt) {
        List<Track> out = new ArrayList<>();
        if (albumId <= 0) return out;
        JSONObject o = getJson(DZ + "album/" + albumId);
        if (o == null) return out;
        String albTitle = o.optString("title", "");
        if (albTitle.isEmpty() && fallbackAlbum != null) albTitle = fallbackAlbum;
        String albArt = o.optString("cover_big", "");
        if (albArt.isEmpty()) albArt = o.optString("cover_medium", "");
        if (albArt.isEmpty() && fallbackArt != null) albArt = fallbackArt;
        JSONObject albArtist = o.optJSONObject("artist");
        String albArtistName = albArtist == null ? "" : albArtist.optString("name", "");
        JSONObject trObj = o.optJSONObject("tracks");
        JSONArray data = trObj == null ? null : trObj.optJSONArray("data");
        if (data == null || data.length() == 0) {
            JSONObject trPage = getJson(DZ + "album/" + albumId + "/tracks?limit=100");
            if (trPage != null) data = trPage.optJSONArray("data");
        }
        if (data == null) return out;
        for (int i = 0; i < data.length(); i++) {
            JSONObject it = data.optJSONObject(i);
            if (it == null) continue;
            Track t = fromDeezer(it);
            if (t == null) continue;
            if (t.album.isEmpty()) t.album = albTitle;
            if (t.art.isEmpty()) t.art = albArt;
            if (t.artists.isEmpty()) t.artists = albArtistName;
            t.albumUri = "deezer:album:" + albumId;
            out.add(t);
        }
        return out;
    }

    /** Поиск альбома в Deezer по названию и исполнителю → загрузка всех его треков. */
    public static List<Track> searchAlbumTracksDeezer(String albumName, String artistName, String fallbackArt) {
        String alb = albumName == null ? "" : albumName.trim();
        String art = artistName == null ? "" : artistName.trim();
        if (alb.isEmpty()) return new ArrayList<>();
        String q = (art + " " + alb).trim();
        JSONObject o = getJson(DZ + "search/album?limit=10&q=" + enc(q));
        JSONArray data = o == null ? null : o.optJSONArray("data");
        if ((data == null || data.length() == 0) && !art.isEmpty()) {
            o = getJson(DZ + "search/album?limit=10&q=" + enc(alb));
            data = o == null ? null : o.optJSONArray("data");
        }
        if (data == null || data.length() == 0) return new ArrayList<>();
        String wantAlb = norm(alb);
        String wantArt = norm(art);
        long bestId = -1;
        int bestScore = 0;
        for (int i = 0; i < data.length(); i++) {
            JSONObject it = data.optJSONObject(i);
            if (it == null) continue;
            long id = it.optLong("id", -1);
            if (id <= 0) continue;
            String haveAlb = norm(it.optString("title", ""));
            JSONObject ar = it.optJSONObject("artist");
            String haveArt = norm(ar == null ? "" : ar.optString("name", ""));
            int sc = 0;
            if (!wantAlb.isEmpty() && haveAlb.equals(wantAlb)) sc += 10;
            else if (!wantAlb.isEmpty() && (haveAlb.contains(wantAlb) || wantAlb.contains(haveAlb))) sc += 5;
            if (!wantArt.isEmpty() && !haveArt.isEmpty()) {
                if (haveArt.equals(wantArt) || haveArt.contains(wantArt) || wantArt.contains(haveArt)) sc += 6;
            }
            if (sc > bestScore) {
                bestScore = sc;
                bestId = id;
            }
        }
        if (bestId > 0 && bestScore >= 5) {
            return albumTracksDeezer(bestId, alb, fallbackArt);
        }
        return new ArrayList<>();
    }

    /** Профиль исполнителя из Deezer (фолбэк без токена Spotify). */
    public static SpotifyApi.ArtistOverview artistOverviewDeezer(String artistNameOrUri) {
        if (artistNameOrUri == null || artistNameOrUri.trim().isEmpty()) return null;
        String s = artistNameOrUri.trim();
        long id = -1;
        if (s.startsWith("deezer:artist:")) {
            try { id = Long.parseLong(s.substring("deezer:artist:".length()).trim()); } catch (Throwable ignored) {}
        } else {
            id = dzArtistId(s);
        }
        if (id <= 0) return null;
        JSONObject info = getJson(DZ + "artist/" + id);
        if (info == null) return null;
        SpotifyApi.ArtistOverview ov = new SpotifyApi.ArtistOverview();
        ov.id = "dz" + id;
        ov.name = info.optString("name", s);
        ov.avatar = info.optString("picture_big", "");
        if (ov.avatar.isEmpty()) ov.avatar = info.optString("picture_medium", "");
        ov.followers = info.optLong("nb_fan", 0);
        ov.topTracks.addAll(dzTracks("artist/" + id + "/top?limit=15"));
        JSONObject albs = getJson(DZ + "artist/" + id + "/albums?limit=25");
        JSONArray data = albs == null ? null : albs.optJSONArray("data");
        if (data != null) {
            for (int i = 0; i < data.length(); i++) {
                JSONObject it = data.optJSONObject(i);
                if (it == null) continue;
                long aid = it.optLong("id", 0);
                String name = it.optString("title", "");
                if (aid <= 0 || name.isEmpty()) continue;
                SpotifyApi.Release rel = new SpotifyApi.Release();
                rel.id = String.valueOf(aid);
                rel.uri = "deezer:album:" + aid;
                rel.name = name;
                rel.art = it.optString("cover_big", "");
                if (rel.art.isEmpty()) rel.art = it.optString("cover_medium", "");
                rel.trackCount = it.optInt("nb_tracks", 0);
                String rd = it.optString("release_date", "");
                if (rd.length() >= 4) {
                    try { rel.year = Integer.parseInt(rd.substring(0, 4)); } catch (Throwable ignored) {}
                }
                String rt = it.optString("record_type", "album");
                rel.type = rt.toUpperCase(java.util.Locale.ROOT);
                if ("single".equalsIgnoreCase(rt) || "ep".equalsIgnoreCase(rt)) ov.singles.add(rel);
                else if ("compile".equalsIgnoreCase(rt)) ov.compilations.add(rel);
                else ov.albums.add(rel);
            }
        }
        return ov;
    }

    /** Хиты исполнителя (сначала top по популярности, при нехватке — radio). */
    private static List<Track> dzArtistHits(long artistId, int limit) {
        List<Track> top = dzTracks("artist/" + artistId + "/top?limit=" + Math.max(10, limit));
        if (top.size() < limit) {
            top.addAll(dzTracks("artist/" + artistId + "/radio"));
        }
        return top;
    }

    private static Track fromDeezer(JSONObject o) {
        long id = o.optLong("id", 0);
        if (id <= 0) return null;
        if (o.has("readable") && !o.optBoolean("readable", true)) return null;
        Track t = new Track();
        t.id = "dz" + id;
        t.uri = "deezer:track:" + id;
        String title = o.optString("title_short", "");
        if (title.isEmpty()) title = o.optString("title", "");
        t.title = title;
        JSONObject ar = o.optJSONObject("artist");
        String artist = ar == null ? "" : ar.optString("name", "");
        long arId = ar == null ? 0 : ar.optLong("id", 0);
        if (arId > 0) t.artistUri = "deezer:artist:" + arId;
        JSONArray c = o.optJSONArray("contributors");
        if (c != null && c.length() > 1) {
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < c.length(); i++) {
                JSONObject co = c.optJSONObject(i);
                if (co == null) continue;
                String nm = co.optString("name", "");
                if (nm.isEmpty() || sb.toString().contains(nm)) continue;
                if (sb.length() > 0) sb.append(", ");
                sb.append(nm);
            }
            if (sb.length() > 0) artist = sb.toString();
        }
        t.artists = artist;
        JSONObject al = o.optJSONObject("album");
        if (al != null) {
            long alId = al.optLong("id", 0);
            if (alId > 0) t.albumUri = "deezer:album:" + alId;
            t.album = al.optString("title", "");
            t.art = al.optString("cover_big", "");
            if (t.art.isEmpty()) t.art = al.optString("cover_medium", "");
        }
        t.durationMs = o.optLong("duration", 0) * 1000L;
        t.preview = ""; // ссылка протухает за ~15 минут — резолвим при игре
        if (t.title.isEmpty() || t.artists.isEmpty()) return null;
        return t;
    }

    /** Треки исполнителя: радио, а если его нет — топ (у части артистов радио пустое). */
    private static List<Track> dzArtistTracks(long artistId) {
        List<Track> r = dzTracks("artist/" + artistId + "/radio");
        if (r.isEmpty()) r = dzTracks("artist/" + artistId + "/top?limit=20");
        return r;
    }

    private static long dzArtistId(String name) {
        String query = alias(name);
        JSONObject o = getJson(DZ + "search/artist?limit=5&q=" + enc(query));
        if (o == null) return -1;
        JSONArray a = o.optJSONArray("data");
        if (a == null || a.length() == 0) return -1;
        String want = norm(query);
        long soft = -1;
        for (int i = 0; i < a.length(); i++) {
            JSONObject f = a.optJSONObject(i);
            if (f == null) continue;
            long id = f.optLong("id", -1);
            if (id <= 0) continue;
            String have = norm(f.optString("name", ""));
            if (have.equals(want)) return id; // точное совпадение — единственное, чему верим безоговорочно
            if (soft < 0 && want.length() >= 4 && have.length() >= 4
                    && (have.contains(want) || want.contains(have))) {
                soft = id; // «Noize MC» ↔ «Noize MC & …» — допустимо, но проверим остальные результаты
            }
        }
        return soft;
    }

    private static List<Long> dzRelated(long artistId) {
        List<Long> out = new ArrayList<>();
        JSONObject o = getJson(DZ + "artist/" + artistId + "/related");
        if (o == null) return out;
        JSONArray a = o.optJSONArray("data");
        if (a == null) return out;
        for (int i = 0; i < a.length(); i++) {
            JSONObject it = a.optJSONObject(i);
            if (it == null) continue;
            long id = it.optLong("id", 0);
            if (id > 0) out.add(id);
        }
        return out;
    }

    private static List<Long> dzChartArtists(int limit) {
        List<Long> out = new ArrayList<>();
        JSONObject o = getJson(DZ + "chart/0/artists?limit=" + limit);
        if (o == null) return out;
        JSONArray a = o.optJSONArray("data");
        if (a == null) return out;
        for (int i = 0; i < a.length(); i++) {
            JSONObject it = a.optJSONObject(i);
            if (it == null) continue;
            long id = it.optLong("id", 0);
            if (id > 0) out.add(id);
        }
        return out;
    }

    private static List<Track> itunesTracks(String store, int genre, int limit) {
        List<Track> out = new ArrayList<>();
        JSONObject o = getJson(String.format(IT_RSS, store, limit, genre));
        if (o == null) return out;
        JSONObject feed = o.optJSONObject("feed");
        if (feed == null) return out;
        Object entries = feed.opt("entry");
        JSONArray list;
        if (entries instanceof JSONArray) {
            list = (JSONArray) entries;
        } else if (entries instanceof JSONObject) {
            list = new JSONArray();
            list.put(entries);
        } else {
            return out;
        }
        for (int i = 0; i < list.length(); i++) {
            JSONObject e = list.optJSONObject(i);
            if (e == null) continue;
            Track t = fromItunes(e);
            if (t != null) out.add(t);
        }
        return out;
    }

    private static Track fromItunes(JSONObject e) {
        JSONObject idObj = e.optJSONObject("id");
        String id = "";
        if (idObj != null) {
            JSONObject at = idObj.optJSONObject("attributes");
            if (at != null) id = at.optString("im:id", "");
        }
        if (id.isEmpty()) return null;
        Track t = new Track();
        t.id = "it" + id;
        t.uri = "itunes:track:" + id;
        t.title = label(e, "im:name");
        t.artists = label(e, "im:artist");
        JSONObject col = e.optJSONObject("im:collection");
        t.album = col == null ? "" : label(col, "im:name");
        JSONArray imgs = e.optJSONArray("im:image");
        if (imgs != null && imgs.length() > 0) {
            JSONObject last = imgs.optJSONObject(imgs.length() - 1);
            String u = last == null ? "" : last.optString("label", "");
            t.art = u.replace("170x170bb", "600x600bb").replace("60x60bb", "600x600bb");
        }
        Object links = e.opt("link");
        JSONArray la;
        if (links instanceof JSONArray) la = (JSONArray) links;
        else if (links instanceof JSONObject) { la = new JSONArray(); la.put(links); }
        else la = null;
        if (la != null) {
            for (int i = 0; i < la.length(); i++) {
                JSONObject l = la.optJSONObject(i);
                if (l == null) continue;
                JSONObject at = l.optJSONObject("attributes");
                if (at == null) continue;
                if ("enclosure".equals(at.optString("rel", ""))) {
                    t.preview = at.optString("href", "");
                    break;
                }
            }
        }
        t.durationMs = 0; // RSS не отдаёт полную длительность — подберём при загрузке полного трека
        if (t.title.isEmpty() || t.artists.isEmpty()) return null;
        return t;
    }

    private static String label(JSONObject o, String key) {
        JSONObject v = o.optJSONObject(key);
        return v == null ? "" : v.optString("label", "");
    }

    // ------------------------------------------------------------------ http

    static JSONObject getJson(String url) {
        String body = get(url);
        if (body == null || body.isEmpty()) return null;
        try {
            return new JSONObject(body);
        } catch (Throwable e) {
            return null;
        }
    }

    static String get(String url) {
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL(url).openConnection();
            c.setConnectTimeout(10000);
            c.setReadTimeout(15000);
            c.setRequestProperty("User-Agent", UA);
            c.setRequestProperty("Accept", "application/json");
            c.setRequestProperty("Accept-Language", "ru-RU,ru;q=0.9,en;q=0.8");
            int code = c.getResponseCode();
            InputStream in = code >= 400 ? c.getErrorStream() : c.getInputStream();
            if (in == null) return null;
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) bo.write(buf, 0, n);
            in.close();
            if (code >= 400) return null;
            return new String(bo.toByteArray(), StandardCharsets.UTF_8);
        } catch (Throwable e) {
            return null;
        } finally {
            if (c != null) c.disconnect();
        }
    }

    static String enc(String s) {
        try {
            return URLEncoder.encode(s == null ? "" : s, "UTF-8");
        } catch (Throwable e) {
            return "";
        }
    }
}
