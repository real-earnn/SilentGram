package org.telegram.ui;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.View;
import android.view.animation.LinearInterpolator;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.LocaleController;
import org.telegram.messenger.MessagesController;
import org.telegram.messenger.R;
import org.telegram.messenger.SilentBranding;
import org.telegram.messenger.browser.Browser;
import org.telegram.ui.ActionBar.ActionBar;
import org.telegram.ui.ActionBar.BaseFragment;
import org.telegram.ui.ActionBar.Theme;
import org.telegram.ui.Components.LayoutHelper;

/**
 * Silent Hackers Team VIP page (opened from Developer → "Silent Hackers Team").
 *
 * Matches the VIP luxury aesthetic of SilentDeveloperActivity with a live
 * animated aurora + starfield background, glowing emblem halo, elevated
 * dark-glass cards, verified blue ticks, and interactive project pill cards:
 *   • Who the team is — a Pakistani developers team, NOT an illegal hacking
 *     group. Ethical security research, bug bounty hunting, project research.
 *   • Owner: Fatima Qazmi. Developer / Co-founder / Co-owner: Muhammad Arslan
 *     ("Nothing is impossible").
 *   • The developer — real name, date of birth, city, contact.
 *   • All projects: Silent Hosting, Silent AI, SilentGram, Real Earn Team,
 *     Silent Exchange, Silent Studio, Silent VPN, Pak Sim Database.
 *   • Free community utilities.
 *
 * No Sigma, no Kami, no best friend — removed on the owner's instruction.
 */
public class SilentTeamActivity extends BaseFragment {

    private VipAuroraView auroraView;

    @Override
    public View createView(Context context) {
        actionBar.setBackButtonImage(R.drawable.ic_ab_back);
        actionBar.setTitle(LocaleController.getString(R.string.SilentHackersTeam));
        actionBar.setBackgroundColor(0xFF0E081F);
        actionBar.setTitleColor(0xFFFFFFFF);
        actionBar.setItemsColor(0xFFFFFFFF, false);
        actionBar.setItemsBackgroundColor(0x22FFFFFF, false);
        actionBar.setActionBarMenuOnItemClick(new ActionBar.ActionBarMenuOnItemClick() {
            @Override
            public void onItemClick(int id) {
                if (id == -1) {
                    finishFragment();
                }
            }
        });

        FrameLayout root = new FrameLayout(context);
        root.setBackgroundColor(0xFF0B0618);
        fragmentView = root;

        // Live animated VIP background canvas (aurora waves + twinkling star orbs).
        auroraView = new VipAuroraView(context);
        root.addView(auroraView, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.MATCH_PARENT));

        ScrollView scrollView = new ScrollView(context);
        scrollView.setVerticalScrollBarEnabled(false);
        root.addView(scrollView, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.MATCH_PARENT));

        LinearLayout layout = new LinearLayout(context);
        layout.setOrientation(LinearLayout.VERTICAL);
        layout.setPadding(AndroidUtilities.dp(16), AndroidUtilities.dp(18), AndroidUtilities.dp(16), AndroidUtilities.dp(28));
        scrollView.addView(layout, LayoutHelper.createScroll(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, Gravity.TOP));

        // 1. VIP Animated Hero Card.
        FrameLayout heroWrap = new FrameLayout(context);
        GradientDrawable heroBg = new GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                new int[]{0xEE2B1055, 0xEE5B21B6, 0xEE1E1B4B}
        );
        heroBg.setCornerRadius(AndroidUtilities.dp(22));
        heroBg.setStroke(AndroidUtilities.dp(1.2f), 0x88F59E0B);
        heroWrap.setBackground(heroBg);
        heroWrap.setElevation(AndroidUtilities.dp(8));
        layout.addView(heroWrap, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 0, 0, 16));

        LinearLayout hero = new LinearLayout(context);
        hero.setOrientation(LinearLayout.VERTICAL);
        hero.setGravity(Gravity.CENTER_HORIZONTAL);
        hero.setPadding(AndroidUtilities.dp(20), AndroidUtilities.dp(24), AndroidUtilities.dp(20), AndroidUtilities.dp(22));
        heroWrap.addView(hero, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));

        // VIP Badge pill.
        TextView vipBadge = new TextView(context);
        vipBadge.setText("\u26A1 " + LocaleController.getString(R.string.SilentVipEdition) + " \u26A1");
        vipBadge.setTextSize(11);
        vipBadge.setTypeface(Typeface.DEFAULT_BOLD);
        vipBadge.setLetterSpacing(0.14f);
        vipBadge.setTextColor(0xFFFDE68A);
        GradientDrawable badgeBg = new GradientDrawable(
                GradientDrawable.Orientation.LEFT_RIGHT,
                new int[]{0x44F59E0B, 0x33A855F7}
        );
        badgeBg.setCornerRadius(AndroidUtilities.dp(20));
        badgeBg.setStroke(AndroidUtilities.dp(1), 0x88FBBF24);
        vipBadge.setBackground(badgeBg);
        vipBadge.setPadding(AndroidUtilities.dp(14), AndroidUtilities.dp(5), AndroidUtilities.dp(14), AndroidUtilities.dp(5));
        hero.addView(vipBadge, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT, Gravity.CENTER_HORIZONTAL, 0, 0, 0, 14));

        // Pulsing Glowing Logo Container.
        VipLogoHaloView logoHalo = new VipLogoHaloView(context);
        hero.addView(logoHalo, LayoutHelper.createLinear(84, 84, Gravity.CENTER_HORIZONTAL, 0, 0, 0, 12));

        TextView title = new TextView(context);
        title.setText(LocaleController.getString(R.string.SilentHackersTeam));
        title.setTextSize(26);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setTextColor(0xFFFFFFFF);
        title.setGravity(Gravity.CENTER);
        hero.addView(title, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));

        TextView subtitle = new TextView(context);
        subtitle.setText(LocaleController.getString(R.string.SilentTeamTagline));
        subtitle.setTextSize(14);
        subtitle.setTextColor(0xE6F3E8FF);
        subtitle.setGravity(Gravity.CENTER);
        subtitle.setPadding(0, AndroidUtilities.dp(8), 0, 0);
        hero.addView(subtitle, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));

        // 2. Who We Are Glass Card.
        LinearLayout whoCard = createGlassCard(context, layout);
        addCardHeader(whoCard, context, LocaleController.getString(R.string.SilentTeamWhoWeAre));
        addBodyText(whoCard, context, LocaleController.getString(R.string.SilentTeamAbout));

        // 3. People Glass Card.
        LinearLayout peopleCard = createGlassCard(context, layout);
        addCardHeader(peopleCard, context, LocaleController.getString(R.string.SilentTeamPeople));
        addPlainRow(peopleCard, context, LocaleController.getString(R.string.SilentOwnedBy), SilentBranding.OWNER_NAME, true, true, true);
        addLinkRow(peopleCard, context, LocaleController.getString(R.string.SilentTeamDeveloper), SilentBranding.DEVELOPER_ALIAS + "  •  " + SilentBranding.DEVELOPER_REAL_NAME, SilentBranding.DEVELOPER_USERNAME, true, true);
        addPlainRow(peopleCard, context, LocaleController.getString(R.string.SilentTeamRole), LocaleController.getString(R.string.SilentTeamRoleValue), false, false, true);
        addPlainRow(peopleCard, context, LocaleController.getString(R.string.SilentTeamDob), "15-05-2004", false, false, true);
        addPlainRow(peopleCard, context, LocaleController.getString(R.string.SilentTeamLocation), "Multan, Pakistan", false, false, true);
        addLinkRow(peopleCard, context, LocaleController.getString(R.string.SilentTeamChannel), SilentBranding.DEV_CHANNEL_DISPLAY_NAME, SilentBranding.DEV_CHANNEL_USERNAME, true, true);
        addLinkRow(peopleCard, context, LocaleController.getString(R.string.SilentTeamContact), SilentBranding.DEVELOPER_ALIAS, SilentBranding.DEVELOPER_USERNAME, true, false);

        // 4. Projects Section Header + Sleek VIP Glass Project Cards.
        addSectionTitle(layout, context, LocaleController.getString(R.string.SilentTeamProjects));
        addProjectCard(layout, context, 0xFFF59E0B,
                LocaleController.getString(R.string.SilentProjectHosting),
                LocaleController.getString(R.string.SilentProjectHostingDesc),
                "silenthost.site", null, null);
        addProjectCard(layout, context, 0xFFA855F7,
                LocaleController.getString(R.string.SilentProjectAI),
                LocaleController.getString(R.string.SilentProjectAIDesc),
                null, null, null);
        addProjectCard(layout, context, 0xFF38BDF8,
                "SilentGram",
                LocaleController.getString(R.string.SilentProjectGramDesc),
                null, SilentBranding.OFFICIAL_CHANNEL_USERNAME, null);
        addProjectCard(layout, context, 0xFF10B981,
                LocaleController.getString(R.string.SilentProjectRealEarn),
                LocaleController.getString(R.string.SilentProjectRealEarnDesc),
                null, "imp_tst", "real_earnn_bot");
        addProjectCard(layout, context, 0xFFEC4899,
                LocaleController.getString(R.string.SilentProjectExchange),
                LocaleController.getString(R.string.SilentProjectExchangeDesc),
                null, "Silent_Exchange", "Silenr_Exchange_Bot");
        addProjectCard(layout, context, 0xFF8B5CF6,
                LocaleController.getString(R.string.SilentProjectStudio),
                LocaleController.getString(R.string.SilentProjectComingSoon),
                null, null, null);
        addProjectCard(layout, context, 0xFF06B6D4,
                LocaleController.getString(R.string.SilentProjectVPN),
                LocaleController.getString(R.string.SilentProjectComingSoon),
                null, null, null);
        addProjectCard(layout, context, 0xFFF97316,
                LocaleController.getString(R.string.SilentProjectSimDb),
                LocaleController.getString(R.string.SilentProjectSimDbDesc),
                null, null, null);

        // 5. Free Community Utilities Glass Card.
        LinearLayout utilsCard = createGlassCard(context, layout);
        addCardHeader(utilsCard, context, LocaleController.getString(R.string.SilentTeamFreeUtils));
        addBodyText(utilsCard, context, LocaleController.getString(R.string.SilentTeamFreeUtilsDesc));
        addDivider(utilsCard, context);
        addLinkRow(utilsCard, context, LocaleController.getString(R.string.SilentTeamChannel), SilentBranding.DEV_CHANNEL_DISPLAY_NAME, SilentBranding.DEV_CHANNEL_USERNAME, true, false);

        return fragmentView;
    }

    @Override
    public void onFragmentDestroy() {
        super.onFragmentDestroy();
        if (auroraView != null) {
            auroraView.stop();
        }
    }

    private void addSectionTitle(LinearLayout parent, Context context, String text) {
        TextView header = new TextView(context);
        header.setText(text.toUpperCase());
        header.setTextSize(12);
        header.setLetterSpacing(0.10f);
        header.setTypeface(Typeface.DEFAULT_BOLD);
        header.setTextColor(0xFFFBBF24);
        header.setPadding(AndroidUtilities.dp(6), AndroidUtilities.dp(4), AndroidUtilities.dp(6), AndroidUtilities.dp(10));
        parent.addView(header, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));
    }

    private LinearLayout createGlassCard(Context context, LinearLayout parent) {
        LinearLayout card = new LinearLayout(context);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(AndroidUtilities.dp(16), AndroidUtilities.dp(14), AndroidUtilities.dp(16), AndroidUtilities.dp(14));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(0xCC160E2B);
        bg.setCornerRadius(AndroidUtilities.dp(18));
        bg.setStroke(AndroidUtilities.dp(1), 0x33C084FC);
        card.setBackground(bg);
        parent.addView(card, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 0, 0, 14));
        return card;
    }

    private void addCardHeader(LinearLayout card, Context context, String text) {
        TextView header = new TextView(context);
        header.setText(text.toUpperCase());
        header.setTextSize(12);
        header.setLetterSpacing(0.08f);
        header.setTypeface(Typeface.DEFAULT_BOLD);
        header.setTextColor(0xFFFBBF24);
        header.setPadding(0, 0, 0, AndroidUtilities.dp(8));
        card.addView(header, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));
    }

    private void addBodyText(LinearLayout card, Context context, String text) {
        TextView body = new TextView(context);
        body.setText(text);
        body.setTextSize(14.5f);
        body.setLineSpacing(AndroidUtilities.dp(3), 1.0f);
        body.setTextColor(0xE6F5F3FF);
        body.setPadding(0, AndroidUtilities.dp(2), 0, AndroidUtilities.dp(6));
        card.addView(body, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));
    }

    /** A tappable row: label on the left, display name (+ optional blue tick)
     * on the right. Tapping opens the hidden username in-app. */
    private void addLinkRow(LinearLayout card, Context context, String label, String displayName, String username, boolean showVerifiedBadge, boolean divider) {
        LinearLayout row = new LinearLayout(context);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setPadding(0, AndroidUtilities.dp(11), 0, AndroidUtilities.dp(11));
        row.setBackground(Theme.createSelectorDrawable(0x22FFFFFF, Theme.RIPPLE_MASK_ALL));
        row.setOnClickListener(v -> {
            if (getParentActivity() == null) {
                return;
            }
            MessagesController.getInstance(currentAccount).openByUserName(username, this, 0);
        });

        TextView labelView = new TextView(context);
        labelView.setText(label);
        labelView.setTextSize(14.5f);
        labelView.setTextColor(0xCCF3E8FF);
        row.addView(labelView, LayoutHelper.createLinear(0, LayoutHelper.WRAP_CONTENT, 1f, Gravity.CENTER_VERTICAL, 0, 0, 8, 0));

        TextView valueView = new TextView(context);
        valueView.setText(displayName);
        valueView.setTextSize(14.5f);
        valueView.setTypeface(Typeface.DEFAULT_BOLD);
        valueView.setTextColor(0xFF93C5FD);
        valueView.setGravity(Gravity.END);
        row.addView(valueView, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT, Gravity.CENTER_VERTICAL));
        if (showVerifiedBadge) {
            row.addView(makeVerifiedBadge(context), LayoutHelper.createLinear(20, 20, Gravity.CENTER_VERTICAL));
        }

        card.addView(row, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));
        if (divider) {
            addDivider(card, context);
        }
    }

    /** A plain row: label on the left, value on the right (+ optional blue tick). NOT clickable. */
    private void addPlainRow(LinearLayout card, Context context, String label, String value, boolean showVerifiedBadge, boolean highlightGold, boolean divider) {
        LinearLayout row = new LinearLayout(context);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setPadding(0, AndroidUtilities.dp(11), 0, AndroidUtilities.dp(11));

        TextView labelView = new TextView(context);
        labelView.setText(label);
        labelView.setTextSize(14.5f);
        labelView.setTextColor(0xCCF3E8FF);
        row.addView(labelView, LayoutHelper.createLinear(0, LayoutHelper.WRAP_CONTENT, 1f, Gravity.CENTER_VERTICAL, 0, 0, 8, 0));

        TextView valueView = new TextView(context);
        valueView.setText(value);
        valueView.setTextSize(14.5f);
        valueView.setTypeface(highlightGold ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
        valueView.setTextColor(highlightGold ? 0xFFFDE68A : 0xFFF5F3FF);
        valueView.setGravity(Gravity.END);
        row.addView(valueView, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT, Gravity.CENTER_VERTICAL));
        if (showVerifiedBadge) {
            row.addView(makeVerifiedBadge(context), LayoutHelper.createLinear(20, 20, Gravity.CENTER_VERTICAL));
        }

        card.addView(row, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));
        if (divider) {
            addDivider(card, context);
        }
    }

    /** The real blue verified badge (circle + check), as used in chat rows. */
    private FrameLayout makeVerifiedBadge(Context context) {
        FrameLayout badge = new FrameLayout(context);
        badge.setPadding(AndroidUtilities.dp(4), 0, 0, 0);
        ImageView badgeBg = new ImageView(context);
        badgeBg.setImageDrawable(Theme.dialogs_verifiedDrawable);
        badge.addView(badgeBg, LayoutHelper.createFrame(16, 16, Gravity.CENTER));
        ImageView badgeCheck = new ImageView(context);
        badgeCheck.setImageDrawable(Theme.dialogs_verifiedCheckDrawable);
        badge.addView(badgeCheck, LayoutHelper.createFrame(16, 16, Gravity.CENTER));
        return badge;
    }

    /** A sleek VIP glass project card with glowing accent stripe + interactive pill links. */
    private void addProjectCard(LinearLayout layout, Context context, int accentColor, String name, String desc, String site, String channel, String bot) {
        LinearLayout card = new LinearLayout(context);
        card.setOrientation(LinearLayout.HORIZONTAL);
        card.setPadding(AndroidUtilities.dp(14), AndroidUtilities.dp(13), AndroidUtilities.dp(14), AndroidUtilities.dp(13));
        GradientDrawable bg = new GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                new int[]{0xD91A1034, 0xCC130C26}
        );
        bg.setCornerRadius(AndroidUtilities.dp(16));
        bg.setStroke(AndroidUtilities.dp(1), (accentColor & 0x00FFFFFF) | 0x44000000);
        card.setBackground(bg);
        layout.addView(card, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 0, 0, 10));

        // Glowing vertical accent bar.
        View accentBar = new View(context);
        GradientDrawable barBg = new GradientDrawable();
        barBg.setColor(accentColor);
        barBg.setCornerRadius(AndroidUtilities.dp(4));
        accentBar.setBackground(barBg);
        card.addView(accentBar, LayoutHelper.createLinear(4, LayoutHelper.MATCH_PARENT, 0, 2, 12, 2));

        LinearLayout inner = new LinearLayout(context);
        inner.setOrientation(LinearLayout.VERTICAL);
        card.addView(inner, LayoutHelper.createLinear(0, LayoutHelper.WRAP_CONTENT, 1f));

        TextView nameView = new TextView(context);
        nameView.setText(name);
        nameView.setTextSize(16);
        nameView.setTypeface(Typeface.DEFAULT_BOLD);
        nameView.setTextColor(0xFFFFFFFF);
        inner.addView(nameView, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));

        TextView descView = new TextView(context);
        descView.setText(desc);
        descView.setTextSize(13.5f);
        descView.setLineSpacing(AndroidUtilities.dp(2), 1.0f);
        descView.setTextColor(0xCCDDD6FE);
        descView.setPadding(0, AndroidUtilities.dp(4), 0, 0);
        inner.addView(descView, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));

        if (site != null || channel != null || bot != null) {
            LinearLayout pills = new LinearLayout(context);
            pills.setOrientation(LinearLayout.VERTICAL);
            pills.setPadding(0, AndroidUtilities.dp(8), 0, 0);
            inner.addView(pills, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));

            if (site != null) {
                addPill(pills, context, "\uD83C\uDF10  " + site, 0xFF93C5FD, () -> {
                    if (getParentActivity() == null) return;
                    Browser.openUrl(getParentActivity(), "https://" + site);
                });
            }
            if (channel != null) {
                addPill(pills, context, LocaleController.getString(R.string.SilentTeamChannel) + ": @" + channel, 0xFF93C5FD, () -> {
                    if (getParentActivity() == null) return;
                    MessagesController.getInstance(currentAccount).openByUserName(channel, this, 0);
                });
            }
            if (bot != null) {
                addPill(pills, context, LocaleController.getString(R.string.SilentTeamBot) + ": @" + bot, 0xFFFDE68A, () -> {
                    if (getParentActivity() == null) return;
                    MessagesController.getInstance(currentAccount).openByUserName(bot, this, 0);
                });
            }
        }
    }

    private void addPill(LinearLayout parent, Context context, String text, int textColor, Runnable onClick) {
        TextView pill = new TextView(context);
        pill.setText(text);
        pill.setTextSize(13);
        pill.setTypeface(Typeface.DEFAULT_BOLD);
        pill.setTextColor(textColor);
        GradientDrawable pillBg = new GradientDrawable();
        pillBg.setColor(0x26FFFFFF);
        pillBg.setCornerRadius(AndroidUtilities.dp(12));
        pillBg.setStroke(AndroidUtilities.dp(0.8f), (textColor & 0x00FFFFFF) | 0x44000000);
        pill.setBackground(pillBg);
        pill.setPadding(AndroidUtilities.dp(11), AndroidUtilities.dp(5), AndroidUtilities.dp(11), AndroidUtilities.dp(5));
        pill.setOnClickListener(v -> onClick.run());
        parent.addView(pill, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT, 0, 0, 0, 6));
    }

    private void addDivider(LinearLayout layout, Context context) {
        View divider = new View(context);
        divider.setBackgroundColor(0x22FFFFFF);
        layout.addView(divider, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, 1));
    }

    /** Animated VIP aurora waves + twinkling starlight orbs canvas. */
    private static class VipAuroraView extends View {
        private final Paint bgPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint orbPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint wavePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint starPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path wavePath = new Path();
        private final float[] starX = new float[28];
        private final float[] starY = new float[28];
        private final float[] starPhase = new float[28];
        private final float[] starRadius = new float[28];
        private ValueAnimator animator;
        private float t = 0f;

        VipAuroraView(Context context) {
            super(context);
            for (int i = 0; i < starX.length; i++) {
                starX[i] = ((i * 37 + 13) % 100) / 100f;
                starY[i] = ((i * 53 + 7) % 100) / 100f;
                starPhase[i] = (i * 0.71f) % 6.28f;
                starRadius[i] = AndroidUtilities.dp(1.2f + (i % 3) * 0.8f);
            }
            wavePaint.setStyle(Paint.Style.FILL);
        }

        @Override
        protected void onAttachedToWindow() {
            super.onAttachedToWindow();
            start();
        }

        @Override
        protected void onDetachedFromWindow() {
            super.onDetachedFromWindow();
            stop();
        }

        void start() {
            if (animator != null) {
                return;
            }
            animator = ValueAnimator.ofFloat(0f, (float) (Math.PI * 2.0));
            animator.setDuration(9000);
            animator.setRepeatCount(ValueAnimator.INFINITE);
            animator.setInterpolator(new LinearInterpolator());
            animator.addUpdateListener(a -> {
                t = (float) a.getAnimatedValue();
                invalidate();
            });
            animator.start();
        }

        void stop() {
            if (animator != null) {
                animator.cancel();
                animator = null;
            }
        }

        @Override
        protected void onDraw(Canvas canvas) {
            int w = getWidth();
            int h = getHeight();
            if (w <= 0 || h <= 0) {
                return;
            }
            bgPaint.setShader(new LinearGradient(0, 0, w, h,
                    new int[]{0xFF0A0518, 0xFF170B33, 0xFF0B0820},
                    null, Shader.TileMode.CLAMP));
            canvas.drawRect(0, 0, w, h, bgPaint);

            // Drifting glowing aurora orbs (royal violet, gold, electric cyan).
            drawOrb(canvas, w * (0.22f + 0.14f * (float) Math.sin(t)), h * (0.18f + 0.06f * (float) Math.cos(t)), w * 0.52f, 0x557C3AED);
            drawOrb(canvas, w * (0.82f + 0.12f * (float) Math.cos(t * 1.1f)), h * (0.42f + 0.08f * (float) Math.sin(t)), w * 0.45f, 0x38F59E0B);
            drawOrb(canvas, w * (0.35f + 0.15f * (float) Math.sin(t + 2f)), h * (0.78f + 0.06f * (float) Math.cos(t)), w * 0.48f, 0x3538BDF8);

            // Soft flowing translucent silk wave across mid-background.
            wavePath.reset();
            float baseY = h * 0.56f;
            wavePath.moveTo(0, baseY);
            for (int x = 0; x <= w; x += Math.max(16, w / 24)) {
                float nx = x / (float) w;
                float y = baseY + (float) Math.sin(nx * 4.5f + t) * AndroidUtilities.dp(24)
                        + (float) Math.cos(nx * 2.5f - t) * AndroidUtilities.dp(14);
                wavePath.lineTo(x, y);
            }
            wavePath.lineTo(w, h);
            wavePath.lineTo(0, h);
            wavePath.close();
            wavePaint.setColor(0x18A855F7);
            canvas.drawPath(wavePath, wavePaint);

            // Twinkling golden & white VIP starlight particles.
            for (int i = 0; i < starX.length; i++) {
                float sx = starX[i] * w;
                float sy = ((starY[i] + t * 0.015f * (1 + (i % 2))) % 1f) * h;
                float pulse = 0.35f + 0.65f * (0.5f + 0.5f * (float) Math.sin(t * 2f + starPhase[i]));
                int alpha = (int) (pulse * 190);
                starPaint.setColor((i % 3 == 0 ? 0x00FDE68A : 0x00E0F2FE) | (alpha << 24));
                canvas.drawCircle(sx, sy, starRadius[i] * (0.75f + 0.35f * pulse), starPaint);
            }
        }

        private void drawOrb(Canvas canvas, float cx, float cy, float radius, int color) {
            orbPaint.setShader(new RadialGradient(cx, cy, Math.max(1f, radius),
                    new int[]{color, Color.TRANSPARENT}, null, Shader.TileMode.CLAMP));
            canvas.drawCircle(cx, cy, radius, orbPaint);
        }
    }

    /** Pulsing golden halo ring around SilentGram's emblem in the VIP hero card. */
    private static class VipLogoHaloView extends FrameLayout {
        private final Paint ringPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint glowPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF arcRect = new RectF();
        private ValueAnimator animator;
        private float angle = 0f;

        VipLogoHaloView(Context context) {
            super(context);
            setWillNotDraw(false);
            ringPaint.setStyle(Paint.Style.STROKE);
            ringPaint.setStrokeWidth(AndroidUtilities.dp(2.5f));
            ringPaint.setStrokeCap(Paint.Cap.ROUND);

            ImageView logo = new ImageView(context);
            logo.setImageResource(R.drawable.icon_plane_crescent);
            logo.setScaleType(ImageView.ScaleType.FIT_CENTER);
            addView(logo, LayoutHelper.createFrame(52, 52, Gravity.CENTER));
        }

        @Override
        protected void onAttachedToWindow() {
            super.onAttachedToWindow();
            if (animator == null) {
                animator = ValueAnimator.ofFloat(0f, 360f);
                animator.setDuration(4200);
                animator.setRepeatCount(ValueAnimator.INFINITE);
                animator.setInterpolator(new LinearInterpolator());
                animator.addUpdateListener(a -> {
                    angle = (float) a.getAnimatedValue();
                    invalidate();
                });
                animator.start();
            }
        }

        @Override
        protected void onDetachedFromWindow() {
            super.onDetachedFromWindow();
            if (animator != null) {
                animator.cancel();
                animator = null;
            }
        }

        @Override
        protected void onDraw(Canvas canvas) {
            float cx = getWidth() / 2f;
            float cy = getHeight() / 2f;
            float r = Math.min(cx, cy) - AndroidUtilities.dp(3);
            if (r <= 0) {
                return;
            }
            glowPaint.setShader(new RadialGradient(cx, cy, r,
                    new int[]{0x44F59E0B, 0x227C3AED, Color.TRANSPARENT}, null, Shader.TileMode.CLAMP));
            canvas.drawCircle(cx, cy, r, glowPaint);

            arcRect.set(cx - r, cy - r, cx + r, cy + r);
            ringPaint.setColor(0x44FDE68A);
            canvas.drawCircle(cx, cy, r, ringPaint);

            canvas.save();
            canvas.rotate(angle, cx, cy);
            ringPaint.setShader(new LinearGradient(cx - r, cy, cx + r, cy,
                    new int[]{0xFFFBBF24, 0xFFC084FC, 0xFF38BDF8}, null, Shader.TileMode.CLAMP));
            canvas.drawArc(arcRect, 0, 220, false, ringPaint);
            ringPaint.setShader(null);
            canvas.restore();
        }
    }
}
