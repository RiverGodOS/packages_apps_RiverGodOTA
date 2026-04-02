/*
 * RiverGod OS - OTA Check Service
 * Тихо проверяет обновления в фоне и показывает уведомление
 */
package com.rivergod.ota;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.os.IBinder;

import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;

public class OtaCheckService extends Service {

    private static final String OTA_URL = "https://ota.rivergod.os/update.json";
    private static final String CHANNEL_ID = "rivergod_ota";
    private static final int NOTIF_ID = 1001;

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        new Thread(() -> {
            try {
                checkForUpdate();
            } catch (Exception e) {
                android.util.Log.w("RGOta", "Check failed: " + e.getMessage());
            } finally {
                stopSelf();
            }
        }).start();
        return START_NOT_STICKY;
    }

    private void checkForUpdate() throws Exception {
        HttpURLConnection conn = (HttpURLConnection) new URL(OTA_URL).openConnection();
        conn.setConnectTimeout(15_000);
        conn.setReadTimeout(15_000);
        if (conn.getResponseCode() != 200) return;

        StringBuilder sb = new StringBuilder();
        try (BufferedReader r = new BufferedReader(new InputStreamReader(conn.getInputStream()))) {
            String line;
            while ((line = r.readLine()) != null) sb.append(line);
        }
        conn.disconnect();

        JSONObject json = new JSONObject(sb.toString());
        int serverCode = json.getInt("version_code");
        String serverVer = json.getString("version");

        int currentCode = Integer.parseInt(
            android.os.SystemProperties.get("ro.rivergod.build.version_code", "1"));

        if (serverCode > currentCode) {
            showUpdateNotification(serverVer, json.getString("changelog"));
        }
    }

    private void showUpdateNotification(String version, String changelog) {
        NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm == null) return;

        // Создаём канал
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
            NotificationChannel ch = new NotificationChannel(
                CHANNEL_ID, "RiverGod OS Updates", NotificationManager.IMPORTANCE_HIGH);
            ch.setDescription("Уведомления о системных обновлениях");
            nm.createNotificationChannel(ch);
        }

        // Intent для открытия OTA экрана
        Intent openIntent = new Intent(this, OtaActivity.class);
        openIntent.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        PendingIntent pi = PendingIntent.getActivity(this, 0, openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

        Notification notif = new Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setContentTitle("⚡ Доступно обновление RiverGod OS")
            .setContentText("Версия " + version + " готова к установке")
            .setStyle(new Notification.BigTextStyle()
                .bigText("Версия " + version + "\n\n" + changelog))
            .setContentIntent(pi)
            .setAutoCancel(true)
            .setPriority(Notification.PRIORITY_HIGH)
            .build();

        nm.notify(NOTIF_ID, notif);
    }

    @Override
    public IBinder onBind(Intent intent) { return null; }
}
