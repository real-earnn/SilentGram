package org.telegram.ui;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.BuildVars;
import org.telegram.messenger.LocaleController;
import org.telegram.messenger.MediaDataController;
import org.telegram.messenger.R;
import org.telegram.messenger.SilentFloatingWindow;
import org.telegram.messenger.SilentSettings;
import org.telegram.messenger.SilentToast;
import org.telegram.tgnet.TLRPC;
import org.telegram.tgnet.tl.TL_account;
import org.telegram.tgnet.tl.TL_stars;
import org.telegram.ui.ActionBar.ActionBar;
import org.telegram.ui.ActionBar.AlertDialog;
import org.telegram.ui.ActionBar.BaseFragment;
import org.telegram.ui.ActionBar.Theme;
import org.telegram.ui.Components.AnimatedEmojiDrawable;
import org.telegram.ui.Components.LayoutHelper;
import org.telegram.ui.Components.Reactions.ReactionsLayoutInBubble;
import org.telegram.ui.Components.Switch;
import org.telegram.utils.settings.SharedSettings;

import java.util.ArrayList;
import java.util.List;

/**
 * SilentGram Features Hub (opened from Settings → SilentGram Features).
 *
 * Cleanly categorized into:
 *   1. Privacy & Control (Per-Account Ghost Mode, Anti-Delete, Edit History, Chat Lock, Confirm Before Call)
 *   2. Appearance & UI (Change Font, Change Theme, Auto-Hide Bars on Scroll)
 *   3. Chats & Media (Double-Tap Reaction emoji panel, Download Boost,
 *      Hybrid Offline Voice-to-Text, Video Gestures, Auto-Download, Scheduled)
 *   4. Tools & Power Features (Bot API Tester, Templates, Notes)
 *   5. Developer (standalone VIP Developer page entry)
 */
public class SilentGramMenuActivity extends BaseFragment {

    private SelectAnimatedEmojiDialog.SelectAnimatedEmojiDialogWindow selectAnimatedEmojiDialog;
    private DoubleTapReactionRow doubleTapReactionRow;
    private TextView fontValueView;
    private TextView themeValueView;

    @Override
    public void onResume() {
        super.onResume();
        if (fontValueView != null) {
            fontValueView.setText(SilentAppearanceActivity.getCurrentFontDisplayName());
        }
        if (themeValueView != null) {
            themeValueView.setText(SilentAppearanceActivity.getCurrentThemeDisplayName());
        }
    }

    @Override
    public View createView(Context context) {
        actionBar.setBackButtonImage(R.drawable.ic_ab_back);
        actionBar.setTitle(LocaleController.getString(R.string.SilentFeaturesTitle));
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

        LinearLayout content = new LinearLayout(context);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(AndroidUtilities.dp(14), AndroidUtilities.dp(14), AndroidUtilities.dp(14), AndroidUtilities.dp(28));
        scrollView.addView(content, LayoutHelper.createScroll(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, Gravity.TOP));

        // 0. Branded SilentGram Header Card.
        addBrandingHeader(content, context);

        // 1. Privacy & Control (per-account isolation for Ghost Mode, Anti-Delete & Edit History).
        addSectionTitle(content, context, LocaleController.getString(R.string.SilentSectionPrivacy));
        LinearLayout privacyCard = createSectionCard(content, context);
        addToggleRow(privacyCard, context,
                0xFF6D28D9, R.drawable.msg_secret,
                LocaleController.getString(R.string.SilentGhostModeTitle),
                LocaleController.getString(R.string.SilentGhostModeSub),
                SilentSettings.isGhostModeEnabled(currentAccount),
                checked -> {
                    SilentSettings.setGhostModeEnabled(currentAccount, checked);
                    if (checked) {
                        org.telegram.tgnet.ConnectionsManager.sendGhostOfflineForAccount(currentAccount);
                    }
                    if (getParentActivity() != null) {
                        SilentToast.show(getParentActivity(), LocaleController.getString(
                                checked ? R.string.SilentGhostModeEnabledToast : R.string.SilentGhostModeDisabledToast));
                    }
                }, true);
        addToggleRow(privacyCard, context,
                0xFFDC2626, R.drawable.msg_delete,
                LocaleController.getString(R.string.SilentAntiDeleteTitle),
                LocaleController.getString(R.string.SilentAntiDeleteSub),
                SilentSettings.isAntiDeleteEnabled(currentAccount),
                checked -> SilentSettings.setAntiDeleteEnabled(currentAccount, checked), true);
        addToggleRow(privacyCard, context,
                0xFFD97706, R.drawable.msg_edit,
                LocaleController.getString(R.string.SilentEditHistoryTitle),
                LocaleController.getString(R.string.SilentEditHistorySub),
                SilentSettings.isEditHistoryEnabled(currentAccount),
                checked -> SilentSettings.setEditHistoryEnabled(currentAccount, checked), true);
        addNavRow(privacyCard, context,
                0xFF2563EB, R.drawable.msg_secret,
                LocaleController.getString(R.string.SilentChatLockTitle),
                LocaleController.getString(R.string.SilentMenuChatLockSub),
                () -> presentFragment(new SilentChatLockActivity()), true);
        addToggleRow(privacyCard, context,
                0xFF059669, R.drawable.msg_calls,
                LocaleController.getString(R.string.SilentConfirmCallTitle),
                LocaleController.getString(R.string.SilentConfirmCallSub),
                SharedSettings.silentConfirmCall.get(),
                SharedSettings.silentConfirmCall::set, false);

        // 2. Appearance & UI (VIP Fonts, VIP Themes, Auto-Hide Bars on Scroll).
        addSectionTitle(content, context, LocaleController.getString(R.string.SilentSectionAppearance));
        LinearLayout appearanceCard = createSectionCard(content, context);
        final TextView[] fontValRef = new TextView[1];
        addValueRow(appearanceCard, context,
                0xFF8B5CF6, R.drawable.msg_edit,
                LocaleController.getString(R.string.SilentChangeFontTitle),
                LocaleController.getString(R.string.SilentChangeFontSub),
                SilentAppearanceActivity.getCurrentFontDisplayName(),
                fontValRef,
                () -> presentFragment(new SilentAppearanceActivity(SilentAppearanceActivity.MODE_FONTS)), true);
        fontValueView = fontValRef[0];

        final TextView[] themeValRef = new TextView[1];
        addValueRow(appearanceCard, context,
                0xFF0EA5E9, R.drawable.msg_theme,
                LocaleController.getString(R.string.SilentChangeThemeTitle),
                LocaleController.getString(R.string.SilentChangeThemeSub),
                SilentAppearanceActivity.getCurrentThemeDisplayName(),
                themeValRef,
                () -> presentFragment(new SilentAppearanceActivity(SilentAppearanceActivity.MODE_THEMES)), true);
        themeValueView = themeValRef[0];

        addToggleRow(appearanceCard, context,
                0xFF0891B2, R.drawable.msg_viewintopic,
                LocaleController.getString(R.string.SilentAutoHideBarsTitle),
                LocaleController.getString(R.string.SilentAutoHideBarsSub),
                SilentSettings.isAutoHideBarsEnabled(),
                SilentSettings::setAutoHideBarsEnabled, false);

        // 3. Chats & Media.
        addSectionTitle(content, context, LocaleController.getString(R.string.SilentSectionChatsMedia));
        LinearLayout mediaCard = createSectionCard(content, context);

        // Double-Tap Reaction row with live emoji icon on right — tap opens full emoji panel.
        doubleTapReactionRow = new DoubleTapReactionRow(context);
        doubleTapReactionRow.update(false);
        doubleTapReactionRow.setOnClickListener(v -> showDoubleTapReactionDialog(doubleTapReactionRow));
        mediaCard.addView(doubleTapReactionRow, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));
        addDivider(mediaCard, context);

        // Download Boost picker row.
        final TextView[] boostValueRef = new TextView[1];
        addValueRow(mediaCard, context,
                0xFF0284C7, R.drawable.msg_download,
                LocaleController.getString(R.string.SilentDownloadBoostTitle),
                LocaleController.getString(R.string.SilentDownloadBoostSub),
                boostLabel(SharedSettings.silentDownloadBoost.get()),
                boostValueRef,
                () -> showDownloadBoostPicker(context, boostValueRef[0]), true);

        // Hybrid Offline Voice-to-Text toggle.
        addToggleRow(mediaCard, context,
                0xFF7C3AED, R.drawable.msg_voice_pip,
                LocaleController.getString(R.string.SilentHybridVoiceTitle),
                LocaleController.getString(R.string.SilentHybridVoiceSub),
                SharedSettings.silentHybridVoiceToText.get(),
                SharedSettings.silentHybridVoiceToText::set, true);

        // Video Player Gestures toggle.
        addToggleRow(mediaCard, context,
                0xFFEA580C, R.drawable.msg_videocall,
                LocaleController.getString(R.string.SilentVideoGesturesTitle),
                LocaleController.getString(R.string.SilentVideoGesturesSub),
                SharedSettings.silentVideoGestures.get(),
                SharedSettings.silentVideoGestures::set, true);

        addNavRow(mediaCard, context,
                0xFF0891B2, R.drawable.msg_media,
                LocaleController.getString(R.string.SilentAutoDownloadTitle),
                LocaleController.getString(R.string.SilentMenuAutoDownloadSub),
                () -> presentFragment(new SilentAutoDownloadActivity()), true);
        addNavRow(mediaCard, context,
                0xFF0EA5E9, R.drawable.msg_calendar,
                LocaleController.getString(R.string.SilentScheduledTitle),
                LocaleController.getString(R.string.SilentMenuScheduledSub),
                () -> presentFragment(new SilentScheduledActivity()), false);

        // 4. Tools & Power Features.
        addSectionTitle(content, context, LocaleController.getString(R.string.SilentSectionTools));
        LinearLayout toolsCard = createSectionCard(content, context);
        addNavRow(toolsCard, context,
                0xFF059669, R.drawable.msg_addcontact,
                LocaleController.getString(R.string.SilentReferralTitle),
                LocaleController.getString(R.string.SilentReferralMenuSub),
                () -> presentFragment(new SilentReferralActivity()), true);
        addNavRow(toolsCard, context,
                0xFF1D4ED8, R.drawable.msg_bot,
                LocaleController.getString(R.string.SilentBotTesterTitle),
                LocaleController.getString(R.string.SilentMenuBotTesterSub),
                () -> presentFragment(new SilentBotTesterActivity()), true);
        addNavRow(toolsCard, context,
                0xFFD97706, R.drawable.msg_saved,
                LocaleController.getString(R.string.SilentTemplatesTitle),
                LocaleController.getString(R.string.SilentMenuTemplatesSub),
                () -> presentFragment(new SilentTemplatesActivity()), true);
        addNavRow(toolsCard, context,
                0xFFEA580C, R.drawable.msg_edit,
                LocaleController.getString(R.string.SilentNotesTitle),
                LocaleController.getString(R.string.SilentMenuNotesSub),
                () -> presentFragment(new SilentNotesActivity()), false);

        // 5. Developer — standalone section right below Tools.
        addSectionTitle(content, context, LocaleController.getString(R.string.SilentSectionDeveloper));
        LinearLayout devCard = createSectionCard(content, context);
        addNavRow(devCard, context,
                0xFF7C3AED, R.drawable.settings_gram_24,
                LocaleController.getString(R.string.SilentDeveloperTitle),
                LocaleController.getString(R.string.SilentMenuDeveloperSub),
                () -> presentFragment(new SilentDeveloperActivity()), false);

        return fragmentView;
    }

    private void addBrandingHeader(LinearLayout parent, Context context) {
        LinearLayout card = new LinearLayout(context);
        card.setOrientation(LinearLayout.HORIZONTAL);
        card.setGravity(Gravity.CENTER_VERTICAL);
        card.setPadding(AndroidUtilities.dp(16), AndroidUtilities.dp(16), AndroidUtilities.dp(16), AndroidUtilities.dp(16));
        GradientDrawable bg = new GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                new int[]{0xFF3B0764, 0xFF6D28D9, 0xFF1E3A8A}
        );
        bg.setCornerRadius(AndroidUtilities.dp(18));
        bg.setStroke(AndroidUtilities.dp(1), 0x55FBBF24);
        card.setBackground(bg);

        ImageView logo = new ImageView(context);
        logo.setImageResource(R.drawable.icon_plane_crescent);
        logo.setScaleType(ImageView.ScaleType.FIT_CENTER);
        card.addView(logo, LayoutHelper.createLinear(52, 52, Gravity.CENTER_VERTICAL, 0, 0, 14, 0));

        LinearLayout texts = new LinearLayout(context);
        texts.setOrientation(LinearLayout.VERTICAL);
        TextView title = new TextView(context);
        title.setText("SilentGram");
        title.setTextSize(20);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setTextColor(0xFFFFFFFF);
        texts.addView(title, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));

        TextView sub = new TextView(context);
        sub.setText("v" + BuildVars.BUILD_VERSION_STRING + "  •  " + LocaleController.getString(R.string.SilentTagline));
        sub.setTextSize(12.5f);
        sub.setTextColor(0xDDE9D5FF);
        texts.addView(sub, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 3, 0, 0));

        card.addView(texts, LayoutHelper.createLinear(0, LayoutHelper.WRAP_CONTENT, 1f));
        parent.addView(card, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 0, 0, 6));
    }

    private void addSectionTitle(LinearLayout parent, Context context, String title) {
        TextView tv = new TextView(context);
        tv.setText(title);
        tv.setTextSize(13.5f);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        tv.setTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteBlueHeader));
        tv.setPadding(AndroidUtilities.dp(8), AndroidUtilities.dp(14), AndroidUtilities.dp(8), AndroidUtilities.dp(6));
        parent.addView(tv, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));
    }

    private LinearLayout createSectionCard(LinearLayout parent, Context context) {
        LinearLayout card = new LinearLayout(context);
        card.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(Theme.getColor(Theme.key_windowBackgroundWhite));
        bg.setCornerRadius(AndroidUtilities.dp(16));
        card.setBackground(bg);
        card.setClipToOutline(true);
        parent.addView(card, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 0, 0, 4));
        return card;
    }

    private FrameLayout makeIconBadge(Context context, int bgColor, int iconRes) {
        FrameLayout badge = new FrameLayout(context);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(bgColor);
        bg.setCornerRadius(AndroidUtilities.dp(10));
        badge.setBackground(bg);
        ImageView iv = new ImageView(context);
        iv.setImageResource(iconRes);
        iv.setColorFilter(0xFFFFFFFF);
        iv.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        badge.addView(iv, LayoutHelper.createFrame(20, 20, Gravity.CENTER));
        return badge;
    }

    private void addNavRow(LinearLayout card, Context context, int iconBg, int iconRes, String title, String subtitle, Runnable onClick, boolean divider) {
        LinearLayout row = new LinearLayout(context);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(AndroidUtilities.dp(14), AndroidUtilities.dp(11), AndroidUtilities.dp(14), AndroidUtilities.dp(11));
        row.setBackground(Theme.getSelectorDrawable(false));
        row.setOnClickListener(v -> onClick.run());

        row.addView(makeIconBadge(context, iconBg, iconRes), LayoutHelper.createLinear(34, 34, Gravity.CENTER_VERTICAL, 0, 0, 14, 0));

        LinearLayout texts = new LinearLayout(context);
        texts.setOrientation(LinearLayout.VERTICAL);
        TextView tvTitle = new TextView(context);
        tvTitle.setText(title);
        tvTitle.setTextSize(15.5f);
        tvTitle.setTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteBlackText));
        texts.addView(tvTitle, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));

        if (subtitle != null && !subtitle.isEmpty()) {
            TextView tvSub = new TextView(context);
            tvSub.setText(subtitle);
            tvSub.setTextSize(12.5f);
            tvSub.setTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteGrayText2));
            texts.addView(tvSub, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 2, 0, 0));
        }
        row.addView(texts, LayoutHelper.createLinear(0, LayoutHelper.WRAP_CONTENT, 1f));

        card.addView(row, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));
        if (divider) {
            addDivider(card, context);
        }
    }

    private interface BoolCallback {
        void onChanged(boolean value);
    }

    private void addToggleRow(LinearLayout card, Context context, int iconBg, int iconRes, String title, String subtitle, boolean initial, BoolCallback onChange, boolean divider) {
        LinearLayout row = new LinearLayout(context);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(AndroidUtilities.dp(14), AndroidUtilities.dp(11), AndroidUtilities.dp(14), AndroidUtilities.dp(11));
        row.setBackground(Theme.getSelectorDrawable(false));

        row.addView(makeIconBadge(context, iconBg, iconRes), LayoutHelper.createLinear(34, 34, Gravity.CENTER_VERTICAL, 0, 0, 14, 0));

        LinearLayout texts = new LinearLayout(context);
        texts.setOrientation(LinearLayout.VERTICAL);
        TextView tvTitle = new TextView(context);
        tvTitle.setText(title);
        tvTitle.setTextSize(15.5f);
        tvTitle.setTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteBlackText));
        texts.addView(tvTitle, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));

        if (subtitle != null && !subtitle.isEmpty()) {
            TextView tvSub = new TextView(context);
            tvSub.setText(subtitle);
            tvSub.setTextSize(12.5f);
            tvSub.setTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteGrayText2));
            texts.addView(tvSub, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 2, 0, 0));
        }
        row.addView(texts, LayoutHelper.createLinear(0, LayoutHelper.WRAP_CONTENT, 1f, Gravity.CENTER_VERTICAL, 0, 0, 10, 0));

        Switch toggle = new Switch(context);
        toggle.setColors(Theme.key_switchTrack, Theme.key_switchTrackChecked, Theme.key_windowBackgroundWhite, Theme.key_windowBackgroundWhite);
        toggle.setChecked(initial, false);
        row.addView(toggle, LayoutHelper.createLinear(37, 20, Gravity.CENTER_VERTICAL));

        row.setOnClickListener(v -> {
            boolean next = !toggle.isChecked();
            toggle.setChecked(next, true);
            onChange.onChanged(next);
        });

        card.addView(row, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));
        if (divider) {
            addDivider(card, context);
        }
    }

    private void addValueRow(LinearLayout card, Context context, int iconBg, int iconRes, String title, String subtitle, String initialValue, TextView[] outValueView, Runnable onClick, boolean divider) {
        LinearLayout row = new LinearLayout(context);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(AndroidUtilities.dp(14), AndroidUtilities.dp(11), AndroidUtilities.dp(14), AndroidUtilities.dp(11));
        row.setBackground(Theme.getSelectorDrawable(false));
        row.setOnClickListener(v -> onClick.run());

        row.addView(makeIconBadge(context, iconBg, iconRes), LayoutHelper.createLinear(34, 34, Gravity.CENTER_VERTICAL, 0, 0, 14, 0));

        LinearLayout texts = new LinearLayout(context);
        texts.setOrientation(LinearLayout.VERTICAL);
        TextView tvTitle = new TextView(context);
        tvTitle.setText(title);
        tvTitle.setTextSize(15.5f);
        tvTitle.setTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteBlackText));
        texts.addView(tvTitle, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));

        if (subtitle != null && !subtitle.isEmpty()) {
            TextView tvSub = new TextView(context);
            tvSub.setText(subtitle);
            tvSub.setTextSize(12.5f);
            tvSub.setTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteGrayText2));
            texts.addView(tvSub, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 2, 0, 0));
        }
        row.addView(texts, LayoutHelper.createLinear(0, LayoutHelper.WRAP_CONTENT, 1f, Gravity.CENTER_VERTICAL, 0, 0, 10, 0));

        TextView valueView = new TextView(context);
        valueView.setText(initialValue);
        valueView.setTextSize(14.5f);
        valueView.setTypeface(Typeface.DEFAULT_BOLD);
        valueView.setTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteBlueText));
        row.addView(valueView, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT, Gravity.CENTER_VERTICAL));
        outValueView[0] = valueView;

        card.addView(row, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));
        if (divider) {
            addDivider(card, context);
        }
    }

    private void addDivider(LinearLayout card, Context context) {
        View d = new View(context);
        d.setBackgroundColor(Theme.getColor(Theme.key_divider));
        card.addView(d, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, 1, 62, 0, 0, 0));
    }

    private String boostLabel(int level) {
        if (level >= 2) {
            return LocaleController.getString(R.string.SilentDownloadBoostExtreme);
        } else if (level == 1) {
            return LocaleController.getString(R.string.SilentDownloadBoostFast);
        }
        return LocaleController.getString(R.string.SilentDownloadBoostNormal);
    }

    private void showDownloadBoostPicker(Context context, TextView valueView) {
        String[] labels = new String[]{
                LocaleController.getString(R.string.SilentDownloadBoostNormal),
                LocaleController.getString(R.string.SilentDownloadBoostFast),
                LocaleController.getString(R.string.SilentDownloadBoostExtreme)
        };
        AlertDialog.Builder builder = new AlertDialog.Builder(context);
        builder.setTitle(LocaleController.getString(R.string.SilentDownloadBoostTitle));
        builder.setItems(labels, (d, which) -> {
            SharedSettings.silentDownloadBoost.set(which);
            if (valueView != null) {
                valueView.setText(boostLabel(which));
            }
        });
        showDialog(builder.create());
    }

    private void showDoubleTapReactionDialog(DoubleTapReactionRow cell) {
        if (selectAnimatedEmojiDialog != null || getContext() == null) {
            return;
        }
        final SelectAnimatedEmojiDialog.SelectAnimatedEmojiDialogWindow[] popup = new SelectAnimatedEmojiDialog.SelectAnimatedEmojiDialogWindow[1];
        int xoff = 0, yoff = 0;
        AnimatedEmojiDrawable.SwapAnimatedEmojiDrawable scrimDrawable = null;
        View scrimDrawableParent = null;
        if (cell != null) {
            scrimDrawable = cell.imageDrawable;
            scrimDrawableParent = cell;
            if (cell.imageDrawable != null) {
                cell.imageDrawable.play();
                cell.updateImageBounds();
                AndroidUtilities.rectTmp2.set(cell.imageDrawable.getBounds());
                yoff = -(cell.getHeight() - AndroidUtilities.rectTmp2.centerY()) - AndroidUtilities.dp(16);
                int popupWidth = (int) Math.min(AndroidUtilities.dp(340 - 16), AndroidUtilities.displaySize.x * .95f);
                xoff = AndroidUtilities.rectTmp2.centerX() - (AndroidUtilities.displaySize.x - AndroidUtilities.dp(12) - popupWidth);
            }
        }
        SelectAnimatedEmojiDialog popupLayout = new SelectAnimatedEmojiDialog(this, getContext(), false, xoff, SelectAnimatedEmojiDialog.TYPE_SET_DEFAULT_REACTION, null) {
            @Override
            protected void onEmojiSelected(View emojiView, Long documentId, TLRPC.Document document, TL_stars.TL_starGiftUnique gift, Integer until) {
                if (documentId == null) {
                    return;
                }
                MediaDataController.getInstance(currentAccount).setDoubleTapReaction("animated_" + documentId);
                if (cell != null) {
                    cell.update(true);
                }
                if (popup[0] != null) {
                    selectAnimatedEmojiDialog = null;
                    popup[0].dismiss();
                }
            }

            @Override
            protected void onReactionClick(ImageViewEmoji emoji, ReactionsLayoutInBubble.VisibleReaction reaction) {
                if (reaction != null && reaction.emojicon != null) {
                    MediaDataController.getInstance(currentAccount).setDoubleTapReaction(reaction.emojicon);
                    if (cell != null) {
                        cell.update(true);
                    }
                }
                if (popup[0] != null) {
                    selectAnimatedEmojiDialog = null;
                    popup[0].dismiss();
                }
            }
        };
        String selectedReaction = getMediaDataController().getDoubleTapReaction();
        if (selectedReaction != null && selectedReaction.startsWith("animated_")) {
            try {
                popupLayout.setSelected(Long.parseLong(selectedReaction.substring(9)));
            } catch (Exception ignore) {
            }
        }
        List<TLRPC.TL_availableReaction> availableReactions = getMediaDataController().getReactionsList();
        ArrayList<ReactionsLayoutInBubble.VisibleReaction> reactions = new ArrayList<>(20);
        if (availableReactions != null) {
            for (int i = 0; i < availableReactions.size(); ++i) {
                ReactionsLayoutInBubble.VisibleReaction reaction = new ReactionsLayoutInBubble.VisibleReaction();
                reaction.emojicon = availableReactions.get(i).reaction;
                reactions.add(reaction);
            }
        }
        popupLayout.setRecentReactions(reactions);
        popupLayout.setSaveState(3);
        popupLayout.setScrimDrawable(scrimDrawable, scrimDrawableParent);
        popup[0] = selectAnimatedEmojiDialog = new SelectAnimatedEmojiDialog.SelectAnimatedEmojiDialogWindow(popupLayout, LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT) {
            @Override
            public void dismiss() {
                super.dismiss();
                selectAnimatedEmojiDialog = null;
            }
        };
        popup[0].showAsDropDown(cell, 0, yoff, Gravity.TOP | Gravity.RIGHT);
        SilentFloatingWindow.trackRawPopup(popup[0]);
        popup[0].dimBehind();
    }

    /** Row displaying Double-Tap Reaction with live standard/Premium emoji icon on the right. */
    private class DoubleTapReactionRow extends FrameLayout {

        final AnimatedEmojiDrawable.SwapAnimatedEmojiDrawable imageDrawable;

        DoubleTapReactionRow(Context context) {
            super(context);
            setBackground(Theme.getSelectorDrawable(false));
            setPadding(AndroidUtilities.dp(14), AndroidUtilities.dp(11), AndroidUtilities.dp(14), AndroidUtilities.dp(11));

            FrameLayout badge = makeIconBadge(context, 0xFFDB2777, R.drawable.msg_reactions);
            addView(badge, LayoutHelper.createFrame(34, 34, Gravity.LEFT | Gravity.CENTER_VERTICAL));

            LinearLayout texts = new LinearLayout(context);
            texts.setOrientation(LinearLayout.VERTICAL);

            TextView title = new TextView(context);
            title.setText(LocaleController.getString(R.string.SilentDoubleTapReactionTitle));
            title.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 15.5f);
            title.setTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteBlackText));
            texts.addView(title, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));

            TextView sub = new TextView(context);
            sub.setText(LocaleController.getString(R.string.SilentDoubleTapReactionSub));
            sub.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12.5f);
            sub.setTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteGrayText2));
            texts.addView(sub, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 2, 0, 0));

            addView(texts, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, Gravity.CENTER_VERTICAL | Gravity.FILL_HORIZONTAL, 48, 0, 44, 0));

            imageDrawable = new AnimatedEmojiDrawable.SwapAnimatedEmojiDrawable(this, AndroidUtilities.dp(26));
        }

        void update(boolean animated) {
            String reactionString = MediaDataController.getInstance(currentAccount).getDoubleTapReaction();
            if (reactionString == null || reactionString.isEmpty()) {
                reactionString = "\u2764";
            }
            if (reactionString.startsWith("animated_")) {
                try {
                    long documentId = Long.parseLong(reactionString.substring(9));
                    imageDrawable.set(documentId, animated);
                    invalidate();
                    return;
                } catch (Exception ignore) {
                }
            }
            TLRPC.TL_availableReaction reaction = MediaDataController.getInstance(currentAccount).getReactionsMap().get(reactionString);
            if (reaction == null) {
                reaction = MediaDataController.getInstance(currentAccount).getReactionsMap().get("\u2764");
            }
            if (reaction != null) {
                imageDrawable.set(reaction.static_icon, animated);
                invalidate();
            }
        }

        void updateImageBounds() {
            int r = getWidth() - AndroidUtilities.dp(16);
            int l = r - imageDrawable.getIntrinsicWidth();
            int t = (getHeight() - imageDrawable.getIntrinsicHeight()) / 2;
            imageDrawable.setBounds(l, t, r, t + imageDrawable.getIntrinsicHeight());
        }

        @Override
        protected void dispatchDraw(Canvas canvas) {
            super.dispatchDraw(canvas);
            updateImageBounds();
            imageDrawable.draw(canvas);
        }

        @Override
        protected void onDetachedFromWindow() {
            super.onDetachedFromWindow();
            imageDrawable.detach();
        }

        @Override
        protected void onAttachedToWindow() {
            super.onAttachedToWindow();
            imageDrawable.attach();
        }
    }
}
