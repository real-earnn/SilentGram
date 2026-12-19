package org.telegram.messenger;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Typeface;
import android.text.TextUtils;

import org.telegram.utils.settings.SharedSettings;

import java.io.File;
import java.util.concurrent.ConcurrentHashMap;

/**
 * SilentGram: centralized per-account privacy toggles, UI behavior toggles,
 * and custom font / theme preferences.
 *
 * All reads are backed by an in-memory cache so hot paths (ConnectionsManager,
 * MessagesController, DialogsActivity scroll, ChatMessageCell bind) never hit
 * SharedPreferences on every frame or RPC.
 */
public final class SilentSettings {

    private static final String PREFS_NAME = "silentgram_settings";

    public static final String FONT_DEFAULT = "default";
    public static final String FONT_POPPINS = "poppins";
    public static final String FONT_BARLOW = "barlow";
    public static final String FONT_UBUNTU = "ubuntu";
    public static final String FONT_VARELA = "varela";
    public static final String FONT_TAJAWAL = "tajawal";
    public static final String FONT_ALMARAI = "almarai";
    public static final String FONT_CUSTOM = "custom";

    private static final ConcurrentHashMap<Integer, Boolean> ghostCache = new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<Integer, Boolean> antiDeleteCache = new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<Integer, Boolean> editHistoryCache = new ConcurrentHashMap<>();
    private static volatile Boolean autoHideBarsCache;

    private static volatile String selectedFontCache;
    private static volatile String customFontPathCache;
    private static volatile Typeface cachedRegularTypeface;
    private static volatile Typeface cachedBoldTypeface;
    private static volatile Typeface cachedItalicTypeface;
    private static volatile Typeface cachedBoldItalicTypeface;
    private static volatile String cachedTypefaceFontKey;

    private SilentSettings() {
    }

    private static SharedPreferences prefs() {
        Context ctx = ApplicationLoader.applicationContext;
        if (ctx == null) {
            return null;
        }
        return ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
    }

    private static long getUidSafe(int account) {
        try {
            if (account >= 0 && account < UserConfig.MAX_ACCOUNT_COUNT) {
                return UserConfig.getInstance(account).getClientUserId();
            }
        } catch (Throwable ignored) {
        }
        return 0;
    }

    // -------------------------------------------------------------------------
    // Per-Account Ghost Mode
    // -------------------------------------------------------------------------

    public static boolean isGhostModeEnabled(int account) {
        if (account < 0 || account >= UserConfig.MAX_ACCOUNT_COUNT) {
            account = UserConfig.selectedAccount;
        }
        Boolean cached = ghostCache.get(account);
        if (cached != null) {
            return cached;
        }
        boolean val = false;
        try {
            SharedPreferences p = prefs();
            if (p != null) {
                long uid = getUidSafe(account);
                if (uid != 0 && p.contains("ghost_uid_" + uid)) {
                    val = p.getBoolean("ghost_uid_" + uid, false);
                } else if (p.contains("ghost_acc_" + account)) {
                    val = p.getBoolean("ghost_acc_" + account, false);
                } else {
                    // One-time fallback to legacy global setting only for account 0 / active account.
                    val = SharedSettings.silentGhostMode.get() && account == UserConfig.selectedAccount;
                }
            } else {
                val = SharedSettings.silentGhostMode.get();
            }
        } catch (Throwable ignored) {
        }
        ghostCache.put(account, val);
        return val;
    }

    public static void setGhostModeEnabled(int account, boolean enabled) {
        if (account < 0 || account >= UserConfig.MAX_ACCOUNT_COUNT) {
            account = UserConfig.selectedAccount;
        }
        ghostCache.put(account, enabled);
        try {
            SharedPreferences p = prefs();
            if (p != null) {
                SharedPreferences.Editor ed = p.edit();
                ed.putBoolean("ghost_acc_" + account, enabled);
                long uid = getUidSafe(account);
                if (uid != 0) {
                    ed.putBoolean("ghost_uid_" + uid, enabled);
                }
                ed.apply();
            }
            // Keep legacy global key false so switching to another account never inherits it.
            if (SharedSettings.silentGhostMode.get()) {
                SharedSettings.silentGhostMode.set(false);
            }
        } catch (Throwable ignored) {
        }
    }

    // -------------------------------------------------------------------------
    // Per-Account Anti-Delete (Private Chats)
    // -------------------------------------------------------------------------

    public static boolean isAntiDeleteEnabled(int account) {
        if (account < 0 || account >= UserConfig.MAX_ACCOUNT_COUNT) {
            account = UserConfig.selectedAccount;
        }
        Boolean cached = antiDeleteCache.get(account);
        if (cached != null) {
            return cached;
        }
        boolean val = true;
        try {
            SharedPreferences p = prefs();
            if (p != null) {
                long uid = getUidSafe(account);
                if (uid != 0 && p.contains("antidelete_uid_" + uid)) {
                    val = p.getBoolean("antidelete_uid_" + uid, true);
                } else if (p.contains("antidelete_acc_" + account)) {
                    val = p.getBoolean("antidelete_acc_" + account, true);
                }
            }
        } catch (Throwable ignored) {
        }
        antiDeleteCache.put(account, val);
        return val;
    }

    public static void setAntiDeleteEnabled(int account, boolean enabled) {
        if (account < 0 || account >= UserConfig.MAX_ACCOUNT_COUNT) {
            account = UserConfig.selectedAccount;
        }
        antiDeleteCache.put(account, enabled);
        try {
            SharedPreferences p = prefs();
            if (p != null) {
                SharedPreferences.Editor ed = p.edit();
                ed.putBoolean("antidelete_acc_" + account, enabled);
                long uid = getUidSafe(account);
                if (uid != 0) {
                    ed.putBoolean("antidelete_uid_" + uid, enabled);
                }
                ed.apply();
            }
        } catch (Throwable ignored) {
        }
    }

    // -------------------------------------------------------------------------
    // Per-Account Edit History (Private Chats)
    // -------------------------------------------------------------------------

    public static boolean isEditHistoryEnabled(int account) {
        if (account < 0 || account >= UserConfig.MAX_ACCOUNT_COUNT) {
            account = UserConfig.selectedAccount;
        }
        Boolean cached = editHistoryCache.get(account);
        if (cached != null) {
            return cached;
        }
        boolean val = true;
        try {
            SharedPreferences p = prefs();
            if (p != null) {
                long uid = getUidSafe(account);
                if (uid != 0 && p.contains("edithistory_uid_" + uid)) {
                    val = p.getBoolean("edithistory_uid_" + uid, true);
                } else if (p.contains("edithistory_acc_" + account)) {
                    val = p.getBoolean("edithistory_acc_" + account, true);
                }
            }
        } catch (Throwable ignored) {
        }
        editHistoryCache.put(account, val);
        return val;
    }

    public static void setEditHistoryEnabled(int account, boolean enabled) {
        if (account < 0 || account >= UserConfig.MAX_ACCOUNT_COUNT) {
            account = UserConfig.selectedAccount;
        }
        editHistoryCache.put(account, enabled);
        try {
            SharedPreferences p = prefs();
            if (p != null) {
                SharedPreferences.Editor ed = p.edit();
                ed.putBoolean("edithistory_acc_" + account, enabled);
                long uid = getUidSafe(account);
                if (uid != 0) {
                    ed.putBoolean("edithistory_uid_" + uid, enabled);
                }
                ed.apply();
            }
        } catch (Throwable ignored) {
        }
    }

    public static void clearAccountCaches(int account) {
        ghostCache.remove(account);
        antiDeleteCache.remove(account);
        editHistoryCache.remove(account);
    }

    // -------------------------------------------------------------------------
    // App-Wide Auto-Hide Bars on Scroll (Immersive Scroll)
    // -------------------------------------------------------------------------

    public static boolean isAutoHideBarsEnabled() {
        Boolean cached = autoHideBarsCache;
        if (cached != null) {
            return cached;
        }
        boolean val = true;
        try {
            SharedPreferences p = prefs();
            if (p != null) {
                val = p.getBoolean("auto_hide_bars", true);
            }
        } catch (Throwable ignored) {
        }
        autoHideBarsCache = val;
        return val;
    }

    public static void setAutoHideBarsEnabled(boolean enabled) {
        autoHideBarsCache = enabled;
        try {
            SharedPreferences p = prefs();
            if (p != null) {
                p.edit().putBoolean("auto_hide_bars", enabled).apply();
            }
        } catch (Throwable ignored) {
        }
    }

    // -------------------------------------------------------------------------
    // Custom App Fonts (Built-in VIP Fonts + User .ttf/.otf Import)
    // -------------------------------------------------------------------------

    public static String getSelectedFontId() {
        String id = selectedFontCache;
        if (id != null) {
            return id;
        }
        id = FONT_DEFAULT;
        try {
            SharedPreferences p = prefs();
            if (p != null) {
                id = p.getString("selected_font_id", FONT_DEFAULT);
                if (TextUtils.isEmpty(id)) {
                    id = FONT_DEFAULT;
                }
            }
        } catch (Throwable ignored) {
        }
        selectedFontCache = id;
        return id;
    }

    public static String getCustomFontPath() {
        String path = customFontPathCache;
        if (path != null) {
            return path;
        }
        path = "";
        try {
            SharedPreferences p = prefs();
            if (p != null) {
                path = p.getString("custom_font_path", "");
            }
        } catch (Throwable ignored) {
        }
        customFontPathCache = path;
        return path;
    }

    public static String getCustomFontName() {
        try {
            SharedPreferences p = prefs();
            if (p != null) {
                return p.getString("custom_font_name", "Custom Font");
            }
        } catch (Throwable ignored) {
        }
        return "Custom Font";
    }

    public static void setSelectedFont(String fontId, String customPath, String customName) {
        if (TextUtils.isEmpty(fontId)) {
            fontId = FONT_DEFAULT;
        }
        selectedFontCache = fontId;
        if (customPath != null) {
            customFontPathCache = customPath;
        }
        cachedTypefaceFontKey = null;
        cachedRegularTypeface = null;
        cachedBoldTypeface = null;
        cachedItalicTypeface = null;
        cachedBoldItalicTypeface = null;
        try {
            SharedPreferences p = prefs();
            if (p != null) {
                SharedPreferences.Editor ed = p.edit();
                ed.putString("selected_font_id", fontId);
                if (customPath != null) {
                    ed.putString("custom_font_path", customPath);
                }
                if (customName != null) {
                    ed.putString("custom_font_name", customName);
                }
                ed.apply();
            }
        } catch (Throwable ignored) {
        }
        AndroidUtilities.clearTypefaceCache();
    }

    /**
     * Resolves an override Typeface for Telegram's text font asset paths.
     * Returns null when the default font is selected OR when assetPath is a special
     * Telegram icon/number/monospace font (gram.ttf, num.otf, rmono*.ttf) that must
     * never be replaced.
     */
    public static Typeface resolveOverrideTypeface(String assetPath) {
        String fontId = getSelectedFontId();
        if (FONT_DEFAULT.equals(fontId) || TextUtils.isEmpty(assetPath)) {
            return null;
        }
        String lower = assetPath.toLowerCase();
        // Never override Telegram's special icon, numeric, or monospace code fonts.
        if (lower.contains("gram.ttf") || lower.contains("num.otf") || lower.contains("rmono") || lower.contains("mono")) {
            return null;
        }
        ensureFontLoaded(fontId);
        boolean isBold = lower.contains("medium") || lower.contains("bold") || lower.contains("extrabold") || lower.contains("condensed");
        boolean isItalic = lower.contains("italic");
        if (isBold && isItalic) {
            return cachedBoldItalicTypeface != null ? cachedBoldItalicTypeface : cachedBoldTypeface;
        } else if (isBold) {
            return cachedBoldTypeface != null ? cachedBoldTypeface : cachedRegularTypeface;
        } else if (isItalic) {
            return cachedItalicTypeface != null ? cachedItalicTypeface : cachedRegularTypeface;
        }
        return cachedRegularTypeface;
    }

    /** Returns the custom regular Typeface for plain text paints, or null for Default. */
    public static Typeface getRegularOverrideTypeface() {
        String fontId = getSelectedFontId();
        if (FONT_DEFAULT.equals(fontId)) {
            return null;
        }
        ensureFontLoaded(fontId);
        return cachedRegularTypeface;
    }

    /** Loads a preview Typeface for a given built-in font ID (never mutates active font). */
    public static Typeface loadPreviewTypeface(Context context, String fontId, boolean bold) {
        if (context == null || FONT_DEFAULT.equals(fontId)) {
            return bold ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT;
        }
        try {
            if (FONT_CUSTOM.equals(fontId)) {
                String path = getCustomFontPath();
                if (!TextUtils.isEmpty(path)) {
                    File f = new File(path);
                    if (f.exists() && f.length() > 0) {
                        Typeface tf = Typeface.createFromFile(f);
                        return bold ? Typeface.create(tf, Typeface.BOLD) : tf;
                    }
                }
                return bold ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT;
            }
            String asset = assetForFontId(fontId, bold);
            if (asset != null) {
                return Typeface.createFromAsset(context.getAssets(), asset);
            }
        } catch (Throwable ignored) {
        }
        return bold ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT;
    }

    private static String assetForFontId(String fontId, boolean bold) {
        switch (fontId) {
            case FONT_POPPINS:
                return bold ? "silent_fonts/poppins_bold.ttf" : "silent_fonts/poppins_regular.ttf";
            case FONT_BARLOW:
                return bold ? "silent_fonts/barlow_bold.ttf" : "silent_fonts/barlow_regular.ttf";
            case FONT_UBUNTU:
                return bold ? "silent_fonts/ubuntu_bold.ttf" : "silent_fonts/ubuntu_regular.ttf";
            case FONT_VARELA:
                return "silent_fonts/varela_regular.ttf";
            case FONT_TAJAWAL:
                return bold ? "silent_fonts/tajawal_bold.ttf" : "silent_fonts/tajawal_regular.ttf";
            case FONT_ALMARAI:
                return bold ? "silent_fonts/almarai_bold.ttf" : "silent_fonts/almarai_regular.ttf";
            default:
                return null;
        }
    }

    private static void ensureFontLoaded(String fontId) {
        String key = fontId + "|" + (FONT_CUSTOM.equals(fontId) ? getCustomFontPath() : "");
        if (key.equals(cachedTypefaceFontKey) && cachedRegularTypeface != null) {
            return;
        }
        synchronized (SilentSettings.class) {
            if (key.equals(cachedTypefaceFontKey) && cachedRegularTypeface != null) {
                return;
            }
            Context ctx = ApplicationLoader.applicationContext;
            if (ctx == null) {
                return;
            }
            Typeface reg = null;
            Typeface bold = null;
            try {
                if (FONT_CUSTOM.equals(fontId)) {
                    String path = getCustomFontPath();
                    if (!TextUtils.isEmpty(path)) {
                        File f = new File(path);
                        if (f.exists() && f.length() > 0) {
                            reg = Typeface.createFromFile(f);
                            bold = Typeface.create(reg, Typeface.BOLD);
                        }
                    }
                } else {
                    String regAsset = assetForFontId(fontId, false);
                    String boldAsset = assetForFontId(fontId, true);
                    if (regAsset != null) {
                        reg = Typeface.createFromAsset(ctx.getAssets(), regAsset);
                    }
                    if (boldAsset != null && !boldAsset.equals(regAsset)) {
                        bold = Typeface.createFromAsset(ctx.getAssets(), boldAsset);
                    } else if (reg != null) {
                        bold = Typeface.create(reg, Typeface.BOLD);
                    }
                }
            } catch (Throwable e) {
                FileLog.e(e);
            }
            if (reg != null) {
                cachedRegularTypeface = reg;
                cachedBoldTypeface = bold != null ? bold : Typeface.create(reg, Typeface.BOLD);
                cachedItalicTypeface = Typeface.create(reg, Typeface.ITALIC);
                cachedBoldItalicTypeface = Typeface.create(cachedBoldTypeface, Typeface.BOLD_ITALIC);
                cachedTypefaceFontKey = key;
            }
        }
    }

    // -------------------------------------------------------------------------
    // Selected SilentGram Theme Label
    // -------------------------------------------------------------------------

    public static String getSelectedThemeId() {
        try {
            SharedPreferences p = prefs();
            if (p != null) {
                return p.getString("selected_theme_id", "");
            }
        } catch (Throwable ignored) {
        }
        return "";
    }

    public static void setSelectedThemeId(String themeId) {
        try {
            SharedPreferences p = prefs();
            if (p != null) {
                p.edit().putString("selected_theme_id", themeId == null ? "" : themeId).apply();
            }
        } catch (Throwable ignored) {
        }
    }
}
