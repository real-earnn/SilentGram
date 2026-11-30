package org.telegram.messenger;

import android.app.ActivityManager;
import android.app.ApplicationExitInfo;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.MediaStore;
import android.util.Log;

import org.telegram.messenger.time.FastDateFormat;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * SilentGram v2.0.41: always-on in-app log capture (release builds too).
 *
 * Why: v2.0.40 crashes 100% on open on the user's Note 10+ (Android 12)
 * at "Connecting to Telegram" / account load, and the release build
 * persists no crash stack trace — the uncaught-exception handler is
 * only installed when BuildVars.LOGS_ENABLED (BuildVars static block),
 * which is false in release unless the user enabled logs. There is no
 * ADB route (the phone's charging port is dead), so the log must be
 * captured in-app and exported from the app itself.
 *
 * Design:
 * - Ring file: <app files dir>/silentgram-ring.log, file-backed (NOT
 *   in-memory) so it survives a crash and the next app start. It lives
 *   in the files dir, NOT the logs dir, so FileLog.cleanupLogs() (which
 *   only cleans the logs dir, and only when the user clears logs from
 *   Settings/Profile) can never delete it.
 * - Every FileLog.d/e/w/fatal call also forwards here (see the hooks
 *   in FileLog — placed BEFORE the LOGS_ENABLED early-return, so the
 *   ring captures the app's own logs even in release). Writes go
 *   through one serial DispatchQueue2 and are flushed after each
 *   write. If the writer is backed up (>200 pending lines) new lines
 *   are dropped rather than growing memory — the ring is a diagnostic
 *   sample, and the fatal trace below is never dropped.
 * - Cap: ~5 MB. When the file grows past it, the oldest ~1 MB is
 *   dropped on the writer queue (in-place rewrite keeping the last
 *   4 MB). The file is plain .txt, one timestamped line per entry.
 * - Crash handler: installed in release regardless of LOGS_ENABLED
 *   (installed from ApplicationLoader.onCreate via ensureInit, and
 *   chained to whatever handler was already installed, so the app
 *   still force-closes exactly as before — only the trace is now
 *   persisted). The fatal stack trace is written SYNCHRONOUSLY on the
 *   crashing thread (never via the queue, which may not drain after a
 *   crash) before delegating to the previous handler.
 * - Export: SilentGramLog.exportToDownloads() copies the ring to
 *   Downloads/SilentGram/Logs/silentgram-log-<timestamp>.txt via
 *   MediaStore (SDK >= 29) or a direct file write (SDK < 29) — the
 *   same Downloads/SilentGram/ layout v2.0.40 used. Triggered from
 *   SilentDebugReport on the 5-second Chat Lock hold.
 *
 * SilentGram v2.0.42: the export is now AUTOMATIC — no button, no
 * Settings dodge, no long-press. The crash handler exports the ring to
 * Downloads/SilentGram/Logs/ synchronously on the crashing thread,
 * before the process dies, and marks the ring so it is not exported
 * twice. If that export fails, the next launch retries it first thing
 * from ApplicationLoader.onCreate (exportPendingFatalLog), before
 * anything below can crash again. Reason: on the user's Note 10+ the
 * v2.0.40/v2.0.41 crash fires within milliseconds of launch — faster
 * than any tap, faster than a 150 ms auto-clicker — so a manual export
 * gesture can never be reached. The log must already be in Downloads
 * by the time the user looks.
 *
 * Secrets: this class only forwards FileLog's own messages (which
 * already avoid tokens/passwords/phone numbers) and stack traces
 * (class/method names + line numbers, no data values). It never logs
 * a token, password, proxy secret or phone number itself. The ring
 * file is in the app-private files dir; only the explicit export
 * copies it to shared Downloads/, at the user's gesture.
 *
 * Limitations: this captures Java logs + Java uncaught exceptions.
 * A native-code crash does not go through the Java uncaught-exception
 * handler and is not captured here.
 */
public class SilentGramLog {

    private static final String TAG = "SilentGramLog";
    private static final String RING_NAME = "silentgram-ring.log";
    private static final long MAX_RING_BYTES = 5L * 1024 * 1024; // 5 MB cap
    private static final long KEEP_BYTES = 4L * 1024 * 1024;     // keep the last 4 MB after a trim
    private static final int MAX_PENDING = 200;                  // drop lines if the writer is backed up
    private static final int MAX_STACK_FRAMES = 10;              // frames kept per forwarded throwable
    private static final int MAX_CAUSE_FRAMES = 5;

    private static final Object fileLock = new Object();
    private static volatile boolean initied;
    private static volatile boolean initFailed;
    private static volatile boolean crashHandlerInstalled;
    private static File ringFile;
    private static FileOutputStream ringStream;
    private static DispatchQueue2 logQueue;
    private static final AtomicInteger pending = new AtomicInteger();
    private static final FastDateFormat dateFormat = FastDateFormat.getInstance("yyyy-MM-dd HH:mm:ss.SSS", Locale.US);

    /** Idempotent. Safe to call from ApplicationLoader.onCreate and from any log() call. */
    public static synchronized void ensureInit() {
        if (initied || initFailed) {
            return;
        }
        if (ApplicationLoader.applicationContext == null) {
            return;
        }
        try {
            File dir = ApplicationLoader.getFilesDirFixed();
            if (dir == null) {
                initFailed = true;
                return;
            }
            ringFile = new File(dir, RING_NAME);
            ringStream = new FileOutputStream(ringFile, true);
            logQueue = new DispatchQueue2("sgLogQueue");
            initied = true;
            installCrashHandler();
            log("I", "----- SilentGram log started " + dateFormat.format(System.currentTimeMillis())
                    + " app=" + BuildVars.BUILD_VERSION_STRING
                    + " device=" + Build.MODEL + " android=" + Build.VERSION.RELEASE + " (API " + Build.VERSION.SDK_INT + ") -----");
        } catch (Throwable e) {
            Log.e(TAG, "init failed", e);
            initFailed = true;
            try {
                if (ringStream != null) {
                    ringStream.close();
                }
            } catch (Throwable ignored) {
            }
            ringStream = null;
            ringFile = null;
        }
    }

    /** The ring file, or null if logging is unavailable. Never throws. */
    public static File getRingFile() {
        ensureInit();
        if (ringFile != null && ringFile.exists()) {
            return ringFile;
        }
        return null;
    }

    public static void log(String level, String message) {
        log(level, message, null);
    }

    public static void log(String level, String message, Throwable throwable) {
        if (!initied) {
            ensureInit();
            if (!initied) {
                return;
            }
        }
        if (pending.incrementAndGet() > MAX_PENDING) {
            pending.decrementAndGet();
            return;
        }
        final String lvl = level;
        final String msg = message;
        final Throwable err = throwable;
        boolean posted = logQueue.postRunnable(() -> {
            try {
                writeLine(lvl, msg, err);
            } finally {
                pending.decrementAndGet();
            }
        });
        if (!posted) {
            pending.decrementAndGet();
        }
    }

    /** Runs only on the writer queue thread. Appends one entry and flushes. */
    private static void writeLine(String level, String message, Throwable throwable) {
        synchronized (fileLock) {
            if (ringStream == null || ringFile == null) {
                return;
            }
            try {
                StringBuilder sb = new StringBuilder();
                String ts = dateFormat.format(System.currentTimeMillis());
                sb.append(ts).append(' ').append(level).append("/tmessages: ");
                if (message != null) {
                    sb.append(message);
                } else if (throwable != null) {
                    sb.append(throwable.toString());
                } else {
                    sb.append("(null)");
                }
                sb.append('\n');
                if (throwable != null) {
                    appendStack(sb, ts, level, throwable, MAX_STACK_FRAMES);
                    Throwable cause = throwable.getCause();
                    if (cause != null && cause != throwable) {
                        sb.append(ts).append(' ').append(level).append("/tmessages: Caused by ").append(cause.toString()).append('\n');
                        appendStack(sb, ts, level, cause, MAX_CAUSE_FRAMES);
                    }
                }
                ringStream.write(sb.toString().getBytes(StandardCharsets.UTF_8));
                ringStream.flush();
                trimIfNeeded();
            } catch (Throwable e) {
                Log.e(TAG, "write failed", e);
            }
        }
    }

    private static void appendStack(StringBuilder sb, String ts, String level, Throwable throwable, int maxFrames) {
        try {
            StackTraceElement[] stack = throwable.getStackTrace();
            if (stack == null) {
                return;
            }
            int count = Math.min(stack.length, maxFrames);
            for (int i = 0; i < count; i++) {
                sb.append(ts).append(' ').append(level).append("/tmessages: \tat ").append(stack[i].toString()).append('\n');
            }
            if (stack.length > maxFrames) {
                sb.append(ts).append(' ').append(level).append("/tmessages: \t... ").append(stack.length - maxFrames).append(" more\n");
            }
        } catch (Throwable ignored) {
        }
    }

    /** Runs only on the writer queue thread, holding fileLock. Drops the oldest ~1 MB once over the cap. */
    private static void trimIfNeeded() {
        try {
            if (ringFile == null || ringStream == null || !ringFile.exists()) {
                return;
            }
            if (ringFile.length() <= MAX_RING_BYTES) {
                return;
            }
            try {
                ringStream.close();
            } catch (Throwable ignored) {
            }
            ringStream = null;
            try (RandomAccessFile raf = new RandomAccessFile(ringFile, "rw")) {
                long len = raf.length();
                if (len > MAX_RING_BYTES) {
                    long keep = Math.min(KEEP_BYTES, len);
                    byte[] tail = new byte[(int) keep];
                    raf.seek(len - keep);
                    int read = 0;
                    while (read < keep) {
                        int n = raf.read(tail, read, (int) (keep - read));
                        if (n < 0) {
                            break;
                        }
                        read += n;
                    }
                    raf.setLength(0);
                    raf.seek(0);
                    String header = "----- log trimmed " + dateFormat.format(System.currentTimeMillis()) + ", oldest lines dropped -----\n";
                    raf.write(header.getBytes(StandardCharsets.UTF_8));
                    raf.write(tail, 0, read);
                }
            }
            ringStream = new FileOutputStream(ringFile, true);
        } catch (Throwable e) {
            Log.e(TAG, "trim failed", e);
            try {
                if (ringStream == null && ringFile != null) {
                    ringStream = new FileOutputStream(ringFile, true);
                }
            } catch (Throwable ignored) {
            }
        }
    }

    /**
     * Installs the uncaught-exception handler in release builds too,
     * chained to whatever handler was already installed (BuildVars'
     * LOGS_ENABLED handler, if any, and ultimately the system handler),
     * so the app still force-closes exactly as before — only the fatal
     * stack trace is now persisted first.
     */
    private static synchronized void installCrashHandler() {
        if (crashHandlerInstalled) {
            return;
        }
        crashHandlerInstalled = true;
        final Thread.UncaughtExceptionHandler previous = Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler((thread, throwable) -> {
            try {
                writeFatalSync(thread, throwable);
            } catch (Throwable ignored) {
            }
            // SilentGram v2.0.42: the crash log exports itself to
            // Downloads/SilentGram/Logs/ right here, synchronously on the
            // crashing thread, before the process dies — no button, no
            // Settings dodge, no long-press needed to reach it. If this
            // export fails, no marker is written, so the next launch
            // retries it from onCreate (exportPendingFatalLog).
            try {
                String exportedName = exportToDownloads();
                if (exportedName != null) {
                    appendMarkerLine("----- FATAL log exported to Downloads/SilentGram/Logs/" + exportedName + " -----");
                }
            } catch (Throwable ignored) {
            }
            if (previous != null) {
                try {
                    previous.uncaughtException(thread, throwable);
                } catch (Throwable ignored) {
                }
            }
        });
    }

    /** Synchronous, on the crashing thread. Never uses the writer queue (it may not drain after a crash). */
    private static void writeFatalSync(Thread thread, Throwable throwable) {
        if (throwable == null) {
            return;
        }
        ensureInit();
        if (ringFile == null) {
            return;
        }
        synchronized (fileLock) {
            FileOutputStream out = null;
            try {
                StringBuilder sb = new StringBuilder();
                String ts = dateFormat.format(System.currentTimeMillis());
                sb.append("----- FATAL ").append(ts)
                        .append(" thread=").append(thread != null ? thread.getName() : "?")
                        .append(" app=").append(BuildVars.BUILD_VERSION_STRING)
                        .append(" device=").append(Build.MODEL)
                        .append(" android=").append(Build.VERSION.RELEASE)
                        .append(" (API ").append(Build.VERSION.SDK_INT).append(") -----\n");
                sb.append(throwable.toString()).append('\n');
                appendStackFull(sb, throwable);
                Throwable cause = throwable.getCause();
                while (cause != null && cause != throwable) {
                    sb.append("Caused by ").append(cause.toString()).append('\n');
                    appendStackFull(sb, cause);
                    cause = cause.getCause();
                }
                sb.append("----- end FATAL -----\n");
                out = new FileOutputStream(ringFile, true);
                out.write(sb.toString().getBytes(StandardCharsets.UTF_8));
                out.flush();
            } catch (Throwable ignored) {
            } finally {
                try {
                    if (out != null) {
                        out.close();
                    }
                } catch (Throwable ignored) {
                }
            }
        }
    }

    private static void appendStackFull(StringBuilder sb, Throwable throwable) {
        try {
            StackTraceElement[] stack = throwable.getStackTrace();
            if (stack == null) {
                return;
            }
            for (StackTraceElement element : stack) {
                sb.append("\tat ").append(element.toString()).append('\n');
            }
        } catch (Throwable ignored) {
        }
    }

    /**
     * SilentGram v2.0.42: called first thing from ApplicationLoader.onCreate
     * (right after ensureInit, before anything that can crash). If the ring
     * holds a FATAL block from a previous session that was never exported
     * to Downloads (the in-crash export failed, or the ring comes from
     * v2.0.41 which had no auto-export), export it now and mark it, so the
     * log is already in Downloads/SilentGram/Logs/ even if this session
     * crashes again a moment later. Never throws.
     */
    public static void exportPendingFatalLog() {
        try {
            ensureInit();
            if (ringFile == null || !ringFile.exists()) {
                return;
            }
            boolean unexported;
            synchronized (fileLock) {
                unexported = hasUnexportedFatalLocked();
            }
            if (!unexported) {
                return;
            }
            String exportedName = exportToDownloads();
            if (exportedName != null) {
                appendMarkerLine("----- FATAL log exported to Downloads/SilentGram/Logs/" + exportedName + " -----");
            }
        } catch (Throwable ignored) {
        }
    }

    /**
     * SilentGram v2.0.43 (diagnostic): names HOW the previous process
     * died. The Java-only ring cannot see native deaths (no FATAL block,
     * no exception), so read the most recent exit reason from
     * ActivityManager.getHistoricalProcessExitReasons() (API 30+) and
     * write it into the ring. Called from ApplicationLoader.onCreate
     * right after exportPendingFatalLog(), so the reason rides the next
     * auto-export. Never throws; never blocks startup materially.
     */
    public static void logPreviousExitReason() {
        try {
            ensureInit();
            if (Build.VERSION.SDK_INT < 30) {
                return;
            }
            Context ctx = ApplicationLoader.applicationContext;
            if (ctx == null) {
                return;
            }
            ActivityManager am = (ActivityManager) ctx.getSystemService(Context.ACTIVITY_SERVICE);
            if (am == null) {
                log("I", "----- previous exit: no exit reason recorded (no ActivityManager) -----");
                return;
            }
            List<ApplicationExitInfo> reasons = am.getHistoricalProcessExitReasons(null, 0, 1);
            if (reasons == null || reasons.isEmpty()) {
                log("I", "----- previous exit: no exit reason recorded -----");
                return;
            }
            ApplicationExitInfo info = reasons.get(0);
            String desc = info.getDescription();
            String line = "----- previous exit: reason=" + exitReasonName(info.getReason())
                    + " (" + info.getReason() + ")"
                    + " time=" + dateFormat.format(info.getTimestamp())
                    + " pss=" + info.getPss() + "KB rss=" + info.getRss() + "KB"
                    + " desc=" + (desc != null ? desc : "-") + " -----";
            log("I", line);
            if (info.getReason() == ApplicationExitInfo.REASON_CRASH_NATIVE) {
                logTombstone(info);
            }
        } catch (Throwable ignored) {
        }
    }

    private static String exitReasonName(int reason) {
        switch (reason) {
            case ApplicationExitInfo.REASON_UNKNOWN:
                return "REASON_UNKNOWN";
            case ApplicationExitInfo.REASON_EXIT_SELF:
                return "REASON_EXIT_SELF";
            case ApplicationExitInfo.REASON_SIGNALED:
                return "REASON_SIGNALED";
            case ApplicationExitInfo.REASON_LOW_MEMORY:
                return "REASON_LOW_MEMORY";
            case ApplicationExitInfo.REASON_CRASH:
                return "REASON_CRASH";
            case ApplicationExitInfo.REASON_CRASH_NATIVE:
                return "REASON_CRASH_NATIVE";
            case ApplicationExitInfo.REASON_ANR:
                return "REASON_ANR";
            case ApplicationExitInfo.REASON_INITIALIZATION_FAILURE:
                return "REASON_INITIALIZATION_FAILURE";
            case ApplicationExitInfo.REASON_PERMISSION_CHANGE:
                return "REASON_PERMISSION_CHANGE";
            case ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE:
                return "REASON_EXCESSIVE_RESOURCE_USAGE";
            case ApplicationExitInfo.REASON_USER_REQUESTED:
                return "REASON_USER_REQUESTED";
            case ApplicationExitInfo.REASON_USER_STOPPED:
                return "REASON_USER_STOPPED";
            case ApplicationExitInfo.REASON_DEPENDENCY_DIED:
                return "REASON_DEPENDENCY_DIED";
            case ApplicationExitInfo.REASON_OTHER:
                return "REASON_OTHER";
            default:
                return "REASON_?";
        }
    }

    /** Reads the first ~100 KB of the native tombstone, if any, into the ring. Never throws. */
    private static void logTombstone(ApplicationExitInfo info) {
        InputStream in = null;
        try {
            in = info.getTraceInputStream();
            if (in == null) {
                log("I", "----- previous exit tombstone: none -----");
                return;
            }
            byte[] buf = new byte[100 * 1024];
            int total = 0;
            int n;
            while (total < buf.length && (n = in.read(buf, total, buf.length - total)) > 0) {
                total += n;
            }
            if (total <= 0) {
                log("I", "----- previous exit tombstone: empty -----");
                return;
            }
            String text = new String(buf, 0, total, StandardCharsets.UTF_8);
            log("I", "----- previous exit tombstone (first " + total + " bytes) -----\n" + text + "\n----- end previous exit tombstone -----");
        } catch (Throwable ignored) {
        } finally {
            try {
                if (in != null) {
                    in.close();
                }
            } catch (Throwable ignored) {
            }
        }
    }

    /**
     * Holds fileLock. True when the ring has a FATAL block with no export
     * marker after it. Note the marker line itself starts with
     * "----- FATAL " too, so when the marker is the newest match both
     * indices point at the same line and this correctly returns false.
     */
    private static boolean hasUnexportedFatalLocked() {
        try {
            if (ringFile == null || !ringFile.exists() || ringFile.length() == 0) {
                return false;
            }
            byte[] bytes = new byte[(int) ringFile.length()];
            try (FileInputStream in = new FileInputStream(ringFile)) {
                int read = 0;
                while (read < bytes.length) {
                    int n = in.read(bytes, read, bytes.length - read);
                    if (n < 0) {
                        break;
                    }
                    read += n;
                }
                String content = new String(bytes, 0, read, StandardCharsets.UTF_8);
                int lastFatal = content.lastIndexOf("----- FATAL ");
                if (lastFatal < 0) {
                    return false;
                }
                int lastExported = content.lastIndexOf("----- FATAL log exported");
                return lastExported < lastFatal;
            }
        } catch (Throwable ignored) {
            return false;
        }
    }

    /** Appends one marker line to the ring (own short-lived stream, under fileLock). Never throws. */
    private static void appendMarkerLine(String line) {
        synchronized (fileLock) {
            if (ringFile == null) {
                return;
            }
            FileOutputStream out = null;
            try {
                out = new FileOutputStream(ringFile, true);
                out.write((line + "\n").getBytes(StandardCharsets.UTF_8));
                out.flush();
            } catch (Throwable ignored) {
            } finally {
                try {
                    if (out != null) {
                        out.close();
                    }
                } catch (Throwable ignored) {
                }
            }
        }
    }

    /**
     * Waits (up to ~1s) for the writer queue to drain, so an export
     * includes every line logged so far. Never holds fileLock (the
     * queued writes need it), so it cannot deadlock with the copy.
     */
    private static void drainQueue() {
        try {
            if (logQueue == null) {
                return;
            }
            CountDownLatch latch = new CountDownLatch(1);
            boolean posted = logQueue.postRunnable(latch::countDown);
            if (posted) {
                latch.await(1, TimeUnit.SECONDS);
            }
        } catch (Throwable ignored) {
        }
    }

    /**
     * Copies the ring file to Downloads/SilentGram/Logs/silentgram-log-
     * <timestamp>.txt (same Downloads/SilentGram/ layout v2.0.40 used for
     * media). Returns the saved file name on success, null on failure.
     * Synchronous and safe on any thread (crash handler thread, onCreate
     * main thread, or a background thread): the copy is bounded by the
     * 5 MB ring cap and drainQueue() caps at ~1s. The manual trigger from
     * SilentDebugReport on the 5-second Chat Lock hold still works, but
     * v2.0.42 no longer depends on it — the crash handler and
     * exportPendingFatalLog() call this automatically.
     */
    public static String exportToDownloads() {
        ensureInit();
        File source = getRingFile();
        if (source == null || !source.exists()) {
            return null;
        }
        drainQueue();
        if (source.length() == 0) {
            return null;
        }
        String name = "silentgram-log-" + new SimpleDateFormat("yyyy_MM_dd_HH_mm_ss", Locale.US).format(new Date()) + ".txt";
        String header = "SilentGram full log — app " + BuildVars.BUILD_VERSION_STRING
                + ", device " + Build.MODEL + ", Android " + Build.VERSION.RELEASE + " (API " + Build.VERSION.SDK_INT + ")"
                + ", exported " + dateFormat.format(System.currentTimeMillis()) + "\n\n";
        synchronized (fileLock) {
            try {
                if (Build.VERSION.SDK_INT >= 29) {
                    ContentValues values = new ContentValues();
                    File dirDest = new File(Environment.DIRECTORY_DOWNLOADS, "SilentGram/Logs");
                    values.put(MediaStore.MediaColumns.RELATIVE_PATH, dirDest + File.separator);
                    values.put(MediaStore.Downloads.DISPLAY_NAME, name);
                    values.put(MediaStore.MediaColumns.MIME_TYPE, "text/plain");
                    ContentResolver resolver = ApplicationLoader.applicationContext.getContentResolver();
                    Uri dstUri = resolver.insert(MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), values);
                    if (dstUri == null) {
                        return null;
                    }
                    OutputStream out = resolver.openOutputStream(dstUri);
                    if (out == null) {
                        try {
                            resolver.delete(dstUri, null, null);
                        } catch (Throwable ignored) {
                        }
                        return null;
                    }
                    try (FileInputStream in = new FileInputStream(source)) {
                        out.write(header.getBytes(StandardCharsets.UTF_8));
                        AndroidUtilities.copyFile(in, out);
                    } finally {
                        try {
                            out.close();
                        } catch (Throwable ignored) {
                        }
                    }
                    return name;
                } else {
                    File dir = new File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "SilentGram/Logs");
                    dir.mkdirs();
                    File dest = new File(dir, name);
                    try (FileOutputStream out = new FileOutputStream(dest);
                         FileInputStream in = new FileInputStream(source)) {
                        out.write(header.getBytes(StandardCharsets.UTF_8));
                        AndroidUtilities.copyFile(in, out);
                    }
                    return name;
                }
            } catch (Throwable e) {
                Log.e(TAG, "export failed", e);
                return null;
            }
        }
    }
}
