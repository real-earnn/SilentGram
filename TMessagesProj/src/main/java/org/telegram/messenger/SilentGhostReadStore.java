package org.telegram.messenger;

import android.content.Context;
import android.content.SharedPreferences;

import org.telegram.tgnet.TLRPC;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * SilentGram Ghost Mode Local Read Cache.
 *
 * When Ghost Mode is enabled, SilentGram never sends read-receipt RPCs to
 * Telegram's servers (so the other party never gets double-ticks and channels
 * never receive readHistory). However, the user still wants unread counts in
 * their own chat list to clear after reading a chat or channel.
 *
 * This store remembers the highest locally-read message ID per (account, dialogId)
 * in fast O(1) memory with debounced background persistence to its own
 * SharedPreferences file so:
 *   1. Unread badges clear locally right away (0 unread after reading).
 *   2. Even if Telegram's server later pushes a dialog refresh with 10,000 old
 *      unread messages, only messages newer than the locally-read ID count as
 *      unread in the user's view.
 *   3. Zero UI-thread disk I/O.
 */
public class SilentGhostReadStore {

    private static final String PREFS_NAME = "silentgram_ghost_reads";
    private static final ConcurrentHashMap<String, Integer> localReadMax = new ConcurrentHashMap<>();
    private static volatile boolean loaded = false;
    private static volatile boolean saveScheduled = false;

    private static SharedPreferences prefs() {
        return ApplicationLoader.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
    }

    private static String makeKey(int account, long dialogId) {
        return account + "_" + dialogId;
    }

    private static void ensureLoaded() {
        if (loaded) {
            return;
        }
        synchronized (SilentGhostReadStore.class) {
            if (loaded) {
                return;
            }
            loaded = true;
            try {
                Map<String, ?> all = prefs().getAll();
                if (all != null) {
                    for (Map.Entry<String, ?> e : all.entrySet()) {
                        if (e.getValue() instanceof Integer) {
                            localReadMax.put(e.getKey(), (Integer) e.getValue());
                        }
                    }
                }
            } catch (Throwable ignore) {
            }
        }
    }

    private static void scheduleSave() {
        if (saveScheduled) {
            return;
        }
        saveScheduled = true;
        Utilities.globalQueue.postRunnable(() -> {
            saveScheduled = false;
            try {
                SharedPreferences.Editor editor = prefs().edit();
                editor.clear();
                for (Map.Entry<String, Integer> e : localReadMax.entrySet()) {
                    editor.putInt(e.getKey(), e.getValue());
                }
                editor.apply();
            } catch (Throwable ignore) {
            }
        }, 1500);
    }

    /** Record that the user locally read dialogId up to maxPositiveId while in Ghost Mode. */
    public static void recordLocalRead(int account, long dialogId, int maxPositiveId) {
        if (maxPositiveId <= 0) {
            return;
        }
        ensureLoaded();
        String key = makeKey(account, dialogId);
        Integer prev = localReadMax.get(key);
        if (prev != null && prev >= maxPositiveId) {
            return;
        }
        localReadMax.put(key, maxPositiveId);
        scheduleSave();
    }

    /** Clear any Ghost Mode local read override once a real server read is issued. */
    public static void clear(int account, long dialogId) {
        ensureLoaded();
        String key = makeKey(account, dialogId);
        if (localReadMax.remove(key) != null) {
            scheduleSave();
        }
    }

    /**
     * Apply the locally-read Ghost Mode watermark to a dialog received from the
     * Telegram server so stale unread counts (e.g. 10,000 old channel posts) do
     * not reappear after syncing.
     */
    public static void applyToServerDialog(int account, TLRPC.Dialog dialog) {
        if (dialog == null) {
            return;
        }
        ensureLoaded();
        if (localReadMax.isEmpty()) {
            return;
        }
        String key = makeKey(account, dialog.id);
        Integer ghostMax = localReadMax.get(key);
        if (ghostMax == null || ghostMax <= 0) {
            return;
        }
        if (dialog.read_inbox_max_id >= ghostMax) {
            // Server has caught up (e.g. read from another device or Ghost Mode turned off).
            localReadMax.remove(key);
            scheduleSave();
            return;
        }
        dialog.read_inbox_max_id = ghostMax;
        if (dialog.top_message <= ghostMax) {
            dialog.unread_count = 0;
            dialog.unread_mark = false;
        } else if (dialog.unread_count > 0) {
            int remaining = dialog.top_message - ghostMax;
            if (dialog.unread_count > remaining) {
                dialog.unread_count = remaining;
            }
        }
    }
}
