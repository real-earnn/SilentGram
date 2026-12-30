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

import androidx.annotation.Nullable;

import com.yandex.mobile.ads.common.AdBindingResult;
import com.yandex.mobile.ads.common.ImpressionData;
import com.yandex.mobile.ads.nativeads.MediaView;
import com.yandex.mobile.ads.nativeads.NativeAd;
import com.yandex.mobile.ads.nativeads.NativeAdAssets;
import com.yandex.mobile.ads.nativeads.NativeAdEventListener;
import com.yandex.mobile.ads.nativeads.NativeAdType;
import com.yandex.mobile.ads.nativeads.NativeAdView;
import com.yandex.mobile.ads.nativeads.NativeAdViewBinder;
import com.yandex.mobile.ads.nativeads.NativeAdWarning;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.FileLog;
import org.telegram.messenger.R;
import org.telegram.messenger.SilentAdsManager;
import org.telegram.ui.ActionBar.Theme;
import org.telegram.ui.Components.LayoutHelper;
import org.telegram.ui.Components.RecyclerListView;
import org.telegram.ui.Components.SilentNativeAdView;
import org.telegram.ui.Components.UItem;
import org.telegram.ui.Components.UniversalAdapter;
import org.telegram.ui.Components.UniversalRecyclerView;
import org.telegram.ui.NewsAds;

/**
 * SilentGram: Telegram-News-post-styled Yandex NativeAd cell for the News tab.
 *
 * Shown to BOTH Premium and free users inside the News feed (spaced every ~11
 * posts via NewsAds.Queue + NewsActivity.placeAds). Styled to blend cleanly
 * with Telegram's News FeedItemCell / FeedAdCell posts:
 * - Compact mode (2 of every 3 non-video ads): circular icon/favicon + title +
 *   "Ad" badge + optional age/rating/domain + 2-line body + clean pill CTA button.
 * - Featured / Video mode (every 3rd slot with media, OR any video/MEDIA ad):
 *   adds a rounded MediaView (176dp height, >= 300x160dp for Yandex video
 *   compliance) between body & CTA.
 */
public class SilentFeedAdCell extends FrameLayout {

    private final Theme.ResourcesProvider resourcesProvider;
    private final NativeAdView nativeAdView;
    private final LinearLayout rootColumn;
    private final ImageView iconView;
    private final ImageView faviconView;
    private final TextView titleView;
    private final TextView sponsoredView;
    private final TextView ageView;
    private final SilentNativeAdView.StarRatingView ratingView;
    private final TextView domainView;
    private final ImageView feedbackView;
    private final ImageView closeView;
    private final TextView bodyView;
    private final FrameLayout mediaContainer;
    private final MediaView mediaView;
    private final TextView warningView;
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

        // Header row: circular avatar/icon + title/badge/meta + Yandex feedback icon + subtle X hide button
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

        faviconView = new ImageView(context);
        faviconView.setScaleType(ImageView.ScaleType.CENTER_CROP);
        faviconView.setClipToOutline(true);
        faviconView.setOutlineProvider(new ViewOutlineProvider() {
            @Override
            public void getOutline(View view, Outline outline) {
                outline.setOval(0, 0, view.getWidth(), view.getHeight());
            }
        });
        faviconView.setVisibility(GONE);
        headerRow.addView(faviconView, LayoutHelper.createLinear(24, 24, 0, 0, 8, 0));

        LinearLayout titleCol = new LinearLayout(context);
        titleCol.setOrientation(LinearLayout.VERTICAL);
        headerRow.addView(titleCol, LayoutHelper.createLinear(0, LayoutHelper.WRAP_CONTENT, 1f));

        titleView = new TextView(context);
        titleView.setTypeface(AndroidUtilities.bold());
        titleView.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 15);
        titleView.setMaxLines(1);
        titleView.setEllipsize(TextUtils.TruncateAt.END);
        titleCol.addView(titleView, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));

        LinearLayout subRow = new LinearLayout(context);
        subRow.setOrientation(LinearLayout.HORIZONTAL);
        subRow.setGravity(Gravity.CENTER_VERTICAL);
        titleCol.addView(subRow, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 2, 0, 0));

        sponsoredView = new TextView(context);
        sponsoredView.setText("Ad");
        sponsoredView.setTypeface(AndroidUtilities.bold());
        sponsoredView.setGravity(Gravity.CENTER);
        sponsoredView.setMinWidth(dp(22));
        sponsoredView.setMinHeight(dp(18));
        sponsoredView.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 11f);
        sponsoredView.setPadding(dp(6), dp(2), dp(6), dp(2));
        subRow.addView(sponsoredView, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT, 0, 0, 6, 0));

        ageView = new TextView(context);
        ageView.setTypeface(AndroidUtilities.bold());
        ageView.setGravity(Gravity.CENTER);
        ageView.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 10.5f);
        ageView.setPadding(dp(4), dp(1), dp(4), dp(1));
        ageView.setVisibility(GONE);
        subRow.addView(ageView, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT, 0, 0, 6, 0));

        ratingView = new SilentNativeAdView.StarRatingView(context, true);
        ratingView.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12f);
        ratingView.setVisibility(GONE);
        subRow.addView(ratingView, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT, 0, 0, 6, 0));

        domainView = new TextView(context);
        domainView.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12.5f);
        domainView.setMaxLines(1);
        domainView.setEllipsize(TextUtils.TruncateAt.END);
        domainView.setVisibility(GONE);
        subRow.addView(domainView, LayoutHelper.createLinear(0, LayoutHelper.WRAP_CONTENT, 1f));

        feedbackView = new ImageView(context);
        feedbackView.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        feedbackView.setPadding(dp(3), dp(3), dp(3), dp(3));
        headerRow.addView(feedbackView, LayoutHelper.createLinear(26, 26, Gravity.CENTER_VERTICAL, 4, 0, 2, 0));

        closeView = new ImageView(context);
        closeView.setImageResource(R.drawable.msg_close);
        closeView.setScaleType(ImageView.ScaleType.CENTER);
        closeView.setPadding(dp(4), dp(4), dp(4), dp(4));
        closeView.setOnClickListener(v -> {
            if (onHideListener != null) {
                onHideListener.run();
            }
        });
        headerRow.addView(closeView, LayoutHelper.createLinear(28, 28, Gravity.CENTER_VERTICAL, 2, 0, 0, 0));

        // Body copy (compact 2 lines, or up to 3 lines on featured/video card)
        bodyView = new TextView(context);
        bodyView.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 14.5f);
        bodyView.setLineSpacing(dp(2), 1f);
        bodyView.setMaxLines(2);
        bodyView.setEllipsize(TextUtils.TruncateAt.END);
        rootColumn.addView(bodyView, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 8, 0, 0));

        // Rounded MediaView (visible on featured slots with media, or any video/MEDIA ad >= 300x160dp)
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
        mediaContainer.addView(mediaView, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, 176));
        rootColumn.addView(mediaContainer, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 10, 0, 0));

        // Legal warning text (shown only when provided by Yandex)
        warningView = new TextView(context);
        warningView.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 11.5f);
        warningView.setMaxLines(2);
        warningView.setEllipsize(TextUtils.TruncateAt.END);
        warningView.setVisibility(GONE);
        rootColumn.addView(warningView, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 6, 0, 0));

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
        titleView.setTextColor(text);
        bodyView.setTextColor(Theme.multAlpha(text, 0.9f));
        warningView.setTextColor(sub);
        sponsoredView.setTextColor(accent);
        sponsoredView.setBackground(Theme.createRoundRectDrawable(dp(4), Theme.multAlpha(accent, 0.14f)));
        ageView.setTextColor(sub);
        ageView.setBackground(Theme.createRoundRectDrawable(dp(4), Theme.multAlpha(sub, 0.14f)));
        ratingView.setTextColor(0xFFFFB300);
        domainView.setTextColor(sub);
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

        NativeAdAssets assets = ad.getAdAssets();
        boolean hasIcon = assets.getIcon() != null;
        boolean hasFavicon = !hasIcon && assets.getFavicon() != null;
        boolean hasVideo = assets.getMedia() != null && assets.getMedia().getHasVideo();
        boolean hasVisual = assets.getMedia() != null || assets.getImage() != null;
        boolean showMedia = hasVideo || ad.getAdType() == NativeAdType.MEDIA || (model.featuredLarge && hasVisual);
        boolean hasBody = !TextUtils.isEmpty(assets.getBody());
        boolean hasDomain = !TextUtils.isEmpty(assets.getDomain());
        boolean hasAge = !TextUtils.isEmpty(assets.getAge());
        boolean hasCta = !TextUtils.isEmpty(assets.getCallToAction());
        NativeAdWarning warning = assets.getWarning();
        boolean hasWarning = warning != null && !TextUtils.isEmpty(warning.getValue());

        iconView.setVisibility(hasIcon ? VISIBLE : GONE);
        faviconView.setVisibility(hasFavicon ? VISIBLE : GONE);
        feedbackView.setVisibility(assets.isFeedbackAvailable() ? VISIBLE : GONE);
        ageView.setVisibility(hasAge ? VISIBLE : GONE);
        domainView.setVisibility(hasDomain ? VISIBLE : GONE);
        bodyView.setVisibility(hasBody ? VISIBLE : GONE);
        bodyView.setMaxLines(showMedia ? 3 : 2);
        mediaContainer.setVisibility(showMedia ? VISIBLE : GONE);
        warningView.setVisibility(hasWarning ? VISIBLE : GONE);
        ctaView.setVisibility(hasCta ? VISIBLE : GONE);
        if (assets.getRating() == null || assets.getRating() <= 0f) {
            ratingView.setVisibility(GONE);
        } else {
            ratingView.setRating(assets.getRating());
        }

        if (!alreadyBound) {
            NativeAdViewBinder.Builder binderBuilder = new NativeAdViewBinder.Builder(nativeAdView)
                    .setTitleView(titleView)
                    .setBodyView(bodyView)
                    .setCallToActionView(ctaView)
                    .setIconView(iconView)
                    .setFaviconView(faviconView)
                    .setFeedbackView(feedbackView)
                    .setSponsoredView(sponsoredView)
                    .setAgeView(ageView)
                    .setDomainView(domainView)
                    .setRatingView(ratingView)
                    .setWarningView(warningView);
            if (showMedia) {
                binderBuilder.setMediaView(mediaView);
            }

            AdBindingResult result = ad.bindNativeAd(binderBuilder.build());
            if (result instanceof AdBindingResult.Failure) {
                AdBindingResult.Failure failure = (AdBindingResult.Failure) result;
                FileLog.e("SilentAds: Yandex news bindNativeAd failed missing=" + failure.getMissingAssetName(), failure.getException());
            } else {
                ad.setNativeAdEventListener(new NativeAdEventListener() {
                    @Override
                    public void onAdClicked() {
                        FileLog.d("SilentAds: Yandex news ad clicked");
                    }

                    @Override
                    public void onImpression(@Nullable ImpressionData impressionData) {
                        FileLog.d("SilentAds: Yandex news ad impression");
                    }
                });
            }
            SilentAdsManager.getInstance().recordShown(showMedia ? "news_featured" : "news_compact", "news_feed");
        }

        if (TextUtils.isEmpty(sponsoredView.getText())) {
            sponsoredView.setText("Ad");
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
