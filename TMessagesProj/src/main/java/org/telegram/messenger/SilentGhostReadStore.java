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
 * count and mention count, overnight syncs (`completeDialogsReset`,
 * `processLoadedDialogs`, `processDialogsUpdate`) used to restore old unreads
 * and `@` mentions.
 *
 * This store persists (maxReadId, absorbedUnread, absorbedMentions) atomically
 * per (account, dialogId) so both regular unreads AND `@` mention badges stay
 * cleared locally until genuinely new messages/mentions arrive.
 */
public class SilentGhostReadStore {

    private static final String PREFS_NAME = "silentgram_ghost_reads";

    private static final class Entry {
        final int maxReadId;
        final int absorbedUnread;
        final int absorbedMentions;

        Entry(int maxReadId, int absorbedUnread, int absorbedMentions) {
            this.maxReadId = maxReadId;
            this.absorbedUnread = Math.max(0, absorbedUnread);
            this.absorbedMentions = Math.max(0, absorbedMentions);
        }

        String serialize() {
            return maxReadId + ":" + absorbedUnread + ":" + absorbedMentions;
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
                                localReadMax.put(e.getKey(), new Entry(id, 0, 0));
                            }
                        } else if (v instanceof String) {
                            String s = (String) v;
                            String[] parts = s.split(":");
                            try {
                                int id = parts.length >= 1 ? Integer.parseInt(parts[0]) : 0;
                                int absorbed = parts.length >= 2 ? Integer.parseInt(parts[1]) : 0;
                                int mentions = parts.length >= 3 ? Integer.parseInt(parts[2]) : 0;
                                if (id > 0) {
                                    localReadMax.put(e.getKey(), new Entry(id, absorbed, mentions));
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
        recordLocalRead(account, dialogId, maxPositiveId, 0, 0, 0);
    }

    /** Legacy 5-arg overload kept for callers without mention count. */
    public static void recordLocalRead(int account, long dialogId, int maxPositiveId, int currentUnreadCount, int dialogTopMessage) {
        recordLocalRead(account, dialogId, maxPositiveId, currentUnreadCount, dialogTopMessage, 0);
    }

    /**
     * Record local Ghost-Mode read with dialog metadata so MAX_VALUE clamps cleanly to
     * topMessage and both absorbed unread count and absorbed mention count stay cleared
     * across overnight server syncs.
     */
    public static void recordLocalRead(int account, long dialogId, int maxPositiveId, int currentUnreadCount, int dialogTopMessage, int currentMentionsCount) {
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
        int nextMentions = prev != null ? prev.absorbedMentions : 0;
        if (currentUnreadCount > 0 && (prev == null || effectiveMax > prev.maxReadId)) {
            nextAbsorbed += currentUnreadCount;
        }
        if (currentMentionsCount > 0 && (prev == null || effectiveMax >= prev.maxReadId)) {
            nextMentions += currentMentionsCount;
        }
        if (prev != null && prev.maxReadId == nextMax && prev.absorbedUnread == nextAbsorbed && prev.absorbedMentions == nextMentions) {
            return;
        }
        Entry next = new Entry(nextMax, nextAbsorbed, nextMentions);
        localReadMax.put(key, next);
        persist(key, next);
    }

    /** Record that a single mention message was locally read while Ghost Mode is active. */
    public static void recordLocalMentionRead(int account, long dialogId, int messageId) {
        if (dialogId == 0) {
            return;
        }
        ensureLoaded();
        String key = makeKey(account, dialogId);
        Entry prev = localReadMax.get(key);
        int nextMax = prev != null ? Math.max(prev.maxReadId, Math.max(0, messageId)) : Math.max(1, messageId);
        int nextAbsorbed = prev != null ? prev.absorbedUnread : 0;
        int nextMentions = (prev != null ? prev.absorbedMentions : 0) + 1;
        Entry next = new Entry(nextMax, nextAbsorbed, nextMentions);
        localReadMax.put(key, next);
        persist(key, next);
    }

    private static void persist(String key, Entry entry) {
        try {
            SharedPreferences p = prefs();
            if (p != null) {
                p.edit().putString(key, entry.serialize()).apply();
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
     * Telegram server or reloaded from cache so stale unread counts AND `@` mention
     * badges NEVER reappear after sync.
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
        if (dialog.read_inbox_max_id >= ghostMax && dialog.unread_mentions_count == 0) {
            // Server has fully caught up (read from another device or Ghost Mode disabled).
            clear(account, dialog.id);
            return;
        }
        if (dialog.read_inbox_max_id < ghostMax) {
            dialog.read_inbox_max_id = ghostMax;
        }
        if (dialog.top_message <= ghostMax) {
            int serverUnread = dialog.unread_count;
            int serverMentions = dialog.unread_mentions_count;
            dialog.unread_count = 0;
            dialog.unread_mentions_count = 0;
            dialog.unread_mark = false;
            int nextUnread = Math.max(entry.absorbedUnread, serverUnread);
            int nextMentions = Math.max(entry.absorbedMentions, serverMentions);
            if (nextUnread != entry.absorbedUnread || nextMentions != entry.absorbedMentions) {
                Entry updated = new Entry(ghostMax, nextUnread, nextMentions);
                localReadMax.put(key, updated);
                persist(key, updated);
            }
        } else {
            if (dialog.unread_count > 0) {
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
            if (dialog.unread_mentions_count > 0 && entry.absorbedMentions > 0) {
                dialog.unread_mentions_count = Math.max(0, dialog.unread_mentions_count - entry.absorbedMentions);
            }
        }
    }
}
