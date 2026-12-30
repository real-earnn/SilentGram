package org.telegram.messenger;

import android.content.Context;

import androidx.annotation.NonNull;

import com.yandex.mobile.ads.common.AdRequest;
import com.yandex.mobile.ads.common.AdRequestError;
import com.yandex.mobile.ads.common.AdTheme;
import com.yandex.mobile.ads.common.YandexAds;
import com.yandex.mobile.ads.nativeads.NativeAd;
import com.yandex.mobile.ads.nativeads.NativeAdLoadListener;
import com.yandex.mobile.ads.nativeads.NativeAdLoader;
import com.yandex.mobile.ads.nativeads.NativeAdOptions;

import org.telegram.ui.ActionBar.Theme;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.Iterator;
import java.util.Locale;

/**
 * SilentGram: Yandex Mobile Ads SDK 8.8.1 Manager.
 *
 * Compliant with Yandex Advertising Network & Google Play policies:
 * - All Yandex SDK calls execute strictly on the main UI thread.
 * - Starts video ads muted via YandexAds.getAdVolumeController().setMuted(true).
 * - Disables location tracking via YandexAds.setLocationTracking(false).
 * - Keeps cached NativeAds fresh (auto-purges entries older than 45 minutes).
 * - Placements:
 *   1. Broadcast channels (non-admin, non-Premium only) -> Native ad (R-M-20772559-1)
 *   2. Bot chats top strip (non-Premium only) -> Sticky Banner ad (R-M-20772559-2)
 *   3. News feed (BOTH Premium and non-Premium users) -> Native ad (R-M-20772559-1)
 */
public class SilentAdsManager {

    /** Yandex Advertising Network App ID for SilentGram (com.silentgram.org). */
    public static final String APP_ID = "20772559";
    /** Production Custom Native Ad Unit ID (text, images, media banners, muted video). */
    public static final String NATIVE_AD_UNIT_ID = "R-M-20772559-1";
    /** Production Banner Ad Unit ID (compact adaptive sticky strip for bot chats). */
    public static final String BANNER_AD_UNIT_ID = "R-M-20772559-2";

    /** Official Yandex demo ad unit IDs (used only during developer Demo Ads testing). */
    public static final String TEST_NATIVE_AD_UNIT_ID = "demo-native-app-yandex";
    public static final String TEST_NATIVE_VIDEO_AD_UNIT_ID = "demo-native-video-yandex";
    public static final String TEST_BANNER_AD_UNIT_ID = "demo-banner-yandex";

    /**
     * Production Yandex mode: uses real Ad Unit IDs by default for all users.
     * Developers can toggle sessionDemoMode (in-memory only, resets on app restart)
     * from Debug Report to visually test layout with guaranteed-fill Yandex demo creatives.
     */
    public static final boolean USE_TEST_ADS = false;

    public static final int DEMO_MODE_OFF = 0;
    public static final int DEMO_MODE_STANDARD = 1;
    public static final int DEMO_MODE_VIDEO = 2;

    private static volatile int sessionDemoMode = DEMO_MODE_OFF;

    /** Keep pooled native ads strictly fresh (45 minutes TTL). */
    private static final long AD_CACHE_TTL_MS = 45L * 60L * 1000L;

    /** How many native ads to request per bulk refill. */
    private static final int REFILL_COUNT = 3;
    /** Max native ads kept pooled. */
    private static final int POOL_MAX = 5;

    private static final class PooledAd {
        final NativeAd ad;
        final long loadedAtMs;

        PooledAd(NativeAd ad, long loadedAtMs) {
            this.ad = ad;
            this.loadedAtMs = loadedAtMs;
        }

        boolean isExpired(long nowMs) {
            return nowMs - loadedAtMs >= AD_CACHE_TTL_MS;
        }
    }

    public static String getActiveAppId() {
        return APP_ID;
    }

    public static int getSessionDemoMode() {
        return sessionDemoMode;
    }

    public static String getModeLabel() {
        if (sessionDemoMode == DEMO_MODE_VIDEO) {
            return "DEMO VIDEO (session only)";
        }
        if (USE_TEST_ADS || sessionDemoMode == DEMO_MODE_STANDARD) {
            return "DEMO IMAGE (session only)";
        }
        return "PRODUCTION";
    }

    public static String getActiveAdUnitId() {
        if (sessionDemoMode == DEMO_MODE_VIDEO) {
            return TEST_NATIVE_VIDEO_AD_UNIT_ID;
        }
        if (USE_TEST_ADS || sessionDemoMode == DEMO_MODE_STANDARD) {
            return TEST_NATIVE_AD_UNIT_ID;
        }
        return NATIVE_AD_UNIT_ID;
    }

    public static String getActiveBannerAdUnitId() {
        return (USE_TEST_ADS || sessionDemoMode != DEMO_MODE_OFF) ? TEST_BANNER_AD_UNIT_ID : BANNER_AD_UNIT_ID;
    }

    public static boolean isTestMode() {
        return USE_TEST_ADS || sessionDemoMode != DEMO_MODE_OFF;
    }

    /**
     * Cycle session-only demo mode: OFF (Production) -> DEMO IMAGE -> DEMO VIDEO -> OFF.
     * Resets automatically to PRODUCTION on app restart. Clears cached pool and reloads immediately.
     */
    public static int cycleSessionDemoMode() {
        int next = (sessionDemoMode + 1) % 3;
        sessionDemoMode = next;
        SilentAdsManager mgr = getInstance();
        mgr.resetAndReloadForModeSwitch();
        return next;
    }

    private int loadGeneration;

    private void resetAndReloadForModeSwitch() {
        synchronized (this) {
            pool.clear();
            loadInFlight = false;
            refillScheduled = false;
            lastLoadFailedAtMs = 0;
            lastLoadError = null;
            loadGeneration++;
            lastLoadState = "reloading (" + getModeLabel() + ")";
        }
        AndroidUtilities.runOnUIThread(() -> {
            try {
                if (nativeAdLoader != null) {
                    nativeAdLoader.cancelLoading();
                }
            } catch (Throwable ignored) {
            }
            // Yandex SDK 8.8.1 cancelLoading() permanently cancels the loader's internal
            // CoroutineScope, so we MUST discard and recreate NativeAdLoader on next load.
            nativeAdLoader = null;
            ensureLoadedForNews();
        });
    }

    public static String getSdkVersion() {
        try {
            return YandexAds.getLibraryVersion();
        } catch (Throwable ignored) {
            return "8.8.1";
        }
    }

    public static AdRequest buildAdRequest(String adUnitId) {
        AdRequest.Builder builder = new AdRequest.Builder(adUnitId);
        try {
            builder.setPreferredTheme(Theme.isCurrentThemeDark() ? AdTheme.DARK : AdTheme.LIGHT);
        } catch (Throwable ignored) {
        }
        return builder.build();
    }

    public static void showDebugPanel(Context context) {
        if (context == null) {
            return;
        }
        AndroidUtilities.runOnUIThread(() -> {
            try {
                YandexAds.showDebugPanel(context);
            } catch (Throwable e) {
                FileLog.e("SilentAds: showDebugPanel failed", e);
            }
        });
    }

    private static SilentAdsManager instance;

    public static synchronized SilentAdsManager getInstance() {
        if (instance == null) {
            instance = new SilentAdsManager();
        }
        return instance;
    }

    private boolean initStarted;
    private boolean initialized;
    private String initError;

    /** Strong reference to the Yandex native ad loader (required by Yandex SDK docs). */
    private NativeAdLoader nativeAdLoader;

    /** Last native load outcome, human readable, for the debug report. */
    private String lastLoadState = "not started";
    private String lastLoadError;
    private long lastLoadAtMs;
    private int loadAttempts;

    /** Last banner load outcome (bot top strip), for the debug report. */
    private String lastBannerState = "not loaded";

    /** Last ad actually shown (bound to a view), for the debug report. */
    private String lastShownPlacement;
    private String lastShownDialog;
    private long lastShownAtMs;

    private final ArrayList<PooledAd> pool = new ArrayList<>();
    private boolean loadInFlight;
    private long lastLoadFailedAtMs;
    private final ArrayList<Runnable> poolListeners = new ArrayList<>();
    private final ArrayList<Runnable> initCallbacks = new ArrayList<>();

    private SilentAdsManager() {
    }

    /** True if the active account is Telegram Premium (no channel/bot ads are shown). */
    private static boolean isCurrentUserPremium() {
        try {
            return UserConfig.getInstance(UserConfig.selectedAccount).isPremium();
        } catch (Throwable ignored) {
            return false;
        }
    }

    /** Initialize Yandex Mobile Ads SDK lazily on demand (skipped for Premium on channels/bots). */
    public void initialize(Context context) {
        initializeInternal(context, false, null);
    }

    /** Initialize Yandex Mobile Ads SDK for the News feed (shown to both Premium and free users). */
    public void initializeForNews(Context context) {
        initializeInternal(context, true, null);
    }

    /** Ensure SDK is initialized and invoke onReady on the main thread once ready (used by BannerAdView). */
    public void runWhenInitialized(Context context, boolean allowPremium, Runnable onReady) {
        if (!allowPremium && isCurrentUserPremium()) {
            return;
        }
        boolean alreadyReady;
        synchronized (this) {
            alreadyReady = initialized;
            if (!alreadyReady && onReady != null && !initCallbacks.contains(onReady)) {
                initCallbacks.add(onReady);
            }
        }
        if (alreadyReady) {
            if (onReady != null) {
                AndroidUtilities.runOnUIThread(onReady);
            }
            return;
        }
        initializeInternal(context != null ? context : ApplicationLoader.applicationContext, allowPremium, null);
    }

    private void initializeInternal(Context context, boolean allowPremium, Runnable extraCallback) {
        if (context == null || (!allowPremium && isCurrentUserPremium())) {
            return;
        }
        boolean shouldStart = false;
        synchronized (this) {
            if (extraCallback != null && !initCallbacks.contains(extraCallback)) {
                initCallbacks.add(extraCallback);
            }
            if (initialized) {
                flushInitCallbacksLocked();
                return;
            }
            if (!initStarted) {
                initStarted = true;
                shouldStart = true;
            }
        }
        if (!shouldStart) {
            return;
        }
        final Context appContext = context.getApplicationContext() != null ? context.getApplicationContext() : context;
        // Yandex Mobile Ads SDK 8 requires all SDK calls on the main UI thread.
        AndroidUtilities.runOnUIThread(() -> {
            try {
                YandexAds.setLocationTracking(false);
                YandexAds.getAdVolumeController().setMuted(true);
                YandexAds.initialize(appContext, () -> {
                    synchronized (SilentAdsManager.this) {
                        initialized = true;
                        initError = null;
                        flushInitCallbacksLocked();
                    }
                    FileLog.d("SilentAds: YandexAds v" + getSdkVersion() + " initialized (allowPremium=" + allowPremium + ")");
                    ensureLoadedInternal(allowPremium);
                });
            } catch (Throwable e) {
                synchronized (SilentAdsManager.this) {
                    initError = String.valueOf(e.getMessage());
                    initStarted = false;
                }
                FileLog.e("SilentAds: YandexAds.initialize failed", e);
            }
        });
    }

    private void flushInitCallbacksLocked() {
        if (initCallbacks.isEmpty()) {
            return;
        }
        ArrayList<Runnable> copy = new ArrayList<>(initCallbacks);
        initCallbacks.clear();
        for (Runnable r : copy) {
            AndroidUtilities.runOnUIThread(r);
        }
    }

    public synchronized boolean isInitialized() {
        return initialized;
    }

    public synchronized String getInitError() {
        return initError;
    }

    /** Remove any cached NativeAds older than AD_CACHE_TTL_MS. */
    private synchronized void purgeExpiredLocked() {
        if (pool.isEmpty()) {
            return;
        }
        long now = System.currentTimeMillis();
        Iterator<PooledAd> it = pool.iterator();
        while (it.hasNext()) {
            PooledAd item = it.next();
            if (item == null || item.ad == null || item.isExpired(now)) {
                it.remove();
            }
        }
    }

    /**
     * Take one loaded NativeAd from the pool for Channels, or null when the pool
     * is empty or the user is Telegram Premium.
     */
    public synchronized NativeAd takeAd() {
        if (isCurrentUserPremium()) {
            return null;
        }
        return takeAdInternal(false);
    }

    /**
     * Take one loaded NativeAd from the pool for the News feed (shown to ALL users,
     * both Premium and non-Premium).
     */
    public synchronized NativeAd takeAdForNews() {
        return takeAdInternal(true);
    }

    private synchronized NativeAd takeAdInternal(boolean allowPremium) {
        purgeExpiredLocked();
        NativeAd ad = null;
        if (!pool.isEmpty()) {
            PooledAd pooled = pool.remove(pool.size() - 1);
            if (pooled != null) {
                ad = pooled.ad;
            }
        }
        if (pool.size() < 2) {
            ensureLoadedInternal(allowPremium);
        }
        return ad;
    }

    public synchronized int getPoolSize() {
        purgeExpiredLocked();
        return pool.size();
    }

    private boolean refillScheduled;
    private boolean refillAllowPremium;

    /** Start a background refill when the pool is low (skipped for Premium on channels). */
    public synchronized void ensureLoaded() {
        ensureLoadedInternal(false);
    }

    /** Start a background refill for the News feed (runs for both Premium and free users). */
    public synchronized void ensureLoadedForNews() {
        ensureLoadedInternal(true);
    }

    private synchronized void ensureLoadedInternal(boolean allowPremium) {
        if (!allowPremium && isCurrentUserPremium()) {
            return;
        }
        purgeExpiredLocked();
        if (!initStarted && ApplicationLoader.applicationContext != null) {
            AndroidUtilities.runOnUIThread(() -> initializeInternal(ApplicationLoader.applicationContext, allowPremium, null), 600);
            return;
        }
        if (allowPremium) {
            refillAllowPremium = true;
        }
        if (!initialized || loadInFlight || refillScheduled || pool.size() >= 2) {
            return;
        }
        // Backoff: a persistently failing load must not retry in a tight loop.
        if (lastLoadFailedAtMs > 0 && System.currentTimeMillis() - lastLoadFailedAtMs < 30000) {
            return;
        }
        refillScheduled = true;
        AndroidUtilities.runOnUIThread(this::executeEnsureLoaded, 600);
    }

    private void executeEnsureLoaded() {
        final boolean allowPremium;
        final int gen;
        synchronized (this) {
            allowPremium = refillAllowPremium;
            refillScheduled = false;
            refillAllowPremium = false;
            purgeExpiredLocked();
            if ((!allowPremium && isCurrentUserPremium()) || !initialized || loadInFlight || pool.size() >= 2) {
                return;
            }
            if (lastLoadFailedAtMs > 0 && System.currentTimeMillis() - lastLoadFailedAtMs < 30000) {
                return;
            }
            loadInFlight = true;
            loadAttempts++;
            gen = ++loadGeneration;
            lastLoadState = "loading";
        }

        Context context = ApplicationLoader.applicationContext;
        if (context == null) {
            synchronized (this) {
                if (loadGeneration == gen) {
                    loadInFlight = false;
                }
            }
            return;
        }

        // Watchdog: if Yandex SDK ever drops a callback silently, recover after 15s
        // instead of leaving loadInFlight stuck forever.
        AndroidUtilities.runOnUIThread(() -> {
            boolean timedOut = false;
            synchronized (SilentAdsManager.this) {
                if (loadInFlight && loadGeneration == gen) {
                    loadInFlight = false;
                    lastLoadAtMs = System.currentTimeMillis();
                    lastLoadError = "load timeout (15s)";
                    lastLoadState = "timeout (retrying)";
                    timedOut = true;
                }
            }
            if (timedOut) {
                nativeAdLoader = null;
                FileLog.d("SilentAds: Yandex native load timed out after 15s — resetting loader");
                ensureLoadedInternal(allowPremium);
            }
        }, 15000);

        try {
            if (nativeAdLoader == null) {
                nativeAdLoader = new NativeAdLoader(context);
            }
            AdRequest request = buildAdRequest(getActiveAdUnitId());
            // shouldLoadImagesAutomatically = true ensures icons/images are ready before bind.
            NativeAdOptions options = new NativeAdOptions(true);
            nativeAdLoader.loadAd(request, options, new NativeAdLoadListener() {
                @Override
                public void onAdLoaded(@NonNull NativeAd nativeAd) {
                    int poolSize;
                    long now = System.currentTimeMillis();
                    synchronized (SilentAdsManager.this) {
                        if (loadGeneration != gen) {
                            return;
                        }
                        loadInFlight = false;
                        lastLoadAtMs = now;
                        purgeExpiredLocked();
                        if (pool.size() < POOL_MAX) {
                            pool.add(new PooledAd(nativeAd, now));
                        }
                        poolSize = pool.size();
                        lastLoadError = null;
                        lastLoadState = "loaded (pool " + poolSize + ")";
                    }
                    FileLog.d("SilentAds: Yandex native loaded pool=" + poolSize);
                    notifyPoolListeners();
                    if (poolSize < 2) {
                        AndroidUtilities.runOnUIThread(() -> ensureLoadedInternal(allowPremium), 1500);
                    }
                }

                @Override
                public void onAdFailedToLoad(@NonNull AdRequestError error) {
                    synchronized (SilentAdsManager.this) {
                        if (loadGeneration != gen) {
                            return;
                        }
                        loadInFlight = false;
                        lastLoadAtMs = System.currentTimeMillis();
                        lastLoadFailedAtMs = lastLoadAtMs;
                        lastLoadError = "code " + error.getCode() + ": " + error.getDescription();
                        lastLoadState = "failed (" + lastLoadError + ")";
                    }
                    FileLog.d("SilentAds: Yandex native load failed: " + lastLoadError);
                    notifyPoolListeners();
                }
            });
        } catch (Throwable e) {
            synchronized (this) {
                if (loadGeneration == gen) {
                    loadInFlight = false;
                    lastLoadFailedAtMs = System.currentTimeMillis();
                    lastLoadError = String.valueOf(e.getMessage());
                    lastLoadState = "failed (exception: " + lastLoadError + ")";
                }
            }
            nativeAdLoader = null;
            FileLog.e("SilentAds: Yandex native loadAd threw", e);
        }
    }

    /** Record banner load status (bot top strip) for diagnostics. */
    public synchronized void recordBannerStatus(boolean success, String detail) {
        if (success) {
            lastBannerState = "loaded @ " + formatTime(System.currentTimeMillis());
        } else {
            lastBannerState = "failed (" + (detail == null ? "unknown" : detail) + ") @ " + formatTime(System.currentTimeMillis());
        }
    }

    public synchronized String getLastBannerState() {
        return lastBannerState;
    }

    /** Called when an ad is bound to a view and becomes visible. */
    public synchronized void recordShown(String placement, String dialogLabel) {
        lastShownPlacement = placement;
        lastShownDialog = dialogLabel == null ? "" : dialogLabel;
        if (lastShownDialog.length() > 100) {
            lastShownDialog = lastShownDialog.substring(0, 100);
        }
        lastShownAtMs = System.currentTimeMillis();
    }

    public void addPoolListener(Runnable listener) {
        if (listener == null) {
            return;
        }
        synchronized (poolListeners) {
            if (!poolListeners.contains(listener)) {
                poolListeners.add(listener);
            }
        }
    }

    public void removePoolListener(Runnable listener) {
        synchronized (poolListeners) {
            poolListeners.remove(listener);
        }
    }

    private void notifyPoolListeners() {
        ArrayList<Runnable> copy;
        synchronized (poolListeners) {
            copy = new ArrayList<>(poolListeners);
        }
        for (Runnable r : copy) {
            try {
                AndroidUtilities.runOnUIThread(r);
            } catch (Throwable e) {
                FileLog.e(e);
            }
        }
    }

    // ---- Debug report state (all plain strings, no secrets) ----

    public synchronized String getLastLoadState() {
        return lastLoadState;
    }

    public synchronized String getLastLoadError() {
        return lastLoadError;
    }

    public synchronized long getLastLoadAtMs() {
        return lastLoadAtMs;
    }

    public synchronized int getLoadAttempts() {
        return loadAttempts;
    }

    public synchronized String getLastShownPlacement() {
        return lastShownPlacement;
    }

    public synchronized String getLastShownDialog() {
        return lastShownDialog;
    }

    public synchronized long getLastShownAtMs() {
        return lastShownAtMs;
    }

    public static String formatTime(long ms) {
        if (ms <= 0) {
            return "never";
        }
        return new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(new Date(ms));
    }

    public synchronized String getLagProfilerSummary() {
        int listeners;
        synchronized (poolListeners) {
            listeners = poolListeners.size();
        }
        return "sdk=Yandex(" + getSdkVersion() + ")"
                + " initStarted=" + initStarted
                + " initialized=" + initialized
                + " pool=" + pool.size()
                + " loadInFlight=" + loadInFlight
                + " loadAttempts=" + loadAttempts
                + " listeners=" + listeners
                + " testMode=" + USE_TEST_ADS
                + " native=" + lastLoadState
                + " banner=" + lastBannerState
                + (lastLoadError != null ? " err=" + lastLoadError : "")
                + (lastShownPlacement != null ? " lastShown=" + lastShownPlacement : "");
    }
}
