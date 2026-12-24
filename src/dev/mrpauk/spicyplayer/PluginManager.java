package dev.mrpauk.spicyplayer;

import android.annotation.SuppressLint;
import android.content.Context;
import android.content.SharedPreferences;
import android.util.Log;
import android.webkit.JavascriptInterface;
import android.webkit.WebSettings;
import android.webkit.WebView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.lang.ref.WeakReference;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * Система JS-плагинов SpicyPlayer (на базе встроенного V8 WebView):
 * любой пользователь может писать и подключать свои JS-плагины в files/plugins/*.js
 * или прямо в редакторе в Настройках — без пересборки APK.
 *
 * Доступный API внутри плагина (window.SpicyAPI):
 *   SpicyAPI.toast(msg)
 *   SpicyAPI.play() / pause() / toggle() / next() / prev() / seek(ms) / like()
 *   SpicyAPI.getTrack() -> JSON текущего трека
 *   SpicyAPI.getTaste() -> JSON топ-артистов
 *   SpicyAPI.getStorage(k) / setStorage(k, v)
 *   SpicyAPI.setBanner(title, text) — показать виджет на Главной (пусто — убрать)
 *   SpicyAPI.on(event, fn) — подписка на 'trackChange', 'playState', 'tick', 'start'
 */
public final class PluginManager {

    private static final String TAG = "SpicyPlayer";
    private static final String PREF = "sp_plugins";

    public static final class PluginInfo {
        public String id = "";
        public String name = "";
        public String description = "";
        public boolean enabled = false;
        public boolean builtin = false;
        public String code = "";
    }

    private static PluginManager inst;

    public static synchronized PluginManager get(Context c) {
        if (inst == null) inst = new PluginManager(c.getApplicationContext());
        return inst;
    }

    private final Context app;
    private final SharedPreferences sp;
    private WeakReference<MainActivity> actRef = new WeakReference<>(null);
    private WebView runtime;
    private boolean initialized = false;
    private volatile String bannerTitle = "", bannerText = "";
    private String lastEmittedTrackId = "";

    private PluginManager(Context app) {
        this.app = app;
        this.sp = app.getSharedPreferences(PREF, Context.MODE_PRIVATE);
    }

    public File pluginsDir() {
        File d = new File(LocalLibrary.baseDir(app), "plugins");
        if (!d.exists()) d.mkdirs();
        return d;
    }

    public String getBannerTitle() { return bannerTitle; }
    public String getBannerText() { return bannerText; }

    public List<PluginInfo> list() {
        List<PluginInfo> out = new ArrayList<>();

        // 1) Статистика прослушиваний
        PluginInfo stats = new PluginInfo();
        stats.id = "builtin_stats";
        stats.name = "Статистика прослушиваний";
        stats.description = "Считает прослушанные треки и показывает компактную карточку на Главной";
        stats.builtin = true;
        stats.enabled = isEnabled(stats.id, false);
        stats.code = "// @name Статистика прослушиваний\n"
                + "SpicyAPI.on('trackChange', function(t) {\n"
                + "  if (!t || !t.id) return;\n"
                + "  if (SpicyAPI.getStorage('last_id') === t.id) return;\n"
                + "  SpicyAPI.setStorage('last_id', t.id);\n"
                + "  var n = parseInt(SpicyAPI.getStorage('cnt') || '0', 10) + 1;\n"
                + "  SpicyAPI.setStorage('cnt', String(n));\n"
                + "  SpicyAPI.setBanner('Статистика', 'Треков послушано: ' + n + ' · Сейчас: ' + t.title);\n"
                + "});\n";
        out.add(stats);

        // 2) Авто-лайк любимых (Auto-Like)
        PluginInfo autolike = new PluginInfo();
        autolike.id = "builtin_autolike";
        autolike.name = "Авто-лайк на 3-е прослушивание";
        autolike.description = "Если ты включил трек 3 раза — плагин сам добавит его в «Мне нравится»";
        autolike.builtin = true;
        autolike.enabled = isEnabled(autolike.id, false);
        autolike.code = "// @name Авто-лайк\n"
                + "SpicyAPI.on('trackChange', function(t) {\n"
                + "  if (!t || !t.id) return;\n"
                + "  var k = 'plays_' + t.id;\n"
                + "  var c = parseInt(SpicyAPI.getStorage(k) || '0', 10) + 1;\n"
                + "  SpicyAPI.setStorage(k, String(c));\n"
                + "  if (c === 3) { SpicyAPI.like(); SpicyAPI.toast('Авто-лайк: ' + t.title); }\n"
                + "});\n";
        out.add(autolike);

        // 3) Пропуск коротких скитов / интро (< 45 сек)
        PluginInfo skipShort = new PluginInfo();
        skipShort.id = "builtin_skip_short";
        skipShort.name = "Пропуск скитов и интро";
        skipShort.description = "Автоматически перелистывает треки короче 45 секунд";
        skipShort.builtin = true;
        skipShort.enabled = isEnabled(skipShort.id, false);
        skipShort.code = "// @name Пропуск скитов\n"
                + "var __skipStreak = 0;\n"
                + "SpicyAPI.on('trackChange', function(t) {\n"
                + "  if (t && t.durationMs > 0 && t.durationMs < 45000) {\n"
                + "    if (__skipStreak >= 5) { SpicyAPI.toast('Подряд много коротких треков — пауза пропуска'); return; }\n"
                + "    __skipStreak++;\n"
                + "    SpicyAPI.toast('Пропуск скита: ' + t.title);\n"
                + "    SpicyAPI.next();\n"
                + "  } else { __skipStreak = 0; }\n"
                + "});\n";
        out.add(skipShort);

        // 4) Discord / Webhook Scrobbler (шаблон)
        PluginInfo webhook = new PluginInfo();
        webhook.id = "builtin_webhook";
        webhook.name = "Scrobbler / Webhook (шаблон)";
        webhook.description = "Отправляет текущий трек на любой URL (Discord, Telegram-бот, Last.fm) через fetch()";
        webhook.builtin = true;
        webhook.enabled = isEnabled(webhook.id, false);
        webhook.code = "// @name Webhook Scrobbler\n"
                + "// Скопируй этот код в свой JS-плагин и вставь URL вебхука:\n"
                + "var WEBHOOK_URL = '';\n"
                + "SpicyAPI.on('trackChange', function(t) {\n"
                + "  if (!WEBHOOK_URL || !t || !t.title) return;\n"
                + "  fetch(WEBHOOK_URL, {\n"
                + "    method: 'POST',\n"
                + "    headers: {'Content-Type': 'application/json'},\n"
                + "    body: JSON.stringify({content: 'Слушаю: ' + t.artists + ' — ' + t.title})\n"
                + "  });\n"
                + "});\n";
        out.add(webhook);

        // Пользовательские плагины из files/plugins/*.js
        File[] fs = pluginsDir().listFiles();
        if (fs != null) {
            for (File f : fs) {
                if (!f.getName().endsWith(".js")) continue;
                try {
                    String code = readText(f);
                    PluginInfo p = new PluginInfo();
                    p.id = "user_" + f.getName().replace(".js", "");
                    p.name = parseMeta(code, "@name", f.getName().replace(".js", ""));
                    p.description = parseMeta(code, "@desc", "Пользовательский JS-плагин");
                    p.builtin = false;
                    p.enabled = isEnabled(p.id, true);
                    p.code = code;
                    out.add(p);
                } catch (Throwable e) {
                    Log.w(TAG, "plugin read " + f.getName() + ": " + e);
                }
            }
        }
        return out;
    }

    public boolean isEnabled(String id, boolean def) {
        return sp.getBoolean("en_" + id, def);
    }

    public void setEnabled(String id, boolean on) {
        sp.edit().putBoolean("en_" + id, on).apply();
        reload();
    }

    public void saveUserPlugin(String name, String code) throws Exception {
        String safe = (name == null ? "plugin" : name).replaceAll("[^a-zA-Z0-9_-]", "_").trim();
        if (safe.isEmpty()) safe = "plugin_" + System.currentTimeMillis();
        File f = new File(pluginsDir(), safe + ".js");
        try (FileOutputStream fo = new FileOutputStream(f)) {
            fo.write(code.getBytes(StandardCharsets.UTF_8));
        }
        sp.edit().putBoolean("en_user_" + safe, true).apply();
        reload();
    }

    public boolean deleteUserPlugin(String id) {
        if (id == null || !id.startsWith("user_")) return false;
        String fname = id.substring(5) + ".js";
        File f = new File(pluginsDir(), fname);
        boolean ok = f.exists() && f.delete();
        sp.edit().remove("en_" + id).apply();
        reload();
        return ok;
    }

    @SuppressLint("SetJavaScriptEnabled")
    public void attach(MainActivity a) {
        actRef = new WeakReference<>(a);
        if (runtime == null) {
            // Используем ApplicationContext, чтобы синглтон не утекал через ссылку на старую Activity после recreate()
            runtime = new WebView(app);
            WebSettings s = runtime.getSettings();
            s.setJavaScriptEnabled(true);
            s.setDomStorageEnabled(true);
            runtime.addJavascriptInterface(new Bridge(), "_SpicyHost");
        }
        if (!initialized) {
            initialized = true;
            reload();
        }
    }

    public void reload() {
        MainActivity a = actRef.get();
        if (a == null || runtime == null) return;
        bannerTitle = "";
        bannerText = "";
        a.runOnUiThread(() -> {
            StringBuilder html = new StringBuilder();
            html.append("<!doctype html><html><head><meta charset='utf-8'></head><body><script>\n");
            html.append("window.__spEvents = {};\n");
            html.append("window.SpicyAPI = {\n");
            html.append("  on: function(ev, fn){ (window.__spEvents[ev] = window.__spEvents[ev] || []).push(fn); },\n");
            html.append("  toast: function(m){ _SpicyHost.toast(String(m)); },\n");
            html.append("  toggle: function(){ _SpicyHost.cmd('toggle', 0); },\n");
            html.append("  play: function(){ _SpicyHost.cmd('play', 0); },\n");
            html.append("  pause: function(){ _SpicyHost.cmd('pause', 0); },\n");
            html.append("  next: function(){ _SpicyHost.cmd('next', 0); },\n");
            html.append("  prev: function(){ _SpicyHost.cmd('prev', 0); },\n");
            html.append("  seek: function(ms){ _SpicyHost.cmd('seek', Number(ms) || 0); },\n");
            html.append("  like: function(){ _SpicyHost.cmd('like', 0); },\n");
            html.append("  getTrack: function(){ try { return JSON.parse(_SpicyHost.getTrack()); } catch(e){ return null; } },\n");
            html.append("  getTaste: function(){ try { return JSON.parse(_SpicyHost.getTaste()); } catch(e){ return []; } },\n");
            html.append("  getStorage: function(k){ return _SpicyHost.getStorage(String(k)); },\n");
            html.append("  setStorage: function(k, v){ _SpicyHost.setStorage(String(k), String(v)); },\n");
            html.append("  setBanner: function(t, d){ _SpicyHost.setBanner(String(t||''), String(d||'')); }\n");
            html.append("};\n");
            html.append("window.__spEmit = function(ev, data){\n");
            html.append("  var list = window.__spEvents[ev] || [];\n");
            html.append("  for (var i=0;i<list.length;i++) { try { list[i](data); } catch(e) { _SpicyHost.log('plugin err: ' + e); } }\n");
            html.append("};\n");
            for (PluginInfo p : list()) {
                if (!p.enabled) continue;
                String safeCode = p.code == null ? "" : p.code.replace("</script", "<\\/script").replace("</SCRIPT", "<\\/SCRIPT");
                String safeId = p.id == null ? "" : p.id.replace("'", "\\'");
                html.append("try {\n").append(safeCode).append("\n} catch(e) { _SpicyHost.log('init err ").append(safeId).append(": ' + e); }\n");
            }
            html.append("window.__spEmit('start', {});\n");
            html.append("</script></body></html>");
            try {
                runtime.loadDataWithBaseURL("https://spicy.local/", html.toString(), "text/html", "UTF-8", null);
            } catch (Throwable e) {
                Log.w(TAG, "plugin reload: " + e);
            }
            a.refreshHome();
        });
    }

    public void emitTrackChange(Track t) {
        if (runtime == null || t == null) return;
        if (t.id != null && !t.id.isEmpty() && t.id.equals(lastEmittedTrackId)) return;
        lastEmittedTrackId = t.id == null ? "" : t.id;
        MainActivity a = actRef.get();
        if (a == null) return;
        final String js = "window.__spEmit && window.__spEmit('trackChange', " + t.toJson().toString() + ");";
        a.runOnUiThread(() -> {
            try { runtime.evaluateJavascript(js, null); } catch (Throwable ignored) {}
        });
    }

    private class Bridge {
        @JavascriptInterface public void toast(String msg) {
            MainActivity a = actRef.get();
            if (a != null) a.runOnUiThread(() -> a.toast(msg));
        }
        @JavascriptInterface public void log(String msg) { Log.i(TAG, "plugin: " + msg); }
        @JavascriptInterface public void cmd(String c, long arg) {
            MainActivity a = actRef.get();
            if (a == null) return;
            a.runOnUiThread(() -> {
                PlayerService s = PlayerService.instance;
                if ("toggle".equals(c)) a.togglePlayback();
                else if ("play".equals(c)) { if (s != null && !s.playing) a.togglePlayback(); }
                else if ("pause".equals(c)) { if (s != null && s.playing) a.togglePlayback(); }
                else if ("next".equals(c)) a.nextTrack();
                else if ("prev".equals(c)) a.prevTrack();
                else if ("seek".equals(c)) a.seekTo(arg);
                else if ("like".equals(c)) a.toggleLikeFromUi();
            });
        }
        @JavascriptInterface public String getTrack() {
            MainActivity a = actRef.get();
            Track t = a == null ? null : a.currentTrack();
            return t == null ? "null" : t.toJson().toString();
        }
        @JavascriptInterface public String getTaste() {
            JSONArray arr = new JSONArray();
            for (String s : TasteProfile.topArtistNames(app, 10)) arr.put(s);
            return arr.toString();
        }
        @JavascriptInterface public String getStorage(String k) {
            return sp.getString("kv_" + k, "");
        }
        @JavascriptInterface public void setStorage(String k, String v) {
            sp.edit().putString("kv_" + k, v == null ? "" : v).apply();
        }
        @JavascriptInterface public void setBanner(String t, String d) {
            bannerTitle = t == null ? "" : t;
            bannerText = d == null ? "" : d;
            MainActivity a = actRef.get();
            if (a != null) a.runOnUiThread(a::refreshHome);
        }
    }

    private static String parseMeta(String code, String tag, String def) {
        if (code == null) return def;
        for (String line : code.split("\\r?\\n")) {
            int i = line.indexOf(tag);
            if (i >= 0) {
                String v = line.substring(i + tag.length()).trim();
                if (!v.isEmpty()) return v;
            }
        }
        return def;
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
