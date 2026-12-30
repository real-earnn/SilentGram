package org.telegram.ui;

// [NEWS-ADS] Sponsored posts for the News feed: the ad model, each tab's queue of ads from feed.getSponsoredMessages,
// and the constructor's settings. Unlike a channel's ads, the feed's are shown to Premium subscribers too.

import android.graphics.Bitmap;
import android.net.Uri;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.MessagesController;
import org.telegram.messenger.Utilities;
import org.telegram.messenger.browser.Browser;
import org.telegram.tgnet.ConnectionsManager;
import org.telegram.tgnet.TLObject;
import org.telegram.tgnet.TLRPC;
import org.telegram.tgnet.tl.TL_feed;

import java.util.ArrayList;

public class NewsAds {

    /**
     * The ads constructor (the palette in News's left corner: label, weight, dots, button, shuffle). Hidden for now: the
     * style is chosen (Post, "Ad" regular with the dots, no button) and the getters below return it. true brings the
     * constructor back with its saved choices.
     */
    public static final boolean CONSTRUCTOR = false;

    public static final int DESIGN_OFF = 0, DESIGN_POST = 1, DESIGN_CARD = 2, DESIGN_BANNER = 3;
    public static final String[] DESIGN_NAMES = {"No ads", "Post", "Card", "Banner"};
    public static final String[] LABELS = {"Ad", "what's this?", "Ad · what's this?", "Sponsored"};
    /** Where the expanded ad's button goes when it has a picture. */
    public static final int BUTTON_BELOW = 0, BUTTON_PHOTO_PILL = 1, BUTTON_PHOTO_BAR = 2, BUTTON_PHOTO_ISLANDS = 3, BUTTON_NONE = 4;
    public static final String[] BUTTON_NAMES = {"Under the photo", "On the photo · pill", "On the photo · bar", "On the photo · islands", "No button"};

    private static final String DESIGN_KEY = "news_ads_design", LABEL_KEY = "news_ads_label", LABEL_BOLD_KEY = "news_ads_label_bold", LABEL_DOTS_KEY = "news_ads_label_dots", BUTTON_KEY = "news_ads_button";

    /** First ad after 5 posts, then every 11 posts (plus Telegram's 2-screen gap). */
    private static final int DEFAULT_FIRST_AFTER_POSTS = 5;
    private static final int DEFAULT_POSTS_BETWEEN = 11;

    private static long nextId = 1;

    /** One sponsored post in the News feed (SilentGram Yandex NativeAd, never Telegram's own ads). */
    public static class Ad {
        /** The row's id in the list. */
        public final long id;
        public final TLRPC.TL_sponsoredMessage message;
        /** SilentGram: owned Yandex NativeAd for this News feed slot. */
        public final com.yandex.mobile.ads.nativeads.NativeAd nativeAd;
        /** True on occasional featured slots (1 out of 3) that show a clean media preview if available. */
        public final boolean featuredLarge;
        public final String name, text, button, url, sponsorInfo, additionalInfo;
        /** Choices under the expanded ad, two per row (a restaurant's menu); null for none. The server sends none. */
        public final String[] inline = null;

        /** The post (NewsActivity's readKey) the ad stands after; null until the feed places it. */
        public String afterKey;
        /** Reported or hidden: its row leaves the feed, its place still counts for the next ad's gap. */
        public boolean hidden;
        boolean viewed;

        Ad(TLRPC.TL_sponsoredMessage message) {
            this.id = nextId++;
            this.message = message;
            this.nativeAd = null;
            this.featuredLarge = false;
            this.name = message.title != null ? message.title : "";
            this.text = message.message != null ? message.message : "";
            this.button = message.button_text != null ? message.button_text : "";
            this.url = message.url;
            this.sponsorInfo = message.sponsor_info;
            this.additionalInfo = message.additional_info;
        }

        Ad(com.yandex.mobile.ads.nativeads.NativeAd nativeAd, boolean featuredLarge) {
            this.id = nextId++;
            this.message = null;
            this.nativeAd = nativeAd;
            this.featuredLarge = featuredLarge;
            com.yandex.mobile.ads.nativeads.NativeAdAssets assets = nativeAd != null ? nativeAd.getAdAssets() : null;
            this.name = assets != null && assets.getTitle() != null ? assets.getTitle() : "";
            this.text = assets != null && assets.getBody() != null ? assets.getBody() : "";
            this.button = assets != null && assets.getCallToAction() != null ? assets.getCallToAction() : "";
            this.url = assets != null ? assets.getDomain() : null;
            this.sponsorInfo = assets != null ? assets.getSponsored() : null;
            this.additionalInfo = null;
        }

        public void destroy() {
            // Yandex NativeAd instances are garbage-collected once unreferenced.
        }

        /** The link for Sponsor Info: whole but without http(s)://, its host decoded from punycode. */
        public String displayUrl() {
            if (url == null) return "";
            String result = url;
            try {
                Uri uri = Uri.parse(url);
                if (uri.getHost() != null) result = Browser.replaceHostname(uri, Browser.IDN_toUnicode(uri.getHost()), null);
            } catch (Exception ignore) {}
            return result.replaceFirst("(?i)^https?://", "");
        }

        public String domain() {
            if (url == null) return "";
            String d = url.replaceFirst("^https?://", "");
            int slash = d.indexOf('/');
            return slash > 0 ? d.substring(0, slash) : d;
        }
    }

    /**
     * One tab's ads in the News feed: backed exclusively by SilentGram's AdMob
     * NativeAd pool (Telegram's own feed.getSponsoredMessages is never called).
     * Shown to BOTH Premium and non-Premium users.
     */
    public static class Queue {
        private final int account;
        private final boolean forYou;
        public final ArrayList<Ad> pending = new ArrayList<>();
        public final ArrayList<Ad> placed = new ArrayList<>();
        /** Posts before the first ad, and between the ads after it. */
        public int firstAfterPosts = DEFAULT_FIRST_AFTER_POSTS, postsBetween = DEFAULT_POSTS_BETWEEN;
        private int nextSlotIndex;

        public Queue(int account, boolean forYou) {
            this.account = account;
            this.forYou = forYou;
        }

        public boolean isLoading() {
            return false;
        }

        public Ad lastPlaced() {
            return placed.isEmpty() ? null : placed.get(placed.size() - 1);
        }

        /** Pulls ready Yandex native ads from SilentAdsManager (works for Premium & free users). */
        public void load(int classGuid, Runnable onLoaded) {
            if (!pending.isEmpty()) {
                return;
            }
            org.telegram.messenger.SilentAdsManager manager = org.telegram.messenger.SilentAdsManager.getInstance();
            int added = 0;
            while (pending.size() < 2) {
                com.yandex.mobile.ads.nativeads.NativeAd nativeAd = manager.takeAdForNews();
                if (nativeAd == null) {
                    break;
                }
                // 2 out of 3 ads are sleek compact cards; every 3rd slot (index 2, 5, 8...)
                // can show a clean featured media preview if the ad includes media.
                boolean featured = (nextSlotIndex % 3) == 2;
                nextSlotIndex++;
                pending.add(new Ad(nativeAd, featured));
                added++;
            }
            if (added > 0) {
                if (onLoaded != null) {
                    onLoaded.run();
                }
            } else {
                // Warm up / refill the Yandex pool; NewsActivity's pool listener will re-trigger placement.
                manager.ensureLoadedForNews();
            }
        }

        /** The feed opened again. */
        public void newSession() {
            org.telegram.messenger.SilentAdsManager.getInstance().ensureLoadedForNews();
        }

        /** The feed was loaded anew from its top: destroy old placed NativeAds cleanly. */
        public void clearPlacements() {
            for (int i = 0; i < placed.size(); i++) {
                placed.get(i).destroy();
            }
            placed.clear();
            nextSlotIndex = 0;
        }

        /** Destroy all owned NativeAds when NewsActivity is destroyed. */
        public void destroy() {
            for (int i = 0; i < placed.size(); i++) {
                placed.get(i).destroy();
            }
            placed.clear();
            for (int i = 0; i < pending.size(); i++) {
                pending.get(i).destroy();
            }
            pending.clear();
        }

        public void markViewed(Ad ad) {
            // AdMob NativeAdView handles view/impression tracking automatically.
            if (ad != null) {
                ad.viewed = true;
            }
        }

        public void markClicked(Ad ad, boolean media) {
            // AdMob NativeAdView handles click tracking automatically.
        }
    }

    // MARK: settings

    public static int getDesign() {
        // The feed's ads wear Post only; Card and Banner stay in the code, out of the menu.
        return DESIGN_POST;
    }

    public static void setDesign(int design) {
        MessagesController.getGlobalMainSettings().edit().putInt(DESIGN_KEY, design).apply();
    }

    public static int getLabel() {
        if (!CONSTRUCTOR) return 0;
        return MessagesController.getGlobalMainSettings().getInt(LABEL_KEY, 0);
    }

    public static void setLabel(int label) {
        MessagesController.getGlobalMainSettings().edit().putInt(LABEL_KEY, label).apply();
    }

    public static boolean isLabelBold() {
        if (!CONSTRUCTOR) return false;
        return MessagesController.getGlobalMainSettings().getBoolean(LABEL_BOLD_KEY, false);
    }

    public static void setLabelBold(boolean bold) {
        MessagesController.getGlobalMainSettings().edit().putBoolean(LABEL_BOLD_KEY, bold).apply();
    }

    public static boolean hasLabelDots() {
        if (!CONSTRUCTOR) return true;
        return MessagesController.getGlobalMainSettings().getBoolean(LABEL_DOTS_KEY, true);
    }

    public static void setLabelDots(boolean dots) {
        MessagesController.getGlobalMainSettings().edit().putBoolean(LABEL_DOTS_KEY, dots).apply();
    }

    public static int getButton() {
        if (!CONSTRUCTOR) return BUTTON_NONE;
        return MessagesController.getGlobalMainSettings().getInt(BUTTON_KEY, BUTTON_NONE);
    }

    public static void setButton(int button) {
        MessagesController.getGlobalMainSettings().edit().putInt(BUTTON_KEY, button).apply();
    }

    // MARK: pictures

    /** The picture small and blurred: the frosted glass under a button laid on it. */
    public static Bitmap blurred(Bitmap source) {
        if (source == null || source.isRecycled()) return null;
        int w = Math.max(1, source.getWidth() / 12), h = Math.max(1, source.getHeight() / 12);
        Bitmap result = Bitmap.createScaledBitmap(source, w, h, true).copy(Bitmap.Config.ARGB_8888, true);
        Utilities.stackBlurBitmap(result, Math.max(3, Math.min(w, h) / 10));
        return result;
    }
}
