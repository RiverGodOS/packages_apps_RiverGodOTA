/*
 * RiverGod OS - OTA Update System
 * Клиент для обновлений по воздуху:
 * - Проверяет update.json на сервере RiverGod
 * - Показывает changelog
 * - Скачивает ZIP с прогрессом
 * - Верифицирует SHA256
 * - Устанавливает через Recovery
 */
package com.rivergod.ota;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.DownloadManager;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.RecoverySystem;
import android.view.View;
import android.widget.Button;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.security.MessageDigest;

public class OtaActivity extends Activity {

    // URL сервера обновлений RiverGod OS
    private static final String OTA_SERVER = "https://ota.rivergod.os";
    private static final String UPDATE_CHECK_URL = OTA_SERVER + "/update.json";

    private TextView mCurrentVersion;
    private TextView mUpdateStatus;
    private TextView mChangelog;
    private ProgressBar mProgress;
    private Button mCheckBtn;
    private Button mDownloadBtn;
    private Button mInstallBtn;

    private OtaInfo mPendingUpdate;
    private File mDownloadedZip;
    private DownloadManager mDm;
    private long mDownloadId = -1;

    private BroadcastReceiver mDownloadReceiver;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_ota);

        mDm = (DownloadManager) getSystemService(Context.DOWNLOAD_SERVICE);

        mCurrentVersion = findViewById(R.id.current_version);
        mUpdateStatus   = findViewById(R.id.update_status);
        mChangelog      = findViewById(R.id.changelog);
        mProgress       = findViewById(R.id.progress);
        mCheckBtn       = findViewById(R.id.btn_check);
        mDownloadBtn    = findViewById(R.id.btn_download);
        mInstallBtn     = findViewById(R.id.btn_install);

        String curVer = android.os.SystemProperties.get("ro.rivergod.version", "1.0-Frost");
        mCurrentVersion.setText("Текущая версия: " + curVer);

        mDownloadBtn.setVisibility(View.GONE);
        mInstallBtn.setVisibility(View.GONE);

        mCheckBtn.setOnClickListener(v -> checkForUpdates());
        mDownloadBtn.setOnClickListener(v -> downloadUpdate());
        mInstallBtn.setOnClickListener(v -> installUpdate());
    }

    // ── Проверка обновлений ───────────────────────────────────────────────────

    private void checkForUpdates() {
        mCheckBtn.setEnabled(false);
        mUpdateStatus.setText("Проверяю обновления...");
        mProgress.setVisibility(View.VISIBLE);
        mProgress.setIndeterminate(true);

        new Thread(() -> {
            try {
                HttpURLConnection conn = (HttpURLConnection) new URL(UPDATE_CHECK_URL).openConnection();
                conn.setConnectTimeout(10_000);
                conn.setReadTimeout(10_000);

                if (conn.getResponseCode() != 200) {
                    throw new Exception("HTTP " + conn.getResponseCode());
                }

                StringBuilder sb = new StringBuilder();
                try (BufferedReader r = new BufferedReader(
                        new InputStreamReader(conn.getInputStream()))) {
                    String line;
                    while ((line = r.readLine()) != null) sb.append(line);
                }
                conn.disconnect();

                JSONObject json = new JSONObject(sb.toString());
                OtaInfo info = new OtaInfo();
                info.version    = json.getString("version");
                info.versionCode = json.getInt("version_code");
                info.url        = json.getString("url");
                info.sha256     = json.getString("sha256");
                info.size       = json.getLong("size");
                info.changelog  = json.getString("changelog");
                info.date       = json.getString("date");

                String curVer = android.os.SystemProperties.get("ro.rivergod.version", "0");
                int curCode = getCurrentVersionCode();

                if (info.versionCode > curCode) {
                    runOnUiThread(() -> showUpdateAvailable(info));
                } else {
                    runOnUiThread(() -> {
                        mUpdateStatus.setText("✓ Система актуальна. Версия: " + info.version);
                        mProgress.setVisibility(View.GONE);
                        mCheckBtn.setEnabled(true);
                    });
                }

            } catch (Exception e) {
                runOnUiThread(() -> {
                    mUpdateStatus.setText("✗ Ошибка: " + e.getMessage()
                        + "\nПроверь подключение к интернету.");
                    mProgress.setVisibility(View.GONE);
                    mCheckBtn.setEnabled(true);
                });
            }
        }).start();
    }

    private void showUpdateAvailable(OtaInfo info) {
        mPendingUpdate = info;
        mProgress.setVisibility(View.GONE);
        mProgress.setIndeterminate(false);
        mCheckBtn.setEnabled(true);

        mUpdateStatus.setText("🆕 Доступно обновление!\n"
            + info.version + " (" + info.date + ")\n"
            + "Размер: " + formatSize(info.size));

        mChangelog.setText("Что нового:\n" + info.changelog);
        mChangelog.setVisibility(View.VISIBLE);

        mDownloadBtn.setVisibility(View.VISIBLE);
        mDownloadBtn.setText("Скачать " + formatSize(info.size));
    }

    // ── Скачивание ────────────────────────────────────────────────────────────

    private void downloadUpdate() {
        if (mPendingUpdate == null) return;
        mDownloadBtn.setEnabled(false);
        mProgress.setVisibility(View.VISIBLE);
        mProgress.setIndeterminate(false);
        mProgress.setProgress(0);
        mUpdateStatus.setText("Скачиваю обновление...");

        // Используем DownloadManager для надёжной загрузки в фоне
        DownloadManager.Request req = new DownloadManager.Request(Uri.parse(mPendingUpdate.url));
        req.setTitle("RiverGod OS " + mPendingUpdate.version);
        req.setDescription("Обновление системы");
        req.setDestinationInExternalFilesDir(this, null,
            "RiverGodOS-" + mPendingUpdate.version + ".zip");
        req.setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED);
        req.allowScanningByMediaScanner();

        mDownloadId = mDm.enqueue(req);

        // Следим за прогрессом
        trackDownloadProgress();

        // Регистрируем receiver для завершения
        mDownloadReceiver = new BroadcastReceiver() {
            @Override
            public void onReceive(Context context, Intent intent) {
                long id = intent.getLongExtra(DownloadManager.EXTRA_DOWNLOAD_ID, -1);
                if (id == mDownloadId) onDownloadComplete();
            }
        };
        registerReceiver(mDownloadReceiver, new IntentFilter(DownloadManager.ACTION_DOWNLOAD_COMPLETE));
    }

    private void trackDownloadProgress() {
        Handler handler = new Handler(Looper.getMainLooper());
        Runnable tracker = new Runnable() {
            @Override
            public void run() {
                if (mDownloadId < 0) return;
                DownloadManager.Query q = new DownloadManager.Query();
                q.setFilterById(mDownloadId);
                android.database.Cursor c = mDm.query(q);
                if (c != null && c.moveToFirst()) {
                    int downloaded = c.getInt(c.getColumnIndexOrThrow(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR));
                    int total      = c.getInt(c.getColumnIndexOrThrow(DownloadManager.COLUMN_TOTAL_SIZE_BYTES));
                    int status     = c.getInt(c.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS));
                    c.close();
                    if (total > 0) {
                        int pct = downloaded * 100 / total;
                        mProgress.setProgress(pct);
                        mUpdateStatus.setText("Скачиваю: " + pct + "% (" + formatSize(downloaded) + " / " + formatSize(total) + ")");
                    }
                    if (status == DownloadManager.STATUS_RUNNING || status == DownloadManager.STATUS_PENDING) {
                        handler.postDelayed(this, 500);
                    }
                }
            }
        };
        handler.post(tracker);
    }

    private void onDownloadComplete() {
        if (mDownloadId < 0) return;

        // Получаем путь к файлу
        DownloadManager.Query q = new DownloadManager.Query();
        q.setFilterById(mDownloadId);
        android.database.Cursor c = mDm.query(q);
        if (c == null || !c.moveToFirst()) {
            mUpdateStatus.setText("✗ Ошибка: файл не найден");
            return;
        }
        String localUri = c.getString(c.getColumnIndexOrThrow(DownloadManager.COLUMN_LOCAL_URI));
        int status = c.getInt(c.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS));
        c.close();

        if (status != DownloadManager.STATUS_SUCCESSFUL) {
            mUpdateStatus.setText("✗ Ошибка скачивания");
            mDownloadBtn.setEnabled(true);
            return;
        }

        mDownloadedZip = new File(Uri.parse(localUri).getPath());
        mUpdateStatus.setText("✓ Скачано. Проверяю целостность...");

        // Верификация SHA256 в фоне
        new Thread(() -> {
            boolean valid = verifySha256(mDownloadedZip, mPendingUpdate.sha256);
            runOnUiThread(() -> {
                mProgress.setVisibility(View.GONE);
                if (valid) {
                    mUpdateStatus.setText("✓ Файл проверен. Готов к установке.");
                    mInstallBtn.setVisibility(View.VISIBLE);
                } else {
                    mUpdateStatus.setText("✗ Ошибка целостности! SHA256 не совпадает.\nФайл повреждён.");
                    mDownloadedZip.delete();
                    mDownloadedZip = null;
                    mDownloadBtn.setEnabled(true);
                }
            });
        }).start();
    }

    // ── Установка ────────────────────────────────────────────────────────────

    private void installUpdate() {
        if (mDownloadedZip == null || !mDownloadedZip.exists()) {
            Toast.makeText(this, "Файл обновления не найден", Toast.LENGTH_SHORT).show();
            return;
        }

        new AlertDialog.Builder(this)
            .setTitle("Установить обновление?")
            .setMessage("RiverGod OS " + mPendingUpdate.version
                + "\n\nУстройство перезагрузится в Recovery для установки.\n"
                + "Данные пользователя сохранятся.")
            .setPositiveButton("УСТАНОВИТЬ", (d, w) -> {
                new Thread(() -> {
                    try {
                        // Верифицируем пакет через системный RecoverySystem
                        RecoverySystem.verifyPackage(mDownloadedZip, null, null);
                        RecoverySystem.installPackage(this, mDownloadedZip);
                        // После этого устройство перезагрузится в recovery
                    } catch (Exception e) {
                        runOnUiThread(() -> {
                            mUpdateStatus.setText("✗ Ошибка установки: " + e.getMessage());
                            Toast.makeText(this, "Ошибка: " + e.getMessage(), Toast.LENGTH_LONG).show();
                        });
                    }
                }).start();
            })
            .setNegativeButton("Отмена", null)
            .show();
    }

    // ── Утилиты ──────────────────────────────────────────────────────────────

    private boolean verifySha256(File file, String expectedHash) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            try (FileInputStream fis = new FileInputStream(file)) {
                byte[] buf = new byte[65536];
                int read;
                while ((read = fis.read(buf)) != -1) md.update(buf, 0, read);
            }
            byte[] hash = md.digest();
            StringBuilder sb = new StringBuilder();
            for (byte b : hash) sb.append(String.format("%02x", b));
            return sb.toString().equalsIgnoreCase(expectedHash);
        } catch (Exception e) {
            return false;
        }
    }

    private int getCurrentVersionCode() {
        try {
            return Integer.parseInt(android.os.SystemProperties.get("ro.rivergod.build.version_code", "1"));
        } catch (NumberFormatException e) {
            return 1;
        }
    }

    private String formatSize(long bytes) {
        if (bytes < 1024 * 1024) return String.format("%.1f KB", bytes / 1024.0);
        return String.format("%.1f MB", bytes / (1024.0 * 1024));
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        if (mDownloadReceiver != null) {
            unregisterReceiver(mDownloadReceiver);
            mDownloadReceiver = null;
        }
    }

    // ── Модель данных ─────────────────────────────────────────────────────────

    private static class OtaInfo {
        String version;
        int versionCode;
        String url;
        String sha256;
        long size;
        String changelog;
        String date;
    }
}
