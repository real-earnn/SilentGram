package org.telegram.ui.Components;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Outline;
import android.graphics.Typeface;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewOutlineProvider;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.startapp.sdk.ads.nativead.NativeAdDetails;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.FileLog;
import org.telegram.messenger.R;
import org.telegram.messenger.SilentAdsManager;
import org.telegram.ui.ActionBar.Theme;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * SilentGram: Start.io Native Ad card & bot strip view.
 *
 * Two modes:
 * - MODE_CARD: channel list row (below the last post & spaced between posts).
 * - MODE_STRIP: compact full-width strip for bot chats, just below the top bar.
 *
 * Uses Start.io NativeAdDetails.registerViewForInteraction(container, clickableViews)
 * with closeView intentionally excluded so tapping X only dismisses the ad and opens
 * Telegram Premium, never firing an ad click.
 */
public class SilentNativeAdView extends FrameLayout {

    public static final int MODE_CARD = 0;
    public static final int MODE_STRIP = 1;

    private static int dp(float v) {
        return AndroidUtilities.dp(v);
    }

    private final int mode;
    private final Theme.ResourcesProvider resourcesProvider;

    private View cardContainer;
    private ImageView iconView;
    private TextView headlineView;
    private TextView ratingView;
    private TextView bodyView;
    private TextView ctaView;
    private TextView adBadgeView;
    private ImageView closeView;

    private NativeAdDetails boundAd;
    private String placement = "";
    private String dialogLabel = "";
    private Runnable onCloseListener;

    public SilentNativeAdView(Context context, int mode, Theme.ResourcesProvider resourcesProvider) {
        super(context);
        this.mode = mode;
        this.resourcesProvider = resourcesProvider;
        setLayoutParams(new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
        if (mode == MODE_STRIP) {
            buildStrip(context);
        } else {
            buildCard(context);
        }
        applyColors();
    }

    public void setPlacement(String placement, String dialogLabel) {
        this.placement = placement == null ? "" : placement;
        this.dialogLabel = dialogLabel == null ? "" : dialogLabel;
    }

    public void setOnCloseListener(Runnable listener) {
        onCloseListener = listener;
    }

    public NativeAdDetails getBoundAd() {
        return boundAd;
    }

    private void buildCard(Context context) {
        FrameLayout card = new FrameLayout(context);
        LayoutParams cardLp = new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        cardLp.leftMargin = dp(8);
        cardLp.rightMargin = dp(8);
        cardLp.topMargin = dp(4);
        cardLp.bottomMargin = dp(4);
        card.setLayoutParams(cardLp);
        cardContainer = card;

        LinearLayout column = new LinearLayout(context);
        column.setOrientation(LinearLayout.VERTICAL);
        column.setPadding(dp(10), dp(10), dp(10), dp(10));
        card.addView(column, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));

        LinearLayout topRow = new LinearLayout(context);
        topRow.setOrientation(LinearLayout.HORIZONTAL);
        topRow.setGravity(Gravity.CENTER_VERTICAL);
        column.addView(topRow, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));

        iconView = new ImageView(context);
        iconView.setScaleType(ImageView.ScaleType.CENTER_CROP);
        iconView.setClipToOutline(true);
        iconView.setOutlineProvider(new ViewOutlineProvider() {
            @Override
            public void getOutline(View view, Outline outline) {
                outline.setRoundRect(0, 0, view.getWidth(), view.getHeight(), dp(8));
            }
        });
        topRow.addView(iconView, LayoutHelper.createLinear(48, 48, 0, 0, 10, 0));

        LinearLayout middle = new LinearLayout(context);
        middle.setOrientation(LinearLayout.VERTICAL);
        topRow.addView(middle, LayoutHelper.createLinear(0, LayoutHelper.WRAP_CONTENT, 1f));

        headlineView = new TextView(context);
        headlineView.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 15);
        headlineView.setTypeface(Typeface.DEFAULT_BOLD);
        headlineView.setSingleLine(true);
        headlineView.setEllipsize(TextUtils.TruncateAt.END);
        middle.addView(headlineView, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));

        ratingView = new TextView(context);
        ratingView.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13);
        middle.addView(ratingView, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 2, 0, 0));

        closeView = new ImageView(context);
        closeView.setImageResource(R.drawable.msg_cancel);
        closeView.setScaleType(ImageView.ScaleType.CENTER);
        closeView.setPadding(dp(4), dp(4), dp(4), dp(4));
        closeView.setOnClickListener(v -> {
            if (onCloseListener != null) {
                onCloseListener.run();
            }
        });
        topRow.addView(closeView, LayoutHelper.createLinear(28, 28));

        bodyView = new TextView(context);
        bodyView.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13);
        bodyView.setMaxLines(2);
        bodyView.setEllipsize(TextUtils.TruncateAt.END);
        column.addView(bodyView, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 6, 0, 0));

        LinearLayout bottomRow = new LinearLayout(context);
        bottomRow.setOrientation(LinearLayout.HORIZONTAL);
        bottomRow.setGravity(Gravity.CENTER_VERTICAL);
        column.addView(bottomRow, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 4, 0, 0));

        adBadgeView = new TextView(context);
        adBadgeView.setText("Ad");
        adBadgeView.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 10);
        adBadgeView.setPadding(dp(6), dp(2), dp(6), dp(2));
        bottomRow.addView(adBadgeView, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT));

        View spacer = new View(context);
        bottomRow.addView(spacer, LayoutHelper.createLinear(0, 1, 1f));

        ctaView = new TextView(context);
        ctaView.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 14);
        ctaView.setTypeface(Typeface.DEFAULT_BOLD);
        ctaView.setPadding(dp(8), dp(4), dp(8), dp(4));
        bottomRow.addView(ctaView, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT));

        addView(card);
    }

    private void buildStrip(Context context) {
        FrameLayout strip = new FrameLayout(context);
        LayoutParams stripLp = new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        stripLp.topMargin = dp(2);
        stripLp.bottomMargin = dp(2);
        strip.setLayoutParams(stripLp);
        cardContainer = strip;

        LinearLayout row = new LinearLayout(context);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(10), dp(8), dp(10), dp(8));
        strip.addView(row, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));

        iconView = new ImageView(context);
        iconView.setScaleType(ImageView.ScaleType.CENTER_CROP);
        iconView.setClipToOutline(true);
        iconView.setOutlineProvider(new ViewOutlineProvider() {
            @Override
            public void getOutline(View view, Outline outline) {
                outline.setRoundRect(0, 0, view.getWidth(), view.getHeight(), dp(6));
            }
        });
        row.addView(iconView, LayoutHelper.createLinear(36, 36, 0, 0, 10, 0));

        headlineView = new TextView(context);
        headlineView.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 14);
        headlineView.setTypeface(Typeface.DEFAULT_BOLD);
        headlineView.setSingleLine(true);
        headlineView.setEllipsize(TextUtils.TruncateAt.END);
        row.addView(headlineView, LayoutHelper.createLinear(0, LayoutHelper.WRAP_CONTENT, 1f));

        ctaView = new TextView(context);
        ctaView.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13);
        ctaView.setTypeface(Typeface.DEFAULT_BOLD);
        ctaView.setPadding(dp(8), dp(4), dp(8), dp(4));
        row.addView(ctaView, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT, 8, 0, 0, 0));

        adBadgeView = new TextView(context);
        adBadgeView.setText("Ad");
        adBadgeView.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 10);
        adBadgeView.setPadding(dp(5), dp(2), dp(5), dp(2));
        row.addView(adBadgeView, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT, 6, 0, 0, 0));

        closeView = new ImageView(context);
        closeView.setImageResource(R.drawable.msg_cancel);
        closeView.setScaleType(ImageView.ScaleType.CENTER);
        closeView.setPadding(dp(2), dp(2), dp(2), dp(2));
        closeView.setOnClickListener(v -> {
            if (onCloseListener != null) {
                onCloseListener.run();
            }
        });
        row.addView(closeView, LayoutHelper.createLinear(24, 24, 6, 0, 0, 0));

        bodyView = null;
        ratingView = null;

        addView(strip);
    }

    private void applyColors() {
        int bg = Theme.getColor(Theme.key_chat_inBubble, resourcesProvider);
        int text = Theme.getColor(Theme.key_chat_messageTextIn, resourcesProvider);
        int link = Theme.getColor(Theme.key_chat_messageLinkIn, resourcesProvider);
        if (cardContainer != null) {
            cardContainer.setBackground(Theme.createRoundRectDrawable(dp(12), bg));
        }
        if (headlineView != null) {
            headlineView.setTextColor(text);
        }
        if (bodyView != null) {
            bodyView.setTextColor(Theme.multAlpha(text, 0.85f));
        }
        if (ratingView != null) {
            ratingView.setTextColor(0xFFFFB300);
        }
        if (ctaView != null) {
            ctaView.setTextColor(link);
        }
        if (adBadgeView != null) {
            adBadgeView.setTextColor(Theme.multAlpha(text, 0.7f));
            adBadgeView.setBackground(Theme.createRoundRectDrawable(dp(4), Theme.multAlpha(text, 0.12f)));
        }
        if (closeView != null) {
            closeView.setColorFilter(Theme.multAlpha(text, 0.6f));
        }
    }

    public void bindAd(NativeAdDetails ad) {
        if (ad == null) {
            unbindAd();
            return;
        }
        applyColors();
        if (boundAd != null && boundAd != ad) {
            try {
                boundAd.unregisterView();
            } catch (Throwable ignored) {
            }
        }
        boundAd = ad;

        String title = ad.getTitle();
        String desc = ad.getDescription();
        String cta = ad.getCallToAction();
        if (TextUtils.isEmpty(cta)) {
            cta = ad.isApp() ? "INSTALL" : "OPEN";
        }
        Bitmap iconBmp = ad.getSecondaryImageBitmap();
        if (iconBmp == null) {
            iconBmp = ad.getImageBitmap();
        }
        float rating = ad.getRating();

        headlineView.setText(title != null ? title : "");
        ctaView.setText(cta);

        if (iconBmp != null && !iconBmp.isRecycled()) {
            iconView.setImageBitmap(iconBmp);
            iconView.setVisibility(VISIBLE);
        } else {
            iconView.setVisibility(GONE);
        }

        if (bodyView != null) {
            if (TextUtils.isEmpty(desc)) {
                bodyView.setVisibility(GONE);
            } else {
                bodyView.setText(desc);
                bodyView.setVisibility(VISIBLE);
            }
        }

        if (ratingView != null) {
            if (rating <= 0f) {
                ratingView.setVisibility(GONE);
            } else {
                ratingView.setText(formatStars(rating));
                ratingView.setVisibility(VISIBLE);
            }
        }

        List<View> clickable = new ArrayList<>();
        clickable.add(iconView);
        clickable.add(headlineView);
        clickable.add(ctaView);
        if (bodyView != null) {
            clickable.add(bodyView);
        }
        try {
            ad.registerViewForInteraction(cardContainer, clickable);
        } catch (Throwable e) {
            FileLog.e(e);
        }

        FileLog.d("SilentAds: Start.io bindAd mode=" + mode + " placement=" + placement
                + " title=" + (title == null ? "null" : "ok")
                + " icon=" + (iconBmp != null ? "ok" : "null")
                + " rating=" + rating);

        setVisibility(VISIBLE);
        SilentAdsManager.getInstance().recordShown(placement, dialogLabel);
    }

    public void unbindAd() {
        if (boundAd != null) {
            try {
                boundAd.unregisterView();
            } catch (Throwable ignored) {
            }
            boundAd = null;
        }
    }

    public void destroyAd() {
        unbindAd();
    }

    private static String formatStars(float rating) {
        int filled = Math.round(Math.max(0f, Math.min(5f, rating)));
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 5; i++) {
            sb.append(i < filled ? '\u2605' : '\u2606');
        }
        sb.append(String.format(Locale.US, " (%.1f/5.0)", rating));
        return sb.toString();
    }
}
