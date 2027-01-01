package dev.mrpauk.spicyplayer;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.os.Handler;
import android.os.Looper;
import android.util.LruCache;
import android.widget.ImageView;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.security.MessageDigest;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Tiny async image loader with memory + disk cache (cover art from i.scdn.co). */
public final class ArtLoader {

    // 48 МБ: sizeOf возвращает КБ, поэтому ёмкость в КБ (раньше было 48 КБ — кэш не работал,
    // и каждая перерисовка заново грузила обложки → иконки треков мигали)
    private static final LruCache<String, Bitmap> MEM = new LruCache<String, Bitmap>(48 * 1024) {
        @Override protected int sizeOf(String key, Bitmap value) {
            return value.getByteCount() / 1024;
        }
    };
    private static final ExecutorService POOL = Executors.newFixedThreadPool(4);
    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    private ArtLoader() {}

    private static String key(String url) {
        try {
            MessageDigest md = MessageDigest.getInstance("MD5");
            byte[] d = md.digest(url.getBytes("UTF-8"));
            StringBuilder sb = new StringBuilder();
            for (byte b : d) sb.append(String.format("%02x", b));
            return sb.toString();
        } catch (Throwable t) {
            return String.valueOf(url.hashCode());
        }
    }

    private static File cacheFile(Context c, String url) {
        File dir = new File(c.getApplicationContext().getFilesDir(), "art");
        if (!dir.exists()) dir.mkdirs();
        return new File(dir, key(url));
    }

    /** Поднимает разрешение известных CDN-обложек (Spotify 300/64→640, Deezer 250/500→1000, iTunes 100→600). */
    static String upgradeUrl(String url) {
        if (url == null || url.isEmpty()) return url;
        if (url.contains("ab67616d00001e02")) return url.replace("ab67616d00001e02", "ab67616d0000b273");
        if (url.contains("ab67616d00004851")) return url.replace("ab67616d00004851", "ab67616d0000b273");
        if (url.contains("dzcdn.net/images/cover/")) {
            return url.replace("250x250-000000-80-0-0.jpg", "1000x1000-000000-80-0-0.jpg")
                    .replace("500x500-000000-80-0-0.jpg", "1000x1000-000000-80-0-0.jpg");
        }
        if (url.contains("mzstatic.com/") && url.contains("100x100bb")) {
            return url.replace("100x100bb", "600x600bb");
        }
        return url;
    }

    /** Synchronous load (memory -> disk -> network). Call from a worker thread. */
    public static Bitmap getSync(Context c, String url) {
        if (url == null || url.isEmpty()) return null;
        String origUrl = url;
        url = upgradeUrl(url);
        Bitmap b = MEM.get(url);
        if (b != null) return b;
        if (url.startsWith("content://")) {
            // Art from another app's MediaSession (e.g. official Spotify): decode via ContentResolver, memory cache only.
            try (InputStream in = c.getApplicationContext().getContentResolver()
                    .openInputStream(android.net.Uri.parse(url))) {
                if (in == null) return null;
                byte[] data = readAll(in);
                b = decodeScaled(data, 1080);
                if (b != null) MEM.put(url, b);
                return b;
            } catch (Throwable t) {
                return null;
            }
        }
        try {
            File f = cacheFile(c, url);
            for (int attempt = 0; attempt < 2; attempt++) {
                if (!f.exists() || f.length() == 0) {
                    byte[] data = SpotifyApi.httpGetBytes(url, "Mozilla/5.0 (Linux; Android 16) SpicyPlayer/2.0");
                    if ((data == null || data.length == 0) && !url.equals(origUrl)) {
                        // Если HD-версия вдруг не нашлась — откатываемся на исходную ссылку
                        url = origUrl;
                        f = cacheFile(c, url);
                        data = SpotifyApi.httpGetBytes(url, "Mozilla/5.0 (Linux; Android 16) SpicyPlayer/2.0");
                    }
                    if (data == null || data.length == 0) {
                        android.util.Log.w("SpicyPlayer", "art: download failed " + url);
                        return null;
                    }
                    File tmp = new File(f.getParentFile(), f.getName() + "." + Thread.currentThread().getId() + ".tmp");
                    try (FileOutputStream fo = new FileOutputStream(tmp)) {
                        fo.write(data);
                    }
                    if (!tmp.renameTo(f)) {
                        tmp.delete();
                    }
                    if (!f.exists()) {
                        b = decodeScaled(data, 1080);
                        if (b != null) MEM.put(url, b);
                        return b;
                    }
                }
                BitmapFactory.Options o = new BitmapFactory.Options();
                o.inJustDecodeBounds = true;
                BitmapFactory.decodeFile(f.getAbsolutePath(), o);
                int sample = 1;
                int max = Math.max(o.outWidth, o.outHeight);
                while (max / sample > 1080) sample *= 2;
                BitmapFactory.Options o2 = new BitmapFactory.Options();
                o2.inSampleSize = sample;
                b = BitmapFactory.decodeFile(f.getAbsolutePath(), o2);
                if (b != null) {
                    MEM.put(url, b);
                    return b;
                }
                f.delete();
            }
            return null;
        } catch (Throwable t) {
            android.util.Log.w("SpicyPlayer", "art: " + t + " " + url);
            return null;
        }
    }

    private static byte[] readAll(InputStream in) throws java.io.IOException {
        java.io.ByteArrayOutputStream bo = new java.io.ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) > 0) bo.write(buf, 0, n);
        return bo.toByteArray();
    }

    private static Bitmap decodeScaled(byte[] data, int maxPx) {
        if (data == null || data.length == 0) return null;
        BitmapFactory.Options o = new BitmapFactory.Options();
        o.inJustDecodeBounds = true;
        BitmapFactory.decodeByteArray(data, 0, data.length, o);
        int sample = 1;
        int max = Math.max(o.outWidth, o.outHeight);
        while (max / sample > maxPx) sample *= 2;
        BitmapFactory.Options o2 = new BitmapFactory.Options();
        o2.inSampleSize = sample;
        return BitmapFactory.decodeByteArray(data, 0, data.length, o2);
    }

    /** Async load into an ImageView (checks view tag so recycled rows don't flash wrong art). */
    public static void load(final Context c, final ImageView iv, final String url) {
        if (iv == null) return;
        final String u = upgradeUrl(url);
        iv.setTag(u == null ? "" : u);
        if (u == null || u.isEmpty()) {
            iv.setImageDrawable(null);
            return;
        }
        Bitmap cached = MEM.get(u);
        if (cached != null) {
            iv.setImageBitmap(cached);
            return;
        }
        iv.setImageDrawable(null);
        final Context app = c.getApplicationContext();
        POOL.execute(() -> {
            final Bitmap b = getSync(app, u);
            if (b == null) return;
            MAIN.post(() -> {
                Object tag = iv.getTag();
                if (tag != null && u.equals(tag)) iv.setImageBitmap(b);
            });
        });
    }

    /** Average-ish dominant colour of a bitmap (for the now-playing background gradient). */
    public static int dominant(Bitmap b) {
        if (b == null) return 0xFF2A2A2A;
        try {
            int w = Math.min(b.getWidth(), 24);
            int h = Math.min(b.getHeight(), 24);
            Bitmap small = Bitmap.createScaledBitmap(b, w, h, false);
            long r = 0, g = 0, bl = 0;
            int n = 0;
            for (int y = 0; y < h; y++) {
                for (int x = 0; x < w; x++) {
                    int p = small.getPixel(x, y);
                    r += Color.red(p);
                    g += Color.green(p);
                    bl += Color.blue(p);
                    n++;
                }
            }
            if (n == 0) return 0xFF2A2A2A;
            int avg = Color.rgb((int) (r / n), (int) (g / n), (int) (bl / n));
            // Boost saturation/brightness a bit so dark covers still tint the background like Spotify.
            float[] hsv = new float[3];
            Color.colorToHSV(avg, hsv);
            hsv[1] = Math.min(1f, Math.max(hsv[1] * 1.5f, 0.35f));
            hsv[2] = Math.min(1f, Math.max(hsv[2] * 1.35f, 0.36f));
            return Color.HSVToColor(hsv);
        } catch (Throwable t) {
            return 0xFF2A2A2A;
        }
    }

    /** Darkened/tinted variant of a colour for gradient tops. */
    public static int shade(int color, float factor) {
        int r = Math.min(255, (int) (Color.red(color) * factor));
        int g = Math.min(255, (int) (Color.green(color) * factor));
        int b = Math.min(255, (int) (Color.blue(color) * factor));
        return Color.rgb(r, g, b);
    }
}
