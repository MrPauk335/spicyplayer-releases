package dev.mrpauk.spicyplayer;

import android.app.AlertDialog;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.content.pm.PackageInstaller;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.net.Uri;
import android.os.Build;
import android.provider.Settings;
import android.util.Log;
import android.view.Gravity;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.ref.WeakReference;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.List;

/**
 * Автоматические облачные обновления SpicyPlayer через GitHub Releases:
 *  - проверяет update.json в последнем релизе репозитория (fallback: GitHub Releases API);
 *  - сравнивает versionCode с установленным приложением;
 *  - скачивает APK с проверкой SHA-256 (если указан) и запускает системный установщик Android.
 */
final class Updater {

    private static final String TAG = "SpicyPlayer";
    private static final String PREF = "sp_updater";
    private static final long AUTO_CHECK_INTERVAL_MS = 6L * 3600 * 1000L;

    static final String REPO = "MrPauk335/spicyplayer-releases";
    static final String UPDATE_JSON_URL = "https://github.com/" + REPO + "/releases/latest/download/update.json";
    static final String RELEASES_API_URL = "https://api.github.com/repos/" + REPO + "/releases/latest";
    static final String DOWNLOAD_PAGE_URL = "https://github.com/" + REPO + "/releases/latest";
    static final String DIRECT_APK_URL = "https://github.com/" + REPO + "/releases/latest/download/SpicyPlayer.apk";

    static final class ReleaseInfo {
        int versionCode;
        String versionName = "";
        String url = "";
        String sha256 = "";
        String notes = "";
        long size = 0;
    }

    private static volatile boolean checking = false;
    private static volatile boolean downloading = false;
    private static WeakReference<MainActivity> activeAct = new WeakReference<>(null);
    private static volatile File lastApkFile = null;

    static MainActivity currentActivity() {
        return activeAct.get();
    }

    static void onInstallSuccess(Context c) {
        MainActivity a = activeAct.get();
        if (a != null && !a.isFinishing()) {
            a.runOnUiThread(() -> a.toast("Обновление установлено!"));
        }
    }

    static void onInstallFailed(Context c, final String err) {
        final MainActivity a = activeAct.get();
        if (a == null || a.isFinishing() || a.isDestroyed()) return;
        a.runOnUiThread(() -> {
            if ("Установка отменена".equals(err)) {
                a.toast(err);
                return;
            }
            AlertDialog.Builder b = new AlertDialog.Builder(a)
                    .setTitle("Не удалось установить обновление")
                    .setMessage(err + "\n\nМожно попробовать запасной установщик или открыть страницу релиза.")
                    .setNegativeButton("Закрыть", null)
                    .setNeutralButton("Скачать вручную", (d, w) -> {
                        try {
                            a.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(DOWNLOAD_PAGE_URL)));
                        } catch (Throwable ignored) {}
                    });
            if (lastApkFile != null && lastApkFile.exists()) {
                b.setPositiveButton("Запасной способ", (d, w) -> launchActionViewFallback(a));
            }
            b.show();
        });
    }

    private Updater() {}

    static long currentVersionCode(Context c) {
        try {
            PackageInfo pi = c.getApplicationContext().getPackageManager().getPackageInfo(c.getPackageName(), 0);
            if (Build.VERSION.SDK_INT >= 28) return pi.getLongVersionCode();
            return pi.versionCode;
        } catch (Throwable e) {
            return 0;
        }
    }

    static String currentVersionName(Context c) {
        try {
            PackageInfo pi = c.getApplicationContext().getPackageManager().getPackageInfo(c.getPackageName(), 0);
            return pi.versionName == null ? "0.0.0" : pi.versionName;
        } catch (Throwable e) {
            return "0.0.0";
        }
    }

    /** Проверить обновления в фоне. manual=false — тихая автопроверка раз в 6 часов. */
    static void check(final MainActivity a, final boolean manual) {
        if (a == null || checking || downloading) return;
        if (!a.isOnline()) {
            if (manual) a.toast("Нет интернета — не удалось проверить обновления");
            return;
        }
        final SharedPreferences sp = a.getApplicationContext().getSharedPreferences(PREF, Context.MODE_PRIVATE);
        long now = System.currentTimeMillis();
        if (!manual && now - sp.getLong("last_check", 0) < AUTO_CHECK_INTERVAL_MS) return;

        checking = true;
        if (manual) a.toast("Проверяю обновления…");
        new Thread(() -> {
            ReleaseInfo info = null;
            String err = null;
            try {
                info = fetchLatest();
            } catch (Throwable e) {
                err = e.getMessage();
                Log.w(TAG, "updater check: " + e);
            }
            checking = false;
            sp.edit().putLong("last_check", System.currentTimeMillis()).apply();

            final ReleaseInfo res = info;
            final String ferr = err;
            a.runOnUiThread(() -> {
                if (a.isFinishing()) return;
                if (res == null || res.url == null || res.url.isEmpty()) {
                    if (manual) {
                        a.toast(ferr != null && !ferr.isEmpty()
                                ? "Не удалось проверить обновления"
                                : "Релизы пока не найдены");
                    }
                    return;
                }
                long cur = currentVersionCode(a);
                if (res.versionCode <= cur) {
                    if (manual) a.toast("У тебя последняя версия (" + currentVersionName(a) + ")");
                    return;
                }
                if (!manual && sp.getInt("skip_code", 0) == res.versionCode) return;
                showUpdateDialog(a, res);
            });
        }, "sp-updater").start();
    }

    private static ReleaseInfo fetchLatest() throws Exception {
        // 1) Приоритет: прямой update.json из последнего GitHub Release
        String raw = httpGetString(UPDATE_JSON_URL);
        if (raw != null && !raw.trim().isEmpty()) {
            JSONObject o = new JSONObject(raw);
            ReleaseInfo r = new ReleaseInfo();
            r.versionCode = o.optInt("versionCode", 0);
            r.versionName = o.optString("versionName", "");
            r.url = o.optString("url", "");
            r.sha256 = o.optString("sha256", "").trim().toLowerCase();
            r.notes = o.optString("notes", "").trim();
            r.size = o.optLong("size", 0);
            if (r.versionCode > 0 && !r.url.isEmpty()) return r;
        }
        // 2) Fallback: GitHub Releases API
        String api = httpGetString(RELEASES_API_URL);
        if (api != null && !api.trim().isEmpty()) {
            JSONObject o = new JSONObject(api);
            ReleaseInfo r = new ReleaseInfo();
            r.versionName = o.optString("tag_name", "").replaceFirst("^v", "");
            r.notes = o.optString("body", "").trim();
            JSONArray assets = o.optJSONArray("assets");
            if (assets != null) {
                for (int i = 0; i < assets.length(); i++) {
                    JSONObject as = assets.optJSONObject(i);
                    if (as == null) continue;
                    String nm = as.optString("name", "");
                    if (nm.endsWith(".apk")) {
                        r.url = as.optString("browser_download_url", "");
                        r.size = as.optLong("size", 0);
                        break;
                    }
                }
            }
            if (!r.url.isEmpty() && r.versionCode > 0) return r;
        }
        return null;
    }

    private static void showUpdateDialog(final MainActivity a, final ReleaseInfo info) {
        StringBuilder msg = new StringBuilder();
        msg.append("Установлена: ").append(currentVersionName(a))
                .append("  →  Новая: ").append(info.versionName.isEmpty() ? ("#" + info.versionCode) : info.versionName);
        if (info.size > 0) {
            msg.append(String.format(java.util.Locale.US, " (%.1f МБ)", info.size / 1048576.0));
        }
        if (!info.notes.isEmpty()) {
            msg.append("\n\nЧто нового:\n").append(info.notes);
        }
        new AlertDialog.Builder(a)
                .setTitle("Доступно обновление")
                .setMessage(msg.toString())
                .setPositiveButton("Обновить", (d, w) -> downloadAndInstall(a, info))
                .setNeutralButton("Пропустить", (d, w) ->
                        a.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit().putInt("skip_code", info.versionCode).apply())
                .setNegativeButton("Позже", null)
                .show();
    }

    private static void downloadAndInstall(final MainActivity a, final ReleaseInfo info) {
        if (downloading) return;
        if (Build.VERSION.SDK_INT >= 26 && !a.getPackageManager().canRequestPackageInstalls()) {
            new AlertDialog.Builder(a)
                    .setTitle("Разреши установку")
                    .setMessage("Android просит разрешить Spicy Player устанавливать обновления из этого источника. Включи переключатель и вернись в приложение.")
                    .setPositiveButton("Открыть настройки", (d, w) -> {
                        try {
                            Intent i = new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                                    Uri.parse("package:" + a.getPackageName()));
                            a.startActivity(i);
                        } catch (Throwable e) {
                            a.toast("Открой настройки → Установка неизвестных приложений");
                        }
                    })
                    .setNegativeButton("Отмена", null)
                    .show();
            return;
        }

        downloading = true;
        LinearLayout box = new LinearLayout(a);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(a.dp(22), a.dp(16), a.dp(22), a.dp(12));
        final TextView statusTv = UiKit.tv(a, "Подготовка загрузки…", 13.5f, UiKit.TEXT, Fonts.uiRegular());
        box.addView(statusTv);
        final ProgressBar bar = new ProgressBar(a, null, android.R.attr.progressBarStyleHorizontal);
        bar.setMax(100);
        bar.setIndeterminate(true);
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        blp.setMargins(0, a.dp(12), 0, 0);
        blp.gravity = Gravity.CENTER_VERTICAL;
        box.addView(bar, blp);

        final AlertDialog dlg = new AlertDialog.Builder(a)
                .setTitle("Загрузка " + info.versionName)
                .setView(box)
                .setCancelable(false)
                .create();
        dlg.show();

        final Context app = a.getApplicationContext();
        activeAct = new WeakReference<>(a);
        new Thread(() -> {
            // Храним во внутреннем cacheDir: нет тормозов и зависаний FUSE/Scoped Storage при передаче в PackageInstaller
            File tmp = new File(app.getCacheDir(), "update.apk.part");
            File dst = new File(app.getCacheDir(), ApkProvider.FILE_NAME);
            File legacyDst = new File(LocalLibrary.baseDir(app), ApkProvider.FILE_NAME);
            String err = null;
            try {
                if (tmp.exists()) tmp.delete();
                if (legacyDst.exists()) legacyDst.delete();
                HttpURLConnection c = openWithRedirects(info.url);
                int code = c.getResponseCode();
                if (code >= 400) throw new Exception("HTTP " + code);
                long total = c.getContentLengthLong();
                if (total <= 0) total = info.size;
                long got = 0;
                int lastPct = -1;
                try (InputStream in = c.getInputStream(); FileOutputStream out = new FileOutputStream(tmp)) {
                    byte[] buf = new byte[16384];
                    int n;
                    while ((n = in.read(buf)) > 0) {
                        out.write(buf, 0, n);
                        got += n;
                        if (total > 0) {
                            final int pct = (int) Math.min(100, (got * 100L) / total);
                            if (pct != lastPct) {
                                lastPct = pct;
                                final long fGot = got, fTotal = total;
                                a.runOnUiThread(() -> {
                                    bar.setIndeterminate(false);
                                    bar.setProgress(pct);
                                    statusTv.setText(String.format(java.util.Locale.US,
                                            "Скачано %d%% (%.1f / %.1f МБ)", pct, fGot / 1048576.0, fTotal / 1048576.0));
                                });
                            }
                        }
                    }
                } finally {
                    c.disconnect();
                }
                if (tmp.length() < 100_000) throw new Exception("файл обновления повреждён");
                if (info.sha256 != null && !info.sha256.isEmpty()) {
                    a.runOnUiThread(() -> statusTv.setText("Проверка контрольной суммы…"));
                    String actual = sha256(tmp);
                    if (!info.sha256.equalsIgnoreCase(actual)) {
                        tmp.delete();
                        throw new Exception("файл обновления повредился — попробуй ещё раз");
                    }
                }
                if (dst.exists()) dst.delete();
                if (!tmp.renameTo(dst)) throw new Exception("не удалось сохранить update.apk");
                lastApkFile = dst;
                a.runOnUiThread(() -> {
                    bar.setIndeterminate(true);
                    statusTv.setText("Подготовка установщика…");
                });
                commitPackageInstaller(app, dst);
            } catch (Throwable e) {
                if (tmp.exists()) tmp.delete();
                err = e.getMessage();
                Log.w(TAG, "updater download/install: " + e);
            }
            downloading = false;
            final String ferr = err;
            a.runOnUiThread(() -> {
                try { dlg.dismiss(); } catch (Throwable ignored) {}
                if (ferr != null) {
                    if (lastApkFile != null && lastApkFile.exists() && ferr.contains("Session")) {
                        launchActionViewFallback(a);
                    } else {
                        a.toast("Ошибка обновления: " + ferr);
                    }
                }
            });
        }, "sp-updater-dl").start();
    }

    /** Установка через PackageInstaller.Session — не зависает на «Подготовке установки» на Android 14–16 (Samsung One UI). */
    private static void commitPackageInstaller(Context app, File apk) throws Exception {
        PackageInstaller pi = app.getPackageManager().getPackageInstaller();
        PackageInstaller.SessionParams params = new PackageInstaller.SessionParams(
                PackageInstaller.SessionParams.MODE_FULL_INSTALL);
        params.setAppPackageName(app.getPackageName());
        params.setSize(apk.length());
        if (Build.VERSION.SDK_INT >= 31) {
            params.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_REQUIRED);
        }
        int sessionId = pi.createSession(params);
        PackageInstaller.Session session = pi.openSession(sessionId);
        try {
            try (OutputStream out = session.openWrite("base.apk", 0, apk.length());
                 FileInputStream in = new FileInputStream(apk)) {
                byte[] buf = new byte[65536];
                int n;
                while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                session.fsync(out);
            }
            Intent cb = new Intent(app, InstallReceiver.class).setAction(InstallReceiver.ACTION);
            int flags = PendingIntent.FLAG_UPDATE_CURRENT;
            if (Build.VERSION.SDK_INT >= 31) flags |= PendingIntent.FLAG_MUTABLE;
            PendingIntent pending = PendingIntent.getBroadcast(app, sessionId, cb, flags);
            session.commit(pending.getIntentSender());
        } catch (Throwable e) {
            try { session.abandon(); } catch (Throwable ignored) {}
            throw e;
        } finally {
            try { session.close(); } catch (Throwable ignored) {}
        }
    }

    /** Запасной способ через ACTION_VIEW с явным grantUriPermission на все подходящие установщики. */
    private static void launchActionViewFallback(MainActivity a) {
        try {
            Uri uri = ApkProvider.updateUri();
            Intent i = new Intent(Intent.ACTION_VIEW);
            i.setDataAndType(uri, "application/vnd.android.package-archive");
            i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
            List<ResolveInfo> res = a.getPackageManager().queryIntentActivities(i, PackageManager.MATCH_DEFAULT_ONLY);
            for (ResolveInfo ri : res) {
                if (ri != null && ri.activityInfo != null) {
                    a.grantUriPermission(ri.activityInfo.packageName, uri, Intent.FLAG_GRANT_READ_URI_PERMISSION);
                }
            }
            a.startActivity(i);
        } catch (Throwable e) {
            Log.w(TAG, "launchActionViewFallback: " + e);
            a.toast("Не удалось открыть установщик: " + e.getMessage());
        }
    }

    private static HttpURLConnection openWithRedirects(String url) throws Exception {
        String cur = url;
        for (int i = 0; i < 6; i++) {
            HttpURLConnection c = (HttpURLConnection) new URL(cur).openConnection();
            c.setInstanceFollowRedirects(false);
            c.setConnectTimeout(10_000);
            c.setReadTimeout(25_000);
            c.setRequestProperty("User-Agent", "SpicyPlayer-Updater/2.0");
            int code = c.getResponseCode();
            if (code == 301 || code == 302 || code == 303 || code == 307 || code == 308) {
                String loc = c.getHeaderField("Location");
                c.disconnect();
                if (loc == null || loc.isEmpty()) throw new Exception("пустой редирект");
                cur = loc;
                continue;
            }
            return c;
        }
        throw new Exception("слишком много редиректов");
    }

    private static String httpGetString(String url) throws Exception {
        HttpURLConnection c = openWithRedirects(url);
        try {
            int code = c.getResponseCode();
            if (code == 404) return null;
            if (code >= 400) throw new Exception("HTTP " + code);
            try (InputStream in = c.getInputStream(); ByteArrayOutputStream bo = new ByteArrayOutputStream()) {
                byte[] buf = new byte[8192];
                int n;
                while ((n = in.read(buf)) > 0) bo.write(buf, 0, n);
                return new String(bo.toByteArray(), StandardCharsets.UTF_8);
            }
        } finally {
            c.disconnect();
        }
    }

    private static String sha256(File f) throws Exception {
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        try (FileInputStream in = new FileInputStream(f)) {
            byte[] buf = new byte[16384];
            int n;
            while ((n = in.read(buf)) > 0) md.update(buf, 0, n);
        }
        byte[] d = md.digest();
        StringBuilder sb = new StringBuilder(d.length * 2);
        for (byte b : d) sb.append(String.format(java.util.Locale.US, "%02x", b));
        return sb.toString();
    }
}
