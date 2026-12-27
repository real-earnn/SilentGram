package org.telegram.messenger;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.IBinder;
import android.os.SystemClock;
import android.text.TextUtils;

import androidx.core.app.NotificationCompat;
import androidx.core.app.NotificationManagerCompat;

import org.telegram.tgnet.TLRPC;
import org.telegram.ui.LaunchActivity;

import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * SilentGram Background-Only Download Progress Notification & Foreground Service.
 *
 * Behavior:
 * - While SilentGram is open in the foreground, downloads are tracked silently in memory
 *   with ZERO notification clutter. Opening/resuming SilentGram immediately clears any
 *   ongoing download progress or "Download complete" notification.
 * - As soon as the user minimizes SilentGram while a download is active, this service
 *   promotes itself to a dataSync Foreground Service with a live horizontal progress bar
 *   so Android does not kill large downloads in the background.
 * - If a download finishes while SilentGram is still in the background, a silent
 *   "Download complete" notification is shown (auto-cleared when the user opens the app).
 * - Automatically prunes cancelled, paused, or completed FileLoader entries so a stale
 *   progress bar never gets stuck in the shade.
 */
public class SilentDownloadNotificationService extends Service {

    private static final String CHANNEL_ID = "silentgram_downloads";
    private static final int NOTIFICATION_ID = 9452;
    private static final int NOTIFICATION_DONE_ID = 9453;
    private static final long MIN_UPDATE_INTERVAL_MS = 800L;
    private static final long STALE_ENTRY_TIMEOUT_MS = 120_000L;
    private static final long WATCHDOG_INTERVAL_MS = 5_000L;

    private static final class Entry {
        final int account;
        final String fileKey;
        final String displayName;
        long loadedBytes;
        long totalBytes;
        long lastActivityMs;

        Entry(int account, String fileKey, String displayName, long totalBytes) {
            this.account = account;
            this.fileKey = fileKey;
            this.displayName = displayName;
            this.totalBytes = totalBytes;
            this.lastActivityMs = SystemClock.elapsedRealtime();
        }
    }

    private static final LinkedHashMap<String, Entry> activeDownloads = new LinkedHashMap<>();
    private static volatile SilentDownloadNotificationService instance;
    private static volatile long lastNotifyMs;
    private static volatile boolean channelCreated;

    private static boolean isAppInBackground() {
        return ApplicationLoader.mainInterfacePaused && ApplicationLoader.externalInterfacePaused;
    }

    public static void onAppForegroundChanged(boolean inBackground) {
        if (!inBackground) {
            // App is visible to the user: hide progress notification, stop FGS, and clear completed notice.
            stopServiceNow(true);
            return;
        }
        // App moved to background: if any tracked download is still genuinely loading, show FGS notification.
        boolean hasActive;
        synchronized (activeDownloads) {
            pruneInactiveLocked();
            hasActive = !activeDownloads.isEmpty();
        }
        if (hasActive) {
            ensureServiceStartedAndUpdate(true);
        } else {
            stopServiceNow(false);
        }
    }

    public static void onDownloadStarted(TLRPC.Document document, MessageObject parentObject) {
        onDownloadStarted(UserConfig.selectedAccount, document, parentObject);
    }

    public static void onDownloadStarted(int account, TLRPC.Document document, MessageObject parentObject) {
        if (document == null || parentObject == null) {
            return;
        }
        String fileKey = parentObject.getFileName();
        if (TextUtils.isEmpty(fileKey)) {
            fileKey = FileLoader.getAttachFileName(document);
        }
        if (TextUtils.isEmpty(fileKey)) {
            return;
        }
        String displayName = FileLoader.getDocumentFileName(document);
        if (TextUtils.isEmpty(displayName)) {
            if (parentObject.isVideo()) {
                displayName = "Video";
            } else if (parentObject.isMusic() || parentObject.isVoice()) {
                displayName = "Audio";
            } else {
                displayName = "File";
            }
        }
        long totalSize = document.size;
        synchronized (activeDownloads) {
            Entry existing = activeDownloads.get(fileKey);
            if (existing == null) {
                activeDownloads.put(fileKey, new Entry(account, fileKey, displayName, totalSize));
            } else {
                existing.totalBytes = Math.max(existing.totalBytes, totalSize);
                existing.lastActivityMs = SystemClock.elapsedRealtime();
            }
        }
        if (isAppInBackground()) {
            ensureServiceStartedAndUpdate(true);
        }
    }

    public static void onDownloadProgress(String fileKey, long loadedBytes, long totalBytes) {
        if (TextUtils.isEmpty(fileKey)) {
            return;
        }
        boolean found = false;
        synchronized (activeDownloads) {
            Entry e = activeDownloads.get(fileKey);
            if (e != null) {
                found = true;
                e.loadedBytes = Math.max(0L, loadedBytes);
                if (totalBytes > 0) {
                    e.totalBytes = totalBytes;
                }
                e.lastActivityMs = SystemClock.elapsedRealtime();
            }
        }
        if (!found) {
            return;
        }
        if (!isAppInBackground()) {
            if (instance != null) {
                stopServiceNow(false);
            }
            return;
        }
        long now = SystemClock.elapsedRealtime();
        if (now - lastNotifyMs >= MIN_UPDATE_INTERVAL_MS) {
            ensureServiceStartedAndUpdate(false);
        }
    }

    public static void onDownloadCancelled(String fileKey) {
        if (TextUtils.isEmpty(fileKey)) {
            return;
        }
        onDownloadFinished(fileKey, false);
    }

    public static void onDownloadFinished(String fileKey, boolean success) {
        if (TextUtils.isEmpty(fileKey)) {
            return;
        }
        Entry removed;
        boolean hasRemaining;
        synchronized (activeDownloads) {
            removed = activeDownloads.remove(fileKey);
            pruneInactiveLocked();
            hasRemaining = !activeDownloads.isEmpty();
        }
        if (removed == null) {
            return;
        }
        boolean inBg = isAppInBackground();
        if (success && inBg && removed.totalBytes >= 1024L * 1024L) {
            showCompletedNotification(removed.displayName, removed.totalBytes);
        }
        if (hasRemaining && inBg) {
            ensureServiceStartedAndUpdate(true);
        } else {
            stopServiceNow(!inBg);
        }
    }

    private static void pruneInactiveLocked() {
        long now = SystemClock.elapsedRealtime();
        Iterator<Map.Entry<String, Entry>> it = activeDownloads.entrySet().iterator();
        while (it.hasNext()) {
            Entry e = it.next().getValue();
            if (now - e.lastActivityMs > STALE_ENTRY_TIMEOUT_MS) {
                it.remove();
                continue;
            }
            // Also drop entries whose FileLoader operation was already cancelled/paused/finished.
            if (now - e.lastActivityMs > 2_000L && UserConfig.isValidAccount(e.account)) {
                try {
                    if (!FileLoader.getInstance(e.account).isLoadingFile(e.fileKey)) {
                        it.remove();
                    }
                } catch (Throwable ignored) {
                }
            }
        }
    }

    private static void ensureServiceStartedAndUpdate(boolean force) {
        if (!isAppInBackground()) {
            stopServiceNow(false);
            return;
        }
        Context ctx = ApplicationLoader.applicationContext;
        if (ctx == null) {
            return;
        }
        long now = SystemClock.elapsedRealtime();
        if (!force && now - lastNotifyMs < MIN_UPDATE_INTERVAL_MS) {
            return;
        }
        lastNotifyMs = now;
        SilentDownloadNotificationService svc = instance;
        if (svc != null) {
            svc.refreshNotification();
            return;
        }
        try {
            Intent intent = new Intent(ctx, SilentDownloadNotificationService.class);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                ctx.startForegroundService(intent);
            } else {
                ctx.startService(intent);
            }
        } catch (Throwable e) {
            // Android 12+ background FGS restriction fallback: still show progress notification directly.
            try {
                Notification notif = buildProgressNotification(ctx);
                if (notif != null) {
                    NotificationManagerCompat.from(ctx).notify(NOTIFICATION_ID, notif);
                }
            } catch (Throwable ignored) {
            }
        }
    }

    private static void stopServiceNow(boolean cancelDoneNotification) {
        Context ctx = ApplicationLoader.applicationContext;
        SilentDownloadNotificationService svc = instance;
        if (svc != null) {
            AndroidUtilities.runOnUIThread(() -> {
                SilentDownloadNotificationService s = instance;
                if (s != null) {
                    boolean shouldStop;
                    if (!isAppInBackground()) {
                        shouldStop = true;
                    } else {
                        synchronized (activeDownloads) {
                            pruneInactiveLocked();
                            shouldStop = activeDownloads.isEmpty();
                        }
                    }
                    if (shouldStop) {
                        s.stopSelf();
                    }
                }
            });
        }
        if (ctx != null) {
            try {
                NotificationManagerCompat nm = NotificationManagerCompat.from(ctx);
                nm.cancel(NOTIFICATION_ID);
                if (cancelDoneNotification) {
                    nm.cancel(NOTIFICATION_DONE_ID);
                }
            } catch (Throwable ignored) {
            }
        }
    }

    private static void ensureChannel(Context ctx) {
        if (channelCreated || Build.VERSION.SDK_INT < Build.VERSION_CODES.O || ctx == null) {
            return;
        }
        try {
            NotificationManager nm = (NotificationManager) ctx.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm != null) {
                NotificationChannel ch = new NotificationChannel(
                        CHANNEL_ID,
                        "File Downloads",
                        NotificationManager.IMPORTANCE_LOW
                );
                ch.setDescription("Shows live download progress while SilentGram is in the background");
                ch.setSound(null, null);
                ch.enableVibration(false);
                ch.setShowBadge(false);
                nm.createNotificationChannel(ch);
                channelCreated = true;
            }
        } catch (Throwable ignored) {
        }
    }

    private static PendingIntent createLaunchPendingIntent(Context ctx) {
        Intent launchIntent = new Intent(ctx, LaunchActivity.class);
        launchIntent.setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        int flags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            flags |= PendingIntent.FLAG_IMMUTABLE;
        }
        return PendingIntent.getActivity(ctx, NOTIFICATION_ID, launchIntent, flags);
    }

    private static Notification buildProgressNotification(Context ctx) {
        if (ctx == null || !isAppInBackground()) {
            return null;
        }
        ensureChannel(ctx);
        int count;
        String primaryName = "Downloading file";
        long loadedSum = 0;
        long totalSum = 0;
        synchronized (activeDownloads) {
            pruneInactiveLocked();
            count = activeDownloads.size();
            if (count == 0) {
                return null;
            }
            Entry latest = null;
            for (Entry e : activeDownloads.values()) {
                latest = e;
                loadedSum += Math.max(0L, e.loadedBytes);
                if (e.totalBytes > 0) {
                    totalSum += e.totalBytes;
                }
            }
            if (latest != null && !TextUtils.isEmpty(latest.displayName)) {
                primaryName = latest.displayName;
            }
        }

        String title = count == 1 ? primaryName : ("Downloading " + count + " files");
        int percent = 0;
        boolean indeterminate = totalSum <= 0;
        String contentText;
        if (!indeterminate) {
            if (loadedSum > totalSum) {
                loadedSum = totalSum;
            }
            percent = (int) Math.min(100L, (loadedSum * 100L) / totalSum);
            contentText = AndroidUtilities.formatFileSize(loadedSum)
                    + " / " + AndroidUtilities.formatFileSize(totalSum)
                    + " • " + percent + "%";
        } else {
            contentText = loadedSum > 0
                    ? ("Downloaded " + AndroidUtilities.formatFileSize(loadedSum))
                    : "Downloading…";
        }

        NotificationCompat.Builder b = new NotificationCompat.Builder(ctx, CHANNEL_ID)
                .setSmallIcon(android.R.drawable.stat_sys_download)
                .setContentTitle(title)
                .setContentText(contentText)
                .setProgress(100, percent, indeterminate)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setSilent(true)
                .setPriority(NotificationCompat.PRIORITY_LOW)
                .setCategory(NotificationCompat.CATEGORY_PROGRESS)
                .setContentIntent(createLaunchPendingIntent(ctx));
        return b.build();
    }

    private static void showCompletedNotification(String displayName, long totalBytes) {
        Context ctx = ApplicationLoader.applicationContext;
        if (ctx == null || !isAppInBackground()) {
            return;
        }
        try {
            ensureChannel(ctx);
            String text = displayName + " (" + AndroidUtilities.formatFileSize(totalBytes) + ")";
            Notification notif = new NotificationCompat.Builder(ctx, CHANNEL_ID)
                    .setSmallIcon(android.R.drawable.stat_sys_download_done)
                    .setContentTitle("Download complete")
                    .setContentText(text)
                    .setAutoCancel(true)
                    .setOnlyAlertOnce(true)
                    .setSilent(true)
                    .setPriority(NotificationCompat.PRIORITY_LOW)
                    .setContentIntent(createLaunchPendingIntent(ctx))
                    .build();
            NotificationManagerCompat.from(ctx).notify(NOTIFICATION_DONE_ID, notif);
        } catch (Throwable ignored) {
        }
    }

    private final Runnable watchdogRunnable = new Runnable() {
        @Override
        public void run() {
            if (instance != SilentDownloadNotificationService.this) {
                return;
            }
            if (!isAppInBackground()) {
                stopSelf();
                return;
            }
            boolean empty;
            synchronized (activeDownloads) {
                pruneInactiveLocked();
                empty = activeDownloads.isEmpty();
            }
            if (empty) {
                stopSelf();
            } else {
                AndroidUtilities.runOnUIThread(this, WATCHDOG_INTERVAL_MS);
            }
        }
    };

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        instance = this;
        Notification notif = buildProgressNotification(this);
        if (notif == null) {
            stopSelf();
            return START_NOT_STICKY;
        }
        try {
            if (Build.VERSION.SDK_INT >= 34) {
                startForeground(NOTIFICATION_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
            } else {
                startForeground(NOTIFICATION_ID, notif);
            }
        } catch (Throwable e) {
            FileLog.e("SilentDownloadNotificationService startForeground failed", e);
            try {
                NotificationManagerCompat.from(this).notify(NOTIFICATION_ID, notif);
            } catch (Throwable ignored) {
            }
        }
        AndroidUtilities.cancelRunOnUIThread(watchdogRunnable);
        AndroidUtilities.runOnUIThread(watchdogRunnable, WATCHDOG_INTERVAL_MS);
        return START_NOT_STICKY;
    }

    private void refreshNotification() {
        try {
            Notification notif = buildProgressNotification(this);
            if (notif == null) {
                stopSelf();
                return;
            }
            NotificationManagerCompat.from(this).notify(NOTIFICATION_ID, notif);
        } catch (Throwable ignored) {
        }
    }

    @Override
    public void onTimeout(int startId, int fgsType) {
        // Android 15+ dataSync FGS timeout guard.
        try {
            stopForeground(true);
        } catch (Throwable ignored) {
        }
        stopSelf();
    }

    @Override
    public void onDestroy() {
        super.onDestroy();
        AndroidUtilities.cancelRunOnUIThread(watchdogRunnable);
        if (instance == this) {
            instance = null;
        }
        try {
            stopForeground(true);
        } catch (Throwable ignored) {
        }
        try {
            NotificationManagerCompat.from(ApplicationLoader.applicationContext).cancel(NOTIFICATION_ID);
        } catch (Throwable ignored) {
        }
    }
}
