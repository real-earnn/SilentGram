package org.telegram.ui;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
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
import org.telegram.messenger.LocaleController;
import org.telegram.messenger.R;
import org.telegram.messenger.SilentReferralManager;
import org.telegram.messenger.SilentToast;
import org.telegram.messenger.UserConfig;
import org.telegram.ui.ActionBar.ActionBar;
import org.telegram.ui.ActionBar.ActionBarMenu;
import org.telegram.ui.ActionBar.BaseFragment;
import org.telegram.ui.ActionBar.Theme;
import org.telegram.ui.Components.LayoutHelper;

import java.util.List;

/**
 * SilentGram VIP Invite & Referrals screen.
 *
 * Generates a unique Google Play Store referral link tied to the active account's
 * Telegram User ID, lets the user 1-tap copy or share it, and displays live referral
 * counts & recent referred users from the SilentGram backend.
 */
public class SilentReferralActivity extends BaseFragment {

    private static final int MENU_REFRESH = 1;

    private TextView totalCountView;
    private TextView todayBadgeView;
    private TextView statusHintView;
    private LinearLayout recentListContainer;

    private long myUserId;
    private String myReferralLink;

    @Override
    public View createView(Context context) {
        myUserId = UserConfig.getInstance(currentAccount).getClientUserId();
        myReferralLink = SilentReferralManager.buildReferralLink(myUserId);

        actionBar.setBackButtonImage(R.drawable.ic_ab_back);
        actionBar.setTitle(LocaleController.getString(R.string.SilentReferralTitle));
        ActionBarMenu menu = actionBar.createMenu();
        menu.addItem(MENU_REFRESH, R.drawable.msg_retry);
        actionBar.setActionBarMenuOnItemClick(new ActionBar.ActionBarMenuOnItemClick() {
            @Override
            public void onItemClick(int id) {
                if (id == -1) {
                    finishFragment();
                } else if (id == MENU_REFRESH) {
                    refreshStats(true);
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

        // 1. Hero Stats Card.
        buildHeroCard(content, context);

        // 2. Personal Play Store Referral Link Card.
        addSectionTitle(content, context, LocaleController.getString(R.string.SilentReferralYourLink));
        buildLinkCard(content, context);

        // 3. How It Works Card.
        addSectionTitle(content, context, LocaleController.getString(R.string.SilentReferralHowItWorks));
        buildHowItWorksCard(content, context);

        // 4. Recent Referrals List Card.
        addSectionTitle(content, context, LocaleController.getString(R.string.SilentReferralRecentTitle));
        recentListContainer = createSectionCard(content, context);

        // Show cached numbers instantly, then fetch live stats from backend.
        SilentReferralManager.ReferralStats cached = SilentReferralManager.getCachedStats(myUserId);
        applyStatsToUI(context, cached, false);
        refreshStats(false);

        return fragmentView;
    }

    private void buildHeroCard(LinearLayout parent, Context context) {
        LinearLayout hero = new LinearLayout(context);
        hero.setOrientation(LinearLayout.VERTICAL);
        hero.setGravity(Gravity.CENTER_HORIZONTAL);
        hero.setPadding(AndroidUtilities.dp(18), AndroidUtilities.dp(20), AndroidUtilities.dp(18), AndroidUtilities.dp(18));
        GradientDrawable bg = new GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                new int[]{0xFF064E3B, 0xFF059669, 0xFF0284C7}
        );
        bg.setCornerRadius(AndroidUtilities.dp(20));
        hero.setBackground(bg);

        TextView label = new TextView(context);
        label.setText(LocaleController.getString(R.string.SilentReferralTotalLabel));
        label.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13f);
        label.setTypeface(AndroidUtilities.bold());
        label.setTextColor(0xDDF0FDF4);
        hero.addView(label, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT));

        totalCountView = new TextView(context);
        totalCountView.setText("0");
        totalCountView.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 44f);
        totalCountView.setTypeface(Typeface.DEFAULT_BOLD);
        totalCountView.setTextColor(0xFFFFFFFF);
        hero.addView(totalCountView, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT, 0, 2, 0, 6));

        todayBadgeView = new TextView(context);
        todayBadgeView.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12.5f);
        todayBadgeView.setTypeface(AndroidUtilities.bold());
        todayBadgeView.setTextColor(0xFFFFFFFF);
        todayBadgeView.setPadding(AndroidUtilities.dp(12), AndroidUtilities.dp(5), AndroidUtilities.dp(12), AndroidUtilities.dp(5));
        GradientDrawable pillBg = new GradientDrawable();
        pillBg.setColor(0x33FFFFFF);
        pillBg.setCornerRadius(AndroidUtilities.dp(99));
        todayBadgeView.setBackground(pillBg);
        hero.addView(todayBadgeView, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT));

        statusHintView = new TextView(context);
        statusHintView.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 11.5f);
        statusHintView.setTextColor(0xCCE0F2FE);
        statusHintView.setGravity(Gravity.CENTER);
        hero.addView(statusHintView, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT, 0, 8, 0, 0));

        parent.addView(hero, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 0, 0, 6));
    }

    private void buildLinkCard(LinearLayout parent, Context context) {
        LinearLayout card = createSectionCard(parent, context);
        card.setPadding(AndroidUtilities.dp(14), AndroidUtilities.dp(14), AndroidUtilities.dp(14), AndroidUtilities.dp(14));

        TextView idBadge = new TextView(context);
        idBadge.setText("Telegram ID: " + myUserId);
        idBadge.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12.5f);
        idBadge.setTypeface(AndroidUtilities.bold());
        idBadge.setTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteBlueHeader));
        card.addView(idBadge, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 0, 0, 8));

        // Link box
        TextView linkBox = new TextView(context);
        linkBox.setText(myReferralLink);
        linkBox.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13f);
        linkBox.setTypeface(Typeface.MONOSPACE);
        linkBox.setTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteBlackText));
        linkBox.setPadding(AndroidUtilities.dp(12), AndroidUtilities.dp(10), AndroidUtilities.dp(12), AndroidUtilities.dp(10));
        GradientDrawable boxBg = new GradientDrawable();
        boxBg.setColor(Theme.getColor(Theme.key_windowBackgroundGray));
        boxBg.setCornerRadius(AndroidUtilities.dp(12));
        linkBox.setBackground(boxBg);
        linkBox.setOnClickListener(v -> copyReferralLink());
        card.addView(linkBox, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 0, 0, 12));

        // Action buttons row: Copy + Share
        LinearLayout btnRow = new LinearLayout(context);
        btnRow.setOrientation(LinearLayout.HORIZONTAL);

        View copyBtn = makeActionButton(context, 0xFF2563EB, R.drawable.msg_copy,
                LocaleController.getString(R.string.SilentReferralCopyBtn), this::copyReferralLink);
        btnRow.addView(copyBtn, LayoutHelper.createLinear(0, 44, 1f, Gravity.CENTER_VERTICAL, 0, 0, 6, 0));

        View shareBtn = makeActionButton(context, 0xFF059669, R.drawable.msg_share,
                LocaleController.getString(R.string.SilentReferralShareBtn), this::shareReferralLink);
        btnRow.addView(shareBtn, LayoutHelper.createLinear(0, 44, 1f, Gravity.CENTER_VERTICAL, 6, 0, 0, 0));

        card.addView(btnRow, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));
    }

    private void buildHowItWorksCard(LinearLayout parent, Context context) {
        LinearLayout card = createSectionCard(parent, context);
        addStepRow(card, context, "1", LocaleController.getString(R.string.SilentReferralStep1), true);
        addStepRow(card, context, "2", LocaleController.getString(R.string.SilentReferralStep2), true);
        addStepRow(card, context, "3", LocaleController.getString(R.string.SilentReferralStep3), false);
    }

    private void addStepRow(LinearLayout card, Context context, String num, String text, boolean divider) {
        LinearLayout row = new LinearLayout(context);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(AndroidUtilities.dp(14), AndroidUtilities.dp(11), AndroidUtilities.dp(14), AndroidUtilities.dp(11));

        TextView badge = new TextView(context);
        badge.setText(num);
        badge.setGravity(Gravity.CENTER);
        badge.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13f);
        badge.setTypeface(Typeface.DEFAULT_BOLD);
        badge.setTextColor(0xFFFFFFFF);
        GradientDrawable bg = new GradientDrawable();
        bg.setShape(GradientDrawable.OVAL);
        bg.setColor(0xFF059669);
        badge.setBackground(bg);
        row.addView(badge, LayoutHelper.createLinear(26, 26, Gravity.CENTER_VERTICAL, 0, 0, 12, 0));

        TextView tv = new TextView(context);
        tv.setText(text);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13.5f);
        tv.setTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteBlackText));
        row.addView(tv, LayoutHelper.createLinear(0, LayoutHelper.WRAP_CONTENT, 1f));

        card.addView(row, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));
        if (divider) {
            View d = new View(context);
            d.setBackgroundColor(Theme.getColor(Theme.key_divider));
            card.addView(d, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, 1, 52, 0, 0, 0));
        }
    }

    private void refreshStats(boolean showToast) {
        if (statusHintView != null) {
            statusHintView.setText(LocaleController.getString(R.string.SilentReferralSyncing));
        }
        SilentReferralManager.fetchStatsAsync(myUserId, (stats, ok) -> {
            Context ctx = getParentActivity();
            if (ctx == null || fragmentView == null) {
                return;
            }
            applyStatsToUI(ctx, stats, ok);
            if (showToast) {
                SilentToast.show(ctx, LocaleController.getString(
                        ok ? R.string.SilentReferralRefreshedToast : R.string.SilentReferralOfflineToast));
            }
        });
    }

    private void applyStatsToUI(Context context, SilentReferralManager.ReferralStats stats, boolean ok) {
        if (totalCountView != null) {
            totalCountView.setText(String.valueOf(stats.totalReferrals));
        }
        if (todayBadgeView != null) {
            todayBadgeView.setText(LocaleController.formatString(R.string.SilentReferralTodayBadge, stats.todayReferrals));
        }
        if (statusHintView != null) {
            statusHintView.setText(ok
                    ? LocaleController.getString(R.string.SilentReferralLiveSynced)
                    : LocaleController.getString(R.string.SilentReferralCachedHint));
        }
        if (recentListContainer == null) {
            return;
        }
        recentListContainer.removeAllViews();
        List<SilentReferralManager.ReferralEntry> list = stats.recent;
        if (list.isEmpty()) {
            TextView empty = new TextView(context);
            empty.setText(LocaleController.getString(R.string.SilentReferralNoRecent));
            empty.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13.5f);
            empty.setGravity(Gravity.CENTER);
            empty.setTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteGrayText2));
            empty.setPadding(AndroidUtilities.dp(16), AndroidUtilities.dp(20), AndroidUtilities.dp(16), AndroidUtilities.dp(20));
            recentListContainer.addView(empty, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));
            return;
        }
        for (int i = 0; i < list.size(); i++) {
            SilentReferralManager.ReferralEntry item = list.get(i);
            LinearLayout row = new LinearLayout(context);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(AndroidUtilities.dp(14), AndroidUtilities.dp(10), AndroidUtilities.dp(14), AndroidUtilities.dp(10));

            String label = !TextUtils.isEmpty(item.name) ? item.name : ("User " + item.referredUserId);
            String initial = label.substring(0, 1).toUpperCase();
            TextView avatar = new TextView(context);
            avatar.setText(initial);
            avatar.setGravity(Gravity.CENTER);
            avatar.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 14f);
            avatar.setTypeface(Typeface.DEFAULT_BOLD);
            avatar.setTextColor(0xFFFFFFFF);
            GradientDrawable avBg = new GradientDrawable();
            avBg.setShape(GradientDrawable.OVAL);
            avBg.setColor(0xFF0284C7);
            avatar.setBackground(avBg);
            row.addView(avatar, LayoutHelper.createLinear(34, 34, Gravity.CENTER_VERTICAL, 0, 0, 12, 0));

            LinearLayout texts = new LinearLayout(context);
            texts.setOrientation(LinearLayout.VERTICAL);

            TextView tvName = new TextView(context);
            tvName.setText(label);
            tvName.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 14.5f);
            tvName.setTypeface(AndroidUtilities.bold());
            tvName.setTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteBlackText));
            texts.addView(tvName, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));

            String sub = !TextUtils.isEmpty(item.username)
                    ? ("@" + item.username + " • ID " + item.referredUserId)
                    : ("ID " + item.referredUserId);
            TextView tvSub = new TextView(context);
            tvSub.setText(sub);
            tvSub.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12f);
            tvSub.setTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteGrayText2));
            texts.addView(tvSub, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 1, 0, 0));

            row.addView(texts, LayoutHelper.createLinear(0, LayoutHelper.WRAP_CONTENT, 1f));

            if (!TextUtils.isEmpty(item.createdAt)) {
                String dateShort = item.createdAt.length() >= 10 ? item.createdAt.substring(0, 10) : item.createdAt;
                TextView tvDate = new TextView(context);
                tvDate.setText(dateShort);
                tvDate.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 11.5f);
                tvDate.setTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteGrayText2));
                row.addView(tvDate, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT, 8, 0, 0, 0));
            }

            recentListContainer.addView(row, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));
            if (i < list.size() - 1) {
                View d = new View(context);
                d.setBackgroundColor(Theme.getColor(Theme.key_divider));
                recentListContainer.addView(d, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, 1, 60, 0, 0, 0));
            }
        }
    }

    private void copyReferralLink() {
        Activity act = getParentActivity();
        if (act == null) {
            return;
        }
        try {
            ClipboardManager cm = (ClipboardManager) act.getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm != null) {
                cm.setPrimaryClip(ClipData.newPlainText("SilentGram Referral Link", myReferralLink));
                SilentToast.show(act, LocaleController.getString(R.string.SilentReferralCopiedToast));
            }
        } catch (Throwable ignored) {
        }
    }

    private void shareReferralLink() {
        Activity act = getParentActivity();
        if (act == null) {
            return;
        }
        try {
            String shareText = LocaleController.formatString(R.string.SilentReferralShareMessage, myReferralLink);
            Intent intent = new Intent(Intent.ACTION_SEND);
            intent.setType("text/plain");
            intent.putExtra(Intent.EXTRA_TEXT, shareText);
            act.startActivity(Intent.createChooser(intent, LocaleController.getString(R.string.SilentReferralShareBtn)));
        } catch (Throwable ignored) {
        }
    }

    private View makeActionButton(Context context, int bgColor, int iconRes, String label, Runnable onClick) {
        LinearLayout btn = new LinearLayout(context);
        btn.setOrientation(LinearLayout.HORIZONTAL);
        btn.setGravity(Gravity.CENTER);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(bgColor);
        bg.setCornerRadius(AndroidUtilities.dp(12));
        btn.setBackground(bg);
        btn.setOnClickListener(v -> onClick.run());

        ImageView iv = new ImageView(context);
        iv.setImageResource(iconRes);
        iv.setColorFilter(0xFFFFFFFF);
        btn.addView(iv, LayoutHelper.createLinear(18, 18, Gravity.CENTER_VERTICAL, 0, 0, 7, 0));

        TextView tv = new TextView(context);
        tv.setText(label);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 14f);
        tv.setTypeface(AndroidUtilities.bold());
        tv.setTextColor(0xFFFFFFFF);
        btn.addView(tv, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT));
        return btn;
    }

    private void addSectionTitle(LinearLayout parent, Context context, String title) {
        TextView tv = new TextView(context);
        tv.setText(title);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13.5f);
        tv.setTypeface(AndroidUtilities.bold());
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
}
