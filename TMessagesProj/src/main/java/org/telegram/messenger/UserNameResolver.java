package org.telegram.messenger;

import android.text.TextUtils;
import android.util.LruCache;

import org.telegram.tgnet.ConnectionsManager;
import org.telegram.tgnet.TLObject;
import org.telegram.tgnet.TLRPC;
import org.telegram.ui.ActionBar.BaseFragment;
import org.telegram.ui.Components.BulletinFactory;
import org.telegram.ui.LaunchActivity;

import java.util.ArrayList;
import java.util.HashMap;

public class UserNameResolver {

    private final int currentAccount;
    private final static long CACHE_TIME = 1000 * 60 * 60; //1 hour

    // SilentGram: retry every resolve forever on a 10s timeout without server ack,
    // cancelling and re-sending on a fresh request until the user cancels (back/dismiss)
    // or the server responds/errors.
    private final static long RESOLVE_TIMEOUT_MS = 10000;

    UserNameResolver(int currentAccount) {
        this.currentAccount = currentAccount;
    }

    LruCache<String, CachedPeer> resolvedCache = new LruCache<>(100);
    HashMap<String, ArrayList<Utilities.Callback<Long>>> resolvingConsumers = new HashMap<>();
    HashMap<String, ResolveState> resolvingStates = new HashMap<>();

    private static class ResolveState {
        String referrer;
        int reqId;
        int attempts;
        int attemptId;
        Runnable timeoutRunnable;
    }

    public Runnable resolve(String username, Utilities.Callback<Long> resolveConsumer) {
        return resolve(username, null, resolveConsumer);
    }

    public Runnable resolve(String username, String referrer, Utilities.Callback<Long> resolveConsumer) {
        return resolve(username, referrer, false, resolveConsumer);
    }

    public Runnable resolve(String username, String referrer, boolean force, Utilities.Callback<Long> resolveConsumer) {
        if (TextUtils.isEmpty(referrer) && !force) {
            CachedPeer cachedPeer = resolvedCache.get(username);
            if (cachedPeer != null) {
                if (System.currentTimeMillis() - cachedPeer.time < CACHE_TIME) {
                    resolveConsumer.run(cachedPeer.peerId);
                    FileLog.d("resolve username from cache " + username + " " + cachedPeer.peerId);
                    return null;
                } else {
                    resolvedCache.remove(username);
                }
            }
        }

        ArrayList<Utilities.Callback<Long>> consumers = resolvingConsumers.get(username);
        if (consumers != null) {
            consumers.add(resolveConsumer);
            return cancelRunnable(username, resolveConsumer);
        }
        consumers = new ArrayList<>();
        consumers.add(resolveConsumer);
        resolvingConsumers.put(username, consumers);

        ResolveState state = new ResolveState();
        state.referrer = referrer;
        resolvingStates.put(username, state);
        sendResolveRequest(username, state);
        return cancelRunnable(username, resolveConsumer);
    }

    private TLObject buildResolveRequest(String username, String referrer) {
        if (AndroidUtilities.isNumeric(username)) {
            TLRPC.TL_contacts_resolvePhone resolvePhone = new TLRPC.TL_contacts_resolvePhone();
            resolvePhone.phone = username;
            return resolvePhone;
        } else {
            TLRPC.TL_contacts_resolveUsername resolveUsername = new TLRPC.TL_contacts_resolveUsername();
            resolveUsername.username = username;
            if (!TextUtils.isEmpty(referrer)) {
                resolveUsername.flags |= 1;
                resolveUsername.referer = referrer;
            }
            return resolveUsername;
        }
    }

    private static final long RESOLVE_PRE_ACK_TIMEOUT_MS = 4500L;
    private static final long RESOLVE_POST_ACK_TIMEOUT_MS = 7000L;
    private static final int RESOLVE_MAX_ATTEMPTS = 4;

    private void sendResolveRequest(final String username, final ResolveState state) {
        state.attempts++;
        state.attemptId++;
        final int attemptId = state.attemptId;
        final boolean[] acked = new boolean[]{false};
        TLObject req = buildResolveRequest(username, state.referrer);
        state.reqId = ConnectionsManager.getInstance(currentAccount).sendRequest(req, (response, error) -> AndroidUtilities.runOnUIThread(() -> {
            ResolveState current = resolvingStates.get(username);
            if (current != state || state.attemptId != attemptId) {
                return;
            }
            cancelResolveTimeout(state);
            ArrayList<Utilities.Callback<Long>> finalConsumers = resolvingConsumers.remove(username);
            resolvingStates.remove(username);
            if (finalConsumers == null) {
                return;
            }
            if (error != null) {
                if (error.text != null && "STARREF_EXPIRED".equals(error.text)) {
                    for (int i = 0; i < finalConsumers.size(); i++) {
                        finalConsumers.get(i).run(Long.MAX_VALUE);
                    }
                    return;
                }
                for (int i = 0; i < finalConsumers.size(); i++) {
                    finalConsumers.get(i).run(null);
                }

                if (error.text != null && error.text.contains("FLOOD_WAIT")) {
                    BaseFragment fragment = LaunchActivity.getLastFragment();
                    if (fragment != null) {
                        BulletinFactory.of(fragment).createErrorBulletin(LocaleController.getString(R.string.FloodWait)).show();
                    }
                }
                return;
            }
            TLRPC.TL_contacts_resolvedPeer res = (TLRPC.TL_contacts_resolvedPeer) response;

            MessagesController.getInstance(currentAccount).putUsers(res.users, false);
            MessagesController.getInstance(currentAccount).putChats(res.chats, false);
            MessagesStorage.getInstance(currentAccount).putUsersAndChats(res.users, res.chats, false, true);

            long peerId = MessageObject.getPeerId(res.peer);
            resolvedCache.put(username, new CachedPeer(peerId));
            for (int i = 0; i < finalConsumers.size(); i++) {
                finalConsumers.get(i).run(peerId);
            }
        }), () -> AndroidUtilities.runOnUIThread(() -> {
            ResolveState current = resolvingStates.get(username);
            if (current == state && state.attemptId == attemptId) {
                acked[0] = true;
                // Keep a 7s post-ack response deadline so a dropped response never spins forever.
                scheduleResolveTimeout(username, state, RESOLVE_POST_ACK_TIMEOUT_MS, true);
            }
        }), ConnectionsManager.RequestFlagFailOnServerErrors | ConnectionsManager.RequestFlagNeedQuickAck);
        scheduleResolveTimeout(username, state, RESOLVE_PRE_ACK_TIMEOUT_MS, false);
    }

    private void scheduleResolveTimeout(final String username, final ResolveState state, long delayMs, boolean afterAck) {
        cancelResolveTimeout(state);
        state.timeoutRunnable = () -> onResolveTimeout(username, state, afterAck);
        AndroidUtilities.runOnUIThread(state.timeoutRunnable, delayMs);
    }

    private void cancelResolveTimeout(ResolveState state) {
        if (state.timeoutRunnable != null) {
            AndroidUtilities.cancelRunOnUIThread(state.timeoutRunnable);
            state.timeoutRunnable = null;
        }
    }

    private void onResolveTimeout(final String username, final ResolveState state, boolean afterAck) {
        if (resolvingStates.get(username) != state) {
            return;
        }
        ArrayList<Utilities.Callback<Long>> consumers = resolvingConsumers.get(username);
        if (consumers == null) {
            resolvingStates.remove(username);
            return;
        }
        ConnectionsManager.getInstance(currentAccount).cancelRequest(state.reqId, true);
        if (state.attempts >= RESOLVE_MAX_ATTEMPTS) {
            FileLog.d("SilentGram: resolve username timed out after " + state.attempts + " attempts: " + username);
            cancelResolveTimeout(state);
            resolvingStates.remove(username);
            resolvingConsumers.remove(username);
            for (int i = 0; i < consumers.size(); i++) {
                consumers.get(i).run(null);
            }
            return;
        }
        if (!afterAck) {
            SilentProxyManager.notifyInteractiveRpcStall("resolve_username");
        }
        FileLog.d("SilentGram: resolve username timeout (afterAck=" + afterAck + "), retrying " + username + " attempt " + (state.attempts + 1));
        sendResolveRequest(username, state);
    }

    private Runnable cancelRunnable(final String username, final Utilities.Callback<Long> resolveConsumer) {
        return () -> {
            ArrayList<Utilities.Callback<Long>> consumers = resolvingConsumers.get(username);
            if (consumers == null) {
                return;
            }
            consumers.remove(resolveConsumer);
            if (!consumers.isEmpty()) {
                return;
            }
            ResolveState state = resolvingStates.remove(username);
            resolvingConsumers.remove(username);
            if (state != null) {
                cancelResolveTimeout(state);
                ConnectionsManager.getInstance(currentAccount).cancelRequest(state.reqId, true);
            }
        };
    }

    public void update(TLRPC.User oldUser, TLRPC.User user) {
        if (oldUser == null || user == null || oldUser.username == null || TextUtils.equals(oldUser.username, user.username)) {
            return;
        }
        resolvedCache.remove(oldUser.username);
        if (user.username != null) {
            resolvedCache.put(user.username, new CachedPeer(user.id));
        }
    }

    public void update(TLRPC.Chat oldChat, TLRPC.Chat chat) {
        if (oldChat == null || chat == null || oldChat.username == null || TextUtils.equals(oldChat.username, chat.username)) {
            return;
        }
        resolvedCache.remove(oldChat.username);
        if (chat.username != null) {
            resolvedCache.put(chat.username, new CachedPeer(-chat.id));
        }
    }

    private class CachedPeer {
        final long peerId;
        final long time;

        public CachedPeer(long peerId) {
            this.peerId = peerId;
            time = System.currentTimeMillis();
        }
    }
}
