package dev.mrpauk.spicyplayer;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInstaller;
import android.os.Build;
import android.util.Log;

/**
 * Приёмник результата PackageInstaller.Session для OTA-обновлений SpicyPlayer.
 * Обрабатывает STATUS_PENDING_USER_ACTION (показ системного диалога установки),
 * STATUS_SUCCESS и понятные сообщения об ошибках на Android 12–16.
 */
public final class InstallReceiver extends BroadcastReceiver {

    private static final String TAG = "SpicyPlayer";
    public static final String ACTION = "dev.mrpauk.spicyplayer.ACTION_INSTALL_RESULT";

    @Override public void onReceive(Context context, Intent intent) {
        if (intent == null || !ACTION.equals(intent.getAction())) return;
        int status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE);
        String msg = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE);
        Log.i(TAG, "install result status=" + status + " msg=" + msg);

        if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            Intent confirm = getExtraIntent(intent);
            if (confirm != null) {
                confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                try {
                    MainActivity act = Updater.currentActivity();
                    if (act != null && !act.isFinishing() && !act.isDestroyed()) {
                        act.startActivity(confirm);
                    } else {
                        context.startActivity(confirm);
                    }
                } catch (Throwable e) {
                    Log.w(TAG, "install confirm launch: " + e);
                    Updater.onInstallFailed(context, "Не удалось открыть диалог установки: " + e.getMessage());
                }
            }
            return;
        }
        if (status == PackageInstaller.STATUS_SUCCESS) {
            Updater.onInstallSuccess(context);
            return;
        }
        Updater.onInstallFailed(context, formatError(status, msg));
    }

    @SuppressWarnings("deprecation")
    private static Intent getExtraIntent(Intent intent) {
        if (Build.VERSION.SDK_INT >= 33) {
            return intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent.class);
        }
        return intent.getParcelableExtra(Intent.EXTRA_INTENT);
    }

    private static String formatError(int status, String msg) {
        switch (status) {
            case PackageInstaller.STATUS_FAILURE_ABORTED:
                return "Установка отменена";
            case PackageInstaller.STATUS_FAILURE_BLOCKED:
                return "Установка заблокирована системой (проверь Защиту / Auto Blocker на Samsung)";
            case PackageInstaller.STATUS_FAILURE_CONFLICT:
                return "Конфликт подписи APK — переустанови приложение один раз со страницы релиза";
            case PackageInstaller.STATUS_FAILURE_INCOMPATIBLE:
                return "Несовместимая версия обновления";
            case PackageInstaller.STATUS_FAILURE_INVALID:
                return "Файл обновления повреждён";
            case PackageInstaller.STATUS_FAILURE_STORAGE:
                return "Недостаточно свободного места для обновления";
            default:
                return (msg == null || msg.trim().isEmpty())
                        ? ("Ошибка установки (код " + status + ")")
                        : ("Ошибка установки: " + msg.trim());
        }
    }
}
