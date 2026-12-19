package org.telegram.messenger;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;
import android.text.TextUtils;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * SilentGram: true SQLite-backed store for private-chat Anti-Delete markers
 * and unlimited DB-level Edit History (text + media captions).
 *
 * Uses a dedicated WAL-mode SQLite DB per account (completely independent of
 * Telegram's cache4.db migrations) plus fast O(1) in-memory caches so UI
 * binds and scrolling never block on disk I/O.
 */
public final class SilentAntiDeleteStore {

    private static final int DB_VERSION = 1;

    private static final SilentAntiDeleteStore[] INSTANCES = new SilentAntiDeleteStore[UserConfig.MAX_ACCOUNT_COUNT];

    private final int account;
    private final DbHelper dbHelper;
    private final ConcurrentHashMap<Long, Set<Integer>> deletedCache = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, List<SilentMessageHistory.Entry>> editCache = new ConcurrentHashMap<>();
    private volatile boolean preloaded;

    private SilentAntiDeleteStore(int account) {
        this.account = account;
        this.dbHelper = new DbHelper(ApplicationLoader.applicationContext, "silent_antidelete_" + account + ".db");
    }

    public static SilentAntiDeleteStore getInstance(int account) {
        if (account < 0 || account >= UserConfig.MAX_ACCOUNT_COUNT) {
            account = UserConfig.selectedAccount;
        }
        SilentAntiDeleteStore inst = INSTANCES[account];
        if (inst == null) {
            synchronized (INSTANCES) {
                inst = INSTANCES[account];
                if (inst == null) {
                    inst = new SilentAntiDeleteStore(account);
                    INSTANCES[account] = inst;
                }
            }
        }
        return inst;
    }

    /** Preload all deleted-message markers for this account into RAM off the UI thread. */
    public void preloadAsync() {
        if (preloaded) {
            return;
        }
        Utilities.globalQueue.postRunnable(this::ensurePreloadedSync);
    }

    private void ensurePreloadedSync() {
        if (preloaded) {
            return;
        }
        synchronized (this) {
            if (preloaded) {
                return;
            }
            preloaded = true;
            Cursor cursor = null;
            try {
                SQLiteDatabase db = dbHelper.getReadableDatabase();
                cursor = db.rawQuery("SELECT dialog_id, msg_id FROM deleted_messages", null);
                while (cursor.moveToNext()) {
                    long did = cursor.getLong(0);
                    int mid = cursor.getInt(1);
                    getOrCreateDeletedSet(did).add(mid);
                }
            } catch (Throwable e) {
                FileLog.e(e);
            } finally {
                if (cursor != null) {
                    try {
                        cursor.close();
                    } catch (Throwable ignored) {
                    }
                }
            }
        }
    }

    private Set<Integer> getOrCreateDeletedSet(long dialogId) {
        Set<Integer> set = deletedCache.get(dialogId);
        if (set == null) {
            Set<Integer> fresh = Collections.newSetFromMap(new ConcurrentHashMap<>());
            Set<Integer> prev = deletedCache.putIfAbsent(dialogId, fresh);
            set = prev != null ? prev : fresh;
        }
        return set;
    }

    /** O(1) UI-safe check: was this message remotely deleted by the other party? */
    public boolean isDeleted(long dialogId, int msgId) {
        if (dialogId == 0 || msgId <= 0) {
            return false;
        }
        if (!preloaded) {
            preloadAsync();
        }
        Set<Integer> set = deletedCache.get(dialogId);
        return set != null && set.contains(msgId);
    }

    /** True if this personal dialog has any anti-deleted messages preserved locally. */
    public boolean hasDeletedMessages(long dialogId) {
        if (dialogId == 0) {
            return false;
        }
        ensurePreloadedSync();
        Set<Integer> set = deletedCache.get(dialogId);
        return set != null && !set.isEmpty();
    }

    /** Mark a message as remotely deleted (called from MessagesStorage on storageQueue). */
    public void markDeleted(long dialogId, int msgId) {
        if (dialogId == 0 || msgId <= 0) {
            return;
        }
        getOrCreateDeletedSet(dialogId).add(msgId);
        Utilities.globalQueue.postRunnable(() -> {
            try {
                SQLiteDatabase db = dbHelper.getWritableDatabase();
                ContentValues cv = new ContentValues();
                cv.put("dialog_id", dialogId);
                cv.put("msg_id", msgId);
                cv.put("deleted_at", System.currentTimeMillis());
                db.insertWithOnConflict("deleted_messages", null, cv, SQLiteDatabase.CONFLICT_REPLACE);
            } catch (Throwable e) {
                FileLog.e(e);
            }
        });
    }

    /** Remove deleted marker + edit history when the local user explicitly deletes a message. */
    public void removeMessage(long dialogId, int msgId) {
        if (dialogId == 0 || msgId <= 0) {
            return;
        }
        Set<Integer> set = deletedCache.get(dialogId);
        if (set != null) {
            set.remove(msgId);
        }
        editCache.remove(dialogId + ":" + msgId);
        Utilities.globalQueue.postRunnable(() -> {
            try {
                SQLiteDatabase db = dbHelper.getWritableDatabase();
                db.delete("deleted_messages", "dialog_id = ? AND msg_id = ?", new String[]{String.valueOf(dialogId), String.valueOf(msgId)});
                db.delete("edit_history", "dialog_id = ? AND msg_id = ?", new String[]{String.valueOf(dialogId), String.valueOf(msgId)});
            } catch (Throwable e) {
                FileLog.e(e);
            }
        });
    }

    /** Clear all markers + edit history for a dialog when the local user clears/deletes the chat. */
    public void clearDialog(long dialogId) {
        if (dialogId == 0) {
            return;
        }
        deletedCache.remove(dialogId);
        String prefix = dialogId + ":";
        for (String key : new ArrayList<>(editCache.keySet())) {
            if (key.startsWith(prefix)) {
                editCache.remove(key);
            }
        }
        Utilities.globalQueue.postRunnable(() -> {
            try {
                SQLiteDatabase db = dbHelper.getWritableDatabase();
                db.delete("deleted_messages", "dialog_id = ?", new String[]{String.valueOf(dialogId)});
                db.delete("edit_history", "dialog_id = ?", new String[]{String.valueOf(dialogId)});
            } catch (Throwable e) {
                FileLog.e(e);
            }
        });
    }

    /**
     * Record a previous version of an edited message (called directly from DB layer
     * on TL_updateEditMessage BEFORE messages_v2 is overwritten, so edits are captured
     * even if the chat was never opened or the app was in background).
     */
    public void recordEdit(long dialogId, int msgId, String oldText, String sender, long senderId, long oldTimeMs) {
        if (dialogId == 0 || msgId <= 0 || TextUtils.isEmpty(oldText)) {
            return;
        }
        final String key = dialogId + ":" + msgId;
        final String safeSender = sender == null ? "" : sender;
        final long safeTime = oldTimeMs > 0 ? oldTimeMs : System.currentTimeMillis();

        List<SilentMessageHistory.Entry> current = getEditHistory(dialogId, msgId);
        for (int i = 0; i < current.size(); i++) {
            if (oldText.equals(current.get(i).text)) {
                return; // already recorded this exact version
            }
        }
        SilentMessageHistory.Entry entry = new SilentMessageHistory.Entry(dialogId, msgId, oldText, safeSender, senderId, safeTime, "edited");
        ArrayList<SilentMessageHistory.Entry> updated = new ArrayList<>(current);
        updated.add(entry);
        editCache.put(key, updated);

        Utilities.globalQueue.postRunnable(() -> {
            try {
                SQLiteDatabase db = dbHelper.getWritableDatabase();
                ContentValues cv = new ContentValues();
                cv.put("dialog_id", dialogId);
                cv.put("msg_id", msgId);
                cv.put("old_text", oldText);
                cv.put("sender", safeSender);
                cv.put("sender_id", senderId);
                cv.put("msg_time", safeTime);
                cv.put("edited_at", System.currentTimeMillis());
                db.insert("edit_history", null, cv);
            } catch (Throwable e) {
                FileLog.e(e);
            }
        });
    }

    /** Returns recorded previous versions of one message, oldest-first. */
    public List<SilentMessageHistory.Entry> getEditHistory(long dialogId, int msgId) {
        if (dialogId == 0 || msgId <= 0) {
            return Collections.emptyList();
        }
        String key = dialogId + ":" + msgId;
        List<SilentMessageHistory.Entry> cached = editCache.get(key);
        if (cached != null) {
            return cached;
        }
        ArrayList<SilentMessageHistory.Entry> out = new ArrayList<>();
        Cursor cursor = null;
        try {
            SQLiteDatabase db = dbHelper.getReadableDatabase();
            cursor = db.rawQuery(
                    "SELECT old_text, sender, sender_id, msg_time FROM edit_history WHERE dialog_id = ? AND msg_id = ? ORDER BY id ASC",
                    new String[]{String.valueOf(dialogId), String.valueOf(msgId)}
            );
            while (cursor.moveToNext()) {
                out.add(new SilentMessageHistory.Entry(
                        dialogId,
                        msgId,
                        cursor.getString(0),
                        cursor.getString(1),
                        cursor.getLong(2),
                        cursor.getLong(3),
                        "edited"
                ));
            }
        } catch (Throwable e) {
            FileLog.e(e);
        } finally {
            if (cursor != null) {
                try {
                    cursor.close();
                } catch (Throwable ignored) {
                }
            }
        }
        editCache.put(key, out);
        return out;
    }

    /** Clear all data on account logout. */
    public void cleanup() {
        deletedCache.clear();
        editCache.clear();
        preloaded = false;
        Utilities.globalQueue.postRunnable(() -> {
            try {
                SQLiteDatabase db = dbHelper.getWritableDatabase();
                db.delete("deleted_messages", null, null);
                db.delete("edit_history", null, null);
            } catch (Throwable e) {
                FileLog.e(e);
            }
        });
    }

    private static final class DbHelper extends SQLiteOpenHelper {
        DbHelper(Context context, String name) {
            super(context, name, null, DB_VERSION);
        }

        @Override
        public void onConfigure(SQLiteDatabase db) {
            super.onConfigure(db);
            try {
                db.enableWriteAheadLogging();
            } catch (Throwable ignored) {
            }
        }

        @Override
        public void onCreate(SQLiteDatabase db) {
            db.execSQL("CREATE TABLE IF NOT EXISTS deleted_messages (" +
                    "dialog_id INTEGER NOT NULL," +
                    "msg_id INTEGER NOT NULL," +
                    "deleted_at INTEGER NOT NULL," +
                    "PRIMARY KEY (dialog_id, msg_id))");
            db.execSQL("CREATE TABLE IF NOT EXISTS edit_history (" +
                    "id INTEGER PRIMARY KEY AUTOINCREMENT," +
                    "dialog_id INTEGER NOT NULL," +
                    "msg_id INTEGER NOT NULL," +
                    "old_text TEXT NOT NULL," +
                    "sender TEXT," +
                    "sender_id INTEGER," +
                    "msg_time INTEGER," +
                    "edited_at INTEGER)");
            db.execSQL("CREATE INDEX IF NOT EXISTS idx_edit_dialog_msg ON edit_history (dialog_id, msg_id)");
        }

        @Override
        public void onUpgrade(SQLiteDatabase db, int oldVersion, int newVersion) {
        }
    }
}
