package org.telegram.messenger;

import android.app.Activity;
import android.app.ActivityManager;
import android.app.Application;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Debug;
import android.os.Environment;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.os.Process;
import android.os.SystemClock;
import android.provider.MediaStore;
import android.view.FrameMetrics;
import android.view.Window;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import org.telegram.ui.ActionBar.BaseFragment;
import org.telegram.ui.Components.AnimatedEmojiDrawable;
import org.telegram.ui.LaunchActivity;
import org.telegram.utils.settings.SharedSettings;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileOutputStream;
import java.io.FileReader;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * SilentGram App-Wide Lag, Memory, GPU & Thread Diagnostics Profiler.
 *
 * Designed for near-zero overhead during normal use:
 * 1. Hardware FrameMetrics listener (API 24+) runs on a background HandlerThread
 *    and fires only when frames actually render — captures exact per-stage timings
 *    (UnknownDelay, Input, Anim, Layout, Draw, Sync, GPU CommandIssue, SwapBuffers).
 * 2. Background UI-thread stall watchdog checks a pre-allocated ping Runnable every
 *    300ms while foregrounded; takes stack traces ONLY when UI is actually frozen >=90ms.
 * 3. Every 30 seconds records one lightweight timeline row (Heap, Native, RSS,
 *    Blocking GC, Threads, FDs, CPU%, Jank%, MaxFrameMs, DominantStage, UIStalls).
 * 4. On 5-second long-press of "Chat Lock" in the 3-dot menu, performs a deep
 *    on-demand audit (including a 500ms live per-thread CPU burst measurement,
 *    Debug.MemoryInfo/Graphics PSS, FD categories, NotificationCenter/Emoji/ImageLoader
 *    leak audit, active thread stacks, and recent app logcat) and exports
 *    Download/SilentGram_LagReport_YYYYMMDD_HHmmss.txt.
 */
public class SilentLagProfiler {

    private static final long STALL_THRESHOLD_MS = 90L;
    private static final long WATCHDOG_POLL_MS = 300L;
    private static final long TIMELINE_INTERVAL_MS = 30_000L;
    private static final double JANK_FRAME_MS = 20.0;
    private static final double RECORD_JANK_MS = 40.0;
    private static final double FROZEN_FRAME_MS = 120.0;

    private static final int MAX_TIMELINE_ROWS = 120;      // 1 hour at 30s intervals
    private static final int MAX_JANK_FRAMES = 60;
    private static final int MAX_WORST_FRAMES = 25;
    private static final int MAX_STALL_RECORDS = 60;
    private static final int MAX_SCREEN_EVENTS = 40;

    private static final SimpleDateFormat TIME_FMT = new SimpleDateFormat("HH:mm:ss.SSS", Locale.US);
    private static final SimpleDateFormat FILE_FMT = new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US);
    private static final SimpleDateFormat FULL_FMT = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US);

    private static final AtomicBoolean installed = new AtomicBoolean(false);
    private static final AtomicBoolean exporting = new AtomicBoolean(false);
    private static volatile long processStartElapsedMs = SystemClock.elapsedRealtime();
    private static volatile String currentScreenName = "Init";
    private static volatile int currentStackDepth = 0;

    private static HandlerThread metricsThread;
    private static Handler metricsHandler;
    private static final WeakHashMap<Window, Object> attachedWindows = new WeakHashMap<>();

    // ---- FrameMetrics accumulators (synchronized on metricsLock) ----
    private static final Object metricsLock = new Object();
    private static long totalFrames = 0;
    private static long jankFrames = 0;
    private static long severeFrames = 0;   // >= 50ms
    private static long frozenFrames = 0;   // >= 120ms
    private static double sumDelayMs, sumInputMs, sumAnimMs, sumLayoutMs, sumDrawMs, sumSyncMs, sumGpuCmdMs, sumSwapMs, sumTotalMs;
    private static double maxDelayMs, maxInputMs, maxAnimMs, maxLayoutMs, maxDrawMs, maxSyncMs, maxGpuCmdMs, maxSwapMs, maxTotalMs;

    // 30-second rolling window frame counters
    private static long winFrames = 0;
    private static long winJank = 0;
    private static long winFrozen = 0;
    private static double winMaxFrameMs = 0;
    private static double winSumDelay, winSumLayout, winSumDraw, winSumSync, winSumGpu, winSumSwap;
    private static int winUiStalls = 0;
    private static long winMaxStallMs = 0;

    private static final ArrayDeque<JankFrameRecord> recentJankFrames = new ArrayDeque<>(MAX_JANK_FRAMES);
    private static final ArrayList<JankFrameRecord> worstFrames = new ArrayList<>(MAX_WORST_FRAMES + 1);

    // ---- Watchdog / Stall state ----
    private static final Object stallLock = new Object();
    private static final ArrayDeque<StallRecord> stallRecords = new ArrayDeque<>(MAX_STALL_RECORDS);
    private static final HashMap<String, HotspotAgg> stallHotspots = new HashMap<>();
    private static long totalStallsCount = 0;
    private static long totalStalledMs = 0;

    // ---- Timeline & Screen Transitions ----
    private static final Object timelineLock = new Object();
    private static final ArrayDeque<TimelineRow> timeline = new ArrayDeque<>(MAX_TIMELINE_ROWS);
    private static final ArrayDeque<String> screenEvents = new ArrayDeque<>(MAX_SCREEN_EVENTS);

    // CPU tracking for 30s timeline
    private static long lastProcCpuTicks = -1;
    private static long lastProcCpuTimeMs = 0;

    private static final class JankFrameRecord {
        final String time;
        final String screen;
        final boolean firstDraw;
        final double totalMs;
        final double delayMs, inputMs, animMs, layoutMs, drawMs, syncMs, gpuCmdMs, swapMs;

        JankFrameRecord(String time, String screen, boolean firstDraw, double totalMs,
                        double delayMs, double inputMs, double animMs, double layoutMs,
                        double drawMs, double syncMs, double gpuCmdMs, double swapMs) {
            this.time = time;
            this.screen = screen;
            this.firstDraw = firstDraw;
            this.totalMs = totalMs;
            this.delayMs = delayMs;
            this.inputMs = inputMs;
            this.animMs = animMs;
            this.layoutMs = layoutMs;
            this.drawMs = drawMs;
            this.syncMs = syncMs;
            this.gpuCmdMs = gpuCmdMs;
            this.swapMs = swapMs;
        }

        String dominantStage() {
            double best = delayMs;
            String name = "DELAY";
            if (layoutMs > best) { best = layoutMs; name = "LAYOUT"; }
            if (drawMs > best) { best = drawMs; name = "DRAW"; }
            if (syncMs > best) { best = syncMs; name = "SYNC"; }
            if (gpuCmdMs > best) { best = gpuCmdMs; name = "GPU_CMD"; }
            if (swapMs > best) { best = swapMs; name = "SWAP"; }
            if (animMs > best) { best = animMs; name = "ANIM"; }
            if (inputMs > best) { name = "INPUT"; }
            return name;
        }

        String formatLine() {
            return String.format(Locale.US,
                    "[%s] total=%6.1fms [%-7s]%s screen=%-22s | delay=%5.1f in=%4.1f anim=%4.1f lay=%5.1f draw=%5.1f sync=%5.1f gpu=%5.1f swap=%5.1f",
                    time, totalMs, dominantStage(), firstDraw ? "(1st)" : "     ",
                    screen, delayMs, inputMs, animMs, layoutMs, drawMs, syncMs, gpuCmdMs, swapMs);
        }
    }

    private static final class StallRecord {
        final String time;
        final long durationMs;
        final String screen;
        final String threadState;
        final String signature;
        final String stackDump;
        final String lockContenders;

        StallRecord(String time, long durationMs, String screen, String threadState,
                    String signature, String stackDump, String lockContenders) {
            this.time = time;
            this.durationMs = durationMs;
            this.screen = screen;
            this.threadState = threadState;
            this.signature = signature;
            this.stackDump = stackDump;
            this.lockContenders = lockContenders;
        }
    }

    private static final class HotspotAgg {
        final String signature;
        int count;
        long totalMs;
        long maxMs;

        HotspotAgg(String signature) {
            this.signature = signature;
        }
    }

    private static final class TimelineRow {
        final long uptimeSec;
        final long javaUsedMB;
        final long javaMaxMB;
        final long nativeMB;
        final long rssMB;
        final long blockGcCount;
        final long blockGcMs;
        final int threads;
        final int fds;
        final double cpuPct;
        final long frames30s;
        final long jank30s;
        final long frozen30s;
        final double maxFrameMs30s;
        final String worstStage;
        final int uiStalls30s;
        final long maxStallMs30s;
        final String screen;

        TimelineRow(long uptimeSec, long javaUsedMB, long javaMaxMB, long nativeMB, long rssMB,
                    long blockGcCount, long blockGcMs, int threads, int fds, double cpuPct,
                    long frames30s, long jank30s, long frozen30s, double maxFrameMs30s,
                    String worstStage, int uiStalls30s, long maxStallMs30s, String screen) {
            this.uptimeSec = uptimeSec;
            this.javaUsedMB = javaUsedMB;
            this.javaMaxMB = javaMaxMB;
            this.nativeMB = nativeMB;
            this.rssMB = rssMB;
            this.blockGcCount = blockGcCount;
            this.blockGcMs = blockGcMs;
            this.threads = threads;
            this.fds = fds;
            this.cpuPct = cpuPct;
            this.frames30s = frames30s;
            this.jank30s = jank30s;
            this.frozen30s = frozen30s;
            this.maxFrameMs30s = maxFrameMs30s;
            this.worstStage = worstStage;
            this.uiStalls30s = uiStalls30s;
            this.maxStallMs30s = maxStallMs30s;
            this.screen = screen;
        }
    }

    private static final class ThreadCpuInfo {
        final int tid;
        final String name;
        final char state;
        final long totalTicks;
        long deltaTicks;

        ThreadCpuInfo(int tid, String name, char state, long totalTicks) {
            this.tid = tid;
            this.name = name;
            this.state = state;
            this.totalTicks = totalTicks;
        }
    }

    /**
     * Installs the zero-overhead profiler once during Application startup.
     */
    public static void install(Context context) {
        if (context == null || !installed.compareAndSet(false, true)) {
            return;
        }
        processStartElapsedMs = SystemClock.elapsedRealtime();

        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                metricsThread = new HandlerThread("silent-perf-metrics", Process.THREAD_PRIORITY_BACKGROUND);
                metricsThread.start();
                metricsHandler = new Handler(metricsThread.getLooper());
            }
        } catch (Throwable ignored) {
        }

        try {
            Context appCtx = context.getApplicationContext();
            if (appCtx instanceof Application) {
                ((Application) appCtx).registerActivityLifecycleCallbacks(new Application.ActivityLifecycleCallbacks() {
                    @Override
                    public void onActivityCreated(@NonNull Activity activity, @Nullable Bundle savedInstanceState) {
                        attachWindowListener(activity);
                    }

                    @Override
                    public void onActivityStarted(@NonNull Activity activity) {
                        attachWindowListener(activity);
                    }

                    @Override
                    public void onActivityResumed(@NonNull Activity activity) {
                        attachWindowListener(activity);
                        updateCurrentScreenFromLaunchActivity(activity);
                    }

                    @Override
                    public void onActivityPaused(@NonNull Activity activity) {
                    }

                    @Override
                    public void onActivityStopped(@NonNull Activity activity) {
                    }

                    @Override
                    public void onActivitySaveInstanceState(@NonNull Activity activity, @NonNull Bundle outState) {
                    }

                    @Override
                    public void onActivityDestroyed(@NonNull Activity activity) {
                        detachWindowListener(activity);
                    }
                });
            }
        } catch (Throwable ignored) {
        }

        // Attach immediately if LaunchActivity already exists.
        try {
            if (LaunchActivity.instance != null) {
                attachWindowListener(LaunchActivity.instance);
                updateCurrentScreenFromLaunchActivity(LaunchActivity.instance);
            }
        } catch (Throwable ignored) {
        }

        startWatchdogAndTimelineThread();
    }

    /**
     * Called when LaunchActivity's fragment stack changes (e.g., opening a chat or pressing Back).
     */
    public static void recordScreenChange(String screenName, int stackDepth) {
        if (screenName == null || screenName.isEmpty()) {
            return;
        }
        String prev = currentScreenName;
        int prevDepth = currentStackDepth;
        currentScreenName = screenName;
        currentStackDepth = stackDepth;
        if (screenName.equals(prev) && stackDepth == prevDepth) {
            return;
        }
        Runtime rt = Runtime.getRuntime();
        long javaMB = (rt.totalMemory() - rt.freeMemory()) / (1024 * 1024);
        long nativeMB = Debug.getNativeHeapAllocatedSize() / (1024 * 1024);
        String entry = String.format(Locale.US, "[%s] %s(%d) -> %s(%d) | java=%dMB native=%dMB",
                nowTimeStr(), prev, prevDepth, screenName, stackDepth, javaMB, nativeMB);
        synchronized (timelineLock) {
            if (screenEvents.size() >= MAX_SCREEN_EVENTS) {
                screenEvents.removeFirst();
            }
            screenEvents.addLast(entry);
        }
    }

    private static void updateCurrentScreenFromLaunchActivity(Activity activity) {
        try {
            if (activity instanceof LaunchActivity) {
                LaunchActivity la = (LaunchActivity) activity;
                if (la.actionBarLayout != null && la.actionBarLayout.getFragmentStack() != null) {
                    List<BaseFragment> stack = la.actionBarLayout.getFragmentStack();
                    if (!stack.isEmpty()) {
                        BaseFragment top = stack.get(stack.size() - 1);
                        if (top != null) {
                            recordScreenChange(top.getClass().getSimpleName(), stack.size());
                            return;
                        }
                    }
                }
            }
            if (activity != null) {
                recordScreenChange(activity.getClass().getSimpleName(), 1);
            }
        } catch (Throwable ignored) {
        }
    }

    private static void attachWindowListener(Activity activity) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N || activity == null || metricsHandler == null) {
            return;
        }
        try {
            Window window = activity.getWindow();
            if (window == null) {
                return;
            }
            synchronized (attachedWindows) {
                if (attachedWindows.containsKey(window)) {
                    return;
                }
                Window.OnFrameMetricsAvailableListener listener = (win, fm, dropCountSinceLastInvocation) -> {
                    onFrameMetrics(fm);
                };
                window.addOnFrameMetricsAvailableListener(listener, metricsHandler);
                attachedWindows.put(window, listener);
            }
        } catch (Throwable ignored) {
        }
    }

    private static void detachWindowListener(Activity activity) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N || activity == null) {
            return;
        }
        try {
            Window window = activity.getWindow();
            if (window == null) {
                return;
            }
            Object listener;
            synchronized (attachedWindows) {
                listener = attachedWindows.remove(window);
            }
            if (listener instanceof Window.OnFrameMetricsAvailableListener) {
                window.removeOnFrameMetricsAvailableListener((Window.OnFrameMetricsAvailableListener) listener);
            }
        } catch (Throwable ignored) {
        }
    }

    private static void onFrameMetrics(FrameMetrics fm) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N || fm == null) {
            return;
        }
        double totalMs = fm.getMetric(FrameMetrics.TOTAL_DURATION) / 1_000_000.0;
        if (totalMs <= 0 || totalMs > 60_000.0) {
            return;
        }
        double delayMs = Math.max(0, fm.getMetric(FrameMetrics.UNKNOWN_DELAY_DURATION) / 1_000_000.0);
        double inputMs = Math.max(0, fm.getMetric(FrameMetrics.INPUT_HANDLING_DURATION) / 1_000_000.0);
        double animMs = Math.max(0, fm.getMetric(FrameMetrics.ANIMATION_DURATION) / 1_000_000.0);
        double layoutMs = Math.max(0, fm.getMetric(FrameMetrics.LAYOUT_MEASURE_DURATION) / 1_000_000.0);
        double drawMs = Math.max(0, fm.getMetric(FrameMetrics.DRAW_DURATION) / 1_000_000.0);
        double syncMs = Math.max(0, fm.getMetric(FrameMetrics.SYNC_DURATION) / 1_000_000.0);
        double gpuCmdMs = Math.max(0, fm.getMetric(FrameMetrics.COMMAND_ISSUE_DURATION) / 1_000_000.0);
        double swapMs = Math.max(0, fm.getMetric(FrameMetrics.SWAP_BUFFERS_DURATION) / 1_000_000.0);
        boolean firstDraw = fm.getMetric(FrameMetrics.FIRST_DRAW_FRAME) == 1;

        synchronized (metricsLock) {
            totalFrames++;
            sumDelayMs += delayMs;
            sumInputMs += inputMs;
            sumAnimMs += animMs;
            sumLayoutMs += layoutMs;
            sumDrawMs += drawMs;
            sumSyncMs += syncMs;
            sumGpuCmdMs += gpuCmdMs;
            sumSwapMs += swapMs;
            sumTotalMs += totalMs;

            if (delayMs > maxDelayMs) maxDelayMs = delayMs;
            if (inputMs > maxInputMs) maxInputMs = inputMs;
            if (animMs > maxAnimMs) maxAnimMs = animMs;
            if (layoutMs > maxLayoutMs) maxLayoutMs = layoutMs;
            if (drawMs > maxDrawMs) maxDrawMs = drawMs;
            if (syncMs > maxSyncMs) maxSyncMs = syncMs;
            if (gpuCmdMs > maxGpuCmdMs) maxGpuCmdMs = gpuCmdMs;
            if (swapMs > maxSwapMs) maxSwapMs = swapMs;
            if (totalMs > maxTotalMs) maxTotalMs = totalMs;

            winFrames++;
            winSumDelay += delayMs;
            winSumLayout += layoutMs;
            winSumDraw += drawMs;
            winSumSync += syncMs;
            winSumGpu += gpuCmdMs;
            winSumSwap += swapMs;
            if (totalMs > winMaxFrameMs) {
                winMaxFrameMs = totalMs;
            }

            if (totalMs >= JANK_FRAME_MS) {
                jankFrames++;
                winJank++;
            }
            if (totalMs >= 50.0) {
                severeFrames++;
            }
            if (totalMs >= FROZEN_FRAME_MS) {
                frozenFrames++;
                winFrozen++;
            }

            if (totalMs >= RECORD_JANK_MS) {
                JankFrameRecord rec = new JankFrameRecord(
                        nowTimeStr(), currentScreenName, firstDraw, totalMs,
                        delayMs, inputMs, animMs, layoutMs, drawMs, syncMs, gpuCmdMs, swapMs);
                if (recentJankFrames.size() >= MAX_JANK_FRAMES) {
                    recentJankFrames.removeFirst();
                }
                recentJankFrames.addLast(rec);

                if (worstFrames.size() < MAX_WORST_FRAMES) {
                    worstFrames.add(rec);
                } else {
                    int minIdx = 0;
                    double minVal = worstFrames.get(0).totalMs;
                    for (int i = 1; i < worstFrames.size(); i++) {
                        if (worstFrames.get(i).totalMs < minVal) {
                            minVal = worstFrames.get(i).totalMs;
                            minIdx = i;
                        }
                    }
                    if (totalMs > minVal) {
                        worstFrames.set(minIdx, rec);
                    }
                }
            }
        }
    }

    private static void startWatchdogAndTimelineThread() {
        Thread t = new Thread(() -> {
            Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND);
            final Handler mainHandler = new Handler(Looper.getMainLooper());
            final Thread mainThread = Looper.getMainLooper().getThread();
            final AtomicBoolean pong = new AtomicBoolean(false);
            final Runnable pongTask = () -> pong.set(true);

            long lastTimelineAt = SystemClock.elapsedRealtime();
            lastProcCpuTicks = readProcessCpuTicks();
            lastProcCpuTimeMs = SystemClock.elapsedRealtime();

            // Record initial baseline at ~3s after startup.
            try {
                Thread.sleep(3000);
            } catch (InterruptedException ignored) {
                return;
            }
            captureTimelineSample();
            lastTimelineAt = SystemClock.elapsedRealtime();

            while (true) {
                try {
                    if (ApplicationLoader.mainInterfacePaused) {
                        Thread.sleep(2000);
                        continue;
                    }

                    long now = SystemClock.elapsedRealtime();
                    if (now - lastTimelineAt >= TIMELINE_INTERVAL_MS) {
                        captureTimelineSample();
                        lastTimelineAt = now;
                    }

                    pong.set(false);
                    long pingSentAt = SystemClock.elapsedRealtime();
                    mainHandler.post(pongTask);
                    Thread.sleep(STALL_THRESHOLD_MS);

                    if (!pong.get() && !ApplicationLoader.mainInterfacePaused) {
                        // Main thread is genuinely blocked right now! Capture stack samples.
                        ArrayList<StackTraceElement[]> samples = new ArrayList<>(3);
                        Thread.State firstState = mainThread.getState();
                        samples.add(mainThread.getStackTrace());

                        String lockContenders = null;
                        if (firstState == Thread.State.BLOCKED) {
                            lockContenders = captureRunnableContenders(mainThread);
                        }

                        long waitLimit = pingSentAt + 4000L;
                        while (!pong.get() && SystemClock.elapsedRealtime() < waitLimit) {
                            Thread.sleep(50);
                            if (!pong.get() && samples.size() < 3) {
                                samples.add(mainThread.getStackTrace());
                            }
                        }
                        long stallMs = SystemClock.elapsedRealtime() - pingSentAt;
                        if (stallMs >= STALL_THRESHOLD_MS) {
                            recordMainThreadStall(stallMs, firstState, samples, lockContenders);
                        }
                    }

                    Thread.sleep(WATCHDOG_POLL_MS);
                } catch (InterruptedException e) {
                    return;
                } catch (Throwable ignored) {
                    try {
                        Thread.sleep(1000);
                    } catch (InterruptedException ie) {
                        return;
                    }
                }
            }
        }, "silent-lag-watchdog");
        t.setDaemon(true);
        t.start();
    }

    private static String captureRunnableContenders(Thread mainThread) {
        try {
            Map<Thread, StackTraceElement[]> all = Thread.getAllStackTraces();
            StringBuilder sb = new StringBuilder();
            int count = 0;
            for (Map.Entry<Thread, StackTraceElement[]> e : all.entrySet()) {
                Thread th = e.getKey();
                if (th == mainThread || th == Thread.currentThread()) continue;
                if (th.getState() != Thread.State.RUNNABLE) continue;
                StackTraceElement[] st = e.getValue();
                if (st == null || st.length == 0) continue;
                String top = st[0].toString();
                if (top.contains("nativePollOnce") || top.contains("epollWait") || top.contains("SocketInputStream")) {
                    continue;
                }
                sb.append("    [RUNNABLE ").append(th.getName()).append("] ");
                for (int i = 0; i < Math.min(4, st.length); i++) {
                    if (i > 0) sb.append(" <- ");
                    sb.append(st[i].getClassName()).append(".").append(st[i].getMethodName())
                            .append(":").append(st[i].getLineNumber());
                }
                sb.append("\n");
                if (++count >= 3) break;
            }
            return sb.length() > 0 ? sb.toString() : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static void recordMainThreadStall(long stallMs, Thread.State state,
                                              ArrayList<StackTraceElement[]> samples,
                                              String lockContenders) {
        StackTraceElement[] primary = samples.isEmpty() ? new StackTraceElement[0] : samples.get(0);
        String sig = extractStackSignature(primary);
        StringBuilder dump = new StringBuilder();
        int maxFrames = Math.min(18, primary.length);
        for (int i = 0; i < maxFrames; i++) {
            dump.append("    at ").append(primary[i].toString()).append("\n");
        }
        if (samples.size() > 1) {
            StackTraceElement[] last = samples.get(samples.size() - 1);
            String lastSig = extractStackSignature(last);
            if (!lastSig.equals(sig)) {
                dump.append("    --- later sample during same stall ---\n");
                for (int i = 0; i < Math.min(8, last.length); i++) {
                    dump.append("    at ").append(last[i].toString()).append("\n");
                }
            }
        }

        StallRecord rec = new StallRecord(
                nowTimeStr(), stallMs, currentScreenName,
                state != null ? state.name() : "UNKNOWN",
                sig, dump.toString(), lockContenders);

        synchronized (metricsLock) {
            winUiStalls++;
            if (stallMs > winMaxStallMs) {
                winMaxStallMs = stallMs;
            }
        }

        synchronized (stallLock) {
            totalStallsCount++;
            totalStalledMs += stallMs;
            if (stallRecords.size() >= MAX_STALL_RECORDS) {
                stallRecords.removeFirst();
            }
            stallRecords.addLast(rec);

            HotspotAgg agg = stallHotspots.get(sig);
            if (agg == null) {
                agg = new HotspotAgg(sig);
                stallHotspots.put(sig, agg);
            }
            agg.count++;
            agg.totalMs += stallMs;
            if (stallMs > agg.maxMs) {
                agg.maxMs = stallMs;
            }
        }
    }

    private static String extractStackSignature(StackTraceElement[] st) {
        if (st == null || st.length == 0) {
            return "(empty stack)";
        }
        // Prefer the first frame in org.telegram / com.google.android.gms / androidx / webview,
        // else fall back to top 2 frames.
        for (int i = 0; i < Math.min(14, st.length); i++) {
            String cls = st[i].getClassName();
            if (cls.startsWith("org.telegram.") || cls.startsWith("com.google.android.gms.")
                    || cls.startsWith("org.chromium.") || cls.startsWith("android.webkit.")) {
                String top = st[0].getClassName() + "." + st[0].getMethodName() + ":" + st[0].getLineNumber();
                String app = cls + "." + st[i].getMethodName() + ":" + st[i].getLineNumber();
                return i == 0 ? app : (app + " -> " + top);
            }
        }
        return st[0].getClassName() + "." + st[0].getMethodName() + ":" + st[0].getLineNumber();
    }

    private static void captureTimelineSample() {
        long uptimeSec = Math.max(0, (SystemClock.elapsedRealtime() - processStartElapsedMs) / 1000L);
        Runtime rt = Runtime.getRuntime();
        long javaUsedMB = (rt.totalMemory() - rt.freeMemory()) / (1024 * 1024);
        long javaMaxMB = rt.maxMemory() / (1024 * 1024);
        long nativeMB = Debug.getNativeHeapAllocatedSize() / (1024 * 1024);
        long rssMB = readRssMB();
        long blockGcCount = parseLongStat("art.gc.blocking-gc-count");
        long blockGcMs = parseLongStat("art.gc.blocking-gc-time");
        int threads = readOsThreadCount();
        int fds = countOpenFds();

        double cpuPct = 0;
        long nowMs = SystemClock.elapsedRealtime();
        long curTicks = readProcessCpuTicks();
        if (lastProcCpuTicks >= 0 && curTicks >= lastProcCpuTicks && nowMs > lastProcCpuTimeMs) {
            // Linux USER_HZ is almost universally 100 ticks/sec on Android (10ms per tick).
            double cpuMs = (curTicks - lastProcCpuTicks) * 10.0;
            cpuPct = (cpuMs * 100.0) / (nowMs - lastProcCpuTimeMs);
        }
        lastProcCpuTicks = curTicks;
        lastProcCpuTimeMs = nowMs;

        long f30, j30, fr30;
        double maxF30;
        String worstStage;
        int st30;
        long maxSt30;
        synchronized (metricsLock) {
            f30 = winFrames;
            j30 = winJank;
            fr30 = winFrozen;
            maxF30 = winMaxFrameMs;
            st30 = winUiStalls;
            maxSt30 = winMaxStallMs;

            double best = winSumDelay;
            worstStage = "DELAY";
            if (winSumLayout > best) { best = winSumLayout; worstStage = "LAYOUT"; }
            if (winSumDraw > best) { best = winSumDraw; worstStage = "DRAW"; }
            if (winSumSync > best) { best = winSumSync; worstStage = "SYNC"; }
            if (winSumGpu > best) { best = winSumGpu; worstStage = "GPU"; }
            if (winSumSwap > best) { worstStage = "SWAP"; }
            if (f30 == 0) worstStage = "-";

            winFrames = 0;
            winJank = 0;
            winFrozen = 0;
            winMaxFrameMs = 0;
            winSumDelay = winSumLayout = winSumDraw = winSumSync = winSumGpu = winSumSwap = 0;
            winUiStalls = 0;
            winMaxStallMs = 0;
        }

        TimelineRow row = new TimelineRow(
                uptimeSec, javaUsedMB, javaMaxMB, nativeMB, rssMB,
                blockGcCount, blockGcMs, threads, fds, cpuPct,
                f30, j30, fr30, maxF30, worstStage, st30, maxSt30, currentScreenName);

        synchronized (timelineLock) {
            if (timeline.size() >= MAX_TIMELINE_ROWS) {
                timeline.removeFirst();
            }
            timeline.addLast(row);
        }
    }

    /**
     * Triggered by a 5-second long-press on "Chat Lock" in the 3-dot menu.
     * Runs a deep on-demand audit off the UI thread and writes
     * Download/SilentGram_LagReport_YYYYMMDD_HHmmss.txt.
     */
    public static void exportToDownloads(Context context, int account) {
        if (context == null) {
            return;
        }
        if (!exporting.compareAndSet(false, true)) {
            AndroidUtilities.runOnUIThread(() -> SilentToast.show(context.getApplicationContext(), "Lag report already collecting..."));
            return;
        }
        final Context appCtx = context.getApplicationContext();
        AndroidUtilities.runOnUIThread(() -> SilentToast.show(appCtx, "Collecting full lag & memory report..."));

        Thread worker = new Thread(() -> {
            Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND);
            try {
                String fileName;
                synchronized (FILE_FMT) {
                    fileName = "SilentGram_LagReport_" + FILE_FMT.format(new Date()) + ".txt";
                }
                String report = buildFullReport(appCtx, account);
                byte[] bytes = report.getBytes(StandardCharsets.UTF_8);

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
                    FileLog.e("SilentLagProfiler export failed", t);
                }

                final String finalSaved = savedPath;
                final String finalError = errorMsg;
                AndroidUtilities.runOnUIThread(() -> {
                    if (finalSaved != null) {
                        SilentToast.show(appCtx, "Lag report saved: " + finalSaved);
                    } else {
                        SilentToast.show(appCtx, "Lag report failed: " + (finalError != null ? finalError : "storage error"));
                    }
                });
            } finally {
                exporting.set(false);
            }
        }, "silent-lag-export");
        worker.start();
    }

    private static String buildFullReport(Context context, int account) {
        StringBuilder sb = new StringBuilder(64 * 1024);

        // 1. Capture live 500ms per-thread CPU burst FIRST while the app is still in its lagging state!
        List<ThreadCpuInfo> cpuThreads = samplePerThreadCpu500ms();

        // 2. Capture fast read-only UI-thread subsystem snapshot (with 450ms timeout so it never hangs)
        final String[] uiSnapshot = new String[5];
        final boolean[] uiResponded = new boolean[1];
        final CountDownLatch uiLatch = new CountDownLatch(1);
        AndroidUtilities.runOnUIThread(() -> {
            try {
                uiSnapshot[0] = captureFragmentStackSummary();
                uiSnapshot[1] = NotificationCenter.getGlobalInstance().getLagProfilerSummary();
                uiSnapshot[2] = NotificationCenter.getInstance(account).getLagProfilerSummary();
                uiSnapshot[3] = AnimatedEmojiDrawable.getLagProfilerSummary();
                uiSnapshot[4] = captureActivatedAccountsSummary();
                uiResponded[0] = true;
            } catch (Throwable t) {
                uiSnapshot[0] = "UI snapshot error: " + t.getMessage();
            } finally {
                uiLatch.countDown();
            }
        });
        try {
            uiLatch.await(450, TimeUnit.MILLISECONDS);
        } catch (InterruptedException ignored) {
        }

        // 3. Collect MemoryInfo & GC & FDs
        Runtime rt = Runtime.getRuntime();
        long javaUsedMB = (rt.totalMemory() - rt.freeMemory()) / (1024 * 1024);
        long javaTotalMB = rt.totalMemory() / (1024 * 1024);
        long javaMaxMB = rt.maxMemory() / (1024 * 1024);
        long nativeAllocMB = Debug.getNativeHeapAllocatedSize() / (1024 * 1024);
        long nativeSizeMB = Debug.getNativeHeapSize() / (1024 * 1024);
        Debug.MemoryInfo memInfo = new Debug.MemoryInfo();
        Debug.getMemoryInfo(memInfo);
        Map<String, String> memStats = Build.VERSION.SDK_INT >= Build.VERSION_CODES.M ? memInfo.getMemoryStats() : Collections.emptyMap();

        long gcCount = parseLongStat("art.gc.gc-count");
        long gcTimeMs = parseLongStat("art.gc.gc-time");
        long blockGcCount = parseLongStat("art.gc.blocking-gc-count");
        long blockGcTimeMs = parseLongStat("art.gc.blocking-gc-time");
        long bytesAllocMB = parseLongStat("art.gc.bytes-allocated") / (1024 * 1024);
        long bytesFreedMB = parseLongStat("art.gc.bytes-freed") / (1024 * 1024);
        int osThreads = readOsThreadCount();
        FdBreakdown fdInfo = analyzeOpenFds();

        // ---- HEADER ----
        sb.append("====================================================================\n");
        sb.append("           SILENTGRAM FULL LAG, MEMORY, GPU & THREAD REPORT         \n");
        sb.append("====================================================================\n");
        synchronized (FULL_FMT) {
            sb.append("Generated: ").append(FULL_FMT.format(new Date())).append("\n");
        }
        long uptimeSec = Math.max(0, (SystemClock.elapsedRealtime() - processStartElapsedMs) / 1000L);
        sb.append("Uptime: ").append(uptimeSec).append("s (").append(uptimeSec / 60).append("m ").append(uptimeSec % 60).append("s)\n");
        sb.append("App Version: ").append(BuildVars.BUILD_VERSION_STRING);
        try {
            android.content.pm.PackageInfo pi = context.getPackageManager().getPackageInfo(context.getPackageName(), 0);
            sb.append(" (").append(pi.versionName).append(" / code ").append(pi.versionCode).append(")");
        } catch (Throwable ignored) {
        }
        sb.append("\n");
        sb.append("Device: ").append(Build.MANUFACTURER).append(" ").append(Build.MODEL)
                .append(" (hw=").append(Build.HARDWARE).append(", board=").append(Build.BOARD)
                .append(", abi=").append(Build.SUPPORTED_ABIS != null && Build.SUPPORTED_ABIS.length > 0 ? Build.SUPPORTED_ABIS[0] : "?")
                .append(")\n");
        sb.append("Android: ").append(Build.VERSION.RELEASE).append(" (SDK ").append(Build.VERSION.SDK_INT).append(")\n");
        try {
            ActivityManager am = (ActivityManager) context.getSystemService(Context.ACTIVITY_SERVICE);
            if (am != null) {
                ActivityManager.MemoryInfo sysMem = new ActivityManager.MemoryInfo();
                am.getMemoryInfo(sysMem);
                sb.append("System RAM: avail=").append(sysMem.availMem / (1024 * 1024)).append("MB / total=")
                        .append(sysMem.totalMem / (1024 * 1024)).append("MB | lowMemory=").append(sysMem.lowMemory)
                        .append(" | memClass=").append(am.getMemoryClass()).append("/").append(am.getLargeMemoryClass()).append("MB\n");
            }
        } catch (Throwable ignored) {
        }
        try {
            int perfClass = SharedConfig.getDevicePerformanceClass();
            String perfLabel = perfClass == SharedConfig.PERFORMANCE_CLASS_HIGH ? "HIGH"
                    : (perfClass == SharedConfig.PERFORMANCE_CLASS_AVERAGE ? "AVERAGE" : "LOW");
            boolean premium = UserConfig.getInstance(account).isPremium();
            String proxyDesc = "none";
            if (SharedConfig.currentProxy != null && SharedConfig.currentProxy.settings != null) {
                proxyDesc = SharedConfig.currentProxy.settings.getAddress() + ":" + SharedConfig.currentProxy.settings.getPort()
                        + " (" + SharedConfig.currentProxy.settings.getType() + ")";
            }
            sb.append("PerfClass=").append(perfLabel)
                    .append(" | LiteModeFlags=0x").append(Integer.toHexString(LiteMode.getValue()))
                    .append(" | Account=#").append(account)
                    .append(" | Premium=").append(premium)
                    .append(" | Ghost=").append(SilentSettings.isGhostModeEnabled(account))
                    .append("\n");
            sb.append("ProxyEnabled=").append(SharedConfig.isProxyEnabled())
                    .append(" | CurrentProxy=").append(proxyDesc)
                    .append(" | CurrentScreen=").append(currentScreenName)
                    .append(" (depth=").append(currentStackDepth).append(")\n");
        } catch (Throwable ignored) {
        }

        // ---- SECTION 1: AUTO RED-FLAG VERDICT ----
        sb.append("\n================ 1. AUTOMATIC RED-FLAG SUMMARY ================\n");
        if (!uiResponded[0]) {
            sb.append("[CRITICAL] UI thread did NOT respond within 450ms during report export!\n");
        }
        long graphicsKB = parseLongSafe(memStats.get("summary.graphics"));
        long totalPssKB = parseLongSafe(memStats.get("summary.total-pss"));
        if (graphicsKB > 200_000) {
            sb.append("[RED FLAG] High Graphics/GPU PSS: ").append(graphicsKB / 1024).append("MB (textures/EGL/blur/WebView GPU leak?)\n");
        }
        if (nativeAllocMB > 250) {
            sb.append("[RED FLAG] High Native Heap: ").append(nativeAllocMB).append("MB\n");
        }
        if (javaMaxMB > 0 && (javaUsedMB * 100 / javaMaxMB) >= 75) {
            sb.append("[RED FLAG] High Java Heap pressure: ").append(javaUsedMB).append("/").append(javaMaxMB).append("MB\n");
        }
        if (blockGcCount > 20 || blockGcTimeMs > 1500) {
            sb.append("[RED FLAG] Heavy Blocking GC: count=").append(blockGcCount).append(" time=").append(blockGcTimeMs).append("ms\n");
        }
        if (osThreads > 120) {
            sb.append("[RED FLAG] High OS thread count: ").append(osThreads).append(" threads\n");
        }
        if (fdInfo.total > 350) {
            sb.append("[RED FLAG] High Open File Descriptors: ").append(fdInfo.total).append(" FDs\n");
        }
        synchronized (metricsLock) {
            if (totalFrames > 0) {
                double jankPct = (jankFrames * 100.0) / totalFrames;
                sb.append(String.format(Locale.US,
                        "Frame Health: total=%d | jank(>20ms)=%d (%.1f%%) | severe(>50ms)=%d | frozen(>120ms)=%d | max=%.1fms\n",
                        totalFrames, jankFrames, jankPct, severeFrames, frozenFrames, maxTotalMs));
            }
        }
        synchronized (stallLock) {
            sb.append("UI Watchdog Stalls (>=").append(STALL_THRESHOLD_MS).append("ms): count=")
                    .append(totalStallsCount).append(" | totalBlocked=").append(totalStalledMs).append("ms\n");
        }
        if (!cpuThreads.isEmpty()) {
            ThreadCpuInfo top = cpuThreads.get(0);
            double topPct = (top.deltaTicks * 10.0 * 100.0) / 500.0;
            if (topPct >= 15.0) {
                sb.append(String.format(Locale.US, "[RED FLAG] Live CPU Hog during export: '%s' (tid=%d) = %.1f%% CPU\n",
                        top.name, top.tid, topPct));
            }
        }

        // ---- SECTION 2: MEMORY, GRAPHICS PSS, GC & FDs ----
        sb.append("\n================ 2. MEMORY, GPU PSS, ART GC & FDs ================\n");
        sb.append(String.format(Locale.US, "Java Heap: used=%dMB | total=%dMB | max=%dMB (%.1f%%)\n",
                javaUsedMB, javaTotalMB, javaMaxMB, javaMaxMB > 0 ? (javaUsedMB * 100.0 / javaMaxMB) : 0));
        sb.append(String.format(Locale.US, "Native Heap: allocated=%dMB | size=%dMB | free=%dMB\n",
                nativeAllocMB, nativeSizeMB, Debug.getNativeHeapFreeSize() / (1024 * 1024)));
        sb.append(String.format(Locale.US, "PSS Breakdown (MB): total=%d | java=%d | native=%d | graphics(GPU)=%d | code=%d | stack=%d | other=%d | sys=%d | swap=%d\n",
                totalPssKB / 1024,
                parseLongSafe(memStats.get("summary.java-heap")) / 1024,
                parseLongSafe(memStats.get("summary.native-heap")) / 1024,
                graphicsKB / 1024,
                parseLongSafe(memStats.get("summary.code")) / 1024,
                parseLongSafe(memStats.get("summary.stack")) / 1024,
                parseLongSafe(memStats.get("summary.private-other")) / 1024,
                parseLongSafe(memStats.get("summary.system")) / 1024,
                parseLongSafe(memStats.get("summary.total-swap")) / 1024));
        sb.append("Proc Status: ").append(readProcStatusSummary()).append("\n");
        sb.append(String.format(Locale.US, "ART GC: count=%d time=%dms | BLOCKING count=%d time=%dms | alloc=%dMB freed=%dMB\n",
                gcCount, gcTimeMs, blockGcCount, blockGcTimeMs, bytesAllocMB, bytesFreedMB));
        sb.append("Open FDs: total=").append(fdInfo.total)
                .append(" | sockets=").append(fdInfo.sockets)
                .append(" | dmabuf/gpu=").append(fdInfo.dmabuf)
                .append(" | anon_inode=").append(fdInfo.anonInode)
                .append(" | pipes=").append(fdInfo.pipes)
                .append(" | sqlite_db=").append(fdInfo.sqlite)
                .append(" | files/other=").append(fdInfo.other).append("\n");

        // ---- SECTION 3: 30-SECOND TIMELINE ----
        sb.append("\n================ 3. 30-SECOND PROGRESSION TIMELINE ================\n");
        sb.append("Up(s) | JavaMB | NatMB | RssMB | BlkGC(cnt/ms) | Thr | FDs | CPU%  | Frm/Jnk/Frz | MaxFrm | Stage  | Stalls(cnt/max) | Screen\n");
        synchronized (timelineLock) {
            for (TimelineRow r : timeline) {
                sb.append(String.format(Locale.US,
                        "%5d | %3d/%3d| %5d | %5d | %5d/%7d | %3d | %3d | %5.1f | %4d/%3d/%2d | %6.1f | %-6s | %3d / %6dms | %s\n",
                        r.uptimeSec, r.javaUsedMB, r.javaMaxMB, r.nativeMB, r.rssMB,
                        r.blockGcCount, r.blockGcMs, r.threads, r.fds, r.cpuPct,
                        r.frames30s, r.jank30s, r.frozen30s, r.maxFrameMs30s, r.worstStage,
                        r.uiStalls30s, r.maxStallMs30s, r.screen));
            }
        }

        // ---- SECTION 4: HARDWARE FRAMEMETRICS ----
        sb.append("\n================ 4. HARDWARE FRAMEMETRICS BREAKDOWN ================\n");
        synchronized (metricsLock) {
            if (totalFrames == 0) {
                sb.append("(No FrameMetrics recorded yet)\n");
            } else {
                sb.append(String.format(Locale.US,
                        "AVG(ms): total=%.2f | delay=%.2f in=%.2f anim=%.2f layout=%.2f draw=%.2f sync=%.2f gpuCmd=%.2f swap=%.2f\n",
                        sumTotalMs / totalFrames, sumDelayMs / totalFrames, sumInputMs / totalFrames,
                        sumAnimMs / totalFrames, sumLayoutMs / totalFrames, sumDrawMs / totalFrames,
                        sumSyncMs / totalFrames, sumGpuCmdMs / totalFrames, sumSwapMs / totalFrames));
                sb.append(String.format(Locale.US,
                        "MAX(ms): total=%.1f | delay=%.1f in=%.1f anim=%.1f layout=%.1f draw=%.1f sync=%.1f gpuCmd=%.1f swap=%.1f\n",
                        maxTotalMs, maxDelayMs, maxInputMs, maxAnimMs, maxLayoutMs, maxDrawMs, maxSyncMs, maxGpuCmdMs, maxSwapMs));

                ArrayList<JankFrameRecord> sortedWorst = new ArrayList<>(worstFrames);
                Collections.sort(sortedWorst, (a, b) -> Double.compare(b.totalMs, a.totalMs));
                sb.append("\n--- Top ").append(sortedWorst.size()).append(" Worst Frames ---\n");
                for (JankFrameRecord r : sortedWorst) {
                    sb.append(r.formatLine()).append("\n");
                }

                sb.append("\n--- Most Recent ").append(Math.min(25, recentJankFrames.size())).append(" Janky Frames (>=40ms) ---\n");
                ArrayList<JankFrameRecord> recList = new ArrayList<>(recentJankFrames);
                int start = Math.max(0, recList.size() - 25);
                for (int i = start; i < recList.size(); i++) {
                    sb.append(recList.get(i).formatLine()).append("\n");
                }
            }
        }

        // ---- SECTION 5: UI THREAD STALLS & STACK HOTSPOTS ----
        sb.append("\n================ 5. UI THREAD STALLS & STACK TRACES ================\n");
        synchronized (stallLock) {
            if (stallHotspots.isEmpty()) {
                sb.append("(No main-thread stalls >=").append(STALL_THRESHOLD_MS).append("ms detected by watchdog)\n");
            } else {
                ArrayList<HotspotAgg> spots = new ArrayList<>(stallHotspots.values());
                Collections.sort(spots, (a, b) -> Long.compare(b.totalMs, a.totalMs));
                sb.append("--- Top Blocking Hotspots (ranked by total blocked ms) ---\n");
                for (int i = 0; i < Math.min(20, spots.size()); i++) {
                    HotspotAgg h = spots.get(i);
                    sb.append(String.format(Locale.US, "%2d) total=%6dms | count=%3d | max=%5dms | %s\n",
                            i + 1, h.totalMs, h.count, h.maxMs, h.signature));
                }

                sb.append("\n--- Recent UI Thread Stalls (latest ").append(Math.min(25, stallRecords.size())).append(") ---\n");
                ArrayList<StallRecord> recs = new ArrayList<>(stallRecords);
                int start = Math.max(0, recs.size() - 25);
                for (int i = start; i < recs.size(); i++) {
                    StallRecord sr = recs.get(i);
                    sb.append(String.format(Locale.US, "[%s] STALL %dms state=%s screen=%s\n",
                            sr.time, sr.durationMs, sr.threadState, sr.screen));
                    sb.append(sr.stackDump);
                    if (sr.lockContenders != null) {
                        sb.append("    Lock contenders (RUNNABLE during BLOCKED main):\n").append(sr.lockContenders);
                    }
                }
            }
        }

        // ---- SECTION 6: LIVE & LIFETIME CPU-HOG THREADS ----
        sb.append("\n================ 6. TOP CPU THREADS (500ms LIVE BURST + LIFETIME) ================\n");
        sb.append("Total OS Threads: ").append(osThreads).append(" (sampled ").append(cpuThreads.size()).append(")\n");
        sb.append("--- Top 20 by LIVE 500ms CPU Burst ---\n");
        for (int i = 0; i < Math.min(20, cpuThreads.size()); i++) {
            ThreadCpuInfo ti = cpuThreads.get(i);
            double burstPct = (ti.deltaTicks * 10.0 * 100.0) / 500.0;
            sb.append(String.format(Locale.US, "%2d) tid=%-6d state=%c burst=%5.1f%% (%3d ticks) | lifetime=%7d ticks | %s\n",
                    i + 1, ti.tid, ti.state, burstPct, ti.deltaTicks, ti.totalTicks, ti.name));
        }
        ArrayList<ThreadCpuInfo> byLife = new ArrayList<>(cpuThreads);
        Collections.sort(byLife, (a, b) -> Long.compare(b.totalTicks, a.totalTicks));
        sb.append("\n--- Top 20 by LIFETIME Cumulative CPU ---\n");
        for (int i = 0; i < Math.min(20, byLife.size()); i++) {
            ThreadCpuInfo ti = byLife.get(i);
            sb.append(String.format(Locale.US, "%2d) tid=%-6d state=%c lifetime=%7d ticks (~%.1fs CPU) | %s\n",
                    i + 1, ti.tid, ti.state, ti.totalTicks, ti.totalTicks / 100.0, ti.name));
        }

        // Live Java thread stacks (Main + active RUNNABLE / BLOCKED threads)
        sb.append("\n--- Live Java Thread Stacks (Main + Active Runnable/Blocked) ---\n");
        try {
            Thread mainThread = Looper.getMainLooper().getThread();
            Map<Thread, StackTraceElement[]> allStacks = Thread.getAllStackTraces();
            sb.append("Total Java Threads: ").append(allStacks.size()).append("\n");
            appendThreadStack(sb, mainThread, allStacks.get(mainThread), 20);
            int dumped = 0;
            for (Map.Entry<Thread, StackTraceElement[]> e : allStacks.entrySet()) {
                Thread th = e.getKey();
                if (th == mainThread || th == Thread.currentThread()) continue;
                Thread.State st = th.getState();
                if (st == Thread.State.RUNNABLE || st == Thread.State.BLOCKED) {
                    StackTraceElement[] frames = e.getValue();
                    if (frames != null && frames.length > 0) {
                        String top = frames[0].toString();
                        if (top.contains("nativePollOnce") || top.contains("epollWait")) continue;
                        appendThreadStack(sb, th, frames, 8);
                        if (++dumped >= 12) break;
                    }
                }
            }
        } catch (Throwable t) {
            sb.append("Stack dump error: ").append(t.getMessage()).append("\n");
        }

        // ---- SECTION 7: TELEGRAM & SILENTGRAM SUBSYSTEM / LEAK AUDIT ----
        sb.append("\n================ 7. SUBSYSTEM, CACHE & LEAK AUDIT ================\n");
        sb.append("Fragment Stack: ").append(uiSnapshot[0] != null ? uiSnapshot[0] : "(UI timed out)").append("\n");
        sb.append("Accounts: ").append(uiSnapshot[4] != null ? uiSnapshot[4] : "(UI timed out)").append("\n");
        sb.append("NotificationCenter[Global]: ").append(uiSnapshot[1] != null ? uiSnapshot[1] : "(UI timed out)").append("\n");
        sb.append("NotificationCenter[Acc#").append(account).append("]: ").append(uiSnapshot[2] != null ? uiSnapshot[2] : "(UI timed out)").append("\n");
        sb.append("AnimatedEmojiDrawable: ").append(uiSnapshot[3] != null ? uiSnapshot[3] : "(UI timed out)").append("\n");
        try {
            sb.append("ImageLoader: ").append(ImageLoader.getInstance().getLagProfilerSummary()).append("\n");
        } catch (Throwable t) {
            sb.append("ImageLoader: error ").append(t.getMessage()).append("\n");
        }
        try {
            sb.append("SilentAdsManager: ").append(SilentAdsManager.getInstance().getLagProfilerSummary()).append("\n");
        } catch (Throwable t) {
            sb.append("SilentAdsManager: error ").append(t.getMessage()).append("\n");
        }
        try {
            MessagesController mc = MessagesController.getInstance(account);
            sb.append("DialogsCount: allDialogs=").append(mc.allDialogs != null ? mc.allDialogs.size() : 0)
                    .append(" dialogs_dict=").append(mc.dialogs_dict != null ? mc.dialogs_dict.size() : 0)
                    .append(" filters=").append(mc.dialogFilters != null ? mc.dialogFilters.size() : 0).append("\n");
        } catch (Throwable ignored) {
        }
        try {
            sb.append("SilentProxyManager: proxies=").append(SharedConfig.proxyList != null ? SharedConfig.proxyList.size() : 0)
                    .append(" enabled=").append(SharedConfig.isProxyEnabled())
                    .append(" mode=").append(SilentProxyManager.getConnectionModeSummary()).append("\n");
        } catch (Throwable ignored) {
        }

        sb.append("\n--- Recent Screen / Back Transitions ---\n");
        synchronized (timelineLock) {
            for (String se : screenEvents) {
                sb.append(se).append("\n");
            }
        }

        // ---- SECTION 8: RECENT PROCESS LOGCAT ----
        sb.append("\n================ 8. RECENT APP LOGCAT (LAST 220 LINES) ================\n");
        sb.append(captureOwnLogcat(220));
        sb.append("\n=== END OF SILENTGRAM LAG REPORT ===\n");
        return sb.toString();
    }

    private static void appendThreadStack(StringBuilder sb, Thread t, StackTraceElement[] frames, int limit) {
        sb.append("[").append(t.getName()).append(" | state=").append(t.getState())
                .append(" | prio=").append(t.getPriority()).append("]\n");
        if (frames == null || frames.length == 0) {
            sb.append("  (no frames)\n");
            return;
        }
        for (int i = 0; i < Math.min(limit, frames.length); i++) {
            sb.append("  at ").append(frames[i].toString()).append("\n");
        }
    }

    private static String captureFragmentStackSummary() {
        try {
            LaunchActivity la = LaunchActivity.instance;
            if (la == null || la.actionBarLayout == null) {
                return "LaunchActivity=null";
            }
            List<BaseFragment> stack = la.actionBarLayout.getFragmentStack();
            StringBuilder sb = new StringBuilder();
            sb.append("depth=").append(stack != null ? stack.size() : 0).append(" [");
            if (stack != null) {
                for (int i = 0; i < stack.size(); i++) {
                    if (i > 0) sb.append(" -> ");
                    BaseFragment f = stack.get(i);
                    sb.append(f != null ? f.getClass().getSimpleName() : "null");
                }
            }
            sb.append("]");
            return sb.toString();
        } catch (Throwable t) {
            return "error: " + t.getMessage();
        }
    }

    private static String captureActivatedAccountsSummary() {
        int active = 0;
        for (int a = 0; a < UserConfig.MAX_ACCOUNT_COUNT; a++) {
            try {
                if (UserConfig.getInstance(a).isClientActivated()) {
                    active++;
                }
            } catch (Throwable ignored) {
            }
        }
        return "activated=" + active + " / MAX=" + UserConfig.MAX_ACCOUNT_COUNT;
    }

    private static List<ThreadCpuInfo> samplePerThreadCpu500ms() {
        Map<Integer, ThreadCpuInfo> before = readAllTaskCpu();
        try {
            Thread.sleep(500);
        } catch (InterruptedException ignored) {
        }
        Map<Integer, ThreadCpuInfo> after = readAllTaskCpu();
        ArrayList<ThreadCpuInfo> result = new ArrayList<>(after.size());
        for (ThreadCpuInfo cur : after.values()) {
            ThreadCpuInfo prev = before.get(cur.tid);
            cur.deltaTicks = prev != null ? Math.max(0, cur.totalTicks - prev.totalTicks) : 0;
            result.add(cur);
        }
        Collections.sort(result, (a, b) -> {
            int cmp = Long.compare(b.deltaTicks, a.deltaTicks);
            if (cmp != 0) return cmp;
            return Long.compare(b.totalTicks, a.totalTicks);
        });
        return result;
    }

    private static Map<Integer, ThreadCpuInfo> readAllTaskCpu() {
        HashMap<Integer, ThreadCpuInfo> map = new HashMap<>();
        File taskDir = new File("/proc/self/task");
        File[] children = taskDir.listFiles();
        if (children == null) {
            return map;
        }
        for (File f : children) {
            try {
                int tid = Integer.parseInt(f.getName());
                String line = readSingleLine(new File(f, "stat"));
                if (line == null) continue;
                int lp = line.indexOf('(');
                int rp = line.lastIndexOf(')');
                if (lp < 0 || rp <= lp || rp + 2 >= line.length()) continue;
                String name = line.substring(lp + 1, rp);
                String rest = line.substring(rp + 2);
                String[] parts = rest.split(" ");
                // parts[0]=state, parts[11]=utime, parts[12]=stime
                if (parts.length > 12) {
                    char state = parts[0].isEmpty() ? '?' : parts[0].charAt(0);
                    long utime = Long.parseLong(parts[11]);
                    long stime = Long.parseLong(parts[12]);
                    map.put(tid, new ThreadCpuInfo(tid, name, state, utime + stime));
                }
            } catch (Throwable ignored) {
            }
        }
        return map;
    }

    private static long readProcessCpuTicks() {
        try {
            String line = readSingleLine(new File("/proc/self/stat"));
            if (line == null) return -1;
            int rp = line.lastIndexOf(')');
            if (rp < 0 || rp + 2 >= line.length()) return -1;
            String[] parts = line.substring(rp + 2).split(" ");
            if (parts.length > 12) {
                return Long.parseLong(parts[11]) + Long.parseLong(parts[12]);
            }
        } catch (Throwable ignored) {
        }
        return -1;
    }

    private static long readRssMB() {
        try {
            String line = readSingleLine(new File("/proc/self/statm"));
            if (line != null) {
                String[] parts = line.trim().split("\\s+");
                if (parts.length >= 2) {
                    long pages = Long.parseLong(parts[1]);
                    return (pages * 4096L) / (1024L * 1024L);
                }
            }
        } catch (Throwable ignored) {
        }
        return 0;
    }

    private static int readOsThreadCount() {
        try {
            File[] list = new File("/proc/self/task").listFiles();
            if (list != null) {
                return list.length;
            }
        } catch (Throwable ignored) {
        }
        return Thread.activeCount();
    }

    private static int countOpenFds() {
        try {
            String[] list = new File("/proc/self/fd").list();
            if (list != null) {
                return list.length;
            }
        } catch (Throwable ignored) {
        }
        return -1;
    }

    private static final class FdBreakdown {
        int total, sockets, dmabuf, anonInode, pipes, sqlite, other;
    }

    private static FdBreakdown analyzeOpenFds() {
        FdBreakdown b = new FdBreakdown();
        try {
            File[] fds = new File("/proc/self/fd").listFiles();
            if (fds == null) return b;
            b.total = fds.length;
            for (File fd : fds) {
                try {
                    String target = Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP
                            ? android.system.Os.readlink(fd.getAbsolutePath())
                            : fd.getCanonicalPath();
                    if (target == null) target = "";
                    if (target.contains("socket:")) b.sockets++;
                    else if (target.contains("dmabuf") || target.contains("kgsl") || target.contains("mali") || target.contains("sync_file")) b.dmabuf++;
                    else if (target.contains("anon_inode:")) b.anonInode++;
                    else if (target.contains("pipe:")) b.pipes++;
                    else if (target.endsWith(".db") || target.contains(".db-")) b.sqlite++;
                    else b.other++;
                } catch (Throwable ignored) {
                    b.other++;
                }
            }
        } catch (Throwable ignored) {
        }
        return b;
    }

    private static String readProcStatusSummary() {
        StringBuilder sb = new StringBuilder();
        try (BufferedReader br = new BufferedReader(new FileReader("/proc/self/status"))) {
            String line;
            while ((line = br.readLine()) != null) {
                if (line.startsWith("VmRSS:") || line.startsWith("VmSize:")
                        || line.startsWith("VmSwap:") || line.startsWith("Threads:")) {
                    if (sb.length() > 0) sb.append(" | ");
                    sb.append(line.replaceAll("\\s+", " ").trim());
                }
            }
        } catch (Throwable ignored) {
        }
        return sb.length() > 0 ? sb.toString() : "unavailable";
    }

    private static String captureOwnLogcat(int maxLines) {
        java.lang.Process proc = null;
        try {
            int pid = Process.myPid();
            proc = new ProcessBuilder("logcat", "-d", "-v", "threadtime", "-t", String.valueOf(maxLines), "--pid=" + pid)
                    .redirectErrorStream(true)
                    .start();
            StringBuilder out = new StringBuilder(16 * 1024);
            try (BufferedReader br = new BufferedReader(new InputStreamReader(proc.getInputStream()))) {
                String line;
                int lines = 0;
                while ((line = br.readLine()) != null && lines < maxLines + 20) {
                    out.append(line).append("\n");
                    lines++;
                }
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                proc.waitFor(2, TimeUnit.SECONDS);
            }
            return out.length() > 0 ? out.toString() : "(empty logcat)\n";
        } catch (Throwable t) {
            return "(logcat unavailable: " + t.getMessage() + ")\n";
        } finally {
            if (proc != null) {
                try {
                    proc.destroy();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    private static String readSingleLine(File file) {
        try (BufferedReader br = new BufferedReader(new FileReader(file))) {
            return br.readLine();
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static long parseLongStat(String key) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) {
            return 0;
        }
        try {
            String v = Debug.getRuntimeStat(key);
            return v != null ? Long.parseLong(v.trim()) : 0;
        } catch (Throwable ignored) {
            return 0;
        }
    }

    private static long parseLongSafe(String val) {
        if (val == null) return 0;
        try {
            return Long.parseLong(val.trim());
        } catch (Throwable ignored) {
            return 0;
        }
    }

    private static String nowTimeStr() {
        synchronized (TIME_FMT) {
            return TIME_FMT.format(new Date());
        }
    }
}
