package org.telegram.ui.Components;

import android.content.Context;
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

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yandex.mobile.ads.banner.BannerAdEventListener;
import com.yandex.mobile.ads.banner.BannerAdSize;
import com.yandex.mobile.ads.banner.BannerAdView;
import com.yandex.mobile.ads.common.AdBindingResult;
import com.yandex.mobile.ads.common.AdRequestError;
import com.yandex.mobile.ads.common.ImpressionData;
import com.yandex.mobile.ads.nativeads.MediaView;
import com.yandex.mobile.ads.nativeads.NativeAd;
import com.yandex.mobile.ads.nativeads.NativeAdAssets;
import com.yandex.mobile.ads.nativeads.NativeAdEventListener;
import com.yandex.mobile.ads.nativeads.NativeAdView;
import com.yandex.mobile.ads.nativeads.NativeAdViewBinder;
import com.yandex.mobile.ads.nativeads.NativeAdWarning;
import com.yandex.mobile.ads.nativeads.Rating;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.FileLog;
import org.telegram.messenger.R;
import org.telegram.messenger.SilentAdsManager;
import org.telegram.ui.ActionBar.Theme;

import java.util.Locale;

/**
 * SilentGram: Yandex Mobile Ads SDK 8.8.1 Ad View for Channels and Bots.
 *
 * Two modes:
 * - MODE_CARD (Broadcast Channels, non-Premium only):
 *   Custom-designed Yandex NativeAd card inside NativeAdView matching
 *   Telegram's incoming message bubble, with icon/favicon, title, star rating,
 *   Yandex feedback menu, rounded MediaView (supports images AND muted video
 *   at >= 300x160dp), body, legal warning, "Ad" sponsored badge, age/domain,
 *   and CTA button.
 * - MODE_STRIP (Bot chats top bar, non-Premium only):
 *   Compact full-width Yandex Adaptive Sticky Banner (BannerAdView) with a
 *   non-overlapping close X button on the right.
 *
 * Close X behavior mirrors official Telegram's sponsored-ad X: opens Telegram's
 * own Premium sheet ("no ads") and dismisses the ad for the current chat open.
 */
public class SilentNativeAdView extends FrameLayout {

    public static final int MODE_CARD = 0;
    public static final int MODE_STRIP = 1;

    private static int dp(float v) {
        return AndroidUtilities.dp(v);
    }

    /**
     * Compact star-rating TextView implementing Yandex's Rating interface so it
     * binds natively via NativeAdViewBinder.Builder.setRatingView().
     */
    public static class StarRatingView extends TextView implements Rating {
        private float rating;
        private boolean compact;

        public StarRatingView(Context context) {
            this(context, false);
        }

        public StarRatingView(Context context, boolean compact) {
            super(context);
            this.compact = compact;
            setSingleLine(true);
        }

        @Override
        public float getRating() {
            return rating;
        }

        @Override
        public void setRating(float rating) {
            this.rating = rating;
            if (rating <= 0f) {
                setText("");
                setVisibility(GONE);
                return;
            }
            if (compact) {
                setText(String.format(Locale.US, "\u2605 %.1f", rating));
            } else {
                int filled = Math.round(Math.max(0f, Math.min(5f, rating)));
                StringBuilder sb = new StringBuilder(16);
                for (int i = 0; i < 5; i++) {
                    sb.append(i < filled ? '\u2605' : '\u2606');
                }
                sb.append(String.format(Locale.US, " %.1f", rating));
                setText(sb.toString());
            }
            setVisibility(VISIBLE);
        }
    }

    private final int mode;
    private final Theme.ResourcesProvider resourcesProvider;

    // MODE_CARD (Yandex NativeAd) views
    private NativeAdView nativeAdView;
    private View cardContainer;
    private ImageView iconView;
    private ImageView faviconView;
    private TextView titleView;
    private StarRatingView ratingView;
    private ImageView feedbackView;
    private ImageView closeView;
    private FrameLayout mediaContainer;
    private MediaView mediaView;
    private TextView bodyView;
    private TextView warningView;
    private TextView sponsoredView;
    private TextView ageView;
    private TextView domainView;
    private TextView priceView;
    private TextView ctaView;

    // MODE_STRIP (Yandex Adaptive Sticky Banner) views
    private BannerAdView bannerAdView;
    private boolean bannerLoadStarted;
    private boolean bannerLoaded;
    private boolean bannerDestroyed;

    private NativeAd boundAd;
    private String placement = "";
    private String dialogLabel = "";
    private Runnable onCloseListener;

    public SilentNativeAdView(Context context, int mode, Theme.ResourcesProvider resourcesProvider) {
        super(context);
        this.mode = mode;
        this.resourcesProvider = resourcesProvider;
        setLayoutParams(new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
        if (mode == MODE_STRIP) {
            buildBannerStrip(context);
        } else {
            buildNativeCard(context);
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

    public NativeAd getBoundAd() {
        return boundAd;
    }

    /** True if a NativeAd is bound (MODE_CARD) or the sticky BannerAdView has loaded (MODE_STRIP). */
    public boolean hasLoadedAd() {
        return mode == MODE_STRIP ? bannerLoaded : (boundAd != null);
    }

    // ---- MODE_CARD: Yandex NativeAd layout ----

    private void buildNativeCard(Context context) {
        nativeAdView = new NativeAdView(context);
        nativeAdView.setLayoutParams(new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
        addView(nativeAdView);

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

        // Top row: icon/favicon + title/rating + Yandex feedback icon + SilentGram close X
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
        topRow.addView(iconView, LayoutHelper.createLinear(44, 44, 0, 0, 10, 0));

        faviconView = new ImageView(context);
        faviconView.setScaleType(ImageView.ScaleType.CENTER_CROP);
        faviconView.setClipToOutline(true);
        faviconView.setOutlineProvider(new ViewOutlineProvider() {
            @Override
            public void getOutline(View view, Outline outline) {
                outline.setRoundRect(0, 0, view.getWidth(), view.getHeight(), dp(4));
            }
        });
        faviconView.setVisibility(GONE);
        topRow.addView(faviconView, LayoutHelper.createLinear(22, 22, 0, 0, 8, 0));

        LinearLayout middle = new LinearLayout(context);
        middle.setOrientation(LinearLayout.VERTICAL);
        topRow.addView(middle, LayoutHelper.createLinear(0, LayoutHelper.WRAP_CONTENT, 1f));

        titleView = new TextView(context);
        titleView.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 15);
        titleView.setTypeface(Typeface.DEFAULT_BOLD);
        titleView.setSingleLine(true);
        titleView.setEllipsize(TextUtils.TruncateAt.END);
        middle.addView(titleView, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));

        ratingView = new StarRatingView(context, false);
        ratingView.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12.5f);
        ratingView.setVisibility(GONE);
        middle.addView(ratingView, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 2, 0, 0));

        feedbackView = new ImageView(context);
        feedbackView.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        feedbackView.setPadding(dp(3), dp(3), dp(3), dp(3));
        topRow.addView(feedbackView, LayoutHelper.createLinear(26, 26, 4, 0, 2, 0));

        closeView = new ImageView(context);
        closeView.setImageResource(R.drawable.msg_cancel);
        closeView.setScaleType(ImageView.ScaleType.CENTER);
        closeView.setPadding(dp(4), dp(4), dp(4), dp(4));
        closeView.setOnClickListener(v -> {
            if (onCloseListener != null) {
                onCloseListener.run();
            }
        });
        topRow.addView(closeView, LayoutHelper.createLinear(28, 28, 2, 0, 0, 0));

        // Rounded MediaView container (supports Yandex images, media banners & muted video >= 300x160dp)
        mediaContainer = new FrameLayout(context);
        mediaContainer.setClipToOutline(true);
        mediaContainer.setOutlineProvider(new ViewOutlineProvider() {
            @Override
            public void getOutline(View view, Outline outline) {
                outline.setRoundRect(0, 0, view.getWidth(), view.getHeight(), dp(10));
            }
        });
        mediaContainer.setVisibility(GONE);
        mediaView = new MediaView(context);
        mediaContainer.addView(mediaView, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, 176));
        column.addView(mediaContainer, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 8, 0, 0));

        bodyView = new TextView(context);
        bodyView.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13.5f);
        bodyView.setMaxLines(2);
        bodyView.setEllipsize(TextUtils.TruncateAt.END);
        column.addView(bodyView, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 6, 0, 0));

        warningView = new TextView(context);
        warningView.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 11);
        warningView.setMaxLines(2);
        warningView.setEllipsize(TextUtils.TruncateAt.END);
        warningView.setVisibility(GONE);
        column.addView(warningView, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 4, 0, 0));

        // Bottom row: sponsored badge + age + domain + price + CTA pill
        LinearLayout bottomRow = new LinearLayout(context);
        bottomRow.setOrientation(LinearLayout.HORIZONTAL);
        bottomRow.setGravity(Gravity.CENTER_VERTICAL);
        column.addView(bottomRow, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 8, 0, 0));

        sponsoredView = new TextView(context);
        sponsoredView.setText("Ad");
        sponsoredView.setTypeface(Typeface.DEFAULT_BOLD);
        sponsoredView.setGravity(Gravity.CENTER);
        sponsoredView.setMinWidth(dp(22));
        sponsoredView.setMinHeight(dp(18));
        sponsoredView.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 11);
        sponsoredView.setPadding(dp(6), dp(2), dp(6), dp(2));
        bottomRow.addView(sponsoredView, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT, 0, 0, 6, 0));

        ageView = new TextView(context);
        ageView.setTypeface(Typeface.DEFAULT_BOLD);
        ageView.setGravity(Gravity.CENTER);
        ageView.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 10.5f);
        ageView.setPadding(dp(4), dp(1), dp(4), dp(1));
        ageView.setVisibility(GONE);
        bottomRow.addView(ageView, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT, 0, 0, 6, 0));

        FrameLayout domainHolder = new FrameLayout(context);
        domainView = new TextView(context);
        domainView.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12);
        domainView.setSingleLine(true);
        domainView.setEllipsize(TextUtils.TruncateAt.END);
        domainView.setVisibility(GONE);
        domainHolder.addView(domainView, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, Gravity.CENTER_VERTICAL));
        bottomRow.addView(domainHolder, LayoutHelper.createLinear(0, LayoutHelper.WRAP_CONTENT, 1f, 0, 0, 6, 0));

        priceView = new TextView(context);
        priceView.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12);
        priceView.setSingleLine(true);
        priceView.setVisibility(GONE);
        bottomRow.addView(priceView, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT, 0, 0, 8, 0));

        ctaView = new TextView(context);
        ctaView.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13.5f);
        ctaView.setTypeface(Typeface.DEFAULT_BOLD);
        ctaView.setSingleLine(true);
        ctaView.setEllipsize(TextUtils.TruncateAt.END);
        ctaView.setPadding(dp(12), dp(5), dp(12), dp(5));
        bottomRow.addView(ctaView, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT));

        nativeAdView.addView(card);
    }

    // ---- MODE_STRIP: Yandex Adaptive Sticky Banner layout ----

    private void buildBannerStrip(Context context) {
        LinearLayout strip = new LinearLayout(context);
        strip.setOrientation(LinearLayout.HORIZONTAL);
        strip.setGravity(Gravity.CENTER_VERTICAL);
        LayoutParams stripLp = new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        stripLp.topMargin = dp(2);
        stripLp.bottomMargin = dp(2);
        strip.setLayoutParams(stripLp);
        cardContainer = strip;

        bannerAdView = new BannerAdView(context);
        strip.addView(bannerAdView, LayoutHelper.createLinear(0, LayoutHelper.WRAP_CONTENT, 1f));

        closeView = new ImageView(context);
        closeView.setImageResource(R.drawable.msg_cancel);
        closeView.setScaleType(ImageView.ScaleType.CENTER);
        closeView.setPadding(dp(6), dp(6), dp(6), dp(6));
        closeView.setOnClickListener(v -> {
            if (onCloseListener != null) {
                onCloseListener.run();
            }
        });
        strip.addView(closeView, LayoutHelper.createLinear(36, 36, Gravity.CENTER_VERTICAL, 2, 0, 4, 0));

        addView(strip);
    }

    /** Load the Yandex Adaptive Sticky Banner for bot chats (MODE_STRIP only). */
    public void loadBannerAd(Runnable onLoaded) {
        if (mode != MODE_STRIP || bannerAdView == null || bannerDestroyed || bannerLoadStarted) {
            return;
        }
        bannerLoadStarted = true;
        final Context ctx = getContext();
        SilentAdsManager.getInstance().runWhenInitialized(ctx, false, () -> {
            if (bannerDestroyed || bannerAdView == null) {
                return;
            }
            try {
                int screenWidthDp = Math.round(ctx.getResources().getDisplayMetrics().widthPixels / Math.max(1f, AndroidUtilities.density));
                // Reserve 44dp on the right for closeView so it never overlaps the Yandex banner.
                int adWidthDp = Math.max(280, screenWidthDp - 44);
                bannerAdView.setAdSize(BannerAdSize.sticky(ctx, adWidthDp));
                bannerAdView.setBannerAdEventListener(new BannerAdEventListener() {
                    @Override
                    public void onAdLoaded() {
                        if (bannerDestroyed) {
                            return;
                        }
                        bannerLoaded = true;
                        applyColors();
                        setVisibility(VISIBLE);
                        SilentAdsManager.getInstance().recordBannerStatus(true, null);
                        SilentAdsManager.getInstance().recordShown(placement, dialogLabel);
                        if (onLoaded != null) {
                            onLoaded.run();
                        }
                    }

                    @Override
                    public void onAdFailedToLoad(@NonNull AdRequestError error) {
                        bannerLoaded = false;
                        String desc = "code " + error.getCode() + ": " + error.getDescription();
                        SilentAdsManager.getInstance().recordBannerStatus(false, desc);
                        FileLog.d("SilentAds: Yandex banner failed: " + desc);
                    }

                    @Override
                    public void onAdClicked() {
                        FileLog.d("SilentAds: Yandex banner clicked (" + placement + ")");
                    }

                    @Override
                    public void onImpression(@Nullable ImpressionData impressionData) {
                        FileLog.d("SilentAds: Yandex banner impression (" + placement + ")");
                    }
                });
                bannerAdView.loadAd(SilentAdsManager.buildAdRequest(SilentAdsManager.getActiveBannerAdUnitId()));
            } catch (Throwable e) {
                SilentAdsManager.getInstance().recordBannerStatus(false, String.valueOf(e.getMessage()));
                FileLog.e("SilentAds: Yandex banner loadAd threw", e);
            }
        });
    }

    /** Re-apply theme colors on build and every bind. */
    private void applyColors() {
        int bg = Theme.getColor(Theme.key_chat_inBubble, resourcesProvider);
        int text = Theme.getColor(Theme.key_chat_messageTextIn, resourcesProvider);
        int link = Theme.getColor(Theme.key_chat_messageLinkIn, resourcesProvider);
        int muted = Theme.multAlpha(text, 0.6f);
        if (cardContainer != null) {
            if (mode == MODE_STRIP) {
                cardContainer.setBackgroundColor(bg);
            } else {
                cardContainer.setBackground(Theme.createRoundRectDrawable(dp(12), bg));
            }
        }
        if (titleView != null) {
            titleView.setTextColor(text);
        }
        if (bodyView != null) {
            bodyView.setTextColor(Theme.multAlpha(text, 0.86f));
        }
        if (warningView != null) {
            warningView.setTextColor(muted);
        }
        if (ratingView != null) {
            ratingView.setTextColor(0xFFFFB300);
        }
        if (domainView != null) {
            domainView.setTextColor(muted);
        }
        if (priceView != null) {
            priceView.setTextColor(muted);
        }
        if (ctaView != null) {
            ctaView.setTextColor(link);
            ctaView.setBackground(Theme.createSimpleSelectorRoundRectDrawable(dp(8), Theme.multAlpha(link, 0.14f), Theme.multAlpha(link, 0.24f)));
        }
        if (sponsoredView != null) {
            sponsoredView.setTextColor(link);
            sponsoredView.setBackground(Theme.createRoundRectDrawable(dp(4), Theme.multAlpha(link, 0.16f)));
        }
        if (ageView != null) {
            ageView.setTextColor(muted);
            ageView.setBackground(Theme.createRoundRectDrawable(dp(4), Theme.multAlpha(text, 0.10f)));
        }
        if (closeView != null) {
            closeView.setColorFilter(muted);
        }
    }

    // ---- MODE_CARD binding ----

    /**
     * Bind a loaded Yandex NativeAd to this card via NativeAdViewBinder.
     * Binds all standard + compliance assets (title, body, icon/favicon,
     * MediaView for images/videos, rating, feedback, sponsored, age, domain,
     * warning, price, CTA).
     */
    public void bindAd(NativeAd ad) {
        if (mode != MODE_CARD || nativeAdView == null) {
            return;
        }
        if (ad == null) {
            unbindAd();
            return;
        }
        applyColors();
        boolean alreadyBound = (boundAd == ad);
        boundAd = ad;

        NativeAdAssets assets = ad.getAdAssets();
        boolean hasIcon = assets.getIcon() != null;
        boolean hasFavicon = !hasIcon && assets.getFavicon() != null;
        boolean hasVisual = assets.getMedia() != null || assets.getImage() != null;
        boolean hasBody = !TextUtils.isEmpty(assets.getBody());
        boolean hasDomain = !TextUtils.isEmpty(assets.getDomain());
        boolean hasAge = !TextUtils.isEmpty(assets.getAge());
        boolean hasPrice = !TextUtils.isEmpty(assets.getPrice());
        boolean hasCta = !TextUtils.isEmpty(assets.getCallToAction());
        NativeAdWarning warning = assets.getWarning();
        boolean hasWarning = warning != null && !TextUtils.isEmpty(warning.getValue());

        iconView.setVisibility(hasIcon ? VISIBLE : GONE);
        faviconView.setVisibility(hasFavicon ? VISIBLE : GONE);
        feedbackView.setVisibility(assets.isFeedbackAvailable() ? VISIBLE : GONE);
        mediaContainer.setVisibility(hasVisual ? VISIBLE : GONE);
        bodyView.setVisibility(hasBody ? VISIBLE : GONE);
        warningView.setVisibility(hasWarning ? VISIBLE : GONE);
        ageView.setVisibility(hasAge ? VISIBLE : GONE);
        domainView.setVisibility(hasDomain ? VISIBLE : GONE);
        priceView.setVisibility(hasPrice ? VISIBLE : GONE);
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
                    .setPriceView(priceView)
                    .setRatingView(ratingView)
                    .setWarningView(warningView);
            if (hasVisual) {
                binderBuilder.setMediaView(mediaView);
            }

            AdBindingResult result = ad.bindNativeAd(binderBuilder.build());
            if (result instanceof AdBindingResult.Failure) {
                AdBindingResult.Failure failure = (AdBindingResult.Failure) result;
                FileLog.e("SilentAds: Yandex bindNativeAd failed (" + placement + ") missing=" + failure.getMissingAssetName(), failure.getException());
            } else {
                ad.setNativeAdEventListener(new NativeAdEventListener() {
                    @Override
                    public void onAdClicked() {
                        FileLog.d("SilentAds: Yandex native clicked (" + placement + ")");
                    }

                    @Override
                    public void onImpression(@Nullable ImpressionData impressionData) {
                        FileLog.d("SilentAds: Yandex native impression (" + placement + ")");
                    }
                });
            }
        }

        // Fallback text if Yandex leaves sponsored badge blank on any test creative.
        if (TextUtils.isEmpty(sponsoredView.getText())) {
            sponsoredView.setText("Ad");
        }

        FileLog.d("SilentAds: bindAd Yandex mode=" + mode + " placement=" + placement
                + " type=" + ad.getAdType()
                + " title=" + (assets.getTitle() != null ? "ok" : "null")
                + " media=" + (assets.getMedia() != null ? ("hasVideo=" + assets.getMedia().getHasVideo()) : "none")
                + " cta=" + (hasCta ? "ok" : "null"));

        setVisibility(VISIBLE);
        if (!alreadyBound) {
            SilentAdsManager.getInstance().recordShown(placement, dialogLabel);
        }
    }

    /** Detach reference to the currently bound native ad. */
    public void unbindAd() {
        boundAd = null;
    }

    /** Release ad resources (destroys BannerAdView in MODE_STRIP; clears NativeAd reference in MODE_CARD). */
    public void destroyAd() {
        boundAd = null;
        if (mode == MODE_STRIP) {
            bannerDestroyed = true;
            bannerLoaded = false;
            if (bannerAdView != null) {
                try {
                    bannerAdView.destroy();
                } catch (Throwable ignored) {
                }
                bannerAdView = null;
            }
        }
    }
}
