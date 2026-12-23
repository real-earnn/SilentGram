package org.telegram.messenger;

import android.content.Context;

import com.google.android.gms.ads.AdListener;
import com.google.android.gms.ads.AdLoader;
import com.google.android.gms.ads.AdRequest;
import com.google.android.gms.ads.LoadAdError;
import com.google.android.gms.ads.MobileAds;
import com.google.android.gms.ads.VideoOptions;
import com.google.android.gms.ads.nativead.NativeAd;
import com.google.android.gms.ads.nativead.NativeAdOptions;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.Iterator;
import java.util.Locale;

/**
 * SilentGram: Google AdMob Native Advanced Ads Manager.
 *
 * Compliant with Google AdMob Native Ads & Google Play policies:
 * - Uses official NativeAdView with explicit AdChoices placement (TOP_RIGHT)
 *   and muted video start via NativeAdOptions.
 * - Enforces AdMob's 1-hour native ad freshness policy (auto-destroys cached
 *   ads older than 50 minutes before displaying).
 * - Initializes MobileAds off the main UI thread (ANR-free).
 * - Placements:
 *   1. Broadcast channels (non-admin, non-Premium only)
 *   2. Bot chats top strip (non-Premium only)
 *   3. News feed (both Premium and non-Premium users)
 */
public class SilentAdsManager {

    /** AdMob App ID (app "SilentGram"). Also in AndroidManifest.xml. */
    public static final String APP_ID = "ca-app-pub-1165992668251695~5605857807";
    /** Google's official demo App ID (developers.google.com/admob/android/test-ads). */
    public static final String TEST_APP_ID = "ca-app-pub-3940256099942544~3347511713";
    /** Native Advanced ad unit ID. */
    public static final String NATIVE_AD_UNIT_ID = "ca-app-pub-1165992668251695/5644320599";
    /** Google's official demo Native ad unit (developers.google.com/admob/android/test-ads). */
    public static final String TEST_NATIVE_AD_UNIT_ID = "ca-app-pub-3940256099942544/2247696110";

    /**
     * Production AdMob mode: uses the real App ID (also set in AndroidManifest.xml)
     * and real Native ad unit ID. For safe testing, add the test version in AdMob
     * Console -> Settings -> Test apps (Test mode ON) so Google serves safe test ads
     * automatically without code changes.
     */
    public static final boolean USE_TEST_ADS = false;

    /** AdMob native ads expire after 60 minutes; purge cached ads after 50 minutes to stay strictly fresh. */
    private static final long AD_CACHE_TTL_MS = 50L * 60L * 1000L;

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

    /** The App ID actually used (test ID while USE_TEST_ADS; mirrors the manifest). */
    public static String getActiveAppId() {
        return USE_TEST_ADS ? TEST_APP_ID : APP_ID;
    }

    /** The ad unit actually used for loads (test unit while USE_TEST_ADS). */
    public static String getActiveAdUnitId() {
        return USE_TEST_ADS ? TEST_NATIVE_AD_UNIT_ID : NATIVE_AD_UNIT_ID;
    }

    public static boolean isTestMode() {
        return USE_TEST_ADS;
    }

    /** How many native ads to request in one background refill. */
    private static final int REFILL_COUNT = 3;
    /** Max ads kept pooled. */
    private static final int POOL_MAX = 5;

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

    /** Last load outcome, human readable, for the debug report. */
    private String lastLoadState = "not started";
    private String lastLoadError;
    private long lastLoadAtMs;
    private int loadAttempts;

    /** Last ad actually shown (bound to a view), for the debug report. */
    private String lastShownPlacement;
    private String lastShownDialog;
    private long lastShownAtMs;

    private final ArrayList<PooledAd> pool = new ArrayList<>();
    private boolean loadInFlight;
    private long lastLoadFailedAtMs;
    private final ArrayList<Runnable> poolListeners = new ArrayList<>();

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

    /** Initialize the Mobile Ads SDK lazily on demand (skipped for Premium users on channels/bots). */
    public void initialize(Context context) {
        initializeInternal(context, false);
    }

    /** Initialize the Mobile Ads SDK for the News feed (shown to both Premium and free users). */
    public void initializeForNews(Context context) {
        initializeInternal(context, true);
    }

    private void initializeInternal(Context context, boolean allowPremium) {
        if (initStarted || context == null || (!allowPremium && isCurrentUserPremium())) {
            return;
        }
        initStarted = true;
        final Context appContext = context.getApplicationContext() != null ? context.getApplicationContext() : context;
        Utilities.globalQueue.postRunnable(() -> {
            try {
                MobileAds.initialize(appContext, status -> {
                    initialized = true;
                    FileLog.d("SilentAds: MobileAds initialized (allowPremium=" + allowPremium + ")");
                    ensureLoadedInternal(allowPremium);
                });
            } catch (Throwable e) {
                initError = String.valueOf(e.getMessage());
                FileLog.e("SilentAds: MobileAds.initialize failed", e);
            }
        });
    }

    public boolean isInitialized() {
        return initialized;
    }

    public String getInitError() {
        return initError;
    }

    /** Remove and destroy any cached NativeAds older than AD_CACHE_TTL_MS (AdMob 1-hour expiry rule). */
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
                if (item != null && item.ad != null) {
                    try {
                        item.ad.destroy();
                    } catch (Throwable ignored) {
                    }
                }
            }
        }
    }

    /**
     * Take one loaded ad from the pool for Channels/Bots, or null when the pool
     * is empty or the user is Telegram Premium.
     */
    public synchronized NativeAd takeAd() {
        if (isCurrentUserPremium()) {
            return null;
        }
        return takeAdInternal(false);
    }

    /**
     * Take one loaded ad from the pool for the News feed (shown to ALL users,
     * both Premium and non-Premium). The caller owns the returned NativeAd and
     * must destroy() it when done.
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

    /** Start a background refill when the pool is low (skipped for Premium on channels/bots). */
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
            AndroidUtilities.runOnUIThread(() -> initializeInternal(ApplicationLoader.applicationContext, allowPremium), 1200);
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
        AndroidUtilities.runOnUIThread(this::executeEnsureLoaded, 1200);
    }

    private synchronized void executeEnsureLoaded() {
        boolean allowPremium = refillAllowPremium;
        refillScheduled = false;
        refillAllowPremium = false;
        purgeExpiredLocked();
        if ((!allowPremium && isCurrentUserPremium()) || !initialized || loadInFlight || pool.size() >= 2) {
            return;
        }
        if (lastLoadFailedAtMs > 0 && System.currentTimeMillis() - lastLoadFailedAtMs < 30000) {
            return;
        }
        Context context = ApplicationLoader.applicationContext;
        if (context == null) {
            return;
        }
        loadInFlight = true;
        loadAttempts++;
        lastLoadState = "loading";
        try {
            VideoOptions videoOptions = new VideoOptions.Builder()
                    .setStartMuted(true)
                    .build();
            NativeAdOptions nativeAdOptions = new NativeAdOptions.Builder()
                    .setAdChoicesPlacement(NativeAdOptions.ADCHOICES_TOP_RIGHT)
                    .setVideoOptions(videoOptions)
                    .build();
            AdLoader loader = new AdLoader.Builder(context, getActiveAdUnitId())
                    .withNativeAdOptions(nativeAdOptions)
                    .forNativeAd(ad -> {
                        synchronized (SilentAdsManager.this) {
                            purgeExpiredLocked();
                            if (pool.size() < POOL_MAX) {
                                pool.add(new PooledAd(ad, System.currentTimeMillis()));
                            } else {
                                ad.destroy();
                            }
                        }
                        onAdLoaded();
                    })
                    .withAdListener(new AdListener() {
                        @Override
                        public void onAdFailedToLoad(LoadAdError error) {
                            synchronized (SilentAdsManager.this) {
                                loadInFlight = false;
                                lastLoadAtMs = System.currentTimeMillis();
                                lastLoadFailedAtMs = lastLoadAtMs;
                                lastLoadError = error == null ? "unknown" : ("code " + error.getCode() + ": " + error.getMessage());
                                lastLoadState = "failed (" + lastLoadError + ")";
                            }
                            FileLog.d("SilentAds: load failed: " + lastLoadError);
                            notifyPoolListeners();
                        }
                    })
                    .build();
            loader.loadAds(new AdRequest.Builder().build(), REFILL_COUNT);
        } catch (Throwable e) {
            loadInFlight = false;
            lastLoadError = String.valueOf(e.getMessage());
            lastLoadState = "failed (exception: " + lastLoadError + ")";
            FileLog.e("SilentAds: loadAds threw", e);
        }
    }

    private void onAdLoaded() {
        synchronized (this) {
            loadInFlight = false;
            lastLoadAtMs = System.currentTimeMillis();
            lastLoadError = null;
            lastLoadState = "loaded (pool " + pool.size() + ")";
        }
        FileLog.d("SilentAds: native ad loaded, pool=" + pool.size());
        notifyPoolListeners();
    }

    /** Called when a native ad is bound to a view and becomes visible. */
    public synchronized void recordShown(String placement, String dialogLabel) {
        lastShownPlacement = placement;
        lastShownDialog = dialogLabel == null ? "" : dialogLabel;
        lastShownAtMs = System.currentTimeMillis();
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
        return "initStarted=" + initStarted
                + " initialized=" + initialized
                + " pool=" + pool.size()
                + " loadInFlight=" + loadInFlight
                + " loadAttempts=" + loadAttempts
                + " listeners=" + listeners
                + " testMode=" + USE_TEST_ADS
                + " state=" + lastLoadState
                + (lastLoadError != null ? " err=" + lastLoadError : "")
                + (lastShownPlacement != null ? " lastShown=" + lastShownPlacement : "");
    }
}
