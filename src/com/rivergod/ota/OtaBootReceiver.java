/*
 * RiverGod OS - OTA Boot Receiver
 * Проверяет обновления через 30 секунд после загрузки
 */
package com.rivergod.ota;

import android.app.AlarmManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.SystemClock;

public class OtaBootReceiver extends BroadcastReceiver {

    @Override
    public void onReceive(Context context, Intent intent) {
        if (!Intent.ACTION_BOOT_COMPLETED.equals(intent.getAction())) return;

        // Проверяем обновления через 60 секунд после загрузки
        AlarmManager am = (AlarmManager) context.getSystemService(Context.ALARM_SERVICE);
        if (am == null) return;

        Intent checkIntent = new Intent(context, OtaCheckService.class);
        PendingIntent pi = PendingIntent.getService(context, 0, checkIntent,
            PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

        // Запуск через 60 секунд после boot
        am.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP,
            SystemClock.elapsedRealtime() + 60_000L, pi);

        // Повторная проверка каждые 12 часов
        am.setRepeating(AlarmManager.ELAPSED_REALTIME_WAKEUP,
            SystemClock.elapsedRealtime() + 60_000L,
            AlarmManager.INTERVAL_HALF_DAY, pi);
    }
}
