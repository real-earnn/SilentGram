package org.telegram.ui.Cells;

import static org.telegram.messenger.AndroidUtilities.dp;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Outline;
import android.graphics.Paint;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewOutlineProvider;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.google.android.gms.ads.MediaContent;
import com.google.android.gms.ads.nativead.MediaView;
import com.google.android.gms.ads.nativead.NativeAd;
import com.google.android.gms.ads.nativead.NativeAdView;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.R;
import org.telegram.messenger.SilentAdsManager;
import org.telegram.ui.ActionBar.Theme;
import org.telegram.ui.Components.LayoutHelper;
import org.telegram.ui.Components.RecyclerListView;
import org.telegram.ui.Components.UItem;
import org.telegram.ui.Components.UniversalAdapter;
import org.telegram.ui.Components.UniversalRecyclerView;
import org.telegram.ui.NewsAds;

import java.util.Locale;

/**
 * SilentGram: Telegram-News-post-styled AdMob NativeAd cell for the News tab.
 *
 * Shown to BOTH Premium and free users inside the News feed (spaced every ~11
 * posts via NewsAds.Queue + NewsActivity.placeAds). Styled to blend cleanly
 * with Telegram's News FeedItemCell / FeedAdCell posts:
 * - Compact mode (2 of every 3 ads): circular icon + headline + "Ad" badge +
 *   optional rating + 1-2 line body + clean pill CTA button (takes minimal space).
 * - Featured mode (1 of every 3 ads, only when the ad includes media): adds a
 *   clean rounded MediaView preview (capped at 165dp height) between body & CTA.
 */
public class SilentFeedAdCell extends FrameLayout {

    private final Theme.ResourcesProvider resourcesProvider;
    private final NativeAdView nativeAdView;
    private final LinearLayout rootColumn;
    private final ImageView iconView;
    private final TextView headlineView;
    private final TextView adBadgeView;
    private final TextView metaView;
    private final ImageView closeView;
    private final TextView bodyView;
    private final FrameLayout mediaContainer;
    private final MediaView mediaView;
    private final TextView ctaView;
    private final Paint dividerPaint = new Paint();

    private NewsAds.Ad boundModel;
    private NativeAd boundNativeAd;
    private Runnable onHideListener;
    private boolean needDivider = true;

    public SilentFeedAdCell(Context context, Theme.ResourcesProvider resourcesProvider) {
        super(context);
        this.resourcesProvider = resourcesProvider;
        setWillNotDraw(false);
        setLayoutParams(new RecyclerListView.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));

        nativeAdView = new NativeAdView(context);
        nativeAdView.setLayoutParams(new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
        addView(nativeAdView);

        rootColumn = new LinearLayout(context);
        rootColumn.setOrientation(LinearLayout.VERTICAL);
        rootColumn.setPadding(dp(16), dp(12), dp(16), dp(12));
        nativeAdView.addView(rootColumn, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));

        // Header row: circular avatar/icon + headline/badge/meta + subtle X hide button
        LinearLayout headerRow = new LinearLayout(context);
        headerRow.setOrientation(LinearLayout.HORIZONTAL);
        headerRow.setGravity(Gravity.CENTER_VERTICAL);
        rootColumn.addView(headerRow, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));

        iconView = new ImageView(context);
        iconView.setScaleType(ImageView.ScaleType.CENTER_CROP);
        iconView.setClipToOutline(true);
        iconView.setOutlineProvider(new ViewOutlineProvider() {
            @Override
            public void getOutline(View view, Outline outline) {
                outline.setOval(0, 0, view.getWidth(), view.getHeight());
            }
        });
        headerRow.addView(iconView, LayoutHelper.createLinear(38, 38, 0, 0, 10, 0));

        LinearLayout titleCol = new LinearLayout(context);
        titleCol.setOrientation(LinearLayout.VERTICAL);
        headerRow.addView(titleCol, LayoutHelper.createLinear(0, LayoutHelper.WRAP_CONTENT, 1f));

        headlineView = new TextView(context);
        headlineView.setTypeface(AndroidUtilities.bold());
        headlineView.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 15);
        headlineView.setMaxLines(1);
        headlineView.setEllipsize(TextUtils.TruncateAt.END);
        titleCol.addView(headlineView, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));

        LinearLayout subRow = new LinearLayout(context);
        subRow.setOrientation(LinearLayout.HORIZONTAL);
        subRow.setGravity(Gravity.CENTER_VERTICAL);
        titleCol.addView(subRow, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 2, 0, 0));

        adBadgeView = new TextView(context);
        adBadgeView.setText("Ad");
        adBadgeView.setTypeface(AndroidUtilities.bold());
        adBadgeView.setGravity(Gravity.CENTER);
        adBadgeView.setMinWidth(dp(22));
        adBadgeView.setMinHeight(dp(18));
        adBadgeView.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 11f);
        adBadgeView.setPadding(dp(6), dp(2), dp(6), dp(2));
        subRow.addView(adBadgeView, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT, 0, 0, 6, 0));

        metaView = new TextView(context);
        metaView.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12.5f);
        metaView.setMaxLines(1);
        metaView.setEllipsize(TextUtils.TruncateAt.END);
        subRow.addView(metaView, LayoutHelper.createLinear(0, LayoutHelper.WRAP_CONTENT, 1f));

        closeView = new ImageView(context);
        closeView.setImageResource(R.drawable.msg_close);
        closeView.setScaleType(ImageView.ScaleType.CENTER);
        closeView.setPadding(dp(4), dp(4), dp(4), dp(4));
        closeView.setOnClickListener(v -> {
            if (onHideListener != null) {
                onHideListener.run();
            }
        });
        // Reserve top-right clearance so Google's AdChoices overlay never collides with closeView.
        headerRow.setPadding(0, 0, dp(24), 0);
        headerRow.addView(closeView, LayoutHelper.createLinear(28, 28, Gravity.CENTER_VERTICAL, 6, 0, 0, 0));

        // Body copy (compact 2 lines, or up to 3 lines on occasional featured card)
        bodyView = new TextView(context);
        bodyView.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 14.5f);
        bodyView.setLineSpacing(dp(2), 1f);
        bodyView.setMaxLines(2);
        bodyView.setEllipsize(TextUtils.TruncateAt.END);
        rootColumn.addView(bodyView, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 8, 0, 0));

        // Optional rounded MediaView (only visible on 1-in-3 featured slots with media)
        mediaContainer = new FrameLayout(context);
        mediaContainer.setClipToOutline(true);
        mediaContainer.setOutlineProvider(new ViewOutlineProvider() {
            @Override
            public void getOutline(View view, Outline outline) {
                outline.setRoundRect(0, 0, view.getWidth(), view.getHeight(), dp(12));
            }
        });
        mediaContainer.setVisibility(GONE);
        mediaView = new MediaView(context);
        mediaView.setImageScaleType(ImageView.ScaleType.CENTER_CROP);
        mediaContainer.addView(mediaView, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, 165));
        rootColumn.addView(mediaContainer, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 10, 0, 0));

        // Subtle Telegram-style full-width tinted CTA pill button
        ctaView = new TextView(context);
        ctaView.setTypeface(AndroidUtilities.bold());
        ctaView.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 14);
        ctaView.setGravity(Gravity.CENTER);
        ctaView.setMaxLines(1);
        ctaView.setEllipsize(TextUtils.TruncateAt.END);
        ctaView.setPadding(dp(16), dp(8), dp(16), dp(8));
        rootColumn.addView(ctaView, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, 36, 0, 10, 0, 0));

        applyColors();
    }

    private void applyColors() {
        int bg = Theme.getColor(Theme.key_windowBackgroundWhite, resourcesProvider);
        int text = Theme.getColor(Theme.key_windowBackgroundWhiteBlackText, resourcesProvider);
        int sub = Theme.getColor(Theme.key_windowBackgroundWhiteGrayText3, resourcesProvider);
        int accent = Theme.getColor(Theme.key_featuredStickers_addButton, resourcesProvider);
        int divider = Theme.getColor(Theme.key_divider, resourcesProvider);

        setBackgroundColor(bg);
        headlineView.setTextColor(text);
        bodyView.setTextColor(Theme.multAlpha(text, 0.9f));
        adBadgeView.setTextColor(accent);
        adBadgeView.setBackground(Theme.createRoundRectDrawable(dp(4), Theme.multAlpha(accent, 0.14f)));
        metaView.setTextColor(sub);
        closeView.setColorFilter(Theme.multAlpha(sub, 0.75f));
        ctaView.setTextColor(accent);
        ctaView.setBackground(Theme.createSimpleSelectorRoundRectDrawable(dp(10), Theme.multAlpha(accent, 0.12f), Theme.multAlpha(accent, 0.22f)));
        dividerPaint.setColor(divider);
    }

    public void bind(NewsAds.Ad model, boolean divider, Runnable onHide) {
        this.needDivider = divider;
        this.onHideListener = onHide;
        applyColors();

        NativeAd ad = model != null ? model.nativeAd : null;
        if (ad == null) {
            setVisibility(GONE);
            return;
        }
        setVisibility(VISIBLE);
        boolean alreadyBound = (boundModel == model && boundNativeAd == ad);
        boundModel = model;
        boundNativeAd = ad;

        nativeAdView.setHeadlineView(headlineView);
        nativeAdView.setBodyView(bodyView);
        nativeAdView.setIconView(iconView);
        nativeAdView.setCallToActionView(ctaView);

        boolean showMedia = false;
        if (model.featuredLarge) {
            MediaContent mc = ad.getMediaContent();
            boolean hasVisual = mc != null && (mc.hasVideoContent() || (ad.getImages() != null && !ad.getImages().isEmpty()));
            if (hasVisual) {
                showMedia = true;
                nativeAdView.setMediaView(mediaView);
                mediaView.setMediaContent(mc);
            }
        }
        if (!showMedia) {
            nativeAdView.setMediaView(null);
        }
        mediaContainer.setVisibility(showMedia ? VISIBLE : GONE);
        bodyView.setMaxLines(showMedia ? 3 : 2);

        if (!alreadyBound) {
            nativeAdView.setNativeAd(ad);
        }

        headlineView.setText(ad.getHeadline() != null ? ad.getHeadline() : "");

        if (ad.getIcon() != null && ad.getIcon().getDrawable() != null) {
            iconView.setImageDrawable(ad.getIcon().getDrawable());
            iconView.setVisibility(VISIBLE);
        } else {
            iconView.setVisibility(GONE);
        }

        StringBuilder meta = new StringBuilder();
        if (ad.getStarRating() != null) {
            meta.append(String.format(Locale.US, "\u2605 %.1f", ad.getStarRating()));
        }
        if (!TextUtils.isEmpty(ad.getAdvertiser())) {
            if (meta.length() > 0) meta.append(" \u00B7 ");
            meta.append(ad.getAdvertiser());
        } else if (!TextUtils.isEmpty(ad.getStore())) {
            if (meta.length() > 0) meta.append(" \u00B7 ");
            meta.append(ad.getStore());
        }
        if (meta.length() > 0) {
            metaView.setText(meta.toString());
            metaView.setVisibility(VISIBLE);
        } else {
            metaView.setVisibility(GONE);
        }

        if (!TextUtils.isEmpty(ad.getBody())) {
            bodyView.setText(ad.getBody());
            bodyView.setVisibility(VISIBLE);
        } else {
            bodyView.setVisibility(GONE);
        }

        if (!TextUtils.isEmpty(ad.getCallToAction())) {
            ctaView.setText(ad.getCallToAction());
            ctaView.setVisibility(VISIBLE);
        } else {
            ctaView.setVisibility(GONE);
        }

        if (!alreadyBound) {
            SilentAdsManager.getInstance().recordShown(showMedia ? "news_featured" : "news_compact", "news_feed");
        }
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        if (needDivider) {
            canvas.drawLine(0, getMeasuredHeight() - 1, getMeasuredWidth(), getMeasuredHeight() - 1, dividerPaint);
        }
    }

    public static class Factory extends UItem.UItemFactory<SilentFeedAdCell> {
        static { setup(new Factory()); }

        @Override
        public SilentFeedAdCell createView(Context context, RecyclerListView listView, int currentAccount, int classGuid, Theme.ResourcesProvider resourcesProvider) {
            return new SilentFeedAdCell(context, resourcesProvider);
        }

        @Override
        public void bindView(View view, UItem item, boolean divider, UniversalAdapter adapter, UniversalRecyclerView listView) {
            SilentFeedAdCell cell = (SilentFeedAdCell) view;
            NewsAds.Ad ad = (NewsAds.Ad) item.object;
            Runnable onHide = (Runnable) item.object2;
            cell.bind(ad, divider, onHide);
        }

        public static UItem of(NewsAds.Ad ad, Runnable onHide) {
            UItem item = UItem.ofFactory(Factory.class);
            item.object = ad;
            item.object2 = onHide;
            item.id = (int) -(2000 + ad.id);
            return item;
        }

        @Override
        public boolean isClickable() {
            return false;
        }

        @Override
        public boolean equals(UItem a, UItem b) {
            return a.id == b.id;
        }

        @Override
        public boolean contentsEquals(UItem a, UItem b) {
            return a.object == b.object && a.hideDivider == b.hideDivider;
        }
    }
}
