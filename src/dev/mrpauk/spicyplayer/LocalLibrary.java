package dev.mrpauk.spicyplayer;

import android.content.Context;
import android.util.Log;

import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;

/**
 * Full-length audio files (auto-downloaded on the phone by DeviceSync/YouTubeAudio) live in the
 * app-specific external dir: /sdcard/Android/data/dev.mrpauk.spicyplayer/files/music/&lt;trackId&gt;.m4a
 * No storage permission needed: it is our own external files dir.
 */
public final class LocalLibrary {

    private static final String TAG = "SpicyPlayer";
    public static final String EXT = ".m4a";

    private LocalLibrary() {}

    public static File baseDir(Context c) {
        Context app = c.getApplicationContext();
        File base = app.getExternalFilesDir(null);
        if (base == null) base = app.getFilesDir();
        if (!base.exists()) base.mkdirs();
        return base;
    }

    public static File dir(Context c) {
        File d = new File(baseDir(c), "music");
        if (!d.exists()) d.mkdirs();
        return d;
    }

    /** Existing non-empty full-track file for the Spotify track id, or null. */
    public static File fileFor(Context c, String id) {
        if (id == null || id.isEmpty()) return null;
        File f = new File(dir(c), id + EXT);
        return (f.exists() && f.length() > 8192) ? f : null;
    }

    public static boolean has(Context c, String id) {
        return fileFor(c, id) != null;
    }

    public static long fileSize(Context c, String id) {
        File f = fileFor(c, id);
        return f == null ? 0L : f.length();
    }

    /** Удалить скачанный файл трека с устройства (и недокачанный .part, если есть). */
    public static boolean delete(Context c, String id) {
        if (c == null || id == null || id.isEmpty()) return false;
        File d = dir(c);
        File f = new File(d, id + EXT);
        File part = new File(d, id + EXT + ".part");
        boolean ok = false;
        if (f.exists()) ok = f.delete();
        if (part.exists()) part.delete();
        if (ok) Log.i(TAG, "local deleted: " + id);
        return ok;
    }

    public static int count(Context c) {
        File[] fs = dir(c).listFiles();
        if (fs == null) return 0;
        int n = 0;
        for (File f : fs) {
            if (f.getName().endsWith(EXT) && f.length() > 8192) n++;
        }
        return n;
    }

    /** Проверяет по magic bytes, является ли файл MP3 (ID3 или MPEG frame sync), а не MP4/M4A. */
    private static boolean isMp3File(File f) {
        try (java.io.FileInputStream in = new java.io.FileInputStream(f)) {
            byte[] h = new byte[12];
            int n = in.read(h);
            if (n < 3) return false;
            // MP4/M4A содержит 'ftyp' по смещению 4..7
            if (n >= 8 && h[4] == 'f' && h[5] == 't' && h[6] == 'y' && h[7] == 'p') return false;
            if (h[0] == 'I' && h[1] == 'D' && h[2] == '3') return true;
            return (h[0] & 0xFF) == 0xFF && (h[1] & 0xE0) == 0xE0;
        } catch (Throwable ignored) {
            return false;
        }
    }

    /**
     * Экспорт скачанного трека в публичную папку Music/SpicyPlayer (через MediaStore на Android 10+),
     * чтобы его сразу видели сторонние плееры вроде AIMP, Poweramp, VLC.
     */
    public static boolean exportToPublicMusic(Context c, Track t) {
        if (c == null || t == null || t.id == null) return false;
        File src = fileFor(c, t.id);
        if (src == null) return false;
        boolean mp3 = isMp3File(src);
        String ext = mp3 ? ".mp3" : ".m4a";
        String mime = mp3 ? "audio/mpeg" : "audio/mp4";
        String safeArtist = sanitizeFileName(t.artists == null || t.artists.isEmpty() ? "Unknown" : t.artists);
        String safeTitle = sanitizeFileName(t.title == null || t.title.isEmpty() ? t.id : t.title);
        String displayName = safeArtist + " - " + safeTitle + ext;
        try {
            if (android.os.Build.VERSION.SDK_INT >= 29) {
                android.content.ContentResolver cr = c.getApplicationContext().getContentResolver();
                String relPath = android.os.Environment.DIRECTORY_MUSIC + "/SpicyPlayer/";
                // Не плодим дубликаты "(1).m4a" при повторном экспорте
                try (android.database.Cursor cur = cr.query(
                        android.provider.MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                        new String[]{android.provider.MediaStore.Audio.Media._ID},
                        android.provider.MediaStore.Audio.Media.DISPLAY_NAME + "=? AND "
                                + android.provider.MediaStore.Audio.Media.RELATIVE_PATH + "=?",
                        new String[]{displayName, relPath}, null)) {
                    if (cur != null && cur.moveToFirst()) return true;
                } catch (Throwable ignored) {}
                android.content.ContentValues cv = new android.content.ContentValues();
                cv.put(android.provider.MediaStore.Audio.Media.DISPLAY_NAME, displayName);
                cv.put(android.provider.MediaStore.Audio.Media.MIME_TYPE, mime);
                cv.put(android.provider.MediaStore.Audio.Media.TITLE, t.title == null ? safeTitle : t.title);
                cv.put(android.provider.MediaStore.Audio.Media.ARTIST, t.artists == null ? safeArtist : t.artists);
                if (t.album != null && !t.album.isEmpty()) {
                    cv.put(android.provider.MediaStore.Audio.Media.ALBUM, t.album);
                }
                cv.put(android.provider.MediaStore.Audio.Media.RELATIVE_PATH, android.os.Environment.DIRECTORY_MUSIC + "/SpicyPlayer");
                cv.put(android.provider.MediaStore.Audio.Media.IS_MUSIC, 1);
                android.net.Uri uri = cr.insert(android.provider.MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, cv);
                if (uri == null) return false;
                try (java.io.FileInputStream in = new java.io.FileInputStream(src);
                     java.io.OutputStream out = cr.openOutputStream(uri)) {
                    if (out == null) return false;
                    byte[] buf = new byte[32768];
                    int n;
                    while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                }
                return true;
            } else {
                File pub = new File(android.os.Environment.getExternalStoragePublicDirectory(
                        android.os.Environment.DIRECTORY_MUSIC), "SpicyPlayer");
                if (!pub.exists()) pub.mkdirs();
                File dst = new File(pub, displayName);
                try (java.io.FileInputStream in = new java.io.FileInputStream(src);
                     FileOutputStream out = new FileOutputStream(dst)) {
                    byte[] buf = new byte[32768];
                    int n;
                    while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                }
                android.media.MediaScannerConnection.scanFile(c.getApplicationContext(),
                        new String[]{dst.getAbsolutePath()}, new String[]{mime}, null);
                return true;
            }
        } catch (Throwable e) {
            Log.w(TAG, "exportToPublicMusic: " + e);
            return false;
        }
    }

    public static String sanitizeFileName(String s) {
        String clean = s.replaceAll("[\\\\/:*?\"<>|]", "_").trim();
        if (clean.length() > 60) clean = clean.substring(0, 60).trim();
        return clean.isEmpty() ? "track" : clean;
    }

    /**
     * Writes liked + recent (+ synced Spotify) tracks to library.json next to the music dir so the PC sync
     * tool can fetch full-length audio for them (adb reads /sdcard/Android/data/&lt;pkg&gt;/files/library.json).
     * Key "spotify" holds tracks synced from the original Spotify (see SpotifySync).
     */
    public static void export(Context c) {
        try {
            File base = baseDir(c);
            JSONObject o = new JSONObject();
            o.put("liked", Track.listToJson(Store.getLiked(c)));
            o.put("recent", Track.listToJson(Store.getRecent(c)));
            o.put("spotify", Track.listToJson(SpotifySync.savedTracks(c)));
            o.put("shared", Track.listToJson(Store.getShared(c)));
            o.put("updated", System.currentTimeMillis());
            File tmp = new File(base, "library.json.tmp");
            File dst = new File(base, "library.json");
            try (FileOutputStream fo = new FileOutputStream(tmp)) {
                fo.write(o.toString().getBytes(StandardCharsets.UTF_8));
            }
            if (!tmp.renameTo(dst)) {
                try (FileOutputStream fo = new FileOutputStream(dst)) {
                    fo.write(o.toString().getBytes(StandardCharsets.UTF_8));
                }
                tmp.delete();
            }
            Log.i(TAG, "library exported: liked=" + Store.getLiked(c).size()
                    + " recent=" + Store.getRecent(c).size()
                    + " spotify=" + SpotifySync.savedTracks(c).size()
                    + " local=" + count(c));
        } catch (Throwable t) {
            Log.w(TAG, "library export: " + t);
        }
    }
}
