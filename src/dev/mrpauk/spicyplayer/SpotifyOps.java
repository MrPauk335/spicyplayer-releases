package dev.mrpauk.spicyplayer;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Persisted pathfinder operations captured from the hidden WebView (open.spotify.com):
 * operationName -> { sha256Hash, body } so we can replay the web player's own queries
 * (home / recommendations, library playlists, playlist page, ...) natively with the session token.
 */
public final class SpotifyOps {

    private static final String PREF = "sp_ops";

    private SpotifyOps() {}

    private static SharedPreferences sp(Context c) {
        return c.getApplicationContext().getSharedPreferences(PREF, Context.MODE_PRIVATE);
    }

    /** Saves an operation; returns true when something changed (new op / new hash / new body). */
    public static boolean save(Context c, String op, String hash, String body) {
        if (op == null || op.isEmpty() || hash == null || hash.isEmpty() || body == null || body.isEmpty()) return false;
        try {
            SharedPreferences p = sp(c);
            String oldHash = p.getString(op + "#hash", "");
            String oldBody = p.getString(op + "#body", "");
            if (hash.equals(oldHash) && body.equals(oldBody)) return false;
            p.edit().putString(op + "#hash", hash).putString(op + "#body", body).putLong(op + "#at", System.currentTimeMillis()).apply();
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    public static String hash(Context c, String op) {
        try { return sp(c).getString(op + "#hash", ""); } catch (Throwable t) { return ""; }
    }

    public static String body(Context c, String op) {
        try { return sp(c).getString(op + "#body", ""); } catch (Throwable t) { return ""; }
    }

    public static boolean has(Context c, String op) {
        return !hash(c, op).isEmpty();
    }

    public static List<String> names(Context c) {
        List<String> out = new ArrayList<>();
        try {
            for (Map.Entry<String, ?> e : sp(c).getAll().entrySet()) {
                String k = e.getKey();
                if (k.endsWith("#hash")) out.add(k.substring(0, k.length() - 5));
            }
        } catch (Throwable ignored) {}
        return out;
    }

    /** operationName -> {hash, body, at} for logging/debug. */
    public static String describe(Context c) {
        try {
            JSONObject o = new JSONObject();
            for (String n : names(c)) {
                JSONObject e = new JSONObject();
                e.put("hash", hash(c, n));
                e.put("body", body(c, n).length());
                o.put(n, e);
            }
            return o.toString();
        } catch (Throwable t) {
            return "{}";
        }
    }
}
