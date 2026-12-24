package dev.mrpauk.spicyplayer;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

/**
 * Отладочная «пробка» для проверки прототипа T2/T3 через adb (UI не рисует, в T4 не нужна).
 *
 * Примеры:
 *   adb shell am start -n dev.mrpauk.spicyplayer/.RemoteProbeActivity --es cmd status
 *   adb shell am start -n dev.mrpauk.spicyplayer/.RemoteProbeActivity --es cmd listen --ei ms 6000
 *   adb shell am start -n dev.mrpauk.spicyplayer/.RemoteProbeActivity --es cmd pause
 *   adb shell am start -n dev.mrpauk.spicyplayer/.RemoteProbeActivity --es cmd seek --ei ms 30000
 *   adb shell am start -n dev.mrpauk.spicyplayer/.RemoteProbeActivity --es cmd search --es q "Noize MC Iz okna"
 *   adb shell am start -n dev.mrpauk.spicyplayer/.RemoteProbeActivity --es cmd track --es id <trackId>
 *   adb shell am start -n dev.mrpauk.spicyplayer/.RemoteProbeActivity --es cmd pfs --es q "..."
 * Все результаты — в logcat с тегом SpicyPlayer (префикс "probe:").
 */
public class RemoteProbeActivity extends Activity {

    private static final String TAG = "SpicyPlayer";
    private final Handler main = new Handler(Looper.getMainLooper());
    private RemoteSpotify.Listener listener;

    @Override protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        final Intent intent = getIntent();
        final String cmd = intent == null ? null : intent.getStringExtra("cmd");
        final RemoteSpotify rs = RemoteSpotify.get(this);
        Log.i(TAG, "probe: cmd=" + cmd + " installed=" + RemoteSpotify.isInstalled(this)
                + " access=" + RemoteSpotify.hasAccess(this));
        if (cmd == null) {
            logState(rs);
            finishIn(300);
            return;
        }
        switch (cmd) {
            case "listen": {
                int ms = intent.getIntExtra("ms", 5000);
                listener = s -> Log.i(TAG, "probe: callback available=" + s.available + " playing=" + s.playing
                        + " ad=" + s.ad + " pos=" + s.positionMs + "/" + s.durationMs
                        + " title='" + s.title + "' artist='" + s.artist + "' id=" + s.trackId
                        + " art=" + s.artUri);
                rs.addListener(listener);
                rs.start();
                Log.i(TAG, "probe: listening " + ms + " ms");
                finishIn(ms);
                break;
            }
            case "play": rs.play(); finishIn(200); break;
            case "pause": rs.pause(); finishIn(200); break;
            case "toggle": rs.toggle(); finishIn(200); break;
            case "next": rs.next(); finishIn(200); break;
            case "prev": rs.prev(); finishIn(200); break;
            case "seek": rs.seekTo(intent.getLongExtra("ms", 0)); finishIn(200); break;
            case "search": {
                String q = intent.getStringExtra("q");
                String title = intent.getStringExtra("title");
                String artist = intent.getStringExtra("artist");
                boolean ok = q != null ? RemoteLauncher.openSearchQuery(this, q)
                        : RemoteLauncher.openSearch(this, title, artist);
                Log.i(TAG, "probe: search ok=" + ok);
                finishIn(200);
                break;
            }
            case "track":
                Log.i(TAG, "probe: track ok=" + RemoteLauncher.openTrack(this, intent.getStringExtra("id")));
                finishIn(200);
                break;
            case "trackweb":
                Log.i(TAG, "probe: trackweb ok=" + RemoteLauncher.openTrackWeb(this, intent.getStringExtra("id")));
                finishIn(200);
                break;
            case "pfs":
                Log.i(TAG, "probe: pfs ok=" + RemoteLauncher.playFromSearch(this, intent.getStringExtra("q")));
                finishIn(200);
                break;
            case "pfm":
                Log.i(TAG, "probe: pfm ok=" + RemoteLauncher.playFromMediaId(this, intent.getStringExtra("id")));
                finishIn(200);
                break;
            case "pfu":
                Log.i(TAG, "probe: pfu ok=" + RemoteLauncher.playFromUri(this, intent.getStringExtra("id")));
                finishIn(200);
                break;
            case "mpfs":
                Log.i(TAG, "probe: mpfs ok=" + RemoteLauncher.mediaPlayFromSearchIntent(this, intent.getStringExtra("q")));
                finishIn(200);
                break;
            case "start":
                rs.start();
                finishIn(1500);
                break;
            case "stop":
                rs.stop();
                finishIn(200);
                break;
            case "art": {
                rs.start();
                main.postDelayed(() -> { logArt(rs); finish(); }, 1500);
                break;
            }
            case "status":
            default:
                logState(rs);
                finishIn(300);
                break;
        }
    }

    private void logState(RemoteSpotify rs) {
        RemoteSpotify.State s = rs.state();
        Log.i(TAG, "probe: state available=" + s.available + " playing=" + s.playing + " ad=" + s.ad
                + " pos=" + s.positionMs + "/" + s.durationMs + " title='" + s.title + "' artist='" + s.artist
                + "' album='" + s.album + "' id=" + s.trackId + " art=" + s.artUri);
    }

    /** Проверка: читает ли наш ContentResolver обложку по State.artUri (content://...mediaapi). */
    private void logArt(RemoteSpotify rs) {
        RemoteSpotify.State s = rs.state();
        String u = s.artUri;
        int total = -1;
        String magic = "";
        String err = "";
        try {
            if (u != null) {
                try (java.io.InputStream in = getContentResolver().openInputStream(android.net.Uri.parse(u))) {
                    if (in != null) {
                        byte[] buf = new byte[8192];
                        int r;
                        total = 0;
                        while ((r = in.read(buf)) > 0) {
                            if (total == 0 && r >= 4) {
                                magic = String.format("%02X %02X %02X %02X", buf[0], buf[1], buf[2], buf[3]);
                            }
                            total += r;
                            if (total > 8_000_000) break;
                        }
                    }
                }
            }
        } catch (Throwable t) {
            err = String.valueOf(t);
        }
        Log.i(TAG, "probe: art uri=" + u + " bytes=" + total + " magic=" + magic + " err=" + err);
    }

    private void finishIn(long ms) {
        main.postDelayed(this::finish, ms);
    }

    @Override protected void onDestroy() {
        if (listener != null) {
            try { RemoteSpotify.get(this).removeListener(listener); } catch (Throwable ignored) {}
        }
        main.removeCallbacksAndMessages(null);
        super.onDestroy();
    }
}
