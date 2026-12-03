package org.telegram.messenger;

import android.content.Context;
import android.content.SharedPreferences;

import org.telegram.tgnet.TLRPC;

import java.util.ArrayList;
import java.util.HashSet;

/**
 * SilentGram emoji-pack import order.
 *
 * Packs stack instead of replacing each other: the Nth imported pack's premium
 * for a base emoji answers N copies of that plain emoji (1st pack -> 1 plain,
 * 2nd pack -> 2 plain, ...), and the panel shows the most recently imported
 * pack first. Both need one stable source of truth for "which pack was imported
 * when", so the order is kept here as an ordered list of pack short_names,
 * OLDEST first (index 0 = first imported pack, last index = most recent).
 * Stored the same way as SilentPackFavorites (comma list in "silentgram" prefs).
 *
 * The list is recorded at install time (MediaDataController.toggleStickerSet)
 * and reconciled against the currently installed packs whenever it is read,
 * so packs installed before this feature (or on another device) are picked up
 * as the oldest entries instead of being lost.
 */
public class SilentPackOrder {

    private static final String PREFS = "silentgram";
    private static final String KEY = "pack_import_order";

    private static SharedPreferences prefs() {
        return ApplicationLoader.applicationContext
                .getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    public static ArrayList<String> getOrder() {
        ArrayList<String> out = new ArrayList<>();
        String saved = prefs().getString(KEY, "");
        if (saved != null && !saved.isEmpty()) {
            for (String n : saved.split(",")) {
                if (!n.isEmpty() && !out.contains(n)) {
                    out.add(n);
                }
            }
        }
        return out;
    }

    private static void saveOrder(ArrayList<String> order) {
        StringBuilder sb = new StringBuilder();
        for (String n : order) {
            if (sb.length() > 0) sb.append(',');
            sb.append(n);
        }
        prefs().edit().putString(KEY, sb.toString()).apply();
    }

    /** Record a pack install: the newest import goes last (oldest-first list). */
    public static void noteInstalled(String shortName) {
        if (shortName == null || shortName.isEmpty()) {
            return;
        }
        ArrayList<String> order = getOrder();
        order.remove(shortName);
        order.add(shortName);
        saveOrder(order);
    }

    /** Record a pack uninstall. */
    public static void noteRemoved(String shortName) {
        if (shortName == null || shortName.isEmpty()) {
            return;
        }
        ArrayList<String> order = getOrder();
        if (order.remove(shortName)) {
            saveOrder(order);
        }
    }

    /**
     * Reconcile the stored order with the currently installed packs and return
     * it (oldest first). Entries for packs that are no longer installed are
     * dropped; installed packs missing from the list (installed before this
     * feature, or on another device) are appended at the end as the oldest
     * ones. `installed` is MediaDataController.getStickerSets(TYPE_EMOJIPACKS),
     * which lists the most recently installed pack first, so untracked packs
     * are appended in reverse list order to keep their relative import order.
     */
    public static ArrayList<String> getOrderSynced(ArrayList<TLRPC.TL_messages_stickerSet> installed) {
        ArrayList<String> order = getOrder();
        HashSet<String> installedNames = new HashSet<>();
        if (installed != null) {
            for (TLRPC.TL_messages_stickerSet set : installed) {
                if (set != null && set.set != null && set.set.short_name != null && !set.set.short_name.isEmpty()) {
                    installedNames.add(set.set.short_name);
                }
            }
        }
        boolean changed = order.retainAll(installedNames);
        if (installed != null) {
            for (int i = installed.size() - 1; i >= 0; i--) {
                TLRPC.TL_messages_stickerSet set = installed.get(i);
                if (set != null && set.set != null && set.set.short_name != null && !set.set.short_name.isEmpty() && !order.contains(set.set.short_name)) {
                    order.add(set.set.short_name);
                    changed = true;
                }
            }
        }
        if (changed) {
            saveOrder(order);
        }
        return order;
    }
}
