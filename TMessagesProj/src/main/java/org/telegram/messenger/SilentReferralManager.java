package org.telegram.messenger;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.Uri;
import android.text.TextUtils;

import com.android.installreferrer.api.InstallReferrerClient;
import com.android.installreferrer.api.InstallReferrerStateListener;
import com.android.installreferrer.api.ReferrerDetails;

import org.json.JSONArray;
import org.json.JSONObject;
import org.telegram.tgnet.TLRPC;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * SilentGram Referral & Google Play Install Referrer Engine.
 *
 * Flow:
 *  1. Every user gets a personal Play Store referral link:
 *     https://play.google.com/store/apps/details?id=com.silentgram.org&referrer=ref_<userId>
 *  2. When a new user installs SilentGram via that link and opens the app, Play Install Referrer
 *     API delivers `ref_<referrerId>` even before the user logs into Telegram. We store it locally.
 *  3. The VERY FIRST time that user logs into a Telegram account (LoginActivity.onAuthSuccess, or
 *     on startup if already logged in), we POST the attribution once to our backend:
 *     POST https://silentgram-proxy.silenthost.site/api/referral/register
 *     Backend deduplicates by (referred_user_id / device_id), increments referrer's count, and
 *     fires a webhook / bot notification to the referrer or admin.
 *  4. Inside SilentReferralActivity, any user can copy/share their personal link and see their
 *     live referral count & recent referrals fetched from:
 *     GET https://silentgram-proxy.silenthost.site/api/referral/stats?user_id=<userId>
 */
public final class SilentReferralManager {

    private static final String PREFS_NAME = "silentgram_referral";
    private static final String KEY_REFERRER_CHECKED = "referrer_checked_v1";
    private static final String KEY_PENDING_REFERRER_ID = "pending_referrer_id";
    private static final String KEY_RAW_REFERRER = "install_referrer_raw";
    private static final String KEY_CLICK_TS = "referrer_click_ts";
    private static final String KEY_INSTALL_TS = "install_begin_ts";
    private static final String KEY_REPORTED = "referral_reported_v1";
    private static final String KEY_REPORTED_UID = "reported_referred_uid";

    public static final String PLAY_STORE_BASE = "https://play.google.com/store/apps/details?id=com.silentgram.org&referrer=ref_";
    private static final String API_REGISTER_URL = "https://silentgram-proxy.silenthost.site/api/referral/register";
    private static final String API_STATS_URL = "https://silentgram-proxy.silenthost.site/api/referral/stats?user_id=";

    private static final Pattern REF_PATTERN = Pattern.compile("(?:^|[&?])(?:ref[_=]|utm_content=ref[_=])(\\d{5,20})(?:$|[&])");
    private static final Pattern DIGITS_ONLY = Pattern.compile("^\\d{5,20}$");

    private static final AtomicBoolean checkingReferrer = new AtomicBoolean(false);
    private static final AtomicBoolean reportingReferral = new AtomicBoolean(false);

    public static final class ReferralEntry {
        public long referredUserId;
        public String name;
        public String username;
        public String createdAt;
    }

    public static final class ReferralStats {
        public long userId;
        public int totalReferrals;
        public int todayReferrals;
        public final List<ReferralEntry> recent = new ArrayList<>();
        public boolean fromNetwork;
    }

    public interface StatsCallback {
        void onResult(ReferralStats stats, boolean ok);
    }

    private SilentReferralManager() {
    }

    private static SharedPreferences prefs() {
        Context ctx = ApplicationLoader.applicationContext;
        if (ctx == null) {
            return null;
        }
        return ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
    }

    /** Returns the user's personal Google Play referral URL. */
    public static String buildReferralLink(long userId) {
        if (userId <= 0) {
            return "https://play.google.com/store/apps/details?id=com.silentgram.org";
        }
        return PLAY_STORE_BASE + userId;
    }

    /** Parses a Telegram referrer user ID from a Play Install Referrer string (e.g. ref_123456789). */
    public static long parseReferrerUserId(String raw) {
        if (TextUtils.isEmpty(raw)) {
            return 0;
        }
        try {
            String decoded = Uri.decode(raw).trim();
            if (DIGITS_ONLY.matcher(decoded).matches()) {
                return Long.parseLong(decoded);
            }
            Matcher m = REF_PATTERN.matcher(decoded);
            if (m.find()) {
                return Long.parseLong(m.group(1));
            }
            int idx = decoded.indexOf("ref_");
            if (idx >= 0) {
                String tail = decoded.substring(idx + 4);
                StringBuilder digits = new StringBuilder();
                for (int i = 0; i < tail.length(); i++) {
                    char c = tail.charAt(i);
                    if (c >= '0' && c <= '9') {
                        digits.append(c);
                    } else {
                        break;
                    }
                }
                if (digits.length() >= 5 && digits.length() <= 20) {
                    return Long.parseLong(digits.toString());
                }
            }
        } catch (Throwable ignored) {
        }
        return 0;
    }

    /**
     * Called once at app startup (off UI thread).
     * Queries Google Play Install Referrer if not yet checked, and reports any pending
     * referral attribution if the user is already logged in.
     */
    public static void initAndCheckAsync(Context context) {
        if (context == null) {
            return;
        }
        final Context appCtx = context.getApplicationContext();
        Utilities.globalQueue.postRunnable(() -> {
            try {
                SharedPreferences p = prefs();
                if (p == null) {
                    return;
                }
                if (p.getBoolean(KEY_REFERRER_CHECKED, false)) {
                    reportPendingReferralIfNeeded();
                    return;
                }
                if (!checkingReferrer.compareAndSet(false, true)) {
                    return;
                }
                final InstallReferrerClient client = InstallReferrerClient.newBuilder(appCtx).build();
                client.startConnection(new InstallReferrerStateListener() {
                    @Override
                    public void onInstallReferrerSetupFinished(int responseCode) {
                        Utilities.globalQueue.postRunnable(() -> {
                            try {
                                SharedPreferences sp = prefs();
                                if (responseCode == InstallReferrerClient.InstallReferrerResponse.OK) {
                                    ReferrerDetails details = client.getInstallReferrer();
                                    String raw = details != null ? details.getInstallReferrer() : "";
                                    long clickTs = details != null ? details.getReferrerClickTimestampSeconds() : 0L;
                                    long installTs = details != null ? details.getInstallBeginTimestampSeconds() : 0L;
                                    long refId = parseReferrerUserId(raw);
                                    FileLog.d("SilentReferral: Play referrer='" + raw + "' parsedId=" + refId);
                                    if (sp != null) {
                                        SharedPreferences.Editor ed = sp.edit();
                                        ed.putBoolean(KEY_REFERRER_CHECKED, true);
                                        ed.putString(KEY_RAW_REFERRER, raw == null ? "" : raw);
                                        ed.putLong(KEY_CLICK_TS, clickTs);
                                        ed.putLong(KEY_INSTALL_TS, installTs);
                                        if (refId > 0) {
                                            ed.putLong(KEY_PENDING_REFERRER_ID, refId);
                                        }
                                        ed.apply();
                                    }
                                    if (refId > 0) {
                                        reportPendingReferralIfNeeded();
                                    }
                                } else if (responseCode == InstallReferrerClient.InstallReferrerResponse.FEATURE_NOT_SUPPORTED
                                        || responseCode == InstallReferrerClient.InstallReferrerResponse.DEVELOPER_ERROR) {
                                    if (sp != null) {
                                        sp.edit().putBoolean(KEY_REFERRER_CHECKED, true).apply();
                                    }
                                }
                                // SERVICE_UNAVAILABLE / transient: leave checked=false to retry next open.
                            } catch (Throwable e) {
                                FileLog.e(e);
                            } finally {
                                try {
                                    client.endConnection();
                                } catch (Throwable ignored) {
                                }
                                checkingReferrer.set(false);
                            }
                        });
                    }

                    @Override
                    public void onInstallReferrerServiceDisconnected() {
                        checkingReferrer.set(false);
                    }
                });
            } catch (Throwable e) {
                checkingReferrer.set(false);
                FileLog.e(e);
            }
        });
    }

    /** Called immediately when a user completes Telegram login (LoginActivity.onAuthSuccess). */
    public static void onUserLoggedIn(final int account) {
        Utilities.globalQueue.postRunnable(() -> {
            SharedPreferences p = prefs();
            if (p == null) {
                return;
            }
            if (!p.getBoolean(KEY_REFERRER_CHECKED, false)) {
                Context ctx = ApplicationLoader.applicationContext;
                if (ctx != null) {
                    initAndCheckAsync(ctx);
                }
                return;
            }
            reportPendingReferralForAccount(account);
        });
    }

    /** Reports pending install referral for the first activated account if not yet reported. */
    public static void reportPendingReferralIfNeeded() {
        for (int a = 0; a < UserConfig.MAX_ACCOUNT_COUNT; a++) {
            try {
                UserConfig uc = UserConfig.getInstance(a);
                if (uc != null && uc.isClientActivated() && uc.getClientUserId() > 0) {
                    reportPendingReferralForAccount(a);
                    return;
                }
            } catch (Throwable ignored) {
            }
        }
    }

    private static void reportPendingReferralForAccount(int account) {
        SharedPreferences p = prefs();
        if (p == null) {
            return;
        }
        if (p.getBoolean(KEY_REPORTED, false)) {
            return;
        }
        long referrerId = p.getLong(KEY_PENDING_REFERRER_ID, 0L);
        if (referrerId <= 0) {
            return;
        }
        if (account < 0 || account >= UserConfig.MAX_ACCOUNT_COUNT) {
            account = UserConfig.selectedAccount;
        }
        UserConfig uc = UserConfig.getInstance(account);
        if (uc == null || !uc.isClientActivated()) {
            return;
        }
        long myUserId = uc.getClientUserId();
        if (myUserId <= 0) {
            return;
        }
        // Self-referral protection: a user cannot refer themselves.
        if (myUserId == referrerId) {
            p.edit().putBoolean(KEY_REPORTED, true).putLong(KEY_REPORTED_UID, myUserId).apply();
            FileLog.d("SilentReferral: ignored self-referral uid=" + myUserId);
            return;
        }
        if (!reportingReferral.compareAndSet(false, true)) {
            return;
        }

        HttpURLConnection conn = null;
        try {
            TLRPC.User me = uc.getCurrentUser();
            String username = "";
            String displayName = "";
            if (me != null) {
                if (!TextUtils.isEmpty(me.username)) {
                    username = me.username;
                }
                displayName = UserObject.getUserName(me);
                if (displayName == null) {
                    displayName = "";
                }
            }

            JSONObject body = new JSONObject();
            body.put("referrer_id", referrerId);
            body.put("referred_user_id", myUserId);
            body.put("referred_username", username);
            body.put("referred_name", displayName);
            body.put("device_id", SilentDeviceIdentity.getDeviceId());
            body.put("install_referrer_raw", p.getString(KEY_RAW_REFERRER, ""));
            body.put("referrer_click_ts", p.getLong(KEY_CLICK_TS, 0L));
            body.put("install_begin_ts", p.getLong(KEY_INSTALL_TS, 0L));

            URL url = new URL(API_REGISTER_URL);
            conn = (HttpURLConnection) url.openConnection();
            conn.setRequestMethod("POST");
            conn.setConnectTimeout(10000);
            conn.setReadTimeout(10000);
            conn.setDoOutput(true);
            conn.setRequestProperty("Content-Type", "application/json; charset=utf-8");
            SilentDeviceIdentity.applyHeaders(conn);

            byte[] payload = body.toString().getBytes(StandardCharsets.UTF_8);
            try (OutputStream os = conn.getOutputStream()) {
                os.write(payload);
            }

            int code = conn.getResponseCode();
            FileLog.d("SilentReferral: POST register referrer=" + referrerId + " referred=" + myUserId + " HTTP " + code);
            // 200/201/204 = recorded, 409 = already recorded (idempotent). Mark done so we only send once.
            if ((code >= 200 && code < 300) || code == 409) {
                p.edit()
                        .putBoolean(KEY_REPORTED, true)
                        .putLong(KEY_REPORTED_UID, myUserId)
                        .apply();
            }
        } catch (Throwable e) {
            FileLog.d("SilentReferral: register deferred (" + e.getMessage() + ")");
        } finally {
            if (conn != null) {
                try {
                    conn.disconnect();
                } catch (Throwable ignored) {
                }
            }
            reportingReferral.set(false);
        }
    }

    /** Returns cached referral stats immediately for instant UI render. */
    public static ReferralStats getCachedStats(long userId) {
        ReferralStats stats = new ReferralStats();
        stats.userId = userId;
        SharedPreferences p = prefs();
        if (p != null && userId > 0) {
            stats.totalReferrals = p.getInt("cached_total_" + userId, 0);
            stats.todayReferrals = p.getInt("cached_today_" + userId, 0);
        }
        return stats;
    }

    /** Fetches live referral counts & recent referred users from the SilentGram backend. */
    public static void fetchStatsAsync(final long userId, final StatsCallback callback) {
        if (userId <= 0) {
            if (callback != null) {
                AndroidUtilities.runOnUIThread(() -> callback.onResult(new ReferralStats(), false));
            }
            return;
        }
        Utilities.globalQueue.postRunnable(() -> {
            HttpURLConnection conn = null;
            try {
                URL url = new URL(API_STATS_URL + userId);
                conn = (HttpURLConnection) url.openConnection();
                conn.setRequestMethod("GET");
                conn.setConnectTimeout(10000);
                conn.setReadTimeout(10000);
                SilentDeviceIdentity.applyHeaders(conn);

                int code = conn.getResponseCode();
                if (code != HttpURLConnection.HTTP_OK) {
                    ReferralStats cached = getCachedStats(userId);
                    if (callback != null) {
                        AndroidUtilities.runOnUIThread(() -> callback.onResult(cached, false));
                    }
                    return;
                }
                StringBuilder sb = new StringBuilder();
                try (BufferedReader br = new BufferedReader(new InputStreamReader(conn.getInputStream(), StandardCharsets.UTF_8))) {
                    String line;
                    while ((line = br.readLine()) != null) {
                        sb.append(line);
                    }
                }
                JSONObject json = new JSONObject(sb.toString());
                ReferralStats stats = new ReferralStats();
                stats.userId = userId;
                stats.totalReferrals = json.optInt("total_referrals", json.optInt("count", 0));
                stats.todayReferrals = json.optInt("today_referrals", json.optInt("today", 0));
                stats.fromNetwork = true;

                JSONArray arr = json.optJSONArray("recent");
                if (arr == null) {
                    arr = json.optJSONArray("referrals");
                }
                if (arr != null) {
                    for (int i = 0; i < arr.length(); i++) {
                        JSONObject item = arr.optJSONObject(i);
                        if (item == null) {
                            continue;
                        }
                        ReferralEntry entry = new ReferralEntry();
                        entry.referredUserId = item.optLong("referred_user_id", item.optLong("user_id", 0L));
                        entry.name = item.optString("referred_name", item.optString("name", ""));
                        entry.username = item.optString("referred_username", item.optString("username", ""));
                        entry.createdAt = item.optString("created_at", "");
                        stats.recent.add(entry);
                    }
                }

                SharedPreferences p = prefs();
                if (p != null) {
                    p.edit()
                            .putInt("cached_total_" + userId, stats.totalReferrals)
                            .putInt("cached_today_" + userId, stats.todayReferrals)
                            .apply();
                }

                if (callback != null) {
                    AndroidUtilities.runOnUIThread(() -> callback.onResult(stats, true));
                }
            } catch (Throwable e) {
                FileLog.d("SilentReferral: stats fetch failed (" + e.getMessage() + ")");
                ReferralStats cached = getCachedStats(userId);
                if (callback != null) {
                    AndroidUtilities.runOnUIThread(() -> callback.onResult(cached, false));
                }
            } finally {
                if (conn != null) {
                    try {
                        conn.disconnect();
                    } catch (Throwable ignored) {
                    }
                }
            }
        });
    }
}
