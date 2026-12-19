package org.telegram.messenger;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.os.Build;
import android.provider.Settings;
import android.text.TextUtils;

import java.net.HttpURLConnection;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Locale;
import java.util.UUID;

/**
 * SilentGram: stable, privacy-safe per-device identity and HTTP telemetry headers
 * sent exclusively to SilentGram's own backend endpoints (silenthost.site) so the
 * backend can accurately deduplicate Daily Active Users (DAU), total installs,
 * version distribution, and device breakdown across app opens, proxy refreshes,
 * and app updates.
 *
 * How the Device ID stays stable across app updates & reinstalls:
 * - On Android 8+ (API 26+), Settings.Secure.ANDROID_ID is uniquely scoped per
 *   (app signing key, device, OS user) and never changes on app update, cache
 *   clear, or reinstall.
 * - We hash ("silentgram-device-v1:" + ANDROID_ID) with SHA-256 and take the
 *   first 32 lowercase hex characters (128-bit opaque ID; raw ANDROID_ID is
 *   never sent).
 * - If ANDROID_ID is unavailable or a known dummy emulator value, we fall back
 *   to a persisted UUID stored in SharedPreferences("silentgram").
 */
public final class SilentDeviceIdentity {

    private static final String PREFS_NAME = "silentgram";
    private static final String KEY_FALLBACK_ID = "sg_device_id_v1";
    private static final String HASH_SALT = "silentgram-device-v1:";
    private static final String DUMMY_ANDROID_ID = "9774d56d682e549c";

    private static volatile String cachedDeviceId;
    private static volatile String cachedVersionName;
    private static volatile String cachedVersionCode;
    private static volatile String cachedDeviceModel;
    private static volatile String cachedAndroidRelease;
    private static volatile String cachedSdkInt;
    private static volatile String cachedUserAgent;

    private SilentDeviceIdentity() {
    }

    /** Returns the stable 32-char lowercase hex device identifier (never empty). */
    public static String getDeviceId() {
        String id = cachedDeviceId;
        if (id != null) {
            return id;
        }
        synchronized (SilentDeviceIdentity.class) {
            if (cachedDeviceId != null) {
                return cachedDeviceId;
            }
            Context ctx = ApplicationLoader.applicationContext;
            String rawAndroidId = null;
            if (ctx != null) {
                try {
                    rawAndroidId = Settings.Secure.getString(ctx.getContentResolver(), Settings.Secure.ANDROID_ID);
                } catch (Throwable ignored) {
                }
            }
            if (!TextUtils.isEmpty(rawAndroidId) && !DUMMY_ANDROID_ID.equalsIgnoreCase(rawAndroidId.trim())) {
                cachedDeviceId = sha256Hex32(HASH_SALT + rawAndroidId.trim().toLowerCase(Locale.US));
            } else {
                String fallback = null;
                if (ctx != null) {
                    try {
                        SharedPreferences prefs = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
                        fallback = prefs.getString(KEY_FALLBACK_ID, null);
                        if (TextUtils.isEmpty(fallback)) {
                            fallback = sha256Hex32(HASH_SALT + UUID.randomUUID().toString());
                            prefs.edit().putString(KEY_FALLBACK_ID, fallback).apply();
                        }
                    } catch (Throwable ignored) {
                    }
                }
                if (TextUtils.isEmpty(fallback)) {
                    fallback = sha256Hex32(HASH_SALT + UUID.randomUUID().toString());
                }
                cachedDeviceId = fallback;
            }
            return cachedDeviceId;
        }
    }

    /** Returns the structured User-Agent string containing app version, device info, and stable device ID. */
    public static String getUserAgent() {
        String ua = cachedUserAgent;
        if (ua != null) {
            return ua;
        }
        ensureMetadata();
        return cachedUserAgent;
    }

    /** Returns comma-separated Telegram user IDs of all activated accounts on this device, or empty if none. */
    public static String getLoggedInUserIdsHeader() {
        try {
            StringBuilder sb = new StringBuilder();
            for (int a = 0; a < UserConfig.MAX_ACCOUNT_COUNT; a++) {
                try {
                    UserConfig uc = UserConfig.getInstance(a);
                    if (uc != null && uc.isClientActivated()) {
                        long uid = uc.getClientUserId();
                        if (uid > 0) {
                            if (sb.length() > 0) {
                                sb.append(',');
                            }
                            sb.append(uid);
                        }
                    }
                } catch (Throwable ignored) {
                }
            }
            return sb.toString();
        } catch (Throwable ignored) {
            return "";
        }
    }

    /** Applies standardized User-Agent and X-SilentGram-* headers to a SilentGram backend HttpURLConnection. */
    public static void applyHeaders(HttpURLConnection conn) {
        if (conn == null) {
            return;
        }
        try {
            ensureMetadata();
            conn.setRequestProperty("User-Agent", cachedUserAgent);
            conn.setRequestProperty("X-SilentGram-Device-Id", cachedDeviceId);
            conn.setRequestProperty("X-SilentGram-Version", cachedVersionName);
            conn.setRequestProperty("X-SilentGram-Version-Code", cachedVersionCode);
            conn.setRequestProperty("X-SilentGram-Device", cachedDeviceModel);
            conn.setRequestProperty("X-SilentGram-Android", cachedAndroidRelease);
            conn.setRequestProperty("X-SilentGram-Sdk", cachedSdkInt);
            String userIds = getLoggedInUserIdsHeader();
            if (!TextUtils.isEmpty(userIds)) {
                conn.setRequestProperty("X-SilentGram-User-Ids", userIds);
            }
        } catch (Throwable e) {
            try {
                conn.setRequestProperty("User-Agent", "SilentGram");
            } catch (Throwable ignored) {
            }
        }
    }

    private static void ensureMetadata() {
        if (cachedUserAgent != null) {
            return;
        }
        synchronized (SilentDeviceIdentity.class) {
            if (cachedUserAgent != null) {
                return;
            }
            String deviceId = getDeviceId();
            String verName = BuildVars.BUILD_VERSION_STRING;
            String verCode = "0";
            Context ctx = ApplicationLoader.applicationContext;
            if (ctx != null) {
                try {
                    PackageInfo pi = ctx.getPackageManager().getPackageInfo(ctx.getPackageName(), 0);
                    if (pi != null) {
                        if (!TextUtils.isEmpty(pi.versionName)) {
                            verName = pi.versionName;
                        }
                        long code = Build.VERSION.SDK_INT >= 28 ? pi.getLongVersionCode() : pi.versionCode;
                        verCode = String.valueOf(code);
                    }
                } catch (Throwable ignored) {
                }
            }
            String manufacturer = sanitizeHeader(Build.MANUFACTURER);
            String model = sanitizeHeader(Build.MODEL);
            String deviceModel;
            if (!TextUtils.isEmpty(manufacturer) && !model.toLowerCase(Locale.US).startsWith(manufacturer.toLowerCase(Locale.US))) {
                deviceModel = (manufacturer + " " + model).trim();
            } else {
                deviceModel = !TextUtils.isEmpty(model) ? model : "Android";
            }
            String androidRel = sanitizeHeader(Build.VERSION.RELEASE);
            if (TextUtils.isEmpty(androidRel)) {
                androidRel = "unknown";
            }
            String sdk = String.valueOf(Build.VERSION.SDK_INT);

            cachedVersionName = sanitizeHeader(verName);
            cachedVersionCode = sanitizeHeader(verCode);
            cachedDeviceModel = deviceModel;
            cachedAndroidRelease = androidRel;
            cachedSdkInt = sdk;
            cachedUserAgent = "SilentGram/" + cachedVersionName
                    + " (Android " + cachedAndroidRelease
                    + "; API " + cachedSdkInt
                    + "; " + cachedDeviceModel
                    + "; id=" + deviceId + ")";
        }
    }

    private static String sanitizeHeader(String s) {
        if (s == null) {
            return "";
        }
        StringBuilder sb = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c >= 0x20 && c <= 0x7E && c != ';' && c != '(' && c != ')') {
                sb.append(c);
            } else if (c == ' ' || c == '\t') {
                sb.append(' ');
            }
        }
        return sb.toString().trim();
    }

    private static String sha256Hex32(String input) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest(input.getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder(32);
            for (int i = 0; i < 16 && i < hash.length; i++) {
                int b = hash[i] & 0xFF;
                if (b < 0x10) {
                    hex.append('0');
                }
                hex.append(Integer.toHexString(b));
            }
            return hex.toString();
        } catch (Throwable e) {
            return Integer.toHexString(input.hashCode());
        }
    }
}
