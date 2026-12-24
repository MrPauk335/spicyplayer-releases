package dev.mrpauk.spicyplayer;

import android.util.Log;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;

/**
 * Минимальный MQTT 3.1.1 клиент поверх TLS (QoS 0, clean session, keepalive 60 с):
 * CONNECT / SUBSCRIBE / UNSUBSCRIBE / PUBLISH / PINGREQ. Нужен для системы друзей (Social.java):
 * публичный брокер пересылает маленькие JSON-сообщения между телефонами без своего сервера.
 * Автопереподключение с backoff, подписки восстанавливаются после реконнекта.
 */
final class Mqtt {

    private static final String TAG = "SpicyPlayer";

    interface Listener {
        void onMqttMessage(String topic, String payload, boolean retained);
        void onMqttState(boolean connected);
    }

    private final String host;
    private final int port;
    private final String clientId;
    private final Listener listener;

    private volatile boolean running = false;
    private volatile boolean connected = false;
    private SSLSocket socket;
    private InputStream in;
    private OutputStream out;
    private final Object writeLock = new Object();
    private final Set<String> topics = new HashSet<>();
    private final AtomicInteger packetId = new AtomicInteger(1);
    private final ExecutorService sender = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "SpicyMqttTx");
        t.setDaemon(true);
        return t;
    });
    private Thread reader;
    private Thread pinger;

    Mqtt(String host, int port, String clientId, Listener listener) {
        this.host = host;
        this.port = port;
        this.clientId = clientId;
        this.listener = listener;
    }

    boolean isConnected() { return connected; }

    void start() {
        if (running) return;
        running = true;
        reader = new Thread(this::runLoop, "SpicyMqtt");
        reader.setDaemon(true);
        reader.start();
    }

    void stop() {
        running = false;
        closeQuietly();
        Thread r = reader;
        if (r != null) {
            try { r.join(800); } catch (InterruptedException ignored) {}
        }
    }

    void subscribe(String topic) {
        if (topic == null || topic.isEmpty()) return;
        synchronized (topics) {
            if (!topics.add(topic)) return;
        }
        if (connected) {
            try { sendSubscribe(topic); } catch (Throwable e) { Log.w(TAG, "mqtt sub: " + e); }
        }
    }

    /** Отправка из любого потока (в т.ч. главного): пакет уходит в отдельный поток-писатель. */
    private void sendAsync(byte[] pkt) {
        sender.execute(() -> {
            try {
                synchronized (writeLock) {
                    if (out != null && connected) {
                        out.write(pkt);
                        out.flush();
                    }
                }
            } catch (Throwable e) {
                Log.w(TAG, "mqtt tx: " + e);
            }
        });
    }

    void unsubscribe(String topic) {
        if (topic == null) return;
        boolean had;
        synchronized (topics) { had = topics.remove(topic); }
        if (had && connected) {
            try {
                ByteArrayOutputStream v = new ByteArrayOutputStream();
                writePacketId(v, packetId.getAndIncrement() & 0xffff);
                writeUtf(v, topic);
                sendAsync(encodePacket(0xA2, v.toByteArray()));
            } catch (Throwable e) {
                Log.w(TAG, "mqtt unsub: " + e);
            }
        }
    }

    void publish(String topic, String payload, boolean retain) {
        if (!connected) return;
        try {
            byte[] t = topic.getBytes(StandardCharsets.UTF_8);
            byte[] p = payload == null ? new byte[0] : payload.getBytes(StandardCharsets.UTF_8);
            ByteArrayOutputStream v = new ByteArrayOutputStream(t.length + p.length + 2);
            v.write((t.length >> 8) & 0xff);
            v.write(t.length & 0xff);
            v.write(t);
            v.write(p);
            sendAsync(encodePacket(0x30 | (retain ? 0x01 : 0x00), v.toByteArray()));
        } catch (Throwable e) {
            Log.w(TAG, "mqtt pub: " + e);
        }
    }

    // ---------------------------------------------------------------- internals

    private void runLoop() {
        long backoff = 1000;
        while (running) {
            boolean wasConnected = false;
            try {
                connectSocket();
                wasConnected = true;
                backoff = 1000;
                readLoop();
            } catch (Throwable e) {
                if (running) Log.w(TAG, "mqtt: " + e);
            }
            connected = false;
            closeQuietly();
            if (wasConnected) {
                try { listener.onMqttState(false); } catch (Throwable ignored) {}
            }
            if (!running) break;
            try { Thread.sleep(backoff); } catch (InterruptedException ie) { break; }
            backoff = Math.min(10000, backoff * 2);
        }
    }

    private void connectSocket() throws IOException {
        java.net.InetAddress[] resolved = java.net.InetAddress.getAllByName(host);
        java.util.List<java.net.InetAddress> ordered = new java.util.ArrayList<>();
        // Сначала IPv4: на broker.hivemq.com:8883 IPv6 часто отдаёт ECONNREFUSED на мобильных сетях
        for (java.net.InetAddress addr : resolved) {
            if (addr instanceof java.net.Inet4Address) ordered.add(addr);
        }
        for (java.net.InetAddress addr : resolved) {
            if (!(addr instanceof java.net.Inet4Address)) ordered.add(addr);
        }
        if (ordered.isEmpty()) throw new IOException("dns empty: " + host);

        IOException lastErr = null;
        java.net.Socket raw = null;
        for (java.net.InetAddress addr : ordered) {
            java.net.Socket candidate = new java.net.Socket();
            try {
                candidate.connect(new java.net.InetSocketAddress(addr, port), 5000);
                try { candidate.setTcpNoDelay(true); } catch (Throwable ignored) {}
                raw = candidate;
                break;
            } catch (IOException e) {
                lastErr = e;
                try { candidate.close(); } catch (Throwable ignored) {}
            }
        }
        if (raw == null) throw lastErr != null ? lastErr : new IOException("connect failed: " + host);

        SSLSocketFactory sf = (SSLSocketFactory) SSLSocketFactory.getDefault();
        SSLSocket s = (SSLSocket) sf.createSocket(raw, host, port, true);
        s.setSoTimeout(15000);
        s.setKeepAlive(true);
        s.startHandshake();
        InputStream is = s.getInputStream();
        OutputStream os = s.getOutputStream();

        ByteArrayOutputStream v = new ByteArrayOutputStream();
        writeUtf(v, "MQTT");
        v.write(4);          // protocol level 3.1.1
        v.write(0x02);       // clean session
        v.write(0x00); v.write(60); // keepalive 60 s
        writeUtf(v, clientId);
        byte[] pkt = encodePacket(0x10, v.toByteArray());
        synchronized (writeLock) {
            os.write(pkt);
            os.flush();
        }
        // CONNACK: 0x20, len 2, flags, rc
        int b0 = is.read();
        int len = is.read();
        byte[] ack = new byte[Math.max(0, len)];
        int off = 0;
        while (off < ack.length) {
            int r = is.read(ack, off, ack.length - off);
            if (r < 0) throw new IOException("connack eof");
            off += r;
        }
        if (b0 != 0x20 || ack.length < 2 || ack[1] != 0) {
            throw new IOException("connack rc=" + (ack.length >= 2 ? ack[1] : -1));
        }
        this.socket = s;
        this.in = is;
        this.out = os;
        this.connected = true;
        try { s.setSoTimeout(90000); } catch (Throwable ignored) {}
        Log.i(TAG, "mqtt: connected to " + host + ":" + port + " as " + clientId);

        // restore subscriptions
        String[] subs;
        synchronized (topics) { subs = topics.toArray(new String[0]); }
        for (String t : subs) sendSubscribe(t);

        // keepalive pinger
        final SSLSocket ps = s;
        pinger = new Thread(() -> {
            while (running && connected && socket == ps) {
                try { Thread.sleep(20000); } catch (InterruptedException ie) { break; }
                if (!connected || socket != ps) break;
                try {
                    synchronized (writeLock) {
                        if (out != null) { out.write(new byte[]{(byte) 0xC0, 0x00}); out.flush(); }
                    }
                } catch (Throwable e) {
                    try { ps.close(); } catch (Throwable ignored) {}
                    break;
                }
            }
        }, "SpicyMqttPing");
        pinger.setDaemon(true);
        pinger.start();

        try { listener.onMqttState(true); } catch (Throwable ignored) {}
    }

    private void readLoop() throws IOException {
        InputStream is = this.in;
        while (running && connected && is != null) {
            int b0 = is.read();
            if (b0 < 0) throw new IOException("eof");
            int len = 0, mul = 1, b;
            do {
                b = is.read();
                if (b < 0) throw new IOException("eof len");
                len += (b & 0x7f) * mul;
                mul *= 128;
                if (mul > 128 * 128 * 128 * 128) throw new IOException("len overflow");
            } while ((b & 0x80) != 0);
            byte[] body = new byte[len];
            int off = 0;
            while (off < len) {
                int r = is.read(body, off, len - off);
                if (r < 0) throw new IOException("eof body");
                off += r;
            }
            int type = (b0 >> 4) & 0x0f;
            if (type == 3) { // PUBLISH
                boolean retain = (b0 & 0x01) != 0;
                int qos = (b0 >> 1) & 0x03;
                if (body.length < 2) continue;
                int tl = ((body[0] & 0xff) << 8) | (body[1] & 0xff);
                int p = 2 + tl;
                if (p > body.length) continue;
                String topic = new String(body, 2, tl, StandardCharsets.UTF_8);
                if (qos > 0) p += 2;
                if (p > body.length) continue;
                String payload = new String(body, p, body.length - p, StandardCharsets.UTF_8);
                try { listener.onMqttMessage(topic, payload, retain); } catch (Throwable e) { Log.w(TAG, "mqtt msg: " + e); }
            }
            // SUBACK/UNSUBACK/PINGRESP — ничего не делаем
        }
    }

    private void sendSubscribe(String topic) throws IOException {
        ByteArrayOutputStream v = new ByteArrayOutputStream();
        writePacketId(v, packetId.getAndIncrement() & 0xffff);
        writeUtf(v, topic);
        v.write(0); // requested QoS 0
        sendAsync(encodePacket(0x82, v.toByteArray()));
    }

    private void closeQuietly() {
        Thread p = pinger;
        pinger = null;
        if (p != null) p.interrupt();
        SSLSocket s = socket;
        socket = null;
        in = null;
        out = null;
        if (s != null) {
            try { s.close(); } catch (Throwable ignored) {}
        }
    }

    private static byte[] encodePacket(int header, byte[] body) {
        ByteArrayOutputStream out = new ByteArrayOutputStream(body.length + 5);
        out.write(header);
        int x = body.length;
        do {
            int d = x % 128;
            x /= 128;
            if (x > 0) d |= 0x80;
            out.write(d);
        } while (x > 0);
        out.write(body, 0, body.length);
        return out.toByteArray();
    }

    private static void writeUtf(ByteArrayOutputStream v, String s) {
        byte[] b = s.getBytes(StandardCharsets.UTF_8);
        v.write((b.length >> 8) & 0xff);
        v.write(b.length & 0xff);
        v.write(b, 0, b.length);
    }

    private static void writePacketId(ByteArrayOutputStream v, int id) {
        v.write((id >> 8) & 0xff);
        v.write(id & 0xff);
    }
}
