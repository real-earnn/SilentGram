package org.telegram.messenger;

import android.content.Context;

import com.startapp.sdk.ads.nativead.NativeAdDetails;
import com.startapp.sdk.ads.nativead.NativeAdPreferences;
import com.startapp.sdk.ads.nativead.StartAppNativeAd;
import com.startapp.sdk.adsbase.Ad;
import com.startapp.sdk.adsbase.StartAppAd;
import com.startapp.sdk.adsbase.StartAppSDK;
import com.startapp.sdk.adsbase.adlisteners.AdEventListener;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.Locale;

/**
 * SilentGram: Start.io (StartApp) Native Ads Manager (App ID: 211800205).
 *
 * AdMob has been completely removed. Only clean inline Native Ads are loaded and
 * rendered inside Telegram-styled cards; Splash Ads, Return Ads, and Auto-Interstitials
 * are explicitly disabled so users never see intrusive full-screen popups.
 *
 * Placements:
 * - Broadcast channels (non-admin, non-Premium users only).
 * - Bot chats top strip (non-Premium users only).
 * - News feed tab (ALL users — both Premium and free — compact cards + occasional featured media card).
 */
public class SilentAdsManager {

    /** Production Start.io App ID (paired with AndroidManifest.xml). */
    public static final String APP_ID = "211800205";
    public static final boolean USE_TEST_ADS = false;

    public static String getActiveAppId() {
        return APP_ID;
    }

    public static String getSdkVersion() {
        try {
            return StartAppSDK.getVersion();
        } catch (Throwable ignored) {
            return "5.5.2";
        }
    }

    public static boolean isTestMode() {
        return USE_TEST_ADS;
    }

    /** How many native ads to request in one background refill. */
    private static final int REFILL_COUNT = 3;
    /** Max ads kept pooled in memory. */
    private static final int POOL_MAX = 6;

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

    private String lastLoadState = "not started";
    private String lastLoadError;
    private long lastLoadAtMs;
    private int loadAttempts;

    private String lastShownPlacement;
    private String lastShownDialog;
    private long lastShownAtMs;

    private final ArrayList<NativeAdDetails> pool = new ArrayList<>();
    private boolean loadInFlight;
    private long lastLoadFailedAtMs;
    private final ArrayList<Runnable> poolListeners = new ArrayList<>();
    private boolean refillScheduled;
    private boolean refillAllowPremium;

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

    /** Initialize Start.io lazily on demand (skipped for Premium users on channels/bots). */
    public void initialize(Context context) {
        initializeInternal(context, false);
    }

    /** Initialize Start.io for the News feed (shown to both Premium and free users). */
    public void initializeForNews(Context context) {
        initializeInternal(context, true);
    }

    private void initializeInternal(Context context, boolean allowPremium) {
        if (initStarted || context == null || (!allowPremium && isCurrentUserPremium())) {
            return;
        }
        initStarted = true;
        try {
            Context appContext = context.getApplicationContext() != null ? context.getApplicationContext() : context;
            StartAppSDK.initParams(appContext, APP_ID)
                    .setReturnAdsEnabled(false)
                    .setCallback(() -> {
                        initialized = true;
                        FileLog.d("SilentAds: Start.io SDK initialized (appId=" + APP_ID + ", allowPremium=" + allowPremium + ")");
                        ensureLoadedInternal(allowPremium);
                    })
                    .init();
            StartAppSDK.enableReturnAds(false);
            StartAppSDK.setTestAdsEnabled(USE_TEST_ADS);
            StartAppAd.disableSplash();
            StartAppAd.disableAutoInterstitial();
            // Safety fallback: if callback fires synchronously or doesn't fire on cached config,
            // mark initialized after a brief delay so native requests still proceed.
            AndroidUtilities.runOnUIThread(() -> {
                if (!initialized && initError == null) {
                    initialized = true;
                    ensureLoadedInternal(allowPremium);
                }
            }, 1500);
        } catch (Throwable e) {
            initError = String.valueOf(e.getMessage());
            FileLog.e("SilentAds: Start.io init failed", e);
        }
    }

    public boolean isInitialized() {
        return initialized;
    }

    public String getInitError() {
        return initError;
    }

    /** Take one loaded Start.io NativeAdDetails for Channels/Bots (null for Premium or empty pool). */
    public synchronized NativeAdDetails takeAd() {
        if (isCurrentUserPremium()) {
            return null;
        }
        return takeAdInternal(false);
    }

    /** Take one loaded Start.io NativeAdDetails for the News feed (both Premium and free users). */
    public synchronized NativeAdDetails takeAdForNews() {
        return takeAdInternal(true);
    }

    private synchronized NativeAdDetails takeAdInternal(boolean allowPremium) {
        NativeAdDetails ad = null;
        if (!pool.isEmpty()) {
            ad = pool.remove(pool.size() - 1);
        }
        if (pool.size() < 2) {
            ensureLoadedInternal(allowPremium);
        }
        return ad;
    }

    public synchronized int getPoolSize() {
        return pool.size();
    }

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
        if (!initStarted && ApplicationLoader.applicationContext != null) {
            AndroidUtilities.runOnUIThread(() -> initializeInternal(ApplicationLoader.applicationContext, allowPremium), 800);
            return;
        }
        if (allowPremium) {
            refillAllowPremium = true;
        }
        if (!initialized || loadInFlight || refillScheduled || pool.size() >= 2) {
            return;
        }
        if (lastLoadFailedAtMs > 0 && System.currentTimeMillis() - lastLoadFailedAtMs < 30000) {
            return;
        }
        refillScheduled = true;
        AndroidUtilities.runOnUIThread(this::executeEnsureLoaded, 800);
    }

    private synchronized void executeEnsureLoaded() {
        boolean allowPremium = refillAllowPremium;
        refillScheduled = false;
        refillAllowPremium = false;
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
            NativeAdPreferences prefs = new NativeAdPreferences()
                    .setAdsNumber(REFILL_COUNT)
                    .setAutoBitmapDownload(true)
                    .setPrimaryImageSize(4)    // 1200x628 landscape banner for News featured cards
                    .setSecondaryImageSize(2); // 150x150 square app icon for compact cards & strips
            final StartAppNativeAd nativeAd = new StartAppNativeAd(context);
            nativeAd.setPreferences(prefs);
            nativeAd.loadAd(new AdEventListener() {
                @Override
                public void onReceiveAd(Ad ad) {
                    ArrayList<NativeAdDetails> received = nativeAd.getNativeAds();
                    int added = 0;
                    synchronized (SilentAdsManager.this) {
                        loadInFlight = false;
                        lastLoadAtMs = System.currentTimeMillis();
                        if (received != null && !received.isEmpty()) {
                            for (int i = 0; i < received.size(); i++) {
                                NativeAdDetails details = received.get(i);
                                if (details != null && pool.size() < POOL_MAX) {
                                    pool.add(details);
                                    added++;
                                }
                            }
                            lastLoadError = null;
                            lastLoadState = "loaded (pool " + pool.size() + ")";
                        } else {
                            lastLoadFailedAtMs = lastLoadAtMs;
                            lastLoadError = "empty native list";
                            lastLoadState = "empty response";
                        }
                    }
                    FileLog.d("SilentAds: Start.io native ads loaded added=" + added + " pool=" + getPoolSize());
                    notifyPoolListeners();
                }

                @Override
                public void onFailedToReceiveAd(Ad ad) {
                    String err = ad != null && ad.getErrorMessage() != null ? ad.getErrorMessage() : "no fill";
                    synchronized (SilentAdsManager.this) {
                        loadInFlight = false;
                        lastLoadAtMs = System.currentTimeMillis();
                        lastLoadFailedAtMs = lastLoadAtMs;
                        lastLoadError = err;
                        lastLoadState = "failed (" + err + ")";
                    }
                    FileLog.d("SilentAds: Start.io load failed: " + err);
                    notifyPoolListeners();
                }
            });
        } catch (Throwable e) {
            loadInFlight = false;
            lastLoadAtMs = System.currentTimeMillis();
            lastLoadFailedAtMs = lastLoadAtMs;
            lastLoadError = String.valueOf(e.getMessage());
            lastLoadState = "failed (exception: " + lastLoadError + ")";
            FileLog.e("SilentAds: Start.io loadAd threw", e);
        }
    }

    /** Called when a native ad is bound to a view and becomes visible. */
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

    // ---- Debug report state ----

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
        return "network=Start.io"
                + " appId=" + APP_ID
                + " initStarted=" + initStarted
                + " initialized=" + initialized
                + " pool=" + pool.size()
                + " loadInFlight=" + loadInFlight
                + " loadAttempts=" + loadAttempts
                + " listeners=" + listeners
                + " state=" + lastLoadState
                + (lastLoadError != null ? " err=" + lastLoadError : "")
                + (lastShownPlacement != null ? " lastShown=" + lastShownPlacement : "");
    }
}
