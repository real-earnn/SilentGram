package org.telegram.messenger;

import org.json.JSONArray;
import org.json.JSONObject;
import org.telegram.tgnet.TLRPC;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * SilentGram E7: Deleted & Edited History viewer.
 *
 * Every message text you see is cached locally (in memory + SharedPreferences,
 * capped at 1000 entries). When a message is later edited, the old text is
 * saved as "Edited History". When a message is deleted, the cached text is
 * saved as "Deleted". A per-chat viewer shows them — tap a message to read
 * the old text.
 *
 * This only ever stores text you already received and saw. Nothing is sent
 * anywhere.
 */
public class SilentMessageHistory {

    public static class Entry {
        public long dialogId;
        public int msgId;
        public String text;
        public String sender;
        // SilentGram Batch Q: Telegram user id of the sender. 0 = unknown
        // / legacy entry recorded before the id was stored (name string
        // only) — such entries still render the name as plain text.
        public long senderId;
        public long time;
        public String kind; // "deleted" or "edited"

        public Entry(long dialogId, int msgId, String text, String sender, long time, String kind) {
            this(dialogId, msgId, text, sender, 0, time, kind);
        }

        public Entry(long dialogId, int msgId, String text, String sender, long senderId, long time, String kind) {
            this.dialogId = dialogId;
            this.msgId = msgId;
            this.text = text;
            this.sender = sender;
            this.senderId = senderId;
            this.time = time;
            this.kind = kind;
        }
    }

    private static final int MAX_CACHE = 1000;
    private static final int MAX_HISTORY_PER_CHAT = 200;

    // In-memory LRU cache: key "dialogId:msgId" -> {text, sender, time, senderId}.
    // SilentGram Batch Q: the 4th element is new — entries cached before this
    // change have only 3 elements and read back with senderId 0 (see
    // silentCacheSenderId); loadCache always builds 4-element arrays.
    private static final LinkedHashMap<String, String[]> cache = new LinkedHashMap<String, String[]>(MAX_CACHE, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, String[]> eldest) {
            return size() > MAX_CACHE;
        }
    };
    private static final String HISTORY_PREFS_NAME = "silentgram_msg_history";
    private static final String LEGACY_PREFS_NAME = "silentgram";
    private static final String MIGRATED_KEY = "migrated_v2";

    private static volatile boolean cacheLoaded = false;
    private static volatile boolean cacheLoadStarted = false;
    private static volatile boolean saveCacheScheduled = false;
    private static final java.util.concurrent.ConcurrentHashMap<Long, List<Entry>> historyCache = new java.util.concurrent.ConcurrentHashMap<>();

    private static android.content.SharedPreferences prefs() {
        return ApplicationLoader.applicationContext.getSharedPreferences(HISTORY_PREFS_NAME, android.content.Context.MODE_PRIVATE);
    }

    /**
     * Pre-warm cache and migrate legacy msg_cache / msg_history_* entries out of the
     * shared "silentgram" prefs file on a background queue so silentgram.xml stays tiny
     * (<2KB) and the UI thread never parses 1,000 JSON entries or blocks on disk I/O.
     */
    public static void preloadAsync() {
        if (cacheLoadStarted) {
            return;
        }
        cacheLoadStarted = true;
        Utilities.globalQueue.postRunnable(() -> {
            migrateLegacyPrefsIfNeeded();
            loadCacheSync();
        });
    }

    private static void migrateLegacyPrefsIfNeeded() {
        try {
            android.content.SharedPreferences newPrefs = prefs();
            if (newPrefs.getBoolean(MIGRATED_KEY, false)) {
                return;
            }
            android.content.SharedPreferences legacy = ApplicationLoader.applicationContext
                    .getSharedPreferences(LEGACY_PREFS_NAME, android.content.Context.MODE_PRIVATE);
            Map<String, ?> all = legacy.getAll();
            android.content.SharedPreferences.Editor newEd = newPrefs.edit();
            android.content.SharedPreferences.Editor oldEd = legacy.edit();
            boolean removedAny = false;
            if (all != null) {
                for (Map.Entry<String, ?> e : all.entrySet()) {
                    String k = e.getKey();
                    if ("msg_cache".equals(k) || k.startsWith("msg_history_")) {
                        if (e.getValue() instanceof String && !newPrefs.contains(k)) {
                            newEd.putString(k, (String) e.getValue());
                        }
                        oldEd.remove(k);
                        removedAny = true;
                    }
                }
            }
            newEd.putBoolean(MIGRATED_KEY, true).apply();
            if (removedAny) {
                oldEd.apply();
            }
        } catch (Throwable ignore) {
        }
    }

    private static void loadCache() {
        if (cacheLoaded) {
            return;
        }
        // Never parse a 1,000-entry JSON blob synchronously on the Android main UI thread!
        if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) {
            preloadAsync();
            return;
        }
        loadCacheSync();
    }

    private static void loadCacheSync() {
        if (cacheLoaded) {
            return;
        }
        synchronized (SilentMessageHistory.class) {
            if (cacheLoaded) {
                return;
            }
            cacheLoaded = true;
            try {
                String raw = prefs().getString("msg_cache", null);
                if (raw != null && raw.length() > 2) {
                    JSONObject obj = new JSONObject(raw);
                    Iterator<String> keys = obj.keys();
                    synchronized (cache) {
                        while (keys.hasNext()) {
                            String key = keys.next();
                            if (!cache.containsKey(key)) {
                                JSONObject v = obj.getJSONObject(key);
                                cache.put(key, new String[]{v.optString("t"), v.optString("s"), String.valueOf(v.optLong("time")), String.valueOf(v.optLong("sid"))});
                            }
                        }
                    }
                }
            } catch (Exception e) {
                // Start fresh on corrupt data.
            }
        }
    }

    private static void scheduleSaveCache() {
        if (saveCacheScheduled) {
            return;
        }
        saveCacheScheduled = true;
        Utilities.globalQueue.postRunnable(() -> {
            saveCacheScheduled = false;
            saveCacheNow();
        }, 5000);
    }

    private static void saveCacheNow() {
        try {
            // Take a fast snapshot under the lock (<0.1ms) and release immediately
            // so ChatMessageCell on the UI thread NEVER blocks while JSON serializes.
            ArrayList<Map.Entry<String, String[]>> snapshot;
            synchronized (cache) {
                snapshot = new ArrayList<>(cache.entrySet());
            }
            JSONObject obj = new JSONObject();
            for (int i = 0; i < snapshot.size(); i++) {
                Map.Entry<String, String[]> e = snapshot.get(i);
                String[] vals = e.getValue();
                JSONObject v = new JSONObject();
                v.put("t", vals[0]);
                v.put("s", vals[1]);
                v.put("time", Long.parseLong(vals[2]));
                v.put("sid", vals.length > 3 ? Long.parseLong(vals[3]) : 0);
                obj.put(e.getKey(), v);
            }
            prefs().edit().putString("msg_cache", obj.toString()).apply();
        } catch (Exception e) {
            // Never crash on a save failure.
        }
    }

    private static void saveCache() {
        scheduleSaveCache();
    }

    // SilentGram Batch Q: sender id stored as the cache array's 4th
    // element. Entries cached before this change have only 3 elements
    // (or a corrupt 4th) and read back as 0 = unknown / legacy.
    private static long silentCacheSenderId(String[] cached) {
        if (cached == null || cached.length <= 3 || cached[3] == null) {
            return 0;
        }
        try {
            return Long.parseLong(cached[3]);
        } catch (Exception e) {
            return 0;
        }
    }

    /**
     * SilentGram v2.0.34: Deleted & Edited History is PERSONAL-ONLY.
     * A dialog counts as personal only when it is a 1:1 chat with a real
     * user — not a group, channel, bot, Saved Messages (self) or secret
     * chat. Groups/channels/bots are excluded because a group bot's
     * auto-delete of spam would otherwise stay visible in history, which
     * channel/group owners will not promote.
     */
    public static boolean isPersonalChat(int account, long dialogId) {
        if (!DialogObject.isUserDialog(dialogId)) {
            return false;
        }
        try {
            TLRPC.User u = MessagesController.getInstance(account).getUser(dialogId);
            if (u == null) {
                return false;
            }
            return !UserObject.isUserSelf(u) && !UserObject.isBot(u);
        } catch (Exception e) {
            return false;
        }
    }

    /**
     * Called whenever a message is shown. If the text changed since we last
     * saw it, the OLD text is saved as edit history.
     */
    public static void onMessageShown(int account, long dialogId, int msgId, String text, String sender, long senderId, long time) {
        if (text == null || text.isEmpty() || !isPersonalChat(account, dialogId)) {
            return;
        }
        loadCache();
        String key = dialogId + ":" + msgId;
        String[] old;
        synchronized (cache) {
            old = cache.get(key);
            if (old != null && text.equals(old[0])) {
                // Already cached with identical text — skip all allocations and disk writes!
                return;
            }
            cache.put(key, new String[]{text, sender == null ? "" : sender, String.valueOf(time), String.valueOf(senderId)});
        }
        if (old != null && !text.equals(old[0])) {
            // Edited — keep the old text (and its sender, id included).
            addHistory(account, new Entry(dialogId, msgId, old[0], old[1], silentCacheSenderId(old), Long.parseLong(old[2]), "edited"));
        }
        scheduleSaveCache();
    }

    /** Called when messages are deleted in a chat — recover their cached text. */
    public static void onMessagesDeleted(int account, long dialogId, List<Integer> ids) {
        if (ids == null || ids.isEmpty() || !isPersonalChat(account, dialogId)) {
            return;
        }
        loadCache();
        boolean changed = false;
        for (int id : ids) {
            String key = dialogId + ":" + id;
            String[] old;
            synchronized (cache) {
                old = cache.remove(key);
            }
            if (old != null && old[0] != null && !old[0].isEmpty()) {
                changed = true;
                addHistory(account, new Entry(dialogId, id, old[0], old[1], silentCacheSenderId(old), Long.parseLong(old[2]), "deleted"));
            }
        }
        if (changed) {
            scheduleSaveCache();
        }
    }

    private static void addHistory(int account, Entry e) {
        if (!isPersonalChat(account, e.dialogId)) {
            return;
        }
        List<Entry> list = new ArrayList<>(getHistoryRaw(e.dialogId));
        // Don't duplicate the same message+kind twice.
        for (Entry x : list) {
            if (x.msgId == e.msgId && x.kind.equals(e.kind) && x.text.equals(e.text)) {
                return;
            }
        }
        list.add(0, e);
        while (list.size() > MAX_HISTORY_PER_CHAT) {
            list.remove(list.size() - 1);
        }
        saveHistory(e.dialogId, list);
    }

    /**
     * Personal-only read: history of a group, channel, bot or Saved
     * Messages never surfaces, even if it was stored by an older build.
     */
    public static List<Entry> getHistory(int account, long dialogId) {
        if (!isPersonalChat(account, dialogId)) {
            return new ArrayList<>();
        }
        return new ArrayList<>(getHistoryRaw(dialogId));
    }

    /** Ungated read — backed by in-memory cache so UI binds never parse JSON repeatedly. */
    private static List<Entry> getHistoryRaw(long dialogId) {
        List<Entry> cached = historyCache.get(dialogId);
        if (cached != null) {
            return cached;
        }
        ArrayList<Entry> out = new ArrayList<>();
        try {
            String raw = prefs().getString("msg_history_" + dialogId, null);
            if (raw != null && raw.length() > 2) {
                JSONArray arr = new JSONArray(raw);
                for (int i = 0; i < arr.length(); i++) {
                    JSONObject o = arr.getJSONObject(i);
                    out.add(new Entry(dialogId, o.optInt("id"), o.optString("t"), o.optString("s"), o.optLong("sid"), o.optLong("time"), o.optString("k")));
                }
            }
        } catch (Exception e) {
            // Return what we have.
        }
        historyCache.put(dialogId, out);
        return out;
    }

    /** Record a deleted message backup directly from MessagesStorage DB layer. */
    public static void recordDeletedBackup(int account, long dialogId, int msgId, String text, String sender, long senderId, long timeMs) {
        if (text == null || text.isEmpty() || !isPersonalChat(account, dialogId)) {
            return;
        }
        addHistory(account, new Entry(dialogId, msgId, text, sender == null ? "" : sender, senderId, timeMs > 0 ? timeMs : System.currentTimeMillis(), "deleted"));
    }

    /**
     * Edit history of ONE message (kind "edited"), oldest first — the
     * versions a message had before its current text. Combines the unlimited
     * SQLite DB-level SilentAntiDeleteStore with any legacy entries.
     */
    public static List<Entry> getHistoryForMessage(int account, long dialogId, int msgId) {
        if (!SilentSettings.isEditHistoryEnabled(account) || !isPersonalChat(account, dialogId)) {
            return java.util.Collections.emptyList();
        }
        ArrayList<Entry> out = new ArrayList<>();
        List<Entry> dbEntries = SilentAntiDeleteStore.getInstance(account).getEditHistory(dialogId, msgId);
        if (dbEntries != null && !dbEntries.isEmpty()) {
            out.addAll(dbEntries);
        }
        List<Entry> all = getHistoryRaw(dialogId);
        if (!all.isEmpty()) {
            ArrayList<Entry> legacy = new ArrayList<>();
            for (int i = 0; i < all.size(); i++) {
                Entry e = all.get(i);
                if (e.msgId == msgId && "edited".equals(e.kind)) {
                    legacy.add(e);
                }
            }
            if (legacy.size() > 1) {
                java.util.Collections.reverse(legacy);
            }
            for (int i = 0; i < legacy.size(); i++) {
                Entry cand = legacy.get(i);
                boolean dup = false;
                for (int j = 0; j < out.size(); j++) {
                    if (cand.text != null && cand.text.equals(out.get(j).text)) {
                        dup = true;
                        break;
                    }
                }
                if (!dup) {
                    out.add(cand);
                }
            }
        }
        return out;
    }

    private static void saveHistory(long dialogId, List<Entry> list) {
        final ArrayList<Entry> snapshot = new ArrayList<>(list);
        historyCache.put(dialogId, snapshot);
        Utilities.globalQueue.postRunnable(() -> {
            try {
                JSONArray arr = new JSONArray();
                for (Entry e : snapshot) {
                    JSONObject o = new JSONObject();
                    o.put("id", e.msgId);
                    o.put("t", e.text);
                    o.put("s", e.sender);
                    o.put("sid", e.senderId);
                    o.put("time", e.time);
                    o.put("k", e.kind);
                    arr.put(o);
                }
                prefs().edit().putString("msg_history_" + dialogId, arr.toString()).apply();
            } catch (Exception e) {
                // Never crash on a save failure.
            }
        });
    }

    public static void clearHistory(long dialogId) {
        historyCache.put(dialogId, new ArrayList<>());
        prefs().edit().remove("msg_history_" + dialogId).apply();
    }

    /**
     * SilentGram Q-B: purge ONE message completely — remove every history
     * entry for it (kind "deleted" or "edited") AND its cached text, so
     * "Delete for me" leaves no backup behind. Called after a delete-for-me
     * is issued; the E7 hook may already have moved the cached text into
     * history during the delete, so both stores must be cleared. Never
     * throws.
     */
    public static void removeEntry(long dialogId, int msgId) {
        try {
            List<Entry> list = new ArrayList<>(getHistoryRaw(dialogId));
            boolean changed = false;
            Iterator<Entry> it = list.iterator();
            while (it.hasNext()) {
                if (it.next().msgId == msgId) {
                    it.remove();
                    changed = true;
                }
            }
            if (changed) {
                saveHistory(dialogId, list);
            }
        } catch (Exception e) {
            // Never crash on a purge failure.
        }
        loadCache();
        String key = dialogId + ":" + msgId;
        boolean removedFromCache;
        synchronized (cache) {
            removedFromCache = cache.remove(key) != null;
        }
        if (removedFromCache) {
            saveCache();
        }
    }

    /** All PERSONAL dialogIds that have any deleted/edited history. */
    public static List<Long> getDialogsWithHistory(int account) {
        ArrayList<Long> out = new ArrayList<>();
        try {
            java.util.Map<String, ?> all = prefs().getAll();
            for (String key : all.keySet()) {
                if (key.startsWith("msg_history_")) {
                    try {
                        long did = Long.parseLong(key.substring("msg_history_".length()));
                        if (!isPersonalChat(account, did)) {
                            continue;
                        }
                        if (!getHistoryRaw(did).isEmpty()) {
                            out.add(did);
                        }
                    } catch (Exception e) {
                        // Skip malformed keys.
                    }
                }
            }
        } catch (Exception e) {
            // Return what we have.
        }
        // Newest first (by latest entry time).
        out.sort((a, b) -> {
            List<Entry> la = getHistoryRaw(a);
            List<Entry> lb = getHistoryRaw(b);
            long ta = la.isEmpty() ? 0 : la.get(0).time;
            long tb = lb.isEmpty() ? 0 : lb.get(0).time;
            return Long.compare(tb, ta);
        });
        return out;
    }

    /** Resolve a display name for a dialog (works even after the dialog is deleted, from cached data). */
    public static String getDialogName(int account, long dialogId) {
        try {
            MessagesController mc = MessagesController.getInstance(account);
            if (dialogId > 0) {
                TLRPC.User u = mc.getUser(dialogId);
                if (u != null) {
                    return UserObject.getUserName(u);
                }
            } else {
                TLRPC.Chat c = mc.getChat(-dialogId);
                if (c != null && c.title != null) {
                    return c.title;
                }
            }
        } catch (Exception e) {
            // Fall through to sender names.
        }
        // Fall back: the most frequent sender name in the history.
        List<Entry> entries = getHistory(account, dialogId);
        String best = "";
        int bestCount = 0;
        java.util.HashMap<String, Integer> counts = new java.util.HashMap<>();
        for (Entry e : entries) {
            if (e.sender == null || e.sender.isEmpty() || e.sender.equals("You")) {
                continue;
            }
            int n = counts.getOrDefault(e.sender, 0) + 1;
            counts.put(e.sender, n);
            if (n > bestCount) {
                bestCount = n;
                best = e.sender;
            }
        }
        return best.isEmpty() ? ("Chat " + Math.abs(dialogId)) : best;
    }
}
