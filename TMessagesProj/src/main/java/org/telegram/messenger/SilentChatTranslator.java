package org.telegram.messenger;

import android.content.Context;
import android.text.TextUtils;

import org.json.JSONObject;
import org.telegram.ui.ActionBar.AlertDialog;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;

/**
 * SilentGram G24: whole-chat translation, in place, Telegram-native look.
 *
 * Telegram's own TranslateController is Premium-gated
 * (isFeatureAvailable() requires Premium), so the engine here is
 * SilentTranslate (free Google endpoint, same as the per-message translate).
 * The presentation, however, is Telegram's own: the translated text is
 * swapped into the message with MessageObject.applyNewText — the exact call
 * Telegram's MessageObject.updateTranslation() uses — so the translation
 * renders in the SAME bubble, with the SAME text layout, as if the message
 * had been sent in that language. Turning it off restores the originals
 * with applyNewText() (no-arg), again the same call Telegram uses.
 *
 * Translations are stored per chat in the "silentgram" prefs
 * (key chat_translate_<dialogId>): target language + msgId -> text.
 * Only plain text messages are translated in this first pass; media
 * captions are left in the original language.
 */
public class SilentChatTranslator {

    private static final String KEY_PREFIX = "chat_translate_";
    private static final int MAX_STORED_PER_CHAT = 200;

    private static class TextUrlSpan {
        final int offset;
        final int length;
        final String url;

        TextUrlSpan(int offset, int length, String url) {
            this.offset = offset;
            this.length = length;
            this.url = url;
        }
    }

    private static class ChatState {
        String lang;
        // Insertion-ordered so the oldest translation can be dropped first.
        LinkedHashMap<Integer, String> msgs = new LinkedHashMap<>();
        // Optional preserved TL_messageEntityTextUrl spans per translated message.
        HashMap<Integer, ArrayList<TextUrlSpan>> textUrls = new HashMap<>();
    }

    private static final java.util.regex.Pattern LINK_START_PATTERN = java.util.regex.Pattern.compile("(?i)SGLKS\\s*(\\d+)\\s*X");
    private static final java.util.regex.Pattern LINK_END_PATTERN = java.util.regex.Pattern.compile("(?i)SGLKE\\s*(\\d+)\\s*X");

    private static final ChatState NOT_TRANSLATING = new ChatState();
    private static final java.util.concurrent.ConcurrentHashMap<Long, ChatState> cache = new java.util.concurrent.ConcurrentHashMap<>();
    // "dialogId:msgId" of translations currently in flight (dedupe).
    private static final Set<String> pending = new HashSet<>();

    private static android.content.SharedPreferences prefs() {
        return ApplicationLoader.applicationContext.getSharedPreferences("silentgram", android.content.Context.MODE_PRIVATE);
    }

    private static ChatState state(long dialogId) {
        ChatState s = cache.get(dialogId);
        if (s != null) {
            return s;
        }
        synchronized (SilentChatTranslator.class) {
            s = cache.get(dialogId);
            if (s != null) {
                return s;
            }
            String raw = prefs().getString(KEY_PREFIX + dialogId, null);
            if (raw == null || raw.length() <= 2) {
                cache.put(dialogId, NOT_TRANSLATING);
                return NOT_TRANSLATING;
            }
            s = new ChatState();
            try {
                JSONObject obj = new JSONObject(raw);
                s.lang = obj.optString("lang", null);
                if (s.lang != null && s.lang.isEmpty()) {
                    s.lang = null;
                }
                JSONObject msgs = obj.optJSONObject("msgs");
                if (msgs != null) {
                    Iterator<String> keys = msgs.keys();
                    while (keys.hasNext()) {
                        String k = keys.next();
                        try {
                            s.msgs.put(Integer.parseInt(k), msgs.optString(k));
                        } catch (Exception e) {
                            // Skip malformed entries.
                        }
                    }
                }
                JSONObject urlsObj = obj.optJSONObject("urls");
                if (urlsObj != null) {
                    Iterator<String> keys = urlsObj.keys();
                    while (keys.hasNext()) {
                        String k = keys.next();
                        try {
                            int mid = Integer.parseInt(k);
                            org.json.JSONArray arr = urlsObj.optJSONArray(k);
                            if (arr != null && arr.length() > 0) {
                                ArrayList<TextUrlSpan> list = new ArrayList<>(arr.length());
                                for (int i = 0; i < arr.length(); i++) {
                                    JSONObject item = arr.optJSONObject(i);
                                    if (item != null) {
                                        String u = item.optString("u", null);
                                        int o = item.optInt("o", -1);
                                        int l = item.optInt("l", 0);
                                        if (!TextUtils.isEmpty(u) && o >= 0 && l > 0) {
                                            list.add(new TextUrlSpan(o, l, u));
                                        }
                                    }
                                }
                                if (!list.isEmpty()) {
                                    s.textUrls.put(mid, list);
                                }
                            }
                        } catch (Exception ignored) {
                        }
                    }
                }
            } catch (Exception e) {
                // Start fresh on corrupt data.
            }
            ChatState toStore = (s.lang == null && s.msgs.isEmpty()) ? NOT_TRANSLATING : s;
            cache.put(dialogId, toStore);
            return toStore;
        }
    }

    private static synchronized void save(long dialogId) {
        try {
            ChatState s = cache.get(dialogId);
            if (s == null || s == NOT_TRANSLATING) {
                return;
            }
            final String langCopy = s.lang;
            final ArrayList<Map.Entry<Integer, String>> entriesCopy = new ArrayList<>(s.msgs.entrySet());
            final HashMap<Integer, ArrayList<TextUrlSpan>> urlsCopy = new HashMap<>();
            for (Map.Entry<Integer, ArrayList<TextUrlSpan>> e : s.textUrls.entrySet()) {
                if (e.getValue() != null && !e.getValue().isEmpty()) {
                    urlsCopy.put(e.getKey(), new ArrayList<>(e.getValue()));
                }
            }
            Utilities.globalQueue.postRunnable(() -> {
                try {
                    JSONObject obj = new JSONObject();
                    if (langCopy != null) {
                        obj.put("lang", langCopy);
                    }
                    JSONObject msgs = new JSONObject();
                    for (int i = 0; i < entriesCopy.size(); i++) {
                        Map.Entry<Integer, String> e = entriesCopy.get(i);
                        msgs.put(String.valueOf(e.getKey()), e.getValue());
                    }
                    obj.put("msgs", msgs);
                    if (!urlsCopy.isEmpty()) {
                        JSONObject urlsObj = new JSONObject();
                        for (Map.Entry<Integer, ArrayList<TextUrlSpan>> e : urlsCopy.entrySet()) {
                            org.json.JSONArray arr = new org.json.JSONArray();
                            for (TextUrlSpan sp : e.getValue()) {
                                JSONObject item = new JSONObject();
                                item.put("o", sp.offset);
                                item.put("l", sp.length);
                                item.put("u", sp.url);
                                arr.put(item);
                            }
                            urlsObj.put(String.valueOf(e.getKey()), arr);
                        }
                        obj.put("urls", urlsObj);
                    }
                    prefs().edit().putString(KEY_PREFIX + dialogId, obj.toString()).apply();
                } catch (Exception ignored) {
                }
            });
        } catch (Exception e) {
            // Never crash on a save failure.
        }
    }

    /** True when this chat is currently translated in place. */
    public static boolean isTranslating(long dialogId) {
        return state(dialogId).lang != null;
    }

    public static String getTargetLang(long dialogId) {
        return state(dialogId).lang;
    }

    /** Enable in-place translation for this chat (target language code). */
    public static synchronized void setTargetLang(long dialogId, String lang) {
        if (lang == null || lang.isEmpty() || "auto".equals(lang)) {
            return;
        }
        ChatState s = state(dialogId);
        if (s == NOT_TRANSLATING) {
            s = new ChatState();
            cache.put(dialogId, s);
        }
        // A new language invalidates translations stored for the old one.
        if (s.lang != null && !s.lang.equals(lang)) {
            s.msgs.clear();
            s.textUrls.clear();
        }
        s.lang = lang;
        save(dialogId);
    }

    /** Turn translation off and forget this chat's stored translations. */
    public static synchronized void disable(long dialogId) {
        cache.put(dialogId, NOT_TRANSLATING);
        prefs().edit().remove(KEY_PREFIX + dialogId).apply();
    }

    public static String getTranslation(long dialogId, int msgId) {
        return state(dialogId).msgs.get(msgId);
    }

    /** Ids of messages that have a stored translation for this chat. */
    public static Set<Integer> getStoredIds(long dialogId) {
        return new HashSet<>(state(dialogId).msgs.keySet());
    }

    public static synchronized void putTranslation(long dialogId, int msgId, String text) {
        putTranslation(dialogId, msgId, text, null);
    }

    private static synchronized void putTranslation(long dialogId, int msgId, String text, ArrayList<TextUrlSpan> textUrls) {
        if (text == null || text.isEmpty()) {
            return;
        }
        ChatState s = state(dialogId);
        if (s == NOT_TRANSLATING) {
            s = new ChatState();
            cache.put(dialogId, s);
        }
        s.msgs.put(msgId, text);
        if (textUrls != null && !textUrls.isEmpty()) {
            s.textUrls.put(msgId, textUrls);
        } else {
            s.textUrls.remove(msgId);
        }
        while (s.msgs.size() > MAX_STORED_PER_CHAT) {
            Integer first = s.msgs.keySet().iterator().next();
            s.msgs.remove(first);
            s.textUrls.remove(first);
        }
        save(dialogId);
    }

    /** Only plain text messages are translated in this first pass. */
    public static boolean shouldTranslate(MessageObject msg) {
        return msg != null
                && msg.type == MessageObject.TYPE_TEXT
                && msg.messageText != null
                && msg.messageText.length() > 0;
    }

    private static ArrayList<org.telegram.tgnet.TLRPC.MessageEntity> buildEntitiesForTranslation(String translated, ArrayList<TextUrlSpan> preservedTextUrls) {
        ArrayList<org.telegram.tgnet.TLRPC.MessageEntity> out = new ArrayList<>();
        if (TextUtils.isEmpty(translated)) {
            return out;
        }
        int textLen = translated.length();
        if (preservedTextUrls != null) {
            for (int i = 0; i < preservedTextUrls.size(); i++) {
                TextUrlSpan sp = preservedTextUrls.get(i);
                if (sp != null && !TextUtils.isEmpty(sp.url) && sp.offset >= 0 && sp.length > 0 && sp.offset + sp.length <= textLen) {
                    org.telegram.tgnet.TLRPC.TL_messageEntityTextUrl e = new org.telegram.tgnet.TLRPC.TL_messageEntityTextUrl();
                    e.offset = sp.offset;
                    e.length = sp.length;
                    e.url = sp.url;
                    out.add(e);
                }
            }
        }
        ArrayList<org.telegram.tgnet.TLRPC.MessageEntity> detected = SilentTranslate.extractLinkEntities(translated);
        for (int i = 0; i < detected.size(); i++) {
            org.telegram.tgnet.TLRPC.MessageEntity cand = detected.get(i);
            boolean overlaps = false;
            for (int j = 0; j < out.size(); j++) {
                org.telegram.tgnet.TLRPC.MessageEntity existing = out.get(j);
                if (cand.offset < existing.offset + existing.length && existing.offset < cand.offset + cand.length) {
                    overlaps = true;
                    break;
                }
            }
            if (!overlaps) {
                out.add(cand);
            }
        }
        return out;
    }

    /**
     * Apply the stored translation to a message, if this chat is translating
     * and one is stored. If none is stored yet, start translating it in the
     * background; onTranslated runs on the UI thread when it lands.
     * Called from ChatMessageCell before the text layout is built.
     */
    public static void applyToMessage(MessageObject msg, Runnable onTranslated) {
        if (msg == null || !shouldTranslate(msg)) {
            return;
        }
        long dialogId = msg.getDialogId();
        if (!isTranslating(dialogId)) {
            return;
        }
        int msgId = msg.getId();
        ChatState st = state(dialogId);
        String tr = st.msgs.get(msgId);
        if (tr != null) {
            if (!msg.translated || msg.messageOwner.translatedText == null || !TextUtils.equals(msg.messageOwner.translatedText.text, tr) || !TextUtils.equals(msg.messageText, tr)) {
                org.telegram.tgnet.TLRPC.TL_textWithEntities twe = new org.telegram.tgnet.TLRPC.TL_textWithEntities();
                twe.text = tr;
                twe.entities = buildEntitiesForTranslation(tr, st.textUrls.get(msgId));
                msg.messageOwner.translatedText = twe;
                msg.translated = true;
                msg.applyNewText(tr);
            }
            return;
        }
        ensureTranslatedMessage(msg, onTranslated);
    }

    private static void ensureTranslatedMessage(MessageObject msg, Runnable onReady) {
        if (msg == null || msg.messageOwner == null) {
            return;
        }
        String original = !TextUtils.isEmpty(msg.messageOwner.message)
                ? msg.messageOwner.message
                : (msg.messageText != null ? msg.messageText.toString() : null);
        if (TextUtils.isEmpty(original)) {
            return;
        }
        long dialogId = msg.getDialogId();
        int msgId = msg.getId();
        ArrayList<org.telegram.tgnet.TLRPC.MessageEntity> origEntities = msg.messageOwner.entities;
        ensureTranslated(dialogId, msgId, original, origEntities, onReady);
    }

    /** Start translating one message (deduped); onReady runs on the UI thread. */
    public static void ensureTranslated(long dialogId, int msgId, String original, Runnable onReady) {
        ensureTranslated(dialogId, msgId, original, null, onReady);
    }

    private static void ensureTranslated(long dialogId, int msgId, String original, ArrayList<org.telegram.tgnet.TLRPC.MessageEntity> origEntities, Runnable onReady) {
        if (original == null || original.isEmpty()) {
            return;
        }
        String key = dialogId + ":" + msgId;
        synchronized (SilentChatTranslator.class) {
            if (pending.contains(key) || getTranslation(dialogId, msgId) != null) {
                return;
            }
            pending.add(key);
        }
        String lang = getTargetLang(dialogId);
        if (lang == null) {
            synchronized (SilentChatTranslator.class) {
                pending.remove(key);
            }
            return;
        }

        // Wrap any TL_messageEntityTextUrl (hidden hyperlinks) with untranslatable start/end markers
        // so the visible anchor text translates naturally while the exact URL stays attached to it.
        final ArrayList<String> hiddenUrls = new ArrayList<>();
        String prepared = original;
        if (origEntities != null && !origEntities.isEmpty()) {
            ArrayList<org.telegram.tgnet.TLRPC.TL_messageEntityTextUrl> textUrlEntities = new ArrayList<>();
            for (int i = 0; i < origEntities.size(); i++) {
                org.telegram.tgnet.TLRPC.MessageEntity e = origEntities.get(i);
                if (e instanceof org.telegram.tgnet.TLRPC.TL_messageEntityTextUrl) {
                    org.telegram.tgnet.TLRPC.TL_messageEntityTextUrl tu = (org.telegram.tgnet.TLRPC.TL_messageEntityTextUrl) e;
                    if (!TextUtils.isEmpty(tu.url) && tu.offset >= 0 && tu.length > 0 && tu.offset + tu.length <= original.length()) {
                        textUrlEntities.add(tu);
                    }
                }
            }
            if (!textUrlEntities.isEmpty()) {
                java.util.Collections.sort(textUrlEntities, (a, b) -> Integer.compare(a.offset, b.offset));
                StringBuilder sb = new StringBuilder(original.length() + textUrlEntities.size() * 20);
                int cursor = 0;
                for (int i = 0; i < textUrlEntities.size(); i++) {
                    org.telegram.tgnet.TLRPC.TL_messageEntityTextUrl tu = textUrlEntities.get(i);
                    if (tu.offset < cursor) {
                        continue; // skip overlapping entity
                    }
                    sb.append(original, cursor, tu.offset);
                    int idx = hiddenUrls.size();
                    hiddenUrls.add(tu.url);
                    sb.append(" SGLKS").append(idx).append("X ");
                    sb.append(original, tu.offset, tu.offset + tu.length);
                    sb.append(" SGLKE").append(idx).append("X ");
                    cursor = tu.offset + tu.length;
                }
                sb.append(original, cursor, original.length());
                prepared = sb.toString();
            }
        }

        SilentTranslate.translateText(prepared, "auto", lang, translated -> {
            synchronized (SilentChatTranslator.class) {
                pending.remove(key);
            }
            if (translated != null) {
                if (hiddenUrls.isEmpty()) {
                    putTranslation(dialogId, msgId, translated, null);
                } else {
                    ArrayList<TextUrlSpan> extractedSpans = new ArrayList<>();
                    String cleaned = unpackHiddenTextUrls(translated, hiddenUrls, extractedSpans);
                    putTranslation(dialogId, msgId, cleaned, extractedSpans);
                }
            }
            if (onReady != null) {
                AndroidUtilities.runOnUIThread(onReady);
            }
        });
    }

    /** Strip SGLKS/SGLKE markers and record exact TL_messageEntityTextUrl spans on the translated text. */
    private static String unpackHiddenTextUrls(String translated, ArrayList<String> hiddenUrls, ArrayList<TextUrlSpan> outSpans) {
        String current = translated;
        boolean[] matched = new boolean[hiddenUrls.size()];
        for (int idx = 0; idx < hiddenUrls.size(); idx++) {
            java.util.regex.Pattern startP = java.util.regex.Pattern.compile("(?i)\\s*SGLKS\\s*" + idx + "\\s*X\\s*");
            java.util.regex.Pattern endP = java.util.regex.Pattern.compile("(?i)\\s*SGLKE\\s*" + idx + "\\s*X\\s*");
            java.util.regex.Matcher sm = startP.matcher(current);
            java.util.regex.Matcher em = endP.matcher(current);
            if (sm.find() && em.find(sm.end())) {
                String before = current.substring(0, sm.start());
                String anchor = current.substring(sm.end(), em.start()).trim();
                String after = current.substring(em.end());
                boolean needSpaceBefore = !before.isEmpty() && !Character.isWhitespace(before.charAt(before.length() - 1));
                boolean needSpaceAfter = !after.isEmpty() && !Character.isWhitespace(after.charAt(0));
                int spanStart = before.length() + (needSpaceBefore ? 1 : 0);
                StringBuilder rebuilt = new StringBuilder(current.length());
                rebuilt.append(before);
                if (needSpaceBefore) rebuilt.append(' ');
                rebuilt.append(anchor);
                if (needSpaceAfter) rebuilt.append(' ');
                rebuilt.append(after);
                int oldLen = em.end() - sm.start();
                int newLen = (needSpaceBefore ? 1 : 0) + anchor.length() + (needSpaceAfter ? 1 : 0);
                int delta = newLen - oldLen;
                for (int j = 0; j < outSpans.size(); j++) {
                    TextUrlSpan prev = outSpans.get(j);
                    if (prev.offset >= em.end()) {
                        outSpans.set(j, new TextUrlSpan(prev.offset + delta, prev.length, prev.url));
                    }
                }
                current = rebuilt.toString();
                if (!anchor.isEmpty()) {
                    outSpans.add(new TextUrlSpan(spanStart, anchor.length(), hiddenUrls.get(idx)));
                    matched[idx] = true;
                }
            }
        }
        // Strip any stray markers that didn't pair cleanly and recompute offsets safely if needed.
        String stripped = LINK_START_PATTERN.matcher(current).replaceAll("");
        stripped = LINK_END_PATTERN.matcher(stripped).replaceAll("");
        if (!stripped.equals(current)) {
            outSpans.clear();
            java.util.Arrays.fill(matched, false);
            current = stripped;
        }
        // Adjust offsets for any trimmed leading whitespace.
        int leadingSpaces = 0;
        while (leadingSpaces < current.length() && Character.isWhitespace(current.charAt(leadingSpaces))) {
            leadingSpaces++;
        }
        if (leadingSpaces > 0) {
            current = current.substring(leadingSpaces);
            for (int j = 0; j < outSpans.size(); j++) {
                TextUrlSpan prev = outSpans.get(j);
                outSpans.set(j, new TextUrlSpan(Math.max(0, prev.offset - leadingSpaces), prev.length, prev.url));
            }
        }
        int trailingEnd = current.length();
        while (trailingEnd > 0 && Character.isWhitespace(current.charAt(trailingEnd - 1))) {
            trailingEnd--;
        }
        current = current.substring(0, trailingEnd);
        // Fallback: if any hidden URL marker was mangled by the translator, append the URL cleanly so it stays clickable.
        StringBuilder finalSb = new StringBuilder(current);
        for (int idx = 0; idx < hiddenUrls.size(); idx++) {
            if (!matched[idx]) {
                String u = hiddenUrls.get(idx);
                if (!finalSb.toString().contains(u)) {
                    if (finalSb.length() > 0) {
                        finalSb.append('\n');
                    }
                    finalSb.append(u);
                }
            }
        }
        return finalSb.toString();
    }

    /**
     * Translate every given message that has no stored translation yet.
     * onEachDone runs on the UI thread after EACH message lands, so the
     * caller can rebind the visible cells as translations arrive.
     */
    public static void translateMessages(long dialogId, List<MessageObject> messages, Runnable onEachDone) {
        if (messages == null || !isTranslating(dialogId)) {
            return;
        }
        for (MessageObject msg : messages) {
            if (!shouldTranslate(msg)) {
                continue;
            }
            if (getTranslation(dialogId, msg.getId()) == null) {
                ensureTranslatedMessage(msg, onEachDone);
            }
        }
    }

    /**
     * Target-language picker — the same language list as SilentTranslate
     * (getLanguages()), shown as Telegram's own AlertDialog list.
     * "Auto-detect" is not offered: a target language must be concrete.
     */
    public static void pickTargetLanguage(Context context, Consumer<String> onPick) {
        if (context == null || onPick == null) {
            return;
        }
        String[][] langs = SilentTranslate.getLanguages();
        ArrayList<String> names = new ArrayList<>();
        ArrayList<String> codes = new ArrayList<>();
        for (int i = 0; i < langs.length; i++) {
            if ("auto".equals(langs[i][0])) {
                continue;
            }
            names.add(langs[i][1]);
            codes.add(langs[i][0]);
        }
        AlertDialog.Builder builder = new AlertDialog.Builder(context);
        builder.setTitle(LocaleController.getString(R.string.SilentChooseLanguage));
        builder.setItems(names.toArray(new CharSequence[0]), (d, which) -> onPick.accept(codes.get(which)));
        builder.show();
    }
}
