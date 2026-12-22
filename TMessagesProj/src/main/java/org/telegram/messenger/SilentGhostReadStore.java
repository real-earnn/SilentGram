package org.telegram.messenger;

import android.content.Context;
import android.content.SharedPreferences;

import org.telegram.tgnet.TLRPC;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * SilentGram Persistent Ghost-Mode Local Read Cache (Per-Account).
 *
 * When Ghost Mode is ON, SilentGram blocks read-receipt RPCs so the other party
 * never sees double ticks. Because Telegram's server still keeps the old unread
 * count (e.g., 1,000 messages in a group), overnight syncs (`completeDialogsReset`,
 * `processLoadedDialogs`, `processDialogsUpdate`) used to restore all 1,000 as unread.
 *
 * This store persists (maxReadId, absorbedUnreadCount) atomically per (account, dialogId):
 *  - Atomic immediate SharedPreferences apply() on each read (survives instant app swipe-kill).
 *  - Applied across ALL dialog load/reset/update paths BEFORE cache4.db & UI updates.
 *  - When new messages arrive later (e.g. 3 new messages while server reports 1,003),
 *    subtracts the already-read absorbed count so the badge shows 3 instead of 1,003.
 */
public class SilentGhostReadStore {

    private static final String PREFS_NAME = "silentgram_ghost_reads";

    private static final class Entry {
        final int maxReadId;
        final int absorbedUnread;

        Entry(int maxReadId, int absorbedUnread) {
            this.maxReadId = maxReadId;
            this.absorbedUnread = Math.max(0, absorbedUnread);
        }
    }

    private static final ConcurrentHashMap<String, Entry> localReadMax = new ConcurrentHashMap<>();
    private static volatile boolean loaded = false;

    private static SharedPreferences prefs() {
        Context ctx = ApplicationLoader.applicationContext;
        return ctx == null ? null : ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
    }

    private static String makeKey(int account, long dialogId) {
        return account + "_" + dialogId;
    }

    /** Preload persisted watermarks off the UI thread at startup. */
    public static void preloadAsync() {
        if (loaded) {
            return;
        }
        Utilities.globalQueue.postRunnable(SilentGhostReadStore::ensureLoaded);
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
                SharedPreferences p = prefs();
                if (p == null) {
                    return;
                }
                Map<String, ?> all = p.getAll();
                if (all != null) {
                    for (Map.Entry<String, ?> e : all.entrySet()) {
                        Object v = e.getValue();
                        if (v instanceof Integer) {
                            int id = (Integer) v;
                            if (id > 0) {
                                localReadMax.put(e.getKey(), new Entry(id, 0));
                            }
                        } else if (v instanceof String) {
                            String s = (String) v;
                            int sep = s.indexOf(':');
                            try {
                                if (sep > 0) {
                                    int id = Integer.parseInt(s.substring(0, sep));
                                    int absorbed = Integer.parseInt(s.substring(sep + 1));
                                    if (id > 0) {
                                        localReadMax.put(e.getKey(), new Entry(id, absorbed));
                                    }
                                } else {
                                    int id = Integer.parseInt(s);
                                    if (id > 0) {
                                        localReadMax.put(e.getKey(), new Entry(id, 0));
                                    }
                                }
                            } catch (Throwable ignored) {
                            }
                        }
                    }
                }
            } catch (Throwable ignore) {
            }
        }
    }

    /** Record that the user locally read dialogId up to maxPositiveId while in Ghost Mode. */
    public static void recordLocalRead(int account, long dialogId, int maxPositiveId) {
        recordLocalRead(account, dialogId, maxPositiveId, 0, 0);
    }

    /**
     * Record local Ghost-Mode read with dialog metadata so MAX_VALUE clamps cleanly to
     * topMessage and the absorbed server unread count is tracked accurately across overnight syncs.
     */
    public static void recordLocalRead(int account, long dialogId, int maxPositiveId, int currentUnreadCount, int dialogTopMessage) {
        int effectiveMax = maxPositiveId;
        if (effectiveMax == Integer.MAX_VALUE) {
            effectiveMax = dialogTopMessage;
        }
        if (effectiveMax <= 0) {
            return;
        }
        ensureLoaded();
        String key = makeKey(account, dialogId);
        Entry prev = localReadMax.get(key);
        int nextMax = prev != null ? Math.max(prev.maxReadId, effectiveMax) : effectiveMax;
        int nextAbsorbed = prev != null ? prev.absorbedUnread : 0;
        if (currentUnreadCount > 0 && (prev == null || effectiveMax > prev.maxReadId)) {
            nextAbsorbed += currentUnreadCount;
        }
        if (prev != null && prev.maxReadId == nextMax && prev.absorbedUnread == nextAbsorbed) {
            return;
        }
        localReadMax.put(key, new Entry(nextMax, nextAbsorbed));
        try {
            SharedPreferences p = prefs();
            if (p != null) {
                p.edit().putString(key, nextMax + ":" + nextAbsorbed).apply();
            }
        } catch (Throwable ignored) {
        }
    }

    /** Clear any Ghost Mode local read override once a real server read or manual Mark-as-Unread is issued. */
    public static void clear(int account, long dialogId) {
        ensureLoaded();
        String key = makeKey(account, dialogId);
        if (localReadMax.remove(key) != null) {
            try {
                SharedPreferences p = prefs();
                if (p != null) {
                    p.edit().remove(key).apply();
                }
            } catch (Throwable ignored) {
            }
        }
    }

    /** Clear all Ghost Mode read watermarks for an account on logout. */
    public static void clearAccount(int account) {
        ensureLoaded();
        String prefix = account + "_";
        SharedPreferences p = prefs();
        SharedPreferences.Editor ed = p != null ? p.edit() : null;
        boolean changed = false;
        for (String key : localReadMax.keySet()) {
            if (key.startsWith(prefix)) {
                localReadMax.remove(key);
                if (ed != null) {
                    ed.remove(key);
                }
                changed = true;
            }
        }
        if (changed && ed != null) {
            try {
                ed.apply();
            } catch (Throwable ignored) {
            }
        }
    }

    /**
     * Apply the locally-read Ghost Mode watermark to a dialog received from the
     * Telegram server or reloaded from cache so stale unread counts (e.g. 1,000 old
     * group/channel messages read last night) NEVER reappear the next morning.
     */
    public static void applyToServerDialog(int account, TLRPC.Dialog dialog) {
        if (dialog == null || dialog.id == 0) {
            return;
        }
        ensureLoaded();
        if (localReadMax.isEmpty()) {
            return;
        }
        String key = makeKey(account, dialog.id);
        Entry entry = localReadMax.get(key);
        if (entry == null || entry.maxReadId <= 0) {
            return;
        }
        int ghostMax = entry.maxReadId;
        if (dialog.read_inbox_max_id >= ghostMax) {
            // Server has caught up (e.g. read from another device or after turning Ghost Mode off).
            clear(account, dialog.id);
            return;
        }
        dialog.read_inbox_max_id = ghostMax;
        if (dialog.top_message <= ghostMax) {
            // Server still has old unread messages we already read in SilentGram -> keep at 0!
            int serverUnread = dialog.unread_count;
            dialog.unread_count = 0;
            dialog.unread_mark = false;
            // Keep absorbedUnread synced to server's true count at this watermark so any
            // future new message overnight computes exact delta (e.g. 1003 - 1000 = 3).
            if (serverUnread > entry.absorbedUnread) {
                localReadMax.put(key, new Entry(ghostMax, serverUnread));
                try {
                    SharedPreferences p = prefs();
                    if (p != null) {
                        p.edit().putString(key, ghostMax + ":" + serverUnread).apply();
                    }
                } catch (Throwable ignored) {
                }
            }
        } else if (dialog.unread_count > 0) {
            int adjusted = dialog.unread_count;
            if (entry.absorbedUnread > 0) {
                adjusted = Math.max(1, adjusted - entry.absorbedUnread);
            }
            int idDiff = dialog.top_message - ghostMax;
            if (idDiff > 0 && adjusted > idDiff) {
                adjusted = idDiff;
            }
            dialog.unread_count = adjusted;
        }
    }
}
