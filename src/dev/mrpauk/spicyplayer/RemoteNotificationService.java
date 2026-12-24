package dev.mrpauk.spicyplayer;

import android.app.NotificationManager;
import android.content.ComponentName;
import android.content.Context;
import android.os.Build;
import android.provider.Settings;
import android.service.notification.NotificationListenerService;
import android.service.notification.StatusBarNotification;
import android.util.Log;

/**
 * Пустой NotificationListenerService: нужен только для того, чтобы нашему пакету разрешили
 * MediaSessionManager.getActiveSessions() и мы могли читать/управлять сессией официального Spotify.
 * (Тот же приём, что LyricsListenerService в SpicyLyricsEmbed.)
 *
 * Включается вручную: Настройки → Уведомления → Доступ к уведомлениям → Spicy Player,
 * либо adb: cmd notification allow_listener dev.mrpauk.spicyplayer/dev.mrpauk.spicyplayer.RemoteNotificationService
 */
public class RemoteNotificationService extends NotificationListenerService {

    private static final String TAG = "SpicyPlayer";

    public static ComponentName component(Context c) {
        Context app = c.getApplicationContext();
        return new ComponentName(app, RemoteNotificationService.class);
    }

    /** Просит систему переподключить слушатель, если доступ уже выдан. */
    static void requestRebind(Context c) {
        try {
            if (Build.VERSION.SDK_INT >= 24) {
                requestRebind(component(c));
            }
        } catch (Throwable t) {
            Log.w(TAG, "remote: requestRebind failed: " + t);
        }
    }

    /** Проверка «выдан ли доступ» без экземпляра сервиса. */
    public static boolean isGranted(Context c) {
        Context app = c.getApplicationContext();
        if (Build.VERSION.SDK_INT >= 27) {
            try {
                NotificationManager nm = (NotificationManager) app.getSystemService(Context.NOTIFICATION_SERVICE);
                if (nm != null && nm.isNotificationListenerAccessGranted(component(app))) return true;
            } catch (Throwable ignored) {
            }
        }
        try {
            String flat = Settings.Secure.getString(app.getContentResolver(), "enabled_notification_listeners");
            return flat != null && flat.contains(component(app).flattenToString());
        } catch (Throwable t) {
            return false;
        }
    }

    @Override public void onListenerConnected() {
        super.onListenerConnected();
        Log.i(TAG, "remote: listener connected");
        try { RemoteSpotify.get(this).onListenerEvent(); } catch (Throwable ignored) {}
    }

    @Override public void onListenerDisconnected() {
        super.onListenerDisconnected();
        Log.i(TAG, "remote: listener disconnected");
    }

    @Override public void onNotificationPosted(StatusBarNotification sbn) {
        if (sbn == null || !RemoteSpotify.SPOTIFY_PKG.equals(sbn.getPackageName())) return;
        try { RemoteSpotify.get(this).onListenerEvent(); } catch (Throwable ignored) {}
    }

    @Override public void onNotificationRemoved(StatusBarNotification sbn) {
        if (sbn == null || !RemoteSpotify.SPOTIFY_PKG.equals(sbn.getPackageName())) return;
        try { RemoteSpotify.get(this).onListenerEvent(); } catch (Throwable ignored) {}
    }
}
