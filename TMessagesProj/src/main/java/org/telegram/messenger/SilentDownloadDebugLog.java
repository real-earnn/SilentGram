package org.telegram.messenger;

import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.MediaStore;

import org.telegram.utils.settings.SharedSettings;

import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayDeque;
import java.util.Date;
import java.util.Locale;

/**
 * SilentGram Download & Network Diagnostics Logger.
 *
 * Keeps a lightweight, thread-safe in-memory ring buffer of the latest 600
 * download/retry/stall/error events (zero disk I/O during normal usage).
 *
 * Triggered by a 5-second long-press on "Chat Lock" in the 3-dot menu
 * (mirroring the 5-second long-press on "Refresh" for Proxy Settings),
 * exporting a complete readable text report directly into the user's
 * Downloads folder (SilentGram_Debug_YYYYMMDD_HHmmss.txt).
 */
public class SilentDownloadDebugLog {

    private static final int MAX_ENTRIES = 600;
    private static final ArrayDeque<String> entries = new ArrayDeque<>(MAX_ENTRIES);
    private static final SimpleDateFormat TIME_FMT = new SimpleDateFormat("HH:mm:ss.SSS", Locale.US);
    private static final SimpleDateFormat FILE_FMT = new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US);

    public static void log(String message) {
        if (message == null) {
            return;
        }
        String ts;
        synchronized (TIME_FMT) {
            ts = TIME_FMT.format(new Date());
        }
        String line = "[" + ts + "] " + message;
        synchronized (entries) {
            if (entries.size() >= MAX_ENTRIES) {
                entries.removeFirst();
            }
            entries.addLast(line);
        }
    }

    public static String buildReport(Context context, int account) {
        StringBuilder sb = new StringBuilder(16 * 1024);
        sb.append("=== SilentGram Download & Network Debug Report ===\n");
        sb.append("Generated: ").append(new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(new Date())).append("\n");
        sb.append("App Version: ").append(BuildVars.BUILD_VERSION_STRING);
        try {
            if (context != null) {
                android.content.pm.PackageInfo pi = context.getPackageManager().getPackageInfo(context.getPackageName(), 0);
                sb.append(" (").append(pi.versionName).append(" / ").append(pi.versionCode).append(")");
            }
        } catch (Throwable ignored) {
        }
        sb.append("\n");
        sb.append("Device: ").append(Build.MANUFACTURER).append(" ").append(Build.MODEL)
                .append(" | Android ").append(Build.VERSION.RELEASE).append(" (SDK ").append(Build.VERSION.SDK_INT).append(")\n");
        try {
            int boost = SharedSettings.silentDownloadBoost.get();
            String boostName = boost >= 2 ? "Extreme (2)" : (boost == 1 ? "Fast (1)" : "Normal (0)");
            boolean premium = UserConfig.getInstance(account).isPremium();
            boolean ghost = SharedSettings.silentGhostMode.get();
            sb.append("Account: #").append(account)
                    .append(" | Premium=").append(premium)
                    .append(" | DownloadBoost=").append(boostName)
                    .append(" | GhostMode=").append(ghost).append("\n");
            String proxyDesc = "none";
            if (SharedConfig.currentProxy != null && SharedConfig.currentProxy.settings != null) {
                proxyDesc = SharedConfig.currentProxy.settings.getAddress()
                        + ":" + SharedConfig.currentProxy.settings.getPort()
                        + " (type=" + SharedConfig.currentProxy.settings.getType() + ")";
            }
            sb.append("ProxyEnabled=").append(SharedConfig.isProxyEnabled())
                    .append(" | CurrentProxy=").append(proxyDesc)
                    .append("\n");
        } catch (Throwable t) {
            sb.append("Account/Proxy info error: ").append(t.getMessage()).append("\n");
        }

        sb.append("\n--- Recent Download / Stall / Retry Events (latest ").append(MAX_ENTRIES).append(") ---\n");
        synchronized (entries) {
            if (entries.isEmpty()) {
                sb.append("(No download events recorded since app start)\n");
            } else {
                for (String e : entries) {
                    sb.append(e).append("\n");
                }
            }
        }

        try {
            String fullReport = SilentDebugReport.buildReport(account);
            if (fullReport != null && !fullReport.isEmpty()) {
                sb.append("\n--- SilentGram System / Proxy / Call Report ---\n");
                sb.append(fullReport).append("\n");
            }
        } catch (Throwable ignore) {
        }

        return sb.toString();
    }

    /**
     * Exports the debug report into the public Downloads folder on a background thread
     * and notifies the user with a toast showing the saved file name.
     */
    public static void exportToDownloads(Context context, int account) {
        if (context == null) {
            return;
        }
        final Context appCtx = context.getApplicationContext();
        Utilities.globalQueue.postRunnable(() -> {
            String fileName;
            synchronized (FILE_FMT) {
                fileName = "SilentGram_Debug_" + FILE_FMT.format(new Date()) + ".txt";
            }
            String content = buildReport(appCtx, account);
            byte[] bytes = content.getBytes(StandardCharsets.UTF_8);
            String savedPath = null;
            String errorMsg = null;
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    ContentResolver resolver = appCtx.getContentResolver();
                    ContentValues values = new ContentValues();
                    values.put(MediaStore.Downloads.DISPLAY_NAME, fileName);
                    values.put(MediaStore.Downloads.MIME_TYPE, "text/plain");
                    values.put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS);
                    Uri uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values);
                    if (uri != null) {
                        try (OutputStream os = resolver.openOutputStream(uri)) {
                            if (os != null) {
                                os.write(bytes);
                                os.flush();
                                savedPath = "Download/" + fileName;
                            }
                        }
                    }
                }
                if (savedPath == null) {
                    File dir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS);
                    if (dir != null && (dir.exists() || dir.mkdirs())) {
                        File out = new File(dir, fileName);
                        try (FileOutputStream fos = new FileOutputStream(out)) {
                            fos.write(bytes);
                            fos.flush();
                            savedPath = "Download/" + fileName;
                        }
                    }
                }
                if (savedPath == null) {
                    File fallbackDir = appCtx.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS);
                    if (fallbackDir != null && (fallbackDir.exists() || fallbackDir.mkdirs())) {
                        File out = new File(fallbackDir, fileName);
                        try (FileOutputStream fos = new FileOutputStream(out)) {
                            fos.write(bytes);
                            fos.flush();
                            savedPath = out.getAbsolutePath();
                        }
                    }
                }
            } catch (Throwable t) {
                errorMsg = t.getMessage();
                FileLog.e("SilentDownloadDebugLog export failed", t);
            }

            final String finalSaved = savedPath;
            final String finalError = errorMsg;
            AndroidUtilities.runOnUIThread(() -> {
                if (finalSaved != null) {
                    SilentToast.show(appCtx, "Debug log saved: " + finalSaved);
                } else {
                    SilentToast.show(appCtx, "Debug log export failed: " + (finalError != null ? finalError : "storage error"));
                }
            });
        });
    }
}
