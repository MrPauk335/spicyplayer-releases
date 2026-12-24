package dev.mrpauk.spicyplayer;

import android.util.Log;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Локальный HTTP Range-прокси (127.0.0.1) для прямого стриминга полных треков с YouTube
 * в Android MediaPlayer — без скачивания на диск и без 30-секундных пробников Spotify.
 *
 * Зачем нужен прокси: YouTube режет цельный поток без Range до ~30 КБ/с, а Range-куски по 512 КБ
 * отдаёт на полной скорости (~5 МБ/с). MediaPlayer ходит на 127.0.0.1, а прокси на лету
 * подкачивает нужные диапазоны кусками по 512 КБ и сразу отдаёт в сокет.
 */
public final class StreamProxy {

    private static final String TAG = "SpicyPlayer";
    private static final int CHUNK = 512 * 1024;
    private static final long CACHE_TTL_MS = 25 * 60 * 1000L;

    private static final class Entry {
        final String trackKey;
        final YouTubeAudio.Stream stream;
        final long createdAt;
        Entry(String tk, YouTubeAudio.Stream s) { this.trackKey = tk; this.stream = s; this.createdAt = System.currentTimeMillis(); }
    }

    private static volatile StreamProxy inst;

    public static synchronized StreamProxy get() throws IOException {
        if (inst == null) inst = new StreamProxy();
        return inst;
    }

    private final ServerSocket server;
    private final int port;
    private final Map<String, Entry> entries = new ConcurrentHashMap<>();
    private final Map<String, Entry> byTrack = new ConcurrentHashMap<>();
    private final AtomicInteger seq = new AtomicInteger(1);
    private final ExecutorService workers = Executors.newFixedThreadPool(6, r -> {
        Thread t = new Thread(r, "SpicyStreamProxy");
        t.setDaemon(true);
        return t;
    });

    private StreamProxy() throws IOException {
        server = new ServerSocket(0, 12, InetAddress.getByName("127.0.0.1"));
        port = server.getLocalPort();
        Thread accept = new Thread(this::acceptLoop, "SpicyStreamAccept");
        accept.setDaemon(true);
        accept.start();
        Log.i(TAG, "stream proxy listening on 127.0.0.1:" + port);
    }

    /**
     * Найти и зарегистрировать полный аудио-поток для трека, вернуть локальный URL для MediaPlayer.
     * Вызывать с фонового потока.
     */
    public String resolveTrackUrl(Track t) throws IOException {
        if (t == null) throw new IOException("empty track");
        String tk = (t.id != null && !t.id.isEmpty()) ? t.id : (t.artists + "|" + t.title);
        Entry cached = byTrack.get(tk);
        if (cached != null && System.currentTimeMillis() - cached.createdAt < CACHE_TTL_MS && cached.stream.size > 0) {
            return register(tk, cached.stream);
        }
        List<YouTubeAudio.Cand> cands = YouTubeAudio.findCandidates(t.title, t.artists, t.durationMs);
        IOException lastErr = null;
        for (YouTubeAudio.Cand c : cands) {
            try {
                YouTubeAudio.Stream st = YouTubeAudio.resolve(c.id);
                if (st != null && st.url != null && !st.url.isEmpty() && st.size > 0) {
                    pruneExpired();
                    byTrack.put(tk, new Entry(tk, st));
                    return register(tk, st);
                }
            } catch (IOException e) {
                lastErr = e;
            }
        }
        throw lastErr != null ? lastErr : new IOException("аудио-поток не найден");
    }

    /** Инвалидировать кэшированную ссылку для трека (например, после ошибки воспроизведения/403). */
    public void invalidate(Track t) {
        if (t == null) return;
        String tk = (t.id != null && !t.id.isEmpty()) ? t.id : (t.artists + "|" + t.title);
        byTrack.remove(tk);
        for (Map.Entry<String, Entry> e : entries.entrySet()) {
            if (tk.equals(e.getValue().trackKey)) entries.remove(e.getKey());
        }
    }

    private void pruneExpired() {
        long now = System.currentTimeMillis();
        if (entries.size() > 16) {
            for (Map.Entry<String, Entry> e : entries.entrySet()) {
                if (now - e.getValue().createdAt > CACHE_TTL_MS) entries.remove(e.getKey());
            }
        }
        if (byTrack.size() > 32) {
            for (Map.Entry<String, Entry> e : byTrack.entrySet()) {
                if (now - e.getValue().createdAt > CACHE_TTL_MS) byTrack.remove(e.getKey());
            }
        }
    }

    private String register(String tk, YouTubeAudio.Stream s) {
        String key = "t" + seq.getAndIncrement();
        entries.put(key, new Entry(tk, s));
        pruneExpired();
        return "http://127.0.0.1:" + port + "/" + key + ".m4a";
    }

    private void acceptLoop() {
        while (!server.isClosed()) {
            try {
                final Socket s = server.accept();
                workers.execute(() -> handle(s));
            } catch (Throwable ignored) {}
        }
    }

    private void handle(Socket sock) {
        try (Socket s = sock) {
            s.setSoTimeout(30000);
            BufferedReader br = new BufferedReader(new InputStreamReader(s.getInputStream(), StandardCharsets.US_ASCII));
            String reqLine = br.readLine();
            if (reqLine == null || reqLine.isEmpty()) return;
            String[] parts = reqLine.split(" ");
            if (parts.length < 2) return;
            String path = parts[1];
            String key = path.startsWith("/") ? path.substring(1) : path;
            int dot = key.indexOf('.');
            if (dot > 0) key = key.substring(0, dot);

            String rangeHdr = null;
            String line;
            while ((line = br.readLine()) != null && !line.isEmpty()) {
                if (line.regionMatches(true, 0, "Range:", 0, 6)) {
                    rangeHdr = line.substring(6).trim();
                }
            }

            Entry entry = entries.get(key);
            OutputStream out = s.getOutputStream();
            if (entry == null || entry.stream == null) {
                out.write("HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".getBytes(StandardCharsets.US_ASCII));
                out.flush();
                return;
            }

            YouTubeAudio.Stream st = entry.stream;
            long total = st.size;
            long start = 0;
            long end = total - 1;
            boolean isPartial = false;

            if (rangeHdr != null && rangeHdr.startsWith("bytes=")) {
                String spec = rangeHdr.substring(6).trim();
                int comma = spec.indexOf(',');
                if (comma > 0) spec = spec.substring(0, comma);
                int dash = spec.indexOf('-');
                if (dash >= 0) {
                    String s1 = spec.substring(0, dash).trim();
                    String s2 = spec.substring(dash + 1).trim();
                    try {
                        if (!s1.isEmpty()) start = Long.parseLong(s1);
                        if (!s2.isEmpty()) end = Long.parseLong(s2);
                    } catch (NumberFormatException ignored) {}
                    if (end >= total) end = total - 1;
                    if (start < 0 || start > end) {
                        out.write(("HTTP/1.1 416 Range Not Satisfiable\r\nContent-Range: bytes */" + total + "\r\nConnection: close\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
                        out.flush();
                        return;
                    }
                    isPartial = true;
                }
            }

            long len = (end - start) + 1;
            String mime = (st.mime != null && !st.mime.isEmpty()) ? st.mime : "audio/mp4";
            StringBuilder hdr = new StringBuilder();
            hdr.append(isPartial ? "HTTP/1.1 206 Partial Content\r\n" : "HTTP/1.1 200 OK\r\n");
            hdr.append("Content-Type: ").append(mime).append("\r\n");
            hdr.append("Accept-Ranges: bytes\r\n");
            hdr.append("Content-Length: ").append(len).append("\r\n");
            if (isPartial) {
                hdr.append("Content-Range: bytes ").append(start).append("-").append(end).append("/").append(total).append("\r\n");
            }
            hdr.append("Connection: close\r\n\r\n");
            out.write(hdr.toString().getBytes(StandardCharsets.US_ASCII));
            out.flush();

            if ("HEAD".equalsIgnoreCase(parts[0])) return;

            long pos = start;
            byte[] buf = new byte[32768];
            while (pos <= end) {
                long chunkEnd = Math.min(end, pos + CHUNK - 1);
                HttpURLConnection c = (HttpURLConnection) new URL(st.url).openConnection();
                try {
                    c.setConnectTimeout(15000);
                    c.setReadTimeout(25000);
                    c.setRequestProperty("User-Agent", st.ua != null ? st.ua : "Mozilla/5.0");
                    c.setRequestProperty("Range", "bytes=" + pos + "-" + chunkEnd);
                    int code = c.getResponseCode();
                    if (code != 206 && code != 200) {
                        Log.w(TAG, "stream proxy upstream HTTP " + code + " at " + pos);
                        if (code == 403 || code == 410) {
                            byTrack.remove(entry.trackKey);
                            entries.remove(key);
                            YouTubeAudio.refreshVisitor();
                        }
                        break;
                    }
                    try (InputStream in = c.getInputStream()) {
                        int n;
                        while ((n = in.read(buf)) > 0) {
                            long rem = (chunkEnd - pos) + 1;
                            int toWrite = (int) Math.min(n, rem);
                            out.write(buf, 0, toWrite);
                            pos += toWrite;
                            if (pos > chunkEnd) break;
                        }
                    }
                    out.flush();
                } finally {
                    c.disconnect();
                }
            }
        } catch (Throwable ignored) {
            // клиент (MediaPlayer) закрыл сокет при перемотке или паузе — это нормально
        }
    }
}
