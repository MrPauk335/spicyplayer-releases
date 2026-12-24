package dev.mrpauk.spicyplayer;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * Официальный developer API Spicy Lyrics (https://developers.spicylyrics.org):
 *   GET https://api.spicylyrics.org/v1/lyrics/{id}   с заголовком  Authorization: Bearer <key>
 * Отдаёт лучшую синхронизацию: Type = Syllable (по слогам, «community sync»), Line (по строкам)
 * или Static (обычный текст). Ключ (sl_sk_… / sl_pk_…) выдаётся по приглашению
 * (hi@spicylyrics.org) и хранится в настройках приложения — в приложение ничего не зашито.
 */
public final class SpicyLyricsApi {

    private static final String BASE = "https://api.spicylyrics.org";
    private static final String PREF = "spicy_lyrics";
    private static final String KEY_API = "api_key";
    private static final String UA = "SpicyPlayer/2.0 (Android)";

    /** Слог (или кусок слова) с таймингами. */
    public static final class Syl {
        public final String text;
        public final long startMs, endMs;
        /** true — следующий слог продолжает то же слово (пробел между ними не ставится). */
        public final boolean partOfWord;

        Syl(String text, long startMs, long endMs, boolean partOfWord) {
            this.text = text;
            this.startMs = startMs;
            this.endMs = endMs;
            this.partOfWord = partOfWord;
        }
    }

    /** Слово: один или несколько слогов, склеенных по IsPartOfWord. */
    public static final class Word {
        public final String text;
        public final long startMs, endMs;
        public final List<Syl> parts;

        Word(String text, long startMs, long endMs, List<Syl> parts) {
            this.text = text;
            this.startMs = startMs;
            this.endMs = endMs;
            this.parts = parts;
        }

        public long duration() {
            return Math.max(0L, endMs - startMs);
        }
    }

    /** Строка текста: ведущий голос + фоновые партии. */
    public static final class Line {
        public final List<Word> words = new ArrayList<>();
        public final List<Word> background = new ArrayList<>();
        public long startMs, endMs;
        public boolean oppositeAligned;
        public String text = "";
    }

    public static final class Result {
        /** Syllable | Line | Static */
        public String type = "";
        public final List<Line> lines = new ArrayList<>();
        /** spicy_lyrics | apple_music | spotify | unknown */
        public String source = "";
        public String uploader = "", uploaderUrl = "", maker = "", makerUrl = "";
        /** Код ошибки API (lyrics_not_found, rate_limited, missing_authorization …), если не 200. */
        public String error;
        /** Человекочитаемое пояснение из Body.message (что сделать дальше), если пришло. */
        public String errorMessage = "";
        public int status;

        public boolean ok() {
            return error == null && !lines.isEmpty();
        }

        /** Атрибуция, которую нужно показать вместе с текстом (требование ToS). */
        public String credit() {
            if ("spicy_lyrics".equals(source)) {
                StringBuilder sb = new StringBuilder("Lyrics from Spicy Lyrics");
                if (!uploader.isEmpty()) sb.append(" · uploaded by ").append(uploader);
                if (!maker.isEmpty()) sb.append(", made by ").append(maker);
                return sb.toString();
            }
            if ("apple_music".equals(source)) return "Lyrics from Apple Music";
            if ("spotify".equals(source)) return "Lyrics from Spotify";
            return "Lyrics source unknown";
        }
    }

    private SpicyLyricsApi() {}

    // ------------------------------------------------------------ ключ

    public static String getKey(Context c) {
        if (c == null) return "";
        SharedPreferences p = c.getApplicationContext().getSharedPreferences(PREF, Context.MODE_PRIVATE);
        String k = p.getString(KEY_API, "");
        return k == null ? "" : k.trim();
    }

    public static void setKey(Context c, String key) {
        if (c == null) return;
        c.getApplicationContext().getSharedPreferences(PREF, Context.MODE_PRIVATE)
                .edit().putString(KEY_API, key == null ? "" : key.trim()).apply();
    }

    // ------------------------------------------------------------ запрос

    public static Result fetch(String key, String trackId) {
        Result r = new Result();
        if (key == null || key.isEmpty() || trackId == null || trackId.isEmpty()) {
            r.error = "no_key";
            return r;
        }
        try {
            HttpURLConnection c = (HttpURLConnection) new URL(BASE + "/v1/lyrics/" + trackId).openConnection();
            c.setConnectTimeout(8000);
            c.setReadTimeout(12000);
            c.setRequestMethod("GET");
            c.setRequestProperty("User-Agent", UA);
            c.setRequestProperty("Accept", "application/json");
            c.setRequestProperty("Authorization", "Bearer " + key);
            int code = c.getResponseCode();
            r.status = code;
            InputStream in = code >= 400 ? c.getErrorStream() : c.getInputStream();
            String body = in == null ? "" : readAll(in);
            c.disconnect();
            if (code != 200) {
                r.error = "http_" + code;
                try {
                    JSONObject o = new JSONObject(body);
                    JSONObject b = o.optJSONObject("Body");
                    if (b != null) {
                        r.error = b.optString("error", r.error);
                        r.errorMessage = b.optString("message", "");
                        Log.w("SpicyPlayer", "spicy api " + code + ": " + r.error + " — " + r.errorMessage);
                    }
                } catch (Throwable ignored) {}
                return r;
            }
            parse(new JSONObject(body), r);
            if (r.lines.isEmpty()) r.error = "empty";
            return r;
        } catch (Throwable t) {
            Log.w("SpicyPlayer", "spicy api: " + t);
            r.error = "network";
            return r;
        }
    }

    private static void parse(JSONObject env, Result r) {
        JSONObject body = env.optJSONObject("Body");
        if (body == null) {
            r.error = "no_body";
            return;
        }
        r.type = body.optString("Type", "");
        r.source = body.optString("source", "");
        JSONObject attr = body.optJSONObject("UploadAttribution");
        if (attr != null) {
            JSONObject up = attr.optJSONObject("Uploader");
            if (up != null) {
                r.uploader = up.optString("username", "");
                r.uploaderUrl = up.optString("url", "");
            }
            JSONObject mk = attr.optJSONObject("Maker");
            if (mk != null) {
                r.maker = mk.optString("username", "");
                r.makerUrl = mk.optString("url", "");
            }
        }
        if ("Syllable".equals(r.type)) {
            JSONArray content = body.optJSONArray("Content");
            if (content == null) return;
            for (int i = 0; i < content.length(); i++) {
                JSONObject lo = content.optJSONObject(i);
                if (lo == null) continue;
                Line line = new Line();
                line.oppositeAligned = lo.optBoolean("OppositeAligned", false);
                JSONObject lead = lo.optJSONObject("Lead");
                if (lead != null) addGroup(line, line.words, lead.optJSONArray("Syllables"));
                JSONArray bg = lo.optJSONArray("Background");
                if (bg != null) {
                    for (int j = 0; j < bg.length(); j++) {
                        JSONObject g = bg.optJSONObject(j);
                        if (g != null) addGroup(line, line.background, g.optJSONArray("Syllables"));
                    }
                }
                finishLine(line);
                r.lines.add(line);
            }
        } else if ("Line".equals(r.type)) {
            JSONArray content = body.optJSONArray("Content");
            if (content == null) return;
            for (int i = 0; i < content.length(); i++) {
                JSONObject lo = content.optJSONObject(i);
                if (lo == null) continue;
                Line line = new Line();
                line.oppositeAligned = lo.optBoolean("OppositeAligned", false);
                line.text = lo.optString("Text", "");
                long s = ms(lo, "StartTime"), e = ms(lo, "EndTime");
                if (!line.text.trim().isEmpty()) {
                    // Line-тип в Spicy рисуется как одно «слово» на всю строку
                    line.words.add(new Word(line.text.trim(), s, e > s ? e : s + 5000, null));
                }
                finishLine(line);
                r.lines.add(line);
            }
        } else if ("Static".equals(r.type)) {
            JSONArray arr = body.optJSONArray("Lines");
            if (arr == null) return;
            for (int i = 0; i < arr.length(); i++) {
                JSONObject lo = arr.optJSONObject(i);
                if (lo == null) continue;
                Line line = new Line();
                line.text = lo.optString("Text", "");
                finishLine(line);
                r.lines.add(line);
            }
        }
    }

    private static void addGroup(Line line, List<Word> out, JSONArray sylls) {
        if (sylls == null) return;
        List<Syl> run = new ArrayList<>();
        for (int i = 0; i < sylls.length(); i++) {
            JSONObject so = sylls.optJSONObject(i);
            if (so == null) continue;
            String text = so.optString("Text", "");
            if (text == null) text = "";
            long s = ms(so, "StartTime"), e = ms(so, "EndTime");
            if (e < s) e = s;
            Syl syl = new Syl(text, s, e, so.optBoolean("IsPartOfWord", false));
            run.add(syl);
            if (!syl.partOfWord) {
                out.add(wordOf(run));
                run = new ArrayList<>();
            }
        }
        if (!run.isEmpty()) out.add(wordOf(run));
    }

    private static Word wordOf(List<Syl> run) {
        StringBuilder sb = new StringBuilder();
        for (Syl s : run) sb.append(s.text);
        String text = sb.toString().trim();
        long start = run.get(0).startMs;
        long end = run.get(run.size() - 1).endMs;
        return new Word(text, start, end, run);
    }

    private static void finishLine(Line line) {
        StringBuilder sb = new StringBuilder();
        for (Word w : line.words) {
            if (sb.length() > 0) sb.append(' ');
            sb.append(w.text);
        }
        if (line.text.isEmpty()) line.text = sb.toString();
        if (!line.words.isEmpty()) {
            line.startMs = line.words.get(0).startMs;
            line.endMs = line.words.get(line.words.size() - 1).endMs;
        }
    }

    private static long ms(JSONObject o, String key) {
        double v = o.optDouble(key, Double.NaN);
        if (Double.isNaN(v)) return 0L;
        return Math.round(v * 1000.0);
    }

    private static String readAll(InputStream in) throws Exception {
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) > 0) bo.write(buf, 0, n);
        in.close();
        return new String(bo.toByteArray(), StandardCharsets.UTF_8);
    }

    // ------------------------------------------------------------ синтез слов из построчных таймингов

    private static final String VOWELS = "аеёиоуыэюяАЕЁИОУЫЭЮЯaeiouyAEIOUYáéíóúýàèìòùâêîôûäëïöüãõ";
    private static final String SONORANTS = "рлмнйвРЛМНЙВ";

    private static boolean isVowel(char c) {
        return VOWELS.indexOf(c) >= 0;
    }

    /**
     * Разбивает слово на слоги (эвристика по гласным): между гласными согласные уходят в следующий слог,
     * кроме случая, когда группа начинается с сонорного (р, л, м, н, й, в) — тогда он остаётся в предыдущем.
     * Нужно, чтобы без послоговой базы заливка всё равно шла по слогам.
     */
    public static List<String> syllabify(String word) {
        List<String> out = new ArrayList<>();
        if (word == null || word.isEmpty()) {
            out.add(word == null ? "" : word);
            return out;
        }
        List<Integer> v = new ArrayList<>();
        for (int i = 0; i < word.length(); i++) if (isVowel(word.charAt(i))) v.add(i);
        if (v.size() <= 1) {
            out.add(word);
            return out;
        }
        int from = 0;
        for (int i = 0; i < v.size() - 1; i++) {
            int vowel = v.get(i);
            int next = v.get(i + 1);
            int cut = vowel + 1;                       // по умолчанию весь кластер уходит в следующий слог
            if (next - vowel - 1 > 0 && SONORANTS.indexOf(word.charAt(vowel + 1)) >= 0) {
                cut = vowel + 2;                       // сонорный остаётся в предыдущем слоге
            }
            if (cut <= from) cut = vowel + 1;
            out.add(word.substring(from, cut));
            from = cut;
        }
        out.add(word.substring(from));
        return out;
    }

    /**
     * Когда послоговой синхронизации нет (Spotify color-lyrics / LRCLIB), раскладываем строку на слова
     * и слоги и распределяем время строки пропорционально длине — чтобы анимация шла по слогам.
     * Длительность пения строки оцениваем (≈350 мс на слово + 60 мс на символ, не меньше 1.2 с),
     * иначе строка растягивалась бы на весь промежуток до следующей строки (бывает и 30 с инструментала).
     */
    public static List<Line> fromLineSynced(List<String> texts, List<Long> times) {
        List<Line> out = new ArrayList<>();
        if (texts == null || times == null) return out;
        int n = Math.min(texts.size(), times.size());
        for (int i = 0; i < n; i++) {
            Line line = new Line();
            line.text = texts.get(i) == null ? "" : texts.get(i);
            long start = times.get(i);
            long gap = (i + 1 < n) ? times.get(i + 1) - start : 5000;
            if (gap <= 0) gap = 500;
            String[] ws = line.text.trim().split("\\s+");
            int total = 0, count = 0;
            for (String w : ws) {
                if (w.isEmpty()) continue;
                total += w.length();
                count++;
            }
            long est = Math.max(1200L, 350L * count + 60L * total);
            long dur = Math.min(gap, est);
            line.startMs = start;
            line.endMs = start + dur;
            long t = start;
            for (String w : ws) {
                if (w.isEmpty()) continue;
                long d = Math.max(1L, Math.round(dur * (w.length() / (double) Math.max(1, total))));
                long e = Math.min(line.endMs, t + d);
                if (e <= t) e = t + 1;
                List<String> syl = syllabify(w);
                List<Syl> parts = new ArrayList<>();
                long wt = t;
                for (String s : syl) {
                    long sd = Math.max(1L, Math.round((e - t) * (s.length() / (double) Math.max(1, w.length()))));
                    long we = Math.min(e, wt + sd);
                    if (we <= wt) we = wt + 1;
                    parts.add(new Syl(s, wt, we, false));
                    wt = we;
                }
                if (!parts.isEmpty()) {
                    Syl last = parts.get(parts.size() - 1);
                    parts.set(parts.size() - 1, new Syl(last.text, last.startMs, e, false));
                }
                line.words.add(new Word(w, t, e, parts));
                t = e;
            }
            if (line.words.isEmpty()) line.words.add(new Word("♪", start, line.endMs, null));
            out.add(line);
        }
        return out;
    }
}
