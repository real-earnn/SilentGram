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
import org.telegram.messenger.BuildVars;
import org.telegram.messenger.LocaleController;
import org.telegram.messenger.MessagesController;
import org.telegram.messenger.R;
import org.telegram.messenger.SilentBranding;
import org.telegram.ui.ActionBar.ActionBar;
import org.telegram.ui.ActionBar.BaseFragment;
import org.telegram.ui.ActionBar.Theme;
import org.telegram.ui.Components.LayoutHelper;

/**
 * SilentGram VIP Developer page (opened from SilentGram Features → Developer).
 *
 * Features a live animated aurora + starfield VIP background, glowing hero
 * emblem card, elevated glass cards for About, Official Links, Credits, and
 * the Silent Hackers Team CTA.
 */
public class SilentDeveloperActivity extends BaseFragment {

    private VipAuroraView auroraView;

    @Override
    public View createView(Context context) {
        actionBar.setBackButtonImage(R.drawable.ic_ab_back);
        actionBar.setTitle(LocaleController.getString(R.string.SilentDeveloperTitle));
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
                new int[]{0xEE2B1055, 0xEE4C1D95, 0xEE1E1B4B}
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
        vipBadge.setText("\u2728 " + LocaleController.getString(R.string.SilentVipEdition) + " \u2728");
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
        hero.addView(logoHalo, LayoutHelper.createLinear(88, 88, Gravity.CENTER_HORIZONTAL, 0, 0, 0, 12));

        TextView title = new TextView(context);
        title.setText("SilentGram");
        title.setTextSize(28);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setTextColor(0xFFFFFFFF);
        title.setGravity(Gravity.CENTER);
        hero.addView(title, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));

        TextView version = new TextView(context);
        version.setText("SilentGram for Android " + BuildVars.BUILD_VERSION_STRING);
        version.setTextSize(13);
        version.setTypeface(Typeface.DEFAULT_BOLD);
        version.setTextColor(0xFFE9D5FF);
        version.setGravity(Gravity.CENTER);
        GradientDrawable verBg = new GradientDrawable();
        verBg.setColor(0x28FFFFFF);
        verBg.setCornerRadius(AndroidUtilities.dp(12));
        version.setBackground(verBg);
        version.setPadding(AndroidUtilities.dp(12), AndroidUtilities.dp(4), AndroidUtilities.dp(12), AndroidUtilities.dp(4));
        hero.addView(version, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT, Gravity.CENTER_HORIZONTAL, 0, 8, 0, 10));

        TextView tagline = new TextView(context);
        tagline.setText(LocaleController.getString(R.string.SilentTagline));
        tagline.setTextSize(14);
        tagline.setTextColor(0xE6F3E8FF);
        tagline.setGravity(Gravity.CENTER);
        hero.addView(tagline, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));

        // 2. About Glass Card.
        LinearLayout aboutCard = createGlassCard(context, layout);
        addCardHeader(aboutCard, context, LocaleController.getString(R.string.SilentAboutTitle));
        TextView about = new TextView(context);
        about.setText(LocaleController.getString(R.string.SilentAboutApp));
        about.setTextSize(14.5f);
        about.setLineSpacing(AndroidUtilities.dp(3), 1.0f);
        about.setTextColor(0xE6F5F3FF);
        aboutCard.addView(about, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 4, 0, 4));

        // 3. Official Links Glass Card.
        LinearLayout linksCard = createGlassCard(context, layout);
        addCardHeader(linksCard, context, LocaleController.getString(R.string.SilentDeveloperLinks));
        addLinkRow(linksCard, context, LocaleController.getString(R.string.SilentOfficialChannel), SilentBranding.getSponsoredTitle(), SilentBranding.getSponsoredUsername(), true, true);
        addLinkRow(linksCard, context, LocaleController.getString(R.string.SilentDevChannel), SilentBranding.DEV_CHANNEL_DISPLAY_NAME, SilentBranding.DEV_CHANNEL_USERNAME, true, true);
        addLinkRow(linksCard, context, LocaleController.getString(R.string.SilentOwner), SilentBranding.DEVELOPER_ALIAS, SilentBranding.OWNER_USERNAME, true, false);

        // 4. Credits Glass Card.
        LinearLayout creditsCard = createGlassCard(context, layout);
        addCardHeader(creditsCard, context, LocaleController.getString(R.string.SilentCredits));
        // Owned by Fatima Qazmi — plain text, NOT clickable, with blue tick.
        addPlainRow(creditsCard, context, LocaleController.getString(R.string.SilentOwnedBy), SilentBranding.OWNER_NAME, true, true);
        // Developed by Nothing is impossible — clickable, opens @only_possible0, with blue tick.
        addLinkRow(creditsCard, context, LocaleController.getString(R.string.SilentDevelopedBy), SilentBranding.DEVELOPER_ALIAS, SilentBranding.DEVELOPER_USERNAME, true, false);

        // 5. VIP Silent Hackers Team CTA Button.
        TextView teamBtn = new TextView(context);
        teamBtn.setText("\u26A1  " + LocaleController.getString(R.string.SilentHackersTeam));
        teamBtn.setTextSize(16);
        teamBtn.setTypeface(Typeface.DEFAULT_BOLD);
        teamBtn.setGravity(Gravity.CENTER);
        teamBtn.setTextColor(0xFFFFFFFF);
        GradientDrawable btnBg = new GradientDrawable(
                GradientDrawable.Orientation.LEFT_RIGHT,
                new int[]{0xFF7C3AED, 0xFF9333EA, 0xFFD97706}
        );
        btnBg.setCornerRadius(AndroidUtilities.dp(16));
        btnBg.setStroke(AndroidUtilities.dp(1), 0x88FDE68A);
        teamBtn.setBackground(btnBg);
        teamBtn.setElevation(AndroidUtilities.dp(6));
        teamBtn.setPadding(AndroidUtilities.dp(16), AndroidUtilities.dp(15), AndroidUtilities.dp(16), AndroidUtilities.dp(15));
        teamBtn.setOnClickListener(v -> presentFragment(new SilentTeamActivity()));
        layout.addView(teamBtn, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 6, 0, 8));

        return fragmentView;
    }

    @Override
    public void onFragmentDestroy() {
        super.onFragmentDestroy();
        if (auroraView != null) {
            auroraView.stop();
        }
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
        labelView.setTextSize(15);
        labelView.setTextColor(0xDDF3E8FF);
        row.addView(labelView, LayoutHelper.createLinear(0, LayoutHelper.WRAP_CONTENT, 1f, Gravity.CENTER_VERTICAL));

        TextView valueView = new TextView(context);
        valueView.setText(displayName);
        valueView.setTextSize(15);
        valueView.setTypeface(Typeface.DEFAULT_BOLD);
        valueView.setTextColor(0xFF93C5FD);
        row.addView(valueView, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT, Gravity.CENTER_VERTICAL));
        if (showVerifiedBadge) {
            row.addView(makeVerifiedBadge(context), LayoutHelper.createLinear(20, 20, Gravity.CENTER_VERTICAL));
        }

        card.addView(row, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));
        if (divider) {
            addDivider(card, context);
        }
    }

    private void addPlainRow(LinearLayout card, Context context, String label, String value, boolean showVerifiedBadge, boolean divider) {
        LinearLayout row = new LinearLayout(context);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setPadding(0, AndroidUtilities.dp(11), 0, AndroidUtilities.dp(11));

        TextView labelView = new TextView(context);
        labelView.setText(label);
        labelView.setTextSize(15);
        labelView.setTextColor(0xDDF3E8FF);
        row.addView(labelView, LayoutHelper.createLinear(0, LayoutHelper.WRAP_CONTENT, 1f, Gravity.CENTER_VERTICAL));

        TextView valueView = new TextView(context);
        valueView.setText(value);
        valueView.setTextSize(15);
        valueView.setTypeface(Typeface.DEFAULT_BOLD);
        valueView.setTextColor(0xFFFDE68A);
        row.addView(valueView, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT, Gravity.CENTER_VERTICAL));
        if (showVerifiedBadge) {
            row.addView(makeVerifiedBadge(context), LayoutHelper.createLinear(20, 20, Gravity.CENTER_VERTICAL));
        }

        card.addView(row, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));
        if (divider) {
            addDivider(card, context);
        }
    }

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
            addView(logo, LayoutHelper.createFrame(56, 56, Gravity.CENTER));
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
