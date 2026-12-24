package dev.mrpauk.spicyplayer;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.util.Log;

import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * Полноценный модульный движок тем SpicyPlayer (Spicetify-style):
 * управляет не только палитрой, а самой архитектурой интерфейса:
 *  - playerStyle: classic | vinyl | fullbleed (обложка во весь экран) | minimal (без очереди)
 *  - navStyle: bottom | pill (плавающая капсула) | icons_only (только иконки)
 *  - miniPlayerStyle: floating | docked | compact
 *  - homeModules: какие блоки показывать на Главной (tiles, playlists, recs, forYou, albums)
 *  - геометрия: cardRadiusDp, coverRadiusDp, chipRadiusDp
 */
public final class ThemeEngine {

    private static final String TAG = "SpicyPlayer";
    private static final String PREF = "sp_theme";
    private static final String KEY_ACTIVE = "active_id";

    public static final class Theme {
        public String id = "encore";
        public String name = "Spotify Encore";
        public String author = "SpicyPlayer";
        public String description = "Классический плоский плеер, нижний бар и плавающий мини-плеер";
        public int bg = 0xFF121212;
        public int elev = 0xFF1F1F1F;
        public int card = 0xFF242424;
        public int text = 0xFFFFFFFF;
        public int sub = 0xFFB3B3B3;
        public int accent = 0xFF1ED760;
        public int accentText = 0xFF000000;
        public float cardRadiusDp = 10f;
        public float coverRadiusDp = 8f;
        public float chipRadiusDp = 18f;
        /** classic | vinyl | fullbleed | minimal */
        public String playerStyle = "classic";
        /** bottom | pill | icons_only */
        public String navStyle = "bottom";
        /** floating | docked | compact */
        public String miniPlayerStyle = "floating";
        /** Порядок/состав модулей Главной через запятую: tiles,playlists,recs,forYou,albums */
        public String homeModules = "tiles,playlists,recs,forYou,albums";
        public boolean custom = false;

        public boolean hasHomeModule(String m) {
            if (homeModules == null || "none".equals(homeModules) || homeModules.isEmpty()) return false;
            return ("," + homeModules + ",").contains("," + m + ",");
        }

        public JSONObject toJson() {
            JSONObject o = new JSONObject();
            try {
                o.put("id", id);
                o.put("name", name);
                o.put("author", author);
                o.put("description", description);
                o.put("bg", hex(bg));
                o.put("elev", hex(elev));
                o.put("card", hex(card));
                o.put("text", hex(text));
                o.put("sub", hex(sub));
                o.put("accent", hex(accent));
                o.put("accentText", hex(accentText));
                o.put("cardRadiusDp", cardRadiusDp);
                o.put("coverRadiusDp", coverRadiusDp);
                o.put("chipRadiusDp", chipRadiusDp);
                o.put("playerStyle", playerStyle);
                o.put("navStyle", navStyle);
                o.put("miniPlayerStyle", miniPlayerStyle);
                o.put("homeModules", homeModules);
            } catch (Throwable ignored) {}
            return o;
        }

        public static Theme fromJson(JSONObject o, boolean isCustom) {
            Theme t = new Theme();
            if (o == null) return t;
            t.id = o.optString("id", "custom_" + System.currentTimeMillis());
            t.name = o.optString("name", "Своя тема");
            t.author = o.optString("author", "Пользователь");
            t.description = o.optString("description", "Пользовательский макет плеера");
            t.bg = parseColor(o.optString("bg", ""), t.bg);
            t.elev = parseColor(o.optString("elev", ""), t.elev);
            t.card = parseColor(o.optString("card", ""), t.card);
            t.text = parseColor(o.optString("text", ""), t.text);
            t.sub = parseColor(o.optString("sub", ""), t.sub);
            t.accent = parseColor(o.optString("accent", ""), t.accent);
            t.accentText = parseColor(o.optString("accentText", ""), t.accentText);
            t.cardRadiusDp = (float) o.optDouble("cardRadiusDp", t.cardRadiusDp);
            t.coverRadiusDp = (float) o.optDouble("coverRadiusDp", t.coverRadiusDp);
            t.chipRadiusDp = (float) o.optDouble("chipRadiusDp", t.chipRadiusDp);
            t.playerStyle = o.optString("playerStyle", t.playerStyle);
            t.navStyle = o.optString("navStyle", t.navStyle);
            t.miniPlayerStyle = o.optString("miniPlayerStyle", t.miniPlayerStyle);
            t.homeModules = o.optString("homeModules", t.homeModules);
            t.custom = isCustom;
            return t;
        }
    }

    private static volatile Theme active = new Theme();

    private ThemeEngine() {}

    public static Theme current() { return active; }

    public static File themesDir(Context c) {
        File d = new File(LocalLibrary.baseDir(c), "themes");
        if (!d.exists()) d.mkdirs();
        return d;
    }

    public static List<Theme> builtins() {
        List<Theme> out = new ArrayList<>();

        Theme encore = new Theme();
        encore.id = "encore";
        encore.name = "Spotify Encore";
        encore.description = "Классический плоский плеер, скругления 8–10dp, нижний бар";
        out.add(encore);

        Theme fullbleed = new Theme();
        fullbleed.id = "apple_fullbleed";
        fullbleed.name = "Full-Bleed Cinema";
        fullbleed.author = "Spicy Marketplace";
        fullbleed.description = "Обложка фоном во весь экран плеера, навигация без подписей (icons_only), AMOLED #000";
        fullbleed.bg = 0xFF000000;
        fullbleed.elev = 0xFF121214;
        fullbleed.card = 0xFF1A1A1E;
        fullbleed.text = 0xFFFFFFFF;
        fullbleed.sub = 0xFFA1A1AA;
        fullbleed.accent = 0xFFFA243C;
        fullbleed.accentText = 0xFFFFFFFF;
        fullbleed.cardRadiusDp = 16f;
        fullbleed.coverRadiusDp = 14f;
        fullbleed.chipRadiusDp = 22f;
        fullbleed.playerStyle = "fullbleed";
        fullbleed.navStyle = "icons_only";
        fullbleed.miniPlayerStyle = "floating";
        out.add(fullbleed);

        Theme vinyl = new Theme();
        vinyl.id = "vinyl";
        vinyl.name = "Warm Vinyl Studio";
        vinyl.author = "Spicy Marketplace";
        vinyl.description = "Круглая пластинка в плеере, плавающая капсула навигации, тёплый янтарь";
        vinyl.bg = 0xFF15110F;
        vinyl.elev = 0xFF221A16;
        vinyl.card = 0xFF2A201B;
        vinyl.text = 0xFFFFF7EE;
        vinyl.sub = 0xFFC4B3A4;
        vinyl.accent = 0xFFF59E0B;
        vinyl.accentText = 0xFF15110F;
        vinyl.cardRadiusDp = 14f;
        vinyl.coverRadiusDp = 16f;
        vinyl.chipRadiusDp = 20f;
        vinyl.playerStyle = "vinyl";
        vinyl.navStyle = "pill";
        vinyl.miniPlayerStyle = "floating";
        out.add(vinyl);

        Theme zen = new Theme();
        zen.id = "minimal_zen";
        zen.name = "Minimalist Zen";
        zen.author = "Spicy Marketplace";
        zen.description = "Плеер без лишнего шума (скрыта очередь), компактный мини-плеер, чистый ч/б AMOLED";
        zen.bg = 0xFF000000;
        zen.elev = 0xFF101010;
        zen.card = 0xFF161616;
        zen.text = 0xFFFFFFFF;
        zen.sub = 0xFF8E8E93;
        zen.accent = 0xFFFFFFFF;
        zen.accentText = 0xFF000000;
        zen.cardRadiusDp = 12f;
        zen.coverRadiusDp = 12f;
        zen.chipRadiusDp = 20f;
        zen.playerStyle = "minimal";
        zen.navStyle = "icons_only";
        zen.miniPlayerStyle = "compact";
        zen.homeModules = "tiles,playlists,recs";
        out.add(zen);

        Theme brutal = new Theme();
        brutal.id = "brutal";
        brutal.name = "Cyber Brutalism";
        brutal.author = "Spicy Marketplace";
        brutal.description = "Острые углы 2dp, пристыкованный мини-плеер во всю ширину, малиновый акцент";
        brutal.bg = 0xFF0D0D12;
        brutal.elev = 0xFF15151E;
        brutal.card = 0xFF1D1D28;
        brutal.text = 0xFFFFFFFF;
        brutal.sub = 0xFFA3A3B8;
        brutal.accent = 0xFFFF2E63;
        brutal.accentText = 0xFFFFFFFF;
        brutal.cardRadiusDp = 2f;
        brutal.coverRadiusDp = 2f;
        brutal.chipRadiusDp = 3f;
        brutal.playerStyle = "classic";
        brutal.navStyle = "bottom";
        brutal.miniPlayerStyle = "docked";
        out.add(brutal);

        return out;
    }

    public static List<Theme> all(Context c) {
        List<Theme> out = new ArrayList<>(builtins());
        File[] fs = themesDir(c).listFiles();
        if (fs != null) {
            for (File f : fs) {
                if (!f.getName().endsWith(".json")) continue;
                try {
                    String raw = readText(f);
                    Theme t = Theme.fromJson(new JSONObject(raw), true);
                    out.add(t);
                } catch (Throwable e) {
                    Log.w(TAG, "theme read " + f.getName() + ": " + e);
                }
            }
        }
        return out;
    }

    public static void init(Context c) {
        SharedPreferences sp = c.getApplicationContext().getSharedPreferences(PREF, Context.MODE_PRIVATE);
        String id = sp.getString(KEY_ACTIVE, "encore");
        Theme picked = null;
        for (Theme t : all(c)) {
            if (t.id.equals(id)) { picked = t; break; }
        }
        if (picked == null) picked = new Theme();
        // применяем пользовательские переопределения модулей (если заданы в «Модули UI»)
        String ovPlayer = sp.getString("ov_player", "");
        String ovNav = sp.getString("ov_nav", "");
        String ovMini = sp.getString("ov_mini", "");
        String ovHome = sp.getString("ov_home", "");
        if (!ovPlayer.isEmpty()) picked.playerStyle = ovPlayer;
        if (!ovNav.isEmpty()) picked.navStyle = ovNav;
        if (!ovMini.isEmpty()) picked.miniPlayerStyle = ovMini;
        if (!ovHome.isEmpty()) picked.homeModules = ovHome;
        applyToUiKit(picked);
    }

    public static void select(Context c, String id) {
        c.getApplicationContext().getSharedPreferences(PREF, Context.MODE_PRIVATE)
                .edit()
                .putString(KEY_ACTIVE, id)
                .remove("ov_player").remove("ov_nav").remove("ov_mini").remove("ov_home")
                .apply();
        init(c);
    }

    public static void setOverride(Context c, String key, String val) {
        c.getApplicationContext().getSharedPreferences(PREF, Context.MODE_PRIVATE)
                .edit().putString(key, val == null ? "" : val).apply();
        init(c);
    }

    public static boolean hasOverrides(Context c) {
        SharedPreferences sp = c.getApplicationContext().getSharedPreferences(PREF, Context.MODE_PRIVATE);
        return !sp.getString("ov_player", "").isEmpty()
                || !sp.getString("ov_nav", "").isEmpty()
                || !sp.getString("ov_mini", "").isEmpty()
                || !sp.getString("ov_home", "").isEmpty();
    }

    public static void clearOverrides(Context c) {
        c.getApplicationContext().getSharedPreferences(PREF, Context.MODE_PRIVATE)
                .edit()
                .remove("ov_player").remove("ov_nav").remove("ov_mini").remove("ov_home")
                .apply();
        init(c);
    }

    public static Theme saveCustomJson(Context c, String rawJson) throws Exception {
        JSONObject o = new JSONObject(rawJson);
        Theme t = Theme.fromJson(o, true);
        String safe = t.id.replaceAll("[^a-zA-Z0-9_-]", "_");
        if (safe.isEmpty()) safe = "custom_" + System.currentTimeMillis();
        t.id = safe;
        File f = new File(themesDir(c), safe + ".json");
        try (FileOutputStream fo = new FileOutputStream(f)) {
            fo.write(t.toJson().toString(2).getBytes(StandardCharsets.UTF_8));
        }
        select(c, t.id);
        return t;
    }

    private static void applyToUiKit(Theme t) {
        active = t;
        UiKit.BG = t.bg;
        UiKit.ELEV = t.elev;
        UiKit.CARD = t.card;
        UiKit.TEXT = t.text;
        UiKit.SUB = t.sub;
        UiKit.GREEN = t.accent;
        UiKit.ACCENT_TEXT = t.accentText;
        UiKit.BLACK = 0xFF000000;
    }

    private static int parseColor(String s, int def) {
        if (s == null || s.trim().isEmpty()) return def;
        try { return Color.parseColor(s.trim()); } catch (Throwable e) { return def; }
    }

    private static String hex(int c) {
        return String.format("#%06X", (0xFFFFFF & c));
    }

    private static String readText(File f) throws Exception {
        byte[] buf = new byte[(int) f.length()];
        try (FileInputStream fi = new FileInputStream(f)) {
            int off = 0, n;
            while (off < buf.length && (n = fi.read(buf, off, buf.length - off)) > 0) off += n;
        }
        return new String(buf, StandardCharsets.UTF_8);
    }
}
