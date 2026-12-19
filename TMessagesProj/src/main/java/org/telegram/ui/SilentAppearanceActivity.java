package org.telegram.ui;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.provider.OpenableColumns;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.ApplicationLoader;
import org.telegram.messenger.FileLog;
import org.telegram.messenger.LocaleController;
import org.telegram.messenger.NotificationCenter;
import org.telegram.messenger.R;
import org.telegram.messenger.SilentSettings;
import org.telegram.messenger.SilentToast;
import org.telegram.ui.ActionBar.ActionBar;
import org.telegram.ui.ActionBar.BaseFragment;
import org.telegram.ui.ActionBar.Theme;
import org.telegram.ui.Components.LayoutHelper;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.util.ArrayList;
import java.util.List;

/**
 * SilentGram VIP Appearance Picker:
 *  - MODE_FONTS: live chat preview + 6 bundled VIP fonts + Default + Import custom .ttf/.otf
 *  - MODE_THEMES: visual 2-column theme cards for 8 bundled 13.4.6-compatible VIP .attheme
 *                 presets + Official Day/Night/Dark Blue + Import custom .attheme file.
 */
public class SilentAppearanceActivity extends BaseFragment {

    public static final int MODE_FONTS = 0;
    public static final int MODE_THEMES = 1;

    private static final int REQ_PICK_FONT = 7401;
    private static final int REQ_PICK_THEME = 7402;

    private final int mode;
    private LinearLayout contentContainer;
    private TextView previewSender;
    private TextView previewInText;
    private TextView previewOutText;

    private static final class FontOption {
        final String id;
        final String name;
        final String subtitle;
        final String sample;

        FontOption(String id, String name, String subtitle, String sample) {
            this.id = id;
            this.name = name;
            this.subtitle = subtitle;
            this.sample = sample;
        }
    }

    private static final class ThemePreset {
        final String id;
        final String assetName;
        final String name;
        final String subtitle;
        final boolean dark;
        final int bgColor;
        final int headerColor;
        final int accentColor;
        final int bubbleInColor;
        final int bubbleOutColor;

        ThemePreset(String id, String assetName, String name, String subtitle, boolean dark,
                    int bgColor, int headerColor, int accentColor, int bubbleInColor, int bubbleOutColor) {
            this.id = id;
            this.assetName = assetName;
            this.name = name;
            this.subtitle = subtitle;
            this.dark = dark;
            this.bgColor = bgColor;
            this.headerColor = headerColor;
            this.accentColor = accentColor;
            this.bubbleInColor = bubbleInColor;
            this.bubbleOutColor = bubbleOutColor;
        }
    }

    private static final FontOption[] FONT_OPTIONS = new FontOption[]{
            new FontOption(SilentSettings.FONT_DEFAULT, "System Default", "Telegram's original clean typeface", "SilentGram • السلام علیکم 123"),
            new FontOption(SilentSettings.FONT_POPPINS, "Poppins", "Modern geometric & crisp", "SilentGram • Smooth VIP UI 123"),
            new FontOption(SilentSettings.FONT_BARLOW, "Barlow", "Sleek neo-grotesque clarity", "SilentGram • Clean & Fast 123"),
            new FontOption(SilentSettings.FONT_UBUNTU, "Ubuntu", "Smooth humanist readability", "SilentGram • Comfortable Chat 123"),
            new FontOption(SilentSettings.FONT_VARELA, "Varela Round", "Soft rounded friendly style", "SilentGram • Soft Rounded 123"),
            new FontOption(SilentSettings.FONT_TAJAWAL, "Tajawal", "Premium Urdu / Arabic + Latin", "السلام علیکم • SilentGram VIP"),
            new FontOption(SilentSettings.FONT_ALMARAI, "Almarai", "Bold modern Urdu / Arabic + Latin", "خوش آمدید • SilentGram Pro")
    };

    private static final ThemePreset[] THEME_PRESETS = new ThemePreset[]{
            new ThemePreset("silent_amoled", "silent_themes/silent_amoled.attheme",
                    "AMOLED Midnight", "Pure black • Electric blue", true,
                    0xFF000000, 0xFF0A0A0D, 0xFF3B82F6, 0xFF141720, 0xFF1E3A8A),
            new ThemePreset("silent_emerald", "silent_themes/silent_emerald.attheme",
                    "Emerald Night", "Dark slate • Emerald green", true,
                    0xFF0B1416, 0xFF111E21, 0xFF10B981, 0xFF16272B, 0xFF065F46),
            new ThemePreset("silent_purple", "silent_themes/silent_purple.attheme",
                    "Royal Purple", "Deep violet • Amethyst", true,
                    0xFF0F0B1A, 0xFF171127, 0xFF9333EA, 0xFF1E1733, 0xFF5B21B6),
            new ThemePreset("silent_gold", "silent_themes/silent_gold.attheme",
                    "Obsidian Gold", "Charcoal • Luxury gold", true,
                    0xFF100E0A, 0xFF1A1610, 0xFFF59E0B, 0xFF211C14, 0xFF92400E),
            new ThemePreset("silent_crimson", "silent_themes/silent_crimson.attheme",
                    "Crimson Night", "Pitch dark • Ruby accent", true,
                    0xFF120B0D, 0xFF1C1014, 0xFFE11D48, 0xFF26151B, 0xFF881337),
            new ThemePreset("silent_ocean", "silent_themes/silent_ocean.attheme",
                    "Deep Ocean", "Abyssal navy • Cyan glow", true,
                    0xFF081421, 0xFF0E2033, 0xFF06B6D4, 0xFF132A42, 0xFF155E75),
            new ThemePreset("silent_ios_light", "silent_themes/silent_ios_light.attheme",
                    "iOS Pure Light", "Crisp white • Apple blue", false,
                    0xFFF2F2F7, 0xFFFFFFFF, 0xFF007AFF, 0xFFFFFFFF, 0xFFD9ECFF),
            new ThemePreset("silent_mint_day", "silent_themes/silent_mint_day.attheme",
                    "Mint Day", "Soft ivory • Fresh mint", false,
                    0xFFF0F9F6, 0xFFFFFFFF, 0xFF059669, 0xFFFFFFFF, 0xFFD1FAE5)
    };

    public SilentAppearanceActivity(int mode) {
        this.mode = mode;
    }

    public static String getCurrentFontDisplayName() {
        String id = SilentSettings.getSelectedFontId();
        if (SilentSettings.FONT_CUSTOM.equals(id)) {
            return SilentSettings.getCustomFontName();
        }
        for (FontOption opt : FONT_OPTIONS) {
            if (opt.id.equals(id)) {
                return opt.name;
            }
        }
        return "System Default";
    }

    public static String getCurrentThemeDisplayName() {
        String saved = SilentSettings.getSelectedThemeId();
        if (!TextUtils.isEmpty(saved)) {
            for (ThemePreset preset : THEME_PRESETS) {
                if (preset.id.equals(saved)) {
                    return preset.name;
                }
            }
            return saved;
        }
        Theme.ThemeInfo current = Theme.getCurrentTheme();
        if (current != null && !TextUtils.isEmpty(current.name)) {
            return current.name.replace(".attheme", "");
        }
        return "Default";
    }

    @Override
    public View createView(Context context) {
        actionBar.setBackButtonImage(R.drawable.ic_ab_back);
        actionBar.setTitle(LocaleController.getString(
                mode == MODE_FONTS ? R.string.SilentChangeFontTitle : R.string.SilentChangeThemeTitle));
        actionBar.setActionBarMenuOnItemClick(new ActionBar.ActionBarMenuOnItemClick() {
            @Override
            public void onItemClick(int id) {
                if (id == -1) {
                    finishFragment();
                }
            }
        });

        FrameLayout root = new FrameLayout(context);
        root.setBackgroundColor(Theme.getColor(Theme.key_windowBackgroundGray));
        fragmentView = root;

        ScrollView scrollView = new ScrollView(context);
        scrollView.setVerticalScrollBarEnabled(false);
        root.addView(scrollView, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.MATCH_PARENT));

        contentContainer = new LinearLayout(context);
        contentContainer.setOrientation(LinearLayout.VERTICAL);
        contentContainer.setPadding(AndroidUtilities.dp(14), AndroidUtilities.dp(14), AndroidUtilities.dp(14), AndroidUtilities.dp(28));
        scrollView.addView(contentContainer, LayoutHelper.createScroll(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, Gravity.TOP));

        rebuildContent(context);
        return fragmentView;
    }

    private void rebuildContent(Context context) {
        if (contentContainer == null) {
            return;
        }
        contentContainer.removeAllViews();
        if (mode == MODE_FONTS) {
            buildFontsUI(context);
        } else {
            buildThemesUI(context);
        }
    }

    // =========================================================================
    // FONTS UI
    // =========================================================================

    private void buildFontsUI(Context context) {
        String currentFontId = SilentSettings.getSelectedFontId();

        // 1. Live Chat Preview Card.
        LinearLayout previewCard = new LinearLayout(context);
        previewCard.setOrientation(LinearLayout.VERTICAL);
        previewCard.setPadding(AndroidUtilities.dp(14), AndroidUtilities.dp(14), AndroidUtilities.dp(14), AndroidUtilities.dp(14));
        GradientDrawable previewBg = new GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                new int[]{0xFF1E1B4B, 0xFF312E81, 0xFF0F172A}
        );
        previewBg.setCornerRadius(AndroidUtilities.dp(18));
        previewCard.setBackground(previewBg);

        TextView previewLabel = new TextView(context);
        previewLabel.setText(LocaleController.getString(R.string.SilentFontLivePreview));
        previewLabel.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 11.5f);
        previewLabel.setTextColor(0xBBA5B4FC);
        previewLabel.setTypeface(AndroidUtilities.bold());
        previewCard.addView(previewLabel, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT, 0, 0, 0, 10));

        // Incoming bubble
        LinearLayout inBubble = new LinearLayout(context);
        inBubble.setOrientation(LinearLayout.VERTICAL);
        inBubble.setPadding(AndroidUtilities.dp(12), AndroidUtilities.dp(8), AndroidUtilities.dp(12), AndroidUtilities.dp(8));
        GradientDrawable inBg = new GradientDrawable();
        inBg.setColor(0xFF1E293B);
        inBg.setCornerRadius(AndroidUtilities.dp(14));
        inBubble.setBackground(inBg);

        previewSender = new TextView(context);
        previewSender.setText("SilentGram VIP");
        previewSender.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13f);
        previewSender.setTextColor(0xFF38BDF8);
        inBubble.addView(previewSender, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT));

        previewInText = new TextView(context);
        previewInText.setText("Assalam-o-Alaikum! Custom fonts look super clean & fast across all chats.");
        previewInText.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 14.5f);
        previewInText.setTextColor(0xFFF1F5F9);
        inBubble.addView(previewInText, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT, 0, 2, 0, 0));
        previewCard.addView(inBubble, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT, Gravity.LEFT, 0, 0, 36, 8));

        // Outgoing bubble
        LinearLayout outBubble = new LinearLayout(context);
        outBubble.setOrientation(LinearLayout.VERTICAL);
        outBubble.setPadding(AndroidUtilities.dp(12), AndroidUtilities.dp(8), AndroidUtilities.dp(12), AndroidUtilities.dp(8));
        GradientDrawable outBg = new GradientDrawable();
        outBg.setColor(0xFF4F46E5);
        outBg.setCornerRadius(AndroidUtilities.dp(14));
        outBubble.setBackground(outBg);

        previewOutText = new TextView(context);
        previewOutText.setText("زبردست! اب پورا ایپ VIP لگ رہا ہے 12:45 ✓✓");
        previewOutText.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 14.5f);
        previewOutText.setTextColor(0xFFFFFFFF);
        outBubble.addView(previewOutText, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT));
        previewCard.addView(outBubble, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT, Gravity.RIGHT, 36, 0, 0, 0));

        updatePreviewTypeface(context, currentFontId);
        contentContainer.addView(previewCard, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 0, 0, 10));

        // 2. Built-in VIP Fonts section.
        addSectionHeader(context, LocaleController.getString(R.string.SilentSectionBuiltInFonts));
        LinearLayout fontCard = createCard(context);

        List<FontOption> allOptions = new ArrayList<>();
        for (FontOption opt : FONT_OPTIONS) {
            allOptions.add(opt);
        }
        String customPath = SilentSettings.getCustomFontPath();
        if (!TextUtils.isEmpty(customPath) && new File(customPath).exists()) {
            allOptions.add(new FontOption(SilentSettings.FONT_CUSTOM, SilentSettings.getCustomFontName(),
                    LocaleController.getString(R.string.SilentFontImportedSub), "SilentGram • Custom Font 123"));
        }

        for (int i = 0; i < allOptions.size(); i++) {
            FontOption opt = allOptions.get(i);
            boolean selected = opt.id.equals(currentFontId);
            addFontOptionRow(fontCard, context, opt, selected, i < allOptions.size() - 1);
        }

        // 3. Import Custom Font & Reset section.
        addSectionHeader(context, LocaleController.getString(R.string.SilentSectionCustomImport));
        LinearLayout importCard = createCard(context);
        addActionRow(importCard, context, 0xFF7C3AED, R.drawable.msg_openin,
                LocaleController.getString(R.string.SilentImportFontTitle),
                LocaleController.getString(R.string.SilentImportFontSub),
                this::openFontFilePicker, true);
        addActionRow(importCard, context, 0xFF475569, R.drawable.msg_reset,
                LocaleController.getString(R.string.SilentResetFontTitle),
                LocaleController.getString(R.string.SilentResetFontSub),
                () -> applyFontSelection(context, SilentSettings.FONT_DEFAULT, null, null, "System Default"), false);
    }

    private void updatePreviewTypeface(Context context, String fontId) {
        Typeface reg = SilentSettings.loadPreviewTypeface(context, fontId, false);
        Typeface bold = SilentSettings.loadPreviewTypeface(context, fontId, true);
        if (previewSender != null) previewSender.setTypeface(bold);
        if (previewInText != null) previewInText.setTypeface(reg);
        if (previewOutText != null) previewOutText.setTypeface(reg);
    }

    private void addFontOptionRow(LinearLayout card, Context context, FontOption opt, boolean selected, boolean divider) {
        LinearLayout row = new LinearLayout(context);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(AndroidUtilities.dp(14), AndroidUtilities.dp(12), AndroidUtilities.dp(14), AndroidUtilities.dp(12));
        row.setBackground(Theme.getSelectorDrawable(false));
        row.setOnClickListener(v -> applyFontSelection(context, opt.id, null, null, opt.name));

        Typeface previewBold = SilentSettings.loadPreviewTypeface(context, opt.id, true);
        Typeface previewReg = SilentSettings.loadPreviewTypeface(context, opt.id, false);

        LinearLayout texts = new LinearLayout(context);
        texts.setOrientation(LinearLayout.VERTICAL);

        TextView tvName = new TextView(context);
        tvName.setText(opt.name);
        tvName.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 16f);
        tvName.setTypeface(previewBold);
        tvName.setTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteBlackText));
        texts.addView(tvName, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));

        TextView tvSample = new TextView(context);
        tvSample.setText(opt.sample);
        tvSample.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13.5f);
        tvSample.setTypeface(previewReg);
        tvSample.setTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteBlueText));
        texts.addView(tvSample, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 2, 0, 0));

        TextView tvSub = new TextView(context);
        tvSub.setText(opt.subtitle);
        tvSub.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12f);
        tvSub.setTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteGrayText2));
        texts.addView(tvSub, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 2, 0, 0));

        row.addView(texts, LayoutHelper.createLinear(0, LayoutHelper.WRAP_CONTENT, 1f, Gravity.CENTER_VERTICAL, 0, 0, 10, 0));

        TextView check = new TextView(context);
        check.setText(selected ? "✓" : "");
        check.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 18f);
        check.setTypeface(Typeface.DEFAULT_BOLD);
        check.setTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteBlueText));
        row.addView(check, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT, Gravity.CENTER_VERTICAL));

        card.addView(row, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));
        if (divider) {
            addDivider(card, context);
        }
    }

    private void applyFontSelection(Context context, String fontId, String customPath, String customName, String displayName) {
        SilentSettings.setSelectedFont(fontId, customPath, customName);
        updatePreviewTypeface(context, fontId);
        if (getParentLayout() != null) {
            getParentLayout().rebuildAllFragmentViews(false, false);
        }
        rebuildContent(context);
        if (getParentActivity() != null) {
            SilentToast.show(getParentActivity(),
                    LocaleController.formatString(R.string.SilentFontAppliedToast, displayName));
        }
    }

    private void openFontFilePicker() {
        Activity activity = getParentActivity();
        if (activity == null) {
            return;
        }
        try {
            Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
            intent.addCategory(Intent.CATEGORY_OPENABLE);
            intent.setType("*/*");
            intent.putExtra(Intent.EXTRA_MIME_TYPES, new String[]{"font/ttf", "font/otf", "application/x-font-ttf", "application/x-font-opentype", "application/octet-stream"});
            startActivityForResult(intent, REQ_PICK_FONT);
        } catch (Throwable e) {
            FileLog.e(e);
            SilentToast.show(activity, LocaleController.getString(R.string.SilentFilePickerError));
        }
    }

    // =========================================================================
    // THEMES UI
    // =========================================================================

    private void buildThemesUI(Context context) {
        String activeId = SilentSettings.getSelectedThemeId();

        // 1. VIP Themes 2-column grid.
        addSectionHeader(context, LocaleController.getString(R.string.SilentSectionVipThemes));
        LinearLayout row = null;
        for (int i = 0; i < THEME_PRESETS.length; i++) {
            ThemePreset preset = THEME_PRESETS[i];
            if (i % 2 == 0) {
                row = new LinearLayout(context);
                row.setOrientation(LinearLayout.HORIZONTAL);
                contentContainer.addView(row, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 0, 0, 10));
            }
            View card = createThemePreviewCard(context, preset, preset.id.equals(activeId));
            int rightMargin = (i % 2 == 0) ? 5 : 0;
            int leftMargin = (i % 2 == 1) ? 5 : 0;
            row.addView(card, LayoutHelper.createLinear(0, LayoutHelper.WRAP_CONTENT, 1f, Gravity.TOP, leftMargin, 0, rightMargin, 0));
        }

        // 2. Official Telegram Themes (1-tap restore).
        addSectionHeader(context, LocaleController.getString(R.string.SilentSectionOfficialThemes));
        LinearLayout officialCard = createCard(context);
        addActionRow(officialCard, context, 0xFF0EA5E9, R.drawable.msg_theme,
                "Telegram Official Day", "Standard Telegram light theme",
                () -> applyOfficialTheme(context, "Day", false, "Telegram Official Day"), true);
        addActionRow(officialCard, context, 0xFF1E293B, R.drawable.msg_theme,
                "Telegram Official Night", "Standard Telegram dark theme",
                () -> applyOfficialTheme(context, "Night", true, "Telegram Official Night"), true);
        addActionRow(officialCard, context, 0xFF1D4ED8, R.drawable.msg_theme,
                "Telegram Dark Blue", "Classic Telegram dark blue",
                () -> applyOfficialTheme(context, "Dark Blue", true, "Telegram Dark Blue"), false);

        // 3. Import Custom .attheme file.
        addSectionHeader(context, LocaleController.getString(R.string.SilentSectionCustomImport));
        LinearLayout importCard = createCard(context);
        addActionRow(importCard, context, 0xFF8B5CF6, R.drawable.msg_openin,
                LocaleController.getString(R.string.SilentImportThemeTitle),
                LocaleController.getString(R.string.SilentImportThemeSub),
                this::openThemeFilePicker, false);
    }

    private View createThemePreviewCard(Context context, ThemePreset preset, boolean selected) {
        LinearLayout card = new LinearLayout(context);
        card.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable cardBg = new GradientDrawable();
        cardBg.setColor(Theme.getColor(Theme.key_windowBackgroundWhite));
        cardBg.setCornerRadius(AndroidUtilities.dp(16));
        if (selected) {
            cardBg.setStroke(AndroidUtilities.dp(2), preset.accentColor);
        } else {
            cardBg.setStroke(AndroidUtilities.dp(1), 0x22888888);
        }
        card.setBackground(cardBg);
        card.setClipToOutline(true);
        card.setOnClickListener(v -> applyPresetTheme(context, preset));

        // Mini chat mockup area
        LinearLayout mockup = new LinearLayout(context);
        mockup.setOrientation(LinearLayout.VERTICAL);
        mockup.setBackgroundColor(preset.bgColor);

        // Mini top bar
        LinearLayout topBar = new LinearLayout(context);
        topBar.setOrientation(LinearLayout.HORIZONTAL);
        topBar.setGravity(Gravity.CENTER_VERTICAL);
        topBar.setBackgroundColor(preset.headerColor);
        topBar.setPadding(AndroidUtilities.dp(10), AndroidUtilities.dp(7), AndroidUtilities.dp(10), AndroidUtilities.dp(7));

        View avatarDot = new View(context);
        GradientDrawable avatarBg = new GradientDrawable();
        avatarBg.setShape(GradientDrawable.OVAL);
        avatarBg.setColor(preset.accentColor);
        avatarDot.setBackground(avatarBg);
        topBar.addView(avatarDot, LayoutHelper.createLinear(14, 14, 0, 0, 6, 0));

        View titleBar = new View(context);
        GradientDrawable titleBg = new GradientDrawable();
        titleBg.setCornerRadius(AndroidUtilities.dp(3));
        titleBg.setColor(preset.dark ? 0xCCFFFFFF : 0xCC1E293B);
        titleBar.setBackground(titleBg);
        topBar.addView(titleBar, LayoutHelper.createLinear(56, 6));

        mockup.addView(topBar, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));

        // Mini chat bubbles
        LinearLayout bubbles = new LinearLayout(context);
        bubbles.setOrientation(LinearLayout.VERTICAL);
        bubbles.setPadding(AndroidUtilities.dp(10), AndroidUtilities.dp(10), AndroidUtilities.dp(10), AndroidUtilities.dp(10));

        View inBubble = new View(context);
        GradientDrawable inBg = new GradientDrawable();
        inBg.setColor(preset.bubbleInColor);
        inBg.setCornerRadius(AndroidUtilities.dp(8));
        inBubble.setBackground(inBg);
        bubbles.addView(inBubble, LayoutHelper.createLinear(76, 16, Gravity.LEFT, 0, 0, 0, 6));

        View outBubble = new View(context);
        GradientDrawable outBg = new GradientDrawable();
        outBg.setColor(preset.bubbleOutColor);
        outBg.setCornerRadius(AndroidUtilities.dp(8));
        outBubble.setBackground(outBg);
        bubbles.addView(outBubble, LayoutHelper.createLinear(84, 16, Gravity.RIGHT, 0, 0, 0, 6));

        View inBubble2 = new View(context);
        GradientDrawable inBg2 = new GradientDrawable();
        inBg2.setColor(preset.bubbleInColor);
        inBg2.setCornerRadius(AndroidUtilities.dp(8));
        inBubble2.setBackground(inBg2);
        bubbles.addView(inBubble2, LayoutHelper.createLinear(54, 14, Gravity.LEFT));

        mockup.addView(bubbles, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));
        card.addView(mockup, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));

        // Footer with name + active badge
        LinearLayout footer = new LinearLayout(context);
        footer.setOrientation(LinearLayout.VERTICAL);
        footer.setPadding(AndroidUtilities.dp(10), AndroidUtilities.dp(9), AndroidUtilities.dp(10), AndroidUtilities.dp(10));

        LinearLayout nameRow = new LinearLayout(context);
        nameRow.setOrientation(LinearLayout.HORIZONTAL);
        nameRow.setGravity(Gravity.CENTER_VERTICAL);

        TextView tvName = new TextView(context);
        tvName.setText(preset.name);
        tvName.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13.5f);
        tvName.setTypeface(AndroidUtilities.bold());
        tvName.setSingleLine(true);
        tvName.setEllipsize(TextUtils.TruncateAt.END);
        tvName.setTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteBlackText));
        nameRow.addView(tvName, LayoutHelper.createLinear(0, LayoutHelper.WRAP_CONTENT, 1f));

        if (selected) {
            TextView badge = new TextView(context);
            badge.setText("✓");
            badge.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13f);
            badge.setTypeface(Typeface.DEFAULT_BOLD);
            badge.setTextColor(preset.accentColor);
            nameRow.addView(badge, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT, 4, 0, 0, 0));
        }
        footer.addView(nameRow, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));

        TextView tvSub = new TextView(context);
        tvSub.setText(preset.subtitle);
        tvSub.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 11f);
        tvSub.setSingleLine(true);
        tvSub.setEllipsize(TextUtils.TruncateAt.END);
        tvSub.setTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteGrayText2));
        footer.addView(tvSub, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 2, 0, 0));

        card.addView(footer, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));
        return card;
    }

    private void applyPresetTheme(Context context, ThemePreset preset) {
        try {
            File tmp = new File(context.getCacheDir(), preset.id + ".attheme");
            try (InputStream in = context.getAssets().open(preset.assetName);
                 FileOutputStream out = new FileOutputStream(tmp)) {
                byte[] buf = new byte[8192];
                int n;
                while ((n = in.read(buf)) > 0) {
                    out.write(buf, 0, n);
                }
            }
            applyThemeFileInternal(context, tmp, preset.id + ".attheme", preset.id, preset.name);
        } catch (Throwable e) {
            FileLog.e(e);
            if (getParentActivity() != null) {
                SilentToast.show(getParentActivity(), LocaleController.getString(R.string.SilentThemeApplyError));
            }
        }
    }

    private void applyThemeFileInternal(Context context, File file, String fileName, String themeId, String displayName) {
        Theme.ThemeInfo applied = Theme.applyThemeFile(file, fileName, null, false);
        if (applied != null) {
            SilentSettings.setSelectedThemeId(themeId);
            try {
                SharedPreferences.Editor editor = ApplicationLoader.applicationContext
                        .getSharedPreferences("themeconfig", Activity.MODE_PRIVATE).edit();
                editor.putString(applied.isDark() ? "lastDarkTheme" : "lastDayTheme", applied.getKey());
                editor.apply();
            } catch (Throwable ignored) {
            }
            Theme.turnOffAutoNight(this);
            if (getParentLayout() != null) {
                getParentLayout().rebuildAllFragmentViews(false, false);
            }
            NotificationCenter.getGlobalInstance().postNotificationName(NotificationCenter.didSetNewTheme, false, true);
            if (getParentActivity() != null) {
                SilentToast.show(getParentActivity(),
                        LocaleController.formatString(R.string.SilentThemeAppliedToast, displayName));
            }
        } else if (getParentActivity() != null) {
            SilentToast.show(getParentActivity(), LocaleController.getString(R.string.SilentThemeApplyError));
        }
    }

    private void applyOfficialTheme(Context context, String key, boolean isNight, String displayName) {
        Theme.ThemeInfo info = Theme.getTheme(key);
        if (info == null) {
            return;
        }
        SilentSettings.setSelectedThemeId("");
        Theme.turnOffAutoNight(this);
        Theme.applyTheme(info, false);
        try {
            SharedPreferences.Editor editor = ApplicationLoader.applicationContext
                    .getSharedPreferences("themeconfig", Activity.MODE_PRIVATE).edit();
            editor.putString(isNight ? "lastDarkTheme" : "lastDayTheme", info.getKey());
            editor.apply();
        } catch (Throwable ignored) {
        }
        if (getParentLayout() != null) {
            getParentLayout().rebuildAllFragmentViews(false, false);
        }
        NotificationCenter.getGlobalInstance().postNotificationName(NotificationCenter.didSetNewTheme, false, true);
        if (getParentActivity() != null) {
            SilentToast.show(getParentActivity(),
                    LocaleController.formatString(R.string.SilentThemeAppliedToast, displayName));
        }
    }

    private void openThemeFilePicker() {
        Activity activity = getParentActivity();
        if (activity == null) {
            return;
        }
        try {
            Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
            intent.addCategory(Intent.CATEGORY_OPENABLE);
            intent.setType("*/*");
            startActivityForResult(intent, REQ_PICK_THEME);
        } catch (Throwable e) {
            FileLog.e(e);
            SilentToast.show(activity, LocaleController.getString(R.string.SilentFilePickerError));
        }
    }

    // =========================================================================
    // ACTIVITY RESULT (Custom .ttf/.otf Font or .attheme Import)
    // =========================================================================

    @Override
    public void onActivityResultFragment(int requestCode, int resultCode, Intent data) {
        if (resultCode != Activity.RESULT_OK || data == null || data.getData() == null) {
            return;
        }
        Context context = getParentActivity();
        if (context == null) {
            return;
        }
        Uri uri = data.getData();
        String pickedName = queryDisplayName(context, uri);

        if (requestCode == REQ_PICK_FONT) {
            handleImportedFont(context, uri, pickedName);
        } else if (requestCode == REQ_PICK_THEME) {
            handleImportedTheme(context, uri, pickedName);
        }
    }

    private void handleImportedFont(Context context, Uri uri, String pickedName) {
        try {
            File dest = new File(ApplicationLoader.getFilesDirFixed(), "silent_custom_font.ttf");
            File tmp = new File(context.getCacheDir(), "silent_custom_font_test.ttf");
            copyUriToFile(context, uri, tmp);
            if (tmp.length() < 1024 || tmp.length() > 20 * 1024 * 1024) {
                SilentToast.show(context, LocaleController.getString(R.string.SilentInvalidFontFile));
                return;
            }
            // Validate font parses cleanly before activating.
            Typeface test = Typeface.createFromFile(tmp);
            if (test == null) {
                SilentToast.show(context, LocaleController.getString(R.string.SilentInvalidFontFile));
                return;
            }
            AndroidUtilities.copyFile(tmp, dest);
            String cleanName = TextUtils.isEmpty(pickedName) ? "Custom Font"
                    : pickedName.replaceAll("(?i)\\.(ttf|otf)$", "");
            applyFontSelection(context, SilentSettings.FONT_CUSTOM, dest.getAbsolutePath(), cleanName, cleanName);
        } catch (Throwable e) {
            FileLog.e(e);
            SilentToast.show(context, LocaleController.getString(R.string.SilentInvalidFontFile));
        }
    }

    private void handleImportedTheme(Context context, Uri uri, String pickedName) {
        try {
            String cleanName = TextUtils.isEmpty(pickedName) ? "Custom Theme"
                    : pickedName.replaceAll("(?i)\\.attheme$", "");
            String safeFileName = cleanName.replaceAll("[^a-zA-Z0-9_\\- ]", "_") + ".attheme";
            File tmp = new File(context.getCacheDir(), safeFileName);
            copyUriToFile(context, uri, tmp);
            if (!looksLikeAtthemeFile(tmp)) {
                SilentToast.show(context, LocaleController.getString(R.string.SilentInvalidThemeFile));
                return;
            }
            applyThemeFileInternal(context, tmp, safeFileName, cleanName, cleanName);
        } catch (Throwable e) {
            FileLog.e(e);
            SilentToast.show(context, LocaleController.getString(R.string.SilentInvalidThemeFile));
        }
    }

    private static boolean looksLikeAtthemeFile(File file) {
        if (file == null || !file.exists() || file.length() < 32 || file.length() > 15 * 1024 * 1024) {
            return false;
        }
        int validLines = 0;
        try (BufferedReader br = new BufferedReader(new InputStreamReader(new FileInputStream(file)))) {
            String line;
            int inspected = 0;
            while ((line = br.readLine()) != null && inspected < 40) {
                inspected++;
                int eq = line.indexOf('=');
                if (eq > 0 && eq < line.length() - 1) {
                    validLines++;
                    if (validLines >= 3) {
                        return true;
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    private static void copyUriToFile(Context context, Uri uri, File dest) throws Exception {
        try (InputStream in = context.getContentResolver().openInputStream(uri);
             FileOutputStream out = new FileOutputStream(dest)) {
            if (in == null) {
                throw new IllegalStateException("Unable to open selected file");
            }
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) {
                out.write(buf, 0, n);
            }
        }
    }

    private static String queryDisplayName(Context context, Uri uri) {
        try (Cursor c = context.getContentResolver().query(uri, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (c != null && c.moveToFirst()) {
                return c.getString(0);
            }
        } catch (Throwable ignored) {
        }
        return uri.getLastPathSegment();
    }

    // =========================================================================
    // SHARED UI HELPERS
    // =========================================================================

    private void addSectionHeader(Context context, String title) {
        TextView tv = new TextView(context);
        tv.setText(title);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13.5f);
        tv.setTypeface(AndroidUtilities.bold());
        tv.setTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteBlueHeader));
        tv.setPadding(AndroidUtilities.dp(8), AndroidUtilities.dp(12), AndroidUtilities.dp(8), AndroidUtilities.dp(6));
        contentContainer.addView(tv, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));
    }

    private LinearLayout createCard(Context context) {
        LinearLayout card = new LinearLayout(context);
        card.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(Theme.getColor(Theme.key_windowBackgroundWhite));
        bg.setCornerRadius(AndroidUtilities.dp(16));
        card.setBackground(bg);
        card.setClipToOutline(true);
        contentContainer.addView(card, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 0, 0, 4));
        return card;
    }

    private void addActionRow(LinearLayout card, Context context, int iconBg, int iconRes,
                              String title, String subtitle, Runnable onClick, boolean divider) {
        LinearLayout row = new LinearLayout(context);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(AndroidUtilities.dp(14), AndroidUtilities.dp(11), AndroidUtilities.dp(14), AndroidUtilities.dp(11));
        row.setBackground(Theme.getSelectorDrawable(false));
        row.setOnClickListener(v -> onClick.run());

        FrameLayout badge = new FrameLayout(context);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(iconBg);
        bg.setCornerRadius(AndroidUtilities.dp(10));
        badge.setBackground(bg);
        ImageView iv = new ImageView(context);
        iv.setImageResource(iconRes);
        iv.setColorFilter(0xFFFFFFFF);
        iv.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        badge.addView(iv, LayoutHelper.createFrame(20, 20, Gravity.CENTER));
        row.addView(badge, LayoutHelper.createLinear(34, 34, Gravity.CENTER_VERTICAL, 0, 0, 14, 0));

        LinearLayout texts = new LinearLayout(context);
        texts.setOrientation(LinearLayout.VERTICAL);
        TextView tvTitle = new TextView(context);
        tvTitle.setText(title);
        tvTitle.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 15.5f);
        tvTitle.setTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteBlackText));
        texts.addView(tvTitle, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));

        if (!TextUtils.isEmpty(subtitle)) {
            TextView tvSub = new TextView(context);
            tvSub.setText(subtitle);
            tvSub.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12.5f);
            tvSub.setTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteGrayText2));
            texts.addView(tvSub, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 2, 0, 0));
        }
        row.addView(texts, LayoutHelper.createLinear(0, LayoutHelper.WRAP_CONTENT, 1f));

        card.addView(row, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));
        if (divider) {
            addDivider(card, context);
        }
    }

    private void addDivider(LinearLayout card, Context context) {
        View d = new View(context);
        d.setBackgroundColor(Theme.getColor(Theme.key_divider));
        card.addView(d, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, 1, 14, 0, 0, 0));
    }
}
