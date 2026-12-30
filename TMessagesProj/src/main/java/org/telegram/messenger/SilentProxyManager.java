package org.telegram.messenger;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkRequest;
import android.os.Build;
import android.os.SystemClock;

import org.json.JSONArray;
import org.json.JSONObject;
import org.telegram.tgnet.ConnectionsManager;
import org.telegram.tgnet.TLRPC;
import org.telegram.ui.Components.ForegroundDetector;
import org.telegram.utils.proxy.ProxySettings;

import java.io.BufferedReader;
import java.io.File;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URL;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.TimeZone;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

/**
 * SilentGram auto-proxy.
 *
 * Telegram is blocked in Pakistan / India, so the app must connect through an
 * MTProto proxy — but the user should never have to find one. This manager
 * fetches the FULL daily proxy list from our own API (however many — no
 * limit), checks every proxy IN PARALLEL in the background, and connects
 * to the FIRST one that verifies live — in milliseconds, even if its ms
 * is high. The rest keep being checked in the background, and if a
 * faster one shows up the app switches to it. The API's latency_ms only
 * orders the probes to start; the APP decides which proxy is live and
 * which is fastest, by a real MTProto handshake on this phone — a proxy
 * can work fine from the API server yet never connect inside Telegram.
 * Telegram's built-in proxy rotation is OFF (it fought this manager);
 * the watcher below owns switching.
 *
 * SilentGram K6: the switch decision uses latencies measured ON THIS
 * PHONE (TCP connect + MTProto handshake time in each probe round), not
 * the API's latency_ms — that number is measured from the API server and
 * says nothing about how fast a proxy is from here. Once connected, a
 * round only decides after EVERY candidate resolved, and switches to the
 * verified-live proxy with the lowest measured latency when it beats the
 * current one by 50ms. The refresh is re-scheduled even when a fetch
 * fails, so one bad fetch can no longer stop all future re-evaluation.
 * (SilentGram A: the hourly refresh is gone — the list is fetched once a
 * day after 06:00 PKT; while the app is open the 3-minute watcher owns
 * re-evaluation, and a failed fetch is retried on the next open.)
 *
 * SilentGram K7: proxies that fail the TCP probe in a round are removed
 * from the managed list — but only when that same round proves the
 * user's own network is fine (at least 3 proxies live and more live
 * than dead). If most fail at once, nothing is cleared. The active
 * proxy and hand-added proxies are never removed.
 *
 * SilentGram K6b (why batch J's K6 never switched in practice):
 * 1) The startup round connected ASAP to the first verified proxy in
 *    API-latency order and set decisionMade, so the rest of that round
 *    never compared on-device latencies — and the only re-evaluation
 *    was the hourly refresh. A 271ms proxy could sit connected for an
 *    hour with a 4ms proxy available. 2) Telegram's own
 *    ProxyRotationController (enabled by applyProxies) switches away
 *    from the current proxy to the lowest-ping OTHER available proxy
 *    whenever a check completes — with no threshold — and every switch
 *    re-triggers its 10s check timer, so it ping-ponged between
 *    proxies and reconnected again and again, undoing K6's switch.
 *    Rotation is now OFF; the watcher below owns switching.
 * 3) The probe published the raw TCP connect time as info.ping even
 *    when the MTProto handshake failed, so the list showed "Ping 4 ms"
 *    for a proxy the gate (rightly) never picks — display and decision
 *    disagreed. Only handshake-verified latencies are now stored or
 *    shown, and a handshake-failed current proxy counts as dead for
 *    the switch bar. 4) The watcher: while the app is open it
 *    re-probes the fastest candidates every 3 minutes (first round
 *    60s after startup) and switches to the lowest-ms verified proxy
 *    whenever it beats the current one by 50ms; a current proxy that
 *    fails verification in 2 rounds running is marked bad for an hour
 *    and abandoned for the fastest verified one. The K7 guard is
 *    unchanged: dead proxies are only cleared when live >= 3 and
 *    live > dead, so a dead phone network never mass-clears the list.
 *
 * SilentGram v2.0.21: the shed below compared the fastest verified
 * proxy OVERALL, which usually IS ours, so bestVerified == current
 * and no shed ever fired. The gate now judges the fastest verified
 * PUBLIC proxy separately (see tryConnectFastest) and sheds to it
 * when the current proxy is ours and its ms is sane (see
 * OWN_SHED_MAX_MS). Every round also logs a one-line diagnostic
 * (see logRoundDiagnostic) with the candidate and verified counts,
 * the best verified public proxy, the current proxy, and whether
 * the shed fired or why not — so a device test shows whether a
 * fast public proxy never verified, never made the kept 10, or
 * lost the gate.
 *
 * SilentGram S (fast first connect — why v2.0.8 took a minute to connect):
 * 1) The startup round waited for the API-fastest proxy's probe before
 *    connecting to any slower verified one, and the API's latency is
 *    measured from the API server — a 37ms proxy from the server can be
 *    slow or dead from this phone. Now the gate connects to the FIRST
 *    proxy that verifies live, whatever its ms, and the background rounds
 *    switch to the fastest once it is known. 2) The app used to keep the
 *    50 fastest BY THE API's latency. Now it keeps only the fastest 10
 *    BY ON-DEVICE measured latency, chosen across yesterday's kept 10
 *    plus today's fetched list (both probed together), and auto-deletes
 *    the rest. 3) The API list is only candidates — liveness is decided
 *    here, by handshake, never by the API.
 *
 * The app itself never talks to the proxy-list sites: if a source changes,
 * only the API (silentgram-proxy.silenthost.site) needs updating — the app
 * keeps working.
 *
 * The proxy settings UI is hidden (see DataSettingsActivity, and the proxy
 * button is removed from the chat-list menu), so the user just sees
 * SilentGram working, as if no proxy were needed at all.
 */
public class SilentProxyManager {

    // Our own API — the single source of proxies for the app.
    // /api/live returns the FULL daily live list (however many — currently
    // ~565), fastest first by the API's latency. The API's numbers only
    // order the probes to start: the APP decides which proxy is live and
    // which is fastest, by probing each one on this phone (a proxy can
    // work fine from the API server yet never connect inside Telegram).
    // /api/proxies is the full list, used only as a fallback.
    // No limit here — the limit=50 cap is gone: the app fetches every
    // live proxy, probes them, and keeps only the top 10 (see MAX_PROXIES).
    private static final String API_LIVE_URL = "https://silentgram-proxy.silenthost.site/api/live?limit=30";
    private static final String API_URL = "https://silentgram-proxy.silenthost.site/api/proxies";
    private static final int MAX_FETCH_CANDIDATES = 25;
    // SilentGram T: OUR OWN MTProto proxy (VPS, mtg, port 443, Fake-TLS).
    // Always live — verified in milliseconds on Telegram Web, official
    // Telegram mobile and SilentGram — so it is the first-connect on
    // every app open, and the fallback when nothing else works. If even
    // this proxy fails, the user's own internet is the problem, not any
    // proxy. Hardcoded by design (like the api_id in BuildVars): the app
    // ships it, so it is public to anyone with the app.
    private static final String OWN_PROXY_HOST = "161.118.196.94";
    private static final int OWN_PROXY_PORT = 443;
    private static final String OWN_PROXY_SECRET = "ee56b74aeebb050ff4c915539d4cba50d9676f6f676c652e636f6d";
    // SilentGram A (2026-11-20): fetch the API list ONCE A DAY, not hourly.
    // The bot posts a fresh list every morning at 06:00 PKT; the app
    // fetches it on the first open after 06:00 PKT and keeps it all day.
    // v2.0.35 (2026-11-25): THREE fixed slots a day instead — slot 1 =
    // 06:00-10:00, slot 2 = 10:00-14:00, slot 3 = 14:00-18:00 PKT. The
    // persisted "yyyy-MM-dd:1,2" slot cache in the "silentgram" prefs is
    // the guard — a slot that already delivered proxies today is never
    // fetched again automatically, and a slot whose fetch delivered
    // nothing stays due for the next open. Slot 1 keeps the 06:00 gate
    // (the backend refreshes at 06:00); the backend list itself still
    // refreshes only once a day, so slots 2 and 3 re-probe the same
    // list (freshness re-probe + pickup if the bot re-posts). The safety
    // nets still fetch: the open round finding <3 live saved proxies,
    // the all-dead refetch, the manual Refresh button, and an empty
    // candidate set. The hourly REFRESH_INTERVAL_MS schedule is gone.
    private static final String DAILY_FETCH_DAY_KEY = "last_api_fetch_day_pkt";
    private static final String SLOT_FETCH_KEY = "last_api_fetch_slots_pkt";
    private static final int DAILY_FETCH_HOUR_PKT = 6;
    private static final TimeZone PKT = TimeZone.getTimeZone("Asia/Karachi");
    // SilentGram A: when the current proxy is OUR proxy, any verified
    // public proxy this fast (handshake ms) wins immediately — ours is
    // first-connect + fallback only, never the permanent home (VPS
    // bandwidth). Without this the 50ms bar below could never be beaten:
    // ours usually has the lowest ms of all, so the app sat on ours
    // forever and no public proxy ever took over.
    private static final long OWN_SHED_MAX_MS = 1000;
    // A proxy must answer a TCP connect within this time to count as live.
    private static final int PROBE_TIMEOUT_MS = 1500;
    // Only switch to a faster proxy if it beats the current one by this much
    // (measured ON-DEVICE latency, see measuredLatencyMs). 50ms: the live
    // list's API latencies span only ~155-347ms, so the old 100ms bar on
    // API numbers almost never fired — the app kept whatever proxy won the
    // first race, even the slowest one. On-device probe latencies differ
    // far more than that, and a 50ms margin still stops flapping between
    // near-equal proxies.
    private static final long SWITCH_FASTER_BY_MS = 50;
    // At most this many proxies are ever KEPT saved — the fastest 10 by
    // ON-DEVICE measured latency (MTProto handshake time on this phone),
    // chosen across yesterday's kept 10 plus today's fetched list (both
    // probed together in the fetch round). Everything else is
    // auto-deleted (see pruneManagedToTop). The API's latency never
    // decides the keep set.
    private static final int MAX_PROXIES = 10;
    // How many proxies to probe in parallel (10 threads; hundreds of
    // candidates now — the gate connects on the first verified proxy,
    // so the round never blocks connecting).
    private static final int PROBE_THREADS = 4;
    // SilentGram V: native MTProto handshake checks per probe round.
    // Telegram's native layer allows only PROXY_CONNECTIONS_COUNT = 4
    // concurrent proxy checks (FIFO queue, no timeout, no cancel). Our old
    // code issued a native check for EVERY TCP-live candidate (hundreds
    // per fetch round), flooding that queue — ProxyListActivity's own
    // checks sat queued behind ours and their callbacks never arrived,
    // so every row stuck on "Checking..." with no ms and nothing
    // auto-switched. Now only this many candidates per round get a native
    // check (the top ones by effective latency); the rest are TCP-only
    // (state 3, fallback). 10 covers the whole kept set.
    private static final int NATIVE_CHECK_BUDGET_PER_ROUND = 10;
    // SilentGram K6b: the continuous watcher. While the app is open it
    // re-probes the fastest candidates periodically when needed — spaced
    // at 10 minutes (and skipped while already connected on a healthy
    // public proxy) so it never steals CPU or stutters animated UI.
    private static final long WATCHER_FIRST_DELAY_MS = 60 * 1000L;
    private static final long WATCHER_INTERVAL_MS = 10 * 60 * 1000L;
    // Watcher rounds probe only the kept candidates — the fastest 10 by
    // on-device latency (lastCandidates after the fetch round prunes).
    // The cap is only a guard for the first round before any prune ran.
    private static final int WATCHER_MAX_CANDIDATES = 10;
    // Watcher rounds in a row the current proxy must fail verification
    // before it is abandoned as unstable (see noteWatcherRound).
    private static final int WATCHER_UNSTABLE_ROUNDS = 2;
    // SilentGram U: the connecting watchdog. If the app is stuck on
    // "Connecting" (or "Connecting to proxy") for more than this long,
    // the current proxy is not delivering — switch to OUR proxy
    // immediately (see onConnectingStall) and let the background rounds
    // find the fastest verified one. 3s: our proxy connects in
    // milliseconds, so anything still connecting after 3s is a dead or
    // slow proxy, not a slow network — a dead network shows "Waiting
    // for network", not "Connecting", and the watchdog never fires for
    // that. The watchdog only watches while the app is in the
    // foreground (like the K6b watcher — switching in the background
    // suppresses push notifications).
    private static final long CONNECTING_WATCHDOG_TIMEOUT_MS = 3 * 1000L;
    private static final long CONNECTING_WATCHDOG_POLL_MS = 1500L;
    // SilentGram U: flapping. A proxy that connects and then drops, over
    // and over, is not useful — remove it from the managed list (see
    // noteFlapCycle / condemnFlappingProxy). A flap cycle is counted
    // only when the watchdog fires (stuck on Connecting > 3s) on a
    // proxy that connected recently — a brief blip that recovers on its
    // own is never counted, and a connection that lived longer than
    // FLAP_CONNECTED_MIN_MS proves the proxy stable and clears its
    // count. FLAP_MIN_CYCLES such cycles inside FLAP_WINDOW_MS condemn
    // the proxy; it stays blocked for FLAP_BLOCK_MS so the next fetch
    // does not re-add it.
    private static final int FLAP_MIN_CYCLES = 3;
    private static final long FLAP_WINDOW_MS = 10 * 60 * 1000L;
    private static final long FLAP_CONNECTED_MIN_MS = 5 * 60 * 1000L;
    private static final long FLAP_BLOCK_MS = 24 * 60 * 60 * 1000L;
    // How soon after a Refresh tap the fresh API list is fetched (the
    // fast saved-candidate round runs first — probeAndConnect only
    // runs one round at a time, so an immediate fetch round would be
    // skipped and the fresh list dropped).
    private static final long REFRESH_FETCH_DELAY_MS = 30 * 1000L;
    // SilentGram X: all-dead fetch refetch — if a fetched list verifies ZERO
    // live public proxies (only our own proxy works), the list is stale/dead;
    // fetch a fresh list instead of sitting on it. At most 2 refetches per
    // hour (the API list only changes once a day at 06:00 PKT, so a re-hit
    // usually returns the identical list — the delay + cap just avoid
    // hammering while leaving room for a mid-day re-post to be picked
    // up); the budget resets after an hour or as soon as any public
    // proxy verifies.
    private static final int MAX_FETCH_REFETCHES = 2;
    private static final long FETCH_REFETCH_DELAY_MS = 5 * 60 * 1000L;
    private static final long FETCH_REFETCH_WINDOW_MS = 60 * 60 * 1000L;
    private static volatile int fetchRefetchAttempts;
    private static volatile long lastFetchRefetchMs;

    private static volatile boolean connectingWatchdogStarted;
    // When the current "Connecting" stall started (0 = not stalled), and
    // which proxy it is on. Re-armed whenever the proxy or the state
    // changes.
    private static volatile long connectingSinceMs;
    private static volatile String connectingProxyKey;
    // Connection-state machine for flap attribution: the last state the
    // watchdog saw, which proxy was connected, and when it connected.
    private static volatile int watchdogLastState = -1;
    private static volatile String watchdogLastConnectedKey;
    private static volatile long watchdogLastConnectedAtMs;
    // Flap cycles per proxy key: [cycles in the current window, window
    // start ms]. In-memory only — a condemned proxy's block is persisted
    // in prefs (see condemnFlappingProxy).
    private static final ConcurrentHashMap<String, long[]> flapByKey = new ConcurrentHashMap<>();

    private static volatile boolean started;
    private static volatile boolean fetching;
    private static volatile boolean watcherStarted;
    // One probe round at a time (fetch round vs watcher round).
    private static final AtomicBoolean roundRunning = new AtomicBoolean(false);
    // Consecutive watcher rounds the current proxy failed verification.
    private static volatile int watcherUnstableRounds;
    // SilentGram v2.0.21: outcome of the shed decision in the current
    // round (written by tryConnectFastest, read by logRoundDiagnostic),
    // and the last round diagnostic line (written by
    // logRoundDiagnostic, readable via getLastRoundDiagnostic for a
    // future proxy-page row). Only address:port keys are ever stored
    // here, never proxy secrets.
    private static volatile String lastShedOutcome = "not evaluated yet";
    private static volatile String lastRoundDiagnostic = "";
    // SilentGram v2.0.21 debug report: the last proxy switch, recorded in
    // enableProxy (the single place the current proxy changes). Keys are
    // address:port only, never proxy secrets.
    private static volatile String lastSwitchFromKey;
    private static volatile String lastSwitchToKey;
    private static volatile long lastSwitchMs;

    // Latency (ms) of the currently active proxy, -1 if unknown.
    private static final AtomicLong currentLatencyMs = new AtomicLong(-1);
    // The fastest proxy found in the current round (for background switching).
    private static final AtomicReference<SharedConfig.ProxyInfo> bestInfo = new AtomicReference<>();
    private static final AtomicLong bestLatencyMs = new AtomicLong(Long.MAX_VALUE);
    // Per-proxy latency, keyed by "address:port" — the API's latency_ms
    // (measured by the API) and the app's own probe round-trip time.
    // Ranking prefers the API latency when present, else the probe time.
    private static final ConcurrentHashMap<String, Long> apiLatencyByKey = new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<String, Long> probeLatencyByKey = new ConcurrentHashMap<>();

    private static String proxyKey(SharedConfig.ProxyInfo info) {
        return info.settings.getAddress() + ":" + info.settings.getPort();
    }

    private static String proxyKey(ProxySettings settings) {
        return settings.getAddress() + ":" + settings.getPort();
    }

    /** "address:port" of OUR OWN proxy (see OWN_PROXY_* above). */
    private static String ownProxyKey() {
        return OWN_PROXY_HOST + ":" + OWN_PROXY_PORT;
    }

    private static boolean isOwnProxyKey(String key) {
        return ownProxyKey().equals(key);
    }

    private static boolean isOwnProxy(SharedConfig.ProxyInfo info) {
        return info != null && isOwnProxyKey(proxyKey(info));
    }

    /**
     * Our proxy as a ProxyInfo — the saved one if it is already in the
     * list (keeps its ping/available state), else a new in-memory one
     * (saved later only if it makes the keep set — see
     * pruneManagedToTop). Built exactly like the fetched ones.
     */
    private static SharedConfig.ProxyInfo ownProxyInfo() {
        for (SharedConfig.ProxyInfo info : SharedConfig.proxyList) {
            if (isOwnProxy(info)) {
                return info;
            }
        }
        ProxySettings settings = ProxySettings.builder()
                .setType(ProxySettings.Type.MTPROTO)
                .setAddress(OWN_PROXY_HOST)
                .setPort(OWN_PROXY_PORT)
                .setSecret(OWN_PROXY_SECRET)
                .setUser("")
                .setPassword("")
                .build();
        return new SharedConfig.ProxyInfo(settings);
    }

    // ------------------------------------------------------------------
    // SilentGram Smart Auto-Direct / Auto-Proxy:
    // Automatically run DIRECT (proxy OFF) when Telegram is directly
    // reachable (users in unblocked countries OR users with a VPN ON),
    // and automatically enable MTProto proxy ONLY when Telegram is blocked.
    // Reacts live to VPN / Wi-Fi / mobile-data changes and stalls.
    // ------------------------------------------------------------------
    private static final String PREF_LAST_DIRECT_MODE = "last_direct_mode";
    private static final String[] DIRECT_DC_HOSTS = {
            "149.154.167.50", // DC2
            "149.154.175.53", // DC1
            "149.154.167.91"  // DC4
    };
    private static final int DIRECT_DC_PORT = 443;
    private static final int DIRECT_TCP_TIMEOUT_MS = 1200;
    private static final int DIRECT_HTTP_TIMEOUT_MS = 1500;
    private static final long DIRECT_CONNECTING_STALL_MS = 4500L;
    private static final long DIRECT_STALL_COOLDOWN_MS = 2 * 60 * 1000L;

    private static volatile boolean directModeActive;
    private static volatile String directModeReason = "proxy-default";
    private static volatile long lastDirectCheckMs;
    private static volatile long lastDirectStallMs;
    private static volatile boolean pendingDirectCheckOnForeground;
    private static volatile boolean networkCallbackRegistered;
    private static final AtomicBoolean directProbeRunning = new AtomicBoolean(false);
    private static final Runnable debouncedNetworkCheckRunnable = () -> {
        try {
            if (ForegroundDetector.getInstance().isBackground()) {
                pendingDirectCheckOnForeground = true;
                return;
            }
        } catch (Throwable ignored) {
        }
        lastDirectStallMs = 0;
        checkDirectConnectivityAsync("network-change");
    };

    /** True when SilentGram is currently running DIRECT without MTProto proxy. */
    public static boolean isDirectModeActive() {
        return directModeActive;
    }

    /**
     * True if a system VPN transport is currently active on the device.
     * Checks both the default active network and all registered networks
     * so Samsung/MIUI VPNs are caught immediately.
     */
    private static boolean isSystemVpnActive() {
        try {
            Context ctx = ApplicationLoader.applicationContext;
            if (ctx == null) {
                return false;
            }
            ConnectivityManager cm = (ConnectivityManager) ctx.getSystemService(Context.CONNECTIVITY_SERVICE);
            if (cm == null) {
                return false;
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                Network active = cm.getActiveNetwork();
                if (active != null) {
                    NetworkCapabilities caps = cm.getNetworkCapabilities(active);
                    if (caps != null && caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) {
                        return true;
                    }
                }
            }
            Network[] all = cm.getAllNetworks();
            if (all != null) {
                for (Network net : all) {
                    if (net == null) continue;
                    NetworkCapabilities caps = cm.getNetworkCapabilities(net);
                    if (caps != null && caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) {
                        return true;
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    /**
     * True if startup / ConnectionsManager.init() should start in Direct Mode
     * (either already direct, system VPN is ON, or last verified network was direct).
     */
    public static boolean shouldStartInDirectMode() {
        try {
            if (directModeActive) {
                return true;
            }
            if (isSystemVpnActive()) {
                return true;
            }
            if (ApplicationLoader.applicationContext != null
                    && silentPrefs().getBoolean(PREF_LAST_DIRECT_MODE, false)) {
                return true;
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    /** Human-readable connection mode summary for SilentDebugReport / SilentLagProfiler. */
    public static String getConnectionModeSummary() {
        boolean vpn = isSystemVpnActive();
        if (directModeActive) {
            return "DIRECT (" + directModeReason + (vpn ? ", VPN=on" : "") + ")";
        }
        SharedConfig.ProxyInfo cur = SharedConfig.currentProxy;
        String key = cur != null && cur.settings != null ? proxyKey(cur) : "none";
        return "PROXY (" + key + ", " + directModeReason + (vpn ? ", VPN=on" : "") + ")";
    }

    /**
     * Real reachability test for direct Telegram access (off UI thread).
     * Requires BOTH:
     * 1) Direct TCP connect to an official Telegram DC on port 443, AND
     * 2) Real TLS+HTTP response (200..499) from https://api.telegram.org/
     *    (proves no ISP/PTA DPI blackhole or TLS reset).
     */
    private static boolean probeTelegramDirectReachable() {
        boolean dcTcpOk = false;
        for (String host : DIRECT_DC_HOSTS) {
            Socket socket = new Socket();
            try {
                socket.connect(new InetSocketAddress(host, DIRECT_DC_PORT), DIRECT_TCP_TIMEOUT_MS);
                dcTcpOk = true;
                break;
            } catch (Throwable ignored) {
            } finally {
                try {
                    socket.close();
                } catch (Throwable ignored) {
                }
            }
        }
        if (!dcTcpOk) {
            return false;
        }
        HttpURLConnection conn = null;
        try {
            URL url = new URL("https://api.telegram.org/");
            conn = (HttpURLConnection) url.openConnection();
            conn.setInstanceFollowRedirects(false);
            conn.setConnectTimeout(DIRECT_HTTP_TIMEOUT_MS);
            conn.setReadTimeout(DIRECT_HTTP_TIMEOUT_MS);
            conn.setRequestMethod("GET");
            int code = conn.getResponseCode();
            return code >= 200 && code < 500;
        } catch (Throwable ignored) {
            return false;
        } finally {
            if (conn != null) {
                try {
                    conn.disconnect();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    private static void checkDirectConnectivityAsync(String reason) {
        if (!directProbeRunning.compareAndSet(false, true)) {
            return;
        }
        Thread t = new Thread(() -> {
            try {
                android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND);
            } catch (Throwable ignored) {
            }
            try {
                long now = System.currentTimeMillis();
                lastDirectCheckMs = now;
                boolean vpn = isSystemVpnActive();
                // Respect stall cooldown unless a VPN just became active or user tapped Refresh.
                if (!directModeActive && !vpn && !"manual-refresh".equals(reason)
                        && !"network-change".equals(reason)
                        && now - lastDirectStallMs < DIRECT_STALL_COOLDOWN_MS) {
                    return;
                }
                boolean reachable = probeTelegramDirectReachable();
                if (reachable) {
                    enterDirectMode((vpn ? "VPN" : "unblocked") + "/" + reason);
                } else {
                    if (directModeActive || !SharedConfig.isProxyEnabled()) {
                        exitDirectModeAndConnectProxy("blocked/" + reason);
                    } else {
                        directModeReason = "blocked/" + reason;
                        try {
                            silentPrefs().edit().putBoolean(PREF_LAST_DIRECT_MODE, false).apply();
                        } catch (Throwable ignored) {
                        }
                    }
                }
            } catch (Throwable e) {
                FileLog.e(e);
            } finally {
                directProbeRunning.set(false);
            }
        }, "silent-direct-probe");
        t.setDaemon(true);
        t.start();
    }

    private static void enterDirectMode(String reason) {
        boolean changed = !directModeActive || SharedConfig.isProxyEnabled();
        directModeActive = true;
        directModeReason = reason;
        try {
            silentPrefs().edit().putBoolean(PREF_LAST_DIRECT_MODE, true).apply();
        } catch (Throwable ignored) {
        }
        if (changed) {
            try {
                SharedPreferences preferences = MessagesController.getGlobalMainSettings();
                preferences.edit().putBoolean("proxy_enabled", false).apply();
                ConnectionsManager.setProxySettings(false, null);
                NotificationCenter.getGlobalInstance().postNotificationName(NotificationCenter.proxySettingsChanged);
                FileLog.d("SilentProxy: switched to DIRECT mode (" + reason + ")");
            } catch (Throwable e) {
                FileLog.e(e);
            }
        }
    }

    private static void exitDirectModeAndConnectProxy(String reason) {
        directModeActive = false;
        directModeReason = reason;
        try {
            silentPrefs().edit().putBoolean(PREF_LAST_DIRECT_MODE, false).apply();
        } catch (Throwable ignored) {
        }
        FileLog.d("SilentProxy: direct blocked (" + reason + ") — switching to MTProxy");
        if (!isAnyAccountUsingTestBackend()) {
            startProxyDiscoveryRound();
        }
    }

    private static void scheduleDebouncedNetworkCheck() {
        AndroidUtilities.cancelRunOnUIThread(debouncedNetworkCheckRunnable);
        AndroidUtilities.runOnUIThread(debouncedNetworkCheckRunnable, 700);
    }

    private static void registerNetworkCallback() {
        if (networkCallbackRegistered) {
            return;
        }
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) {
            return;
        }
        try {
            Context ctx = ApplicationLoader.applicationContext;
            if (ctx == null) {
                return;
            }
            ConnectivityManager cm = (ConnectivityManager) ctx.getSystemService(Context.CONNECTIVITY_SERVICE);
            if (cm == null) {
                return;
            }
            networkCallbackRegistered = true;
            ConnectivityManager.NetworkCallback cb = new ConnectivityManager.NetworkCallback() {
                @Override
                public void onAvailable(Network network) {
                    scheduleDebouncedNetworkCheck();
                }

                @Override
                public void onLost(Network network) {
                    scheduleDebouncedNetworkCheck();
                }

                @Override
                public void onCapabilitiesChanged(Network network, NetworkCapabilities caps) {
                    scheduleDebouncedNetworkCheck();
                }
            };
            cm.registerDefaultNetworkCallback(cb);
            try {
                NetworkRequest vpnRequest = new NetworkRequest.Builder()
                        .addTransportType(NetworkCapabilities.TRANSPORT_VPN)
                        .removeCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
                        .build();
                cm.registerNetworkCallback(vpnRequest, new ConnectivityManager.NetworkCallback() {
                    @Override
                    public void onAvailable(Network network) {
                        scheduleDebouncedNetworkCheck();
                    }

                    @Override
                    public void onLost(Network network) {
                        scheduleDebouncedNetworkCheck();
                    }
                });
            } catch (Throwable ignored) {
            }
        } catch (Throwable e) {
            FileLog.e(e);
        }
    }

    /**
     * SilentGram W + Auto-Direct: synchronously apply OUR proxy right now
     * UNLESS Direct Mode / VPN is active (in which case keep proxy OFF so
     * ConnectionsManager starts cleanly direct).
     */
    public static void applyOwnProxyNow() {
        try {
            if (shouldStartInDirectMode()) {
                directModeActive = true;
                directModeReason = isSystemVpnActive() ? "VPN-startup" : "cached-direct";
                SharedPreferences preferences = MessagesController.getGlobalMainSettings();
                preferences.edit().putBoolean("proxy_enabled", false).apply();
                ConnectionsManager.setProxySettings(false, null);
                return;
            }
            enableProxy(ownProxyInfo(), -1);
        } catch (Throwable e) {
            FileLog.e(e);
        }
    }

    /** Latency used for RANKING: API latency_ms if present, else the app's own probe RTT, else "unknown" (sorts last). */
    private static long effectiveLatencyMs(String key) {
        Long api = apiLatencyByKey.get(key);
        if (api != null && api >= 0) {
            return api;
        }
        Long probe = probeLatencyByKey.get(key);
        if (probe != null && probe >= 0) {
            return probe;
        }
        return Long.MAX_VALUE;
    }

    // SilentGram V: how long an upstream check's ping counts as fresh for
    // the switch decision (availableCheckTime is elapsedRealtime, exactly
    // like ProxyListActivity). 10 minutes: the watcher re-probes every 3,
    // and the proxy page re-checks after 2.
    private static final long UPSTREAM_PING_FRESH_MS = 10 * 60 * 1000L;

    /** Saved ProxyInfo for "address:port", or null (a fetch candidate not saved yet). */
    private static SharedConfig.ProxyInfo findSavedProxyInfo(String key) {
        for (SharedConfig.ProxyInfo info : SharedConfig.proxyList) {
            if (key.equals(proxyKey(info))) {
                return info;
            }
        }
        return null;
    }

    /** This round's VERIFIED on-device latency for a proxy (MTProto handshake time), or -1 if it was not verified live this round. A bare TCP connect time is never stored here — a proxy that accepts TCP but fails the handshake has no usable latency. */
    private static long measuredLatencyMs(String key) {
        // SilentGram V: prefer the latency Telegram's own upstream check
        // reported for this proxy (ProxyInfo.ping, set by the checkProxy
        // callback together with availableCheckTime) when it is fresh —
        // that is the ms the proxy page shows, and the switcher is driven
        // by it. Fall back to this round's probe map for proxies the
        // upstream check never covered (e.g. in-memory fetch candidates
        // not in the saved list) or when the upstream value is stale.
        SharedConfig.ProxyInfo saved = findSavedProxyInfo(key);
        if (saved != null && saved.available && saved.ping > 0 && saved.availableCheckTime > 0
                && SystemClock.elapsedRealtime() - saved.availableCheckTime < UPSTREAM_PING_FRESH_MS) {
            return saved.ping;
        }
        Long ms = probeLatencyByKey.get(key);
        return ms != null && ms >= 0 ? ms : -1;
    }

    /**
     * Latency used for the switch decision: the on-device measured latency
     * when present, else the API latency (or -1 if neither is known).
     * The API latency is only a fallback — it is measured from the API
     * server, not from this phone.
     */
    private static long latencyForDecision(String key) {
        long measured = measuredLatencyMs(key);
        return measured >= 0 ? measured : knownLatencyMs(key);
    }

    /** latencyForDecision with "unknown" sorted last (for ranking), so an unknown latency never beats a measured one. */
    private static long latencyForRank(String key) {
        long ms = latencyForDecision(key);
        return ms >= 0 ? ms : Long.MAX_VALUE;
    }

    /** Probe state of the currently active proxy in this round (0 = still probing, 1 = verified, 2 = dead, 3 = TCP-only), or -1 if it is not a candidate this round. */
    private static int currentProxyState(List<SharedConfig.ProxyInfo> ranked, int[] state) {
        SharedConfig.ProxyInfo curProxy = SharedConfig.currentProxy;
        if (curProxy == null) {
            return -1;
        }
        for (int i = 0; i < ranked.size(); i++) {
            if (sameProxy(ranked.get(i), curProxy)) {
                return state[i];
            }
        }
        return -1;
    }

    /**
     * Fresh on-device latency of the currently active proxy, measured in
     * THIS probe round: its handshake-verified probe time if it was
     * verified live, Long.MAX_VALUE if it probed dead OR if its MTProto
     * handshake failed (state 3) — a proxy that accepts TCP but never
     * completes a handshake cannot carry traffic, so its TCP connect
     * time must NOT be used as the bar: any handshake-verified proxy
     * beats it, however slow. The last recorded latency (activeLatency,
     * may be -1 = unknown) is used only if it was not a candidate this
     * round or is still probing.
     */
    private static long currentProxyMeasuredLatency(List<SharedConfig.ProxyInfo> ranked, int[] state, long activeLatency) {
        SharedConfig.ProxyInfo curProxy = SharedConfig.currentProxy;
        if (curProxy == null) {
            return activeLatency;
        }
        for (int i = 0; i < ranked.size(); i++) {
            if (sameProxy(ranked.get(i), curProxy)) {
                if (state[i] == 2 || state[i] == 3) {
                    // Dead, or TCP-only (handshake failed) — any verified
                    // proxy is better than staying on it.
                    return Long.MAX_VALUE;
                }
                if (state[i] == 1) {
                    long ms = measuredLatencyMs(proxyKey(curProxy));
                    if (ms >= 0) {
                        return ms;
                    }
                }
                // Still probing — no fresh number yet.
                return activeLatency;
            }
        }
        return activeLatency;
    }

    /** Best known latency for display/logging: API latency_ms if present, else probe RTT, else -1 (unknown). */
    private static long knownLatencyMs(String key) {
        Long api = apiLatencyByKey.get(key);
        if (api != null && api >= 0) {
            return api;
        }
        Long probe = probeLatencyByKey.get(key);
        if (probe != null && probe >= 0) {
            return probe;
        }
        return -1;
    }

    /** True if the download watchdog blocked this proxy (within the last hour). */
    private static boolean isProxyBlocked(String key) {
        SharedPreferences prefs = ApplicationLoader.applicationContext
                .getSharedPreferences("silentgram", android.content.Context.MODE_PRIVATE);
        long blockedAt = prefs.getLong("proxy_bad_" + key, 0);
        return blockedAt > 0 && System.currentTimeMillis() - blockedAt < BAD_PROXY_BLOCK_MS;
    }

    // SilentGram A: per-proxy download health — the last time a download
    // made real progress while on this proxy. Abandon paths prefer a
    // proxy where downloads actually work over a lower-ms one that never
    // delivers (a proxy can have the best ms and still stall every file).
    private static final ConcurrentHashMap<String, Long> downloadProgressByKey = new ConcurrentHashMap<>();
    private static final long DOWNLOAD_HEALTHY_MS = 30 * 60 * 1000L;

    /** 0 = a download made progress through this proxy recently, 1 = not (sorts after healthy ones). */
    private static int downloadHealthRank(String key) {
        Long last = downloadProgressByKey.get(key);
        return (last != null && System.currentTimeMillis() - last < DOWNLOAD_HEALTHY_MS) ? 0 : 1;
    }

    private static SharedPreferences silentPrefs() {
        return ApplicationLoader.applicationContext
                .getSharedPreferences("silentgram", android.content.Context.MODE_PRIVATE);
    }

    /** Today's calendar date in PKT (yyyy-MM-dd), e.g. the day the bot posted at 06:00. */
    private static String pktToday() {
        SimpleDateFormat fmt = new SimpleDateFormat("yyyy-MM-dd", Locale.US);
        fmt.setTimeZone(PKT);
        return fmt.format(new Date());
    }

    /** Fixed fetch slot for the current PKT hour: 1 = 06:00-10:00, 2 = 10:00-14:00, 3 = 14:00-18:00, 0 = outside any slot (before 06:00 or from 18:00). */
    private static int currentSlotPkt() {
        try {
            SimpleDateFormat hourFmt = new SimpleDateFormat("HH", Locale.US);
            hourFmt.setTimeZone(PKT);
            int hour = Integer.parseInt(hourFmt.format(new Date()));
            if (hour >= DAILY_FETCH_HOUR_PKT && hour < 10) {
                return 1;
            }
            if (hour >= 10 && hour < 14) {
                return 2;
            }
            if (hour >= 14 && hour < 18) {
                return 3;
            }
            return 0;
        } catch (Throwable e) {
            return 0;
        }
    }

    /** Completed slot numbers for today ("1,2"), or "" when no slot fetched today yet. Stored as "yyyy-MM-dd:1,2" so a new day starts empty. */
    private static String fetchedSlotsToday() {
        try {
            String stored = silentPrefs().getString(SLOT_FETCH_KEY, "");
            if (stored == null || stored.isEmpty()) {
                return "";
            }
            int colon = stored.indexOf(':');
            if (colon < 0) {
                return "";
            }
            if (!pktToday().equals(stored.substring(0, colon))) {
                return "";
            }
            return stored.substring(colon + 1);
        } catch (Throwable e) {
            return "";
        }
    }

    /** True when slot s (1..3) already delivered proxies today. */
    private static boolean isSlotDone(int slot) {
        String slots = fetchedSlotsToday();
        if (slots.isEmpty()) {
            return false;
        }
        return ("," + slots + ",").contains("," + slot + ",");
    }

    /** True when the current slot has not yet fetched the API list today. Slot 1 keeps the 06:00 gate (the bot's fresh list lands at 06:00 PKT); outside 06:00-18:00 there is no slot and nothing is due. A slot whose last fetch delivered nothing stays due, so it is retried on the next open. */
    private static boolean isDailyFetchDue() {
        try {
            int slot = currentSlotPkt();
            if (slot == 0) {
                return false;
            }
            return !isSlotDone(slot);
        } catch (Throwable e) {
            return false;
        }
    }

    /** Record that the current slot's API fetch delivered proxies (only called after a fetch actually delivered proxies). The old day key is still written, so the "last fetch day" record stays true. A fetch outside any slot (a safety-net or manual fetch after 18:00) records the day only. */
    private static void markDailyFetchDone() {
        try {
            SharedPreferences.Editor ed = silentPrefs().edit();
            ed.putString(DAILY_FETCH_DAY_KEY, pktToday());
            int slot = currentSlotPkt();
            if (slot != 0 && !isSlotDone(slot)) {
                String slots = fetchedSlotsToday();
                String updated = slots.isEmpty() ? String.valueOf(slot) : slots + "," + slot;
                ed.putString(SLOT_FETCH_KEY, pktToday() + ":" + updated);
            }
            ed.apply();
        } catch (Throwable e) {
            FileLog.e(e);
        }
    }

    /** Fetch the API list if the current slot has not fetched it yet today; a no-op otherwise. */
    private static void maybeDailyFetch() {
        if (isDailyFetchDue()) {
            refreshAsync();
        }
    }

    // Download watchdog: some proxies accept a TCP connect but never relay
    // real data — stickers, emoji and files just never download. The
    // watchdog watches active downloads; if one makes zero progress for
    // 30 seconds on a proxy, that proxy is marked bad and the app switches
    // to the next candidate. Cooldown stops it flapping.
    private static final long WATCHDOG_INTERVAL_MS = 10_000L;
    private static final int WATCHDOG_STALL_CHECKS = 3; // 3 x 10s = 30s
    private static final long WATCHDOG_SWITCH_COOLDOWN_MS = 2 * 60 * 1000L;
    private static final long BAD_PROXY_BLOCK_MS = 60 * 60 * 1000L;
    private static volatile boolean watchdogStarted;
    private static volatile long lastWatchdogSwitchMs;
    private static volatile List<SharedConfig.ProxyInfo> lastCandidates = new ArrayList<>();

    public static void init() {
        if (started) {
            return;
        }
        started = true;
        // App config (verified channels + sponsored row) from the same API.
        SilentConfig.loadCached();
        SilentConfig.refreshAsync();
        registerNetworkCallback();
        // SilentGram: Smart Auto-Direct / Auto-Proxy open round.
        // If VPN is ON or the network was last direct, start DIRECT immediately
        // and verify reachability in the background. Otherwise start on OUR proxy
        // immediately (instant connect in blocked regions) AND probe direct
        // connectivity in the background so users abroad or on VPN auto-switch
        // to Direct Mode with zero manual setup.
        fastOpenRound();
        startDownloadWatchdog();
        startProxyWatcher();
        startConnectingWatchdog();
    }

    /**
     * SilentGram T + Auto-Direct: the open round.
     */
    private static void fastOpenRound() {
        SharedConfig.loadProxyList();
        if (shouldStartInDirectMode()) {
            enterDirectMode(isSystemVpnActive() ? "VPN-startup" : "cached-direct");
            checkDirectConnectivityAsync("startup");
            return;
        }
        directModeActive = false;
        directModeReason = "proxy-startup";
        startProxyDiscoveryRound();
        checkDirectConnectivityAsync("startup");
    }

    /** Connect immediately to OUR proxy and probe saved candidates in the background. */
    private static void startProxyDiscoveryRound() {
        SharedConfig.loadProxyList();
        SharedConfig.ProxyInfo own = ownProxyInfo();
        try {
            enableProxy(own, -1);
        } catch (Throwable e) {
            FileLog.e(e);
        }
        ArrayList<SharedConfig.ProxyInfo> candidates = new ArrayList<>();
        candidates.add(own);
        SharedConfig.ProxyInfo current = SharedConfig.currentProxy;
        if (current != null && !sameProxy(current, own)) {
            candidates.add(current);
        }
        SharedPreferences prefs = ApplicationLoader.applicationContext
                .getSharedPreferences("silentgram", android.content.Context.MODE_PRIVATE);
        HashSet<String> managed = new HashSet<>();
        String savedManaged = prefs.getString("managed_proxies", "");
        if (savedManaged != null && !savedManaged.isEmpty()) {
            for (String k : savedManaged.split(",")) {
                if (!k.isEmpty()) managed.add(k);
            }
        }
        HashSet<String> seen = new HashSet<>();
        seen.add(proxyKey(own));
        if (current != null) {
            seen.add(proxyKey(current));
        }
        for (SharedConfig.ProxyInfo info : SharedConfig.proxyList) {
            String key = proxyKey(info);
            if (managed.contains(key) && seen.add(key)) {
                candidates.add(info);
            }
        }
        lastCandidates = new ArrayList<>(candidates);
        probeAndConnect(candidates, false, true);
    }

    /** Fetch the list from our API and apply the best proxy. Runs off the UI thread. */
    public static void refreshAsync() {
        refreshAsync(false);
    }

    /**
     * SilentGram X: fullOnly=true fetches /api/proxies directly (the whole
     * merged list, including the latency_ms 9999 entries) instead of
     * /api/live first — used by the all-dead refetch, where /api/live just
     * returned an all-dead non-empty list and would return it again.
     */
    public static void refreshAsync(boolean fullOnly) {
        if (fetching) {
            return;
        }
        fetching = true;
        new Thread(() -> {
            try {
                android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND);
            } catch (Throwable ignored) {
            }
            boolean ok = false;
            try {
                // /api/live first (fastest-first by the API's latency, capped at top 30
                // so a fetch round finishes in ~4s instead of a 3.5-minute 565-socket storm).
                List<ProxySettings> proxies = fullOnly ? null : fetchFromUrl(API_LIVE_URL);
                if (proxies == null || proxies.isEmpty()) {
                    proxies = fetchFromUrl(API_URL);
                }
                if (proxies != null && !proxies.isEmpty()) {
                    applyProxies(proxies);
                    ok = true;
                }
            } catch (Throwable e) {
                FileLog.e(e);
            } finally {
                fetching = false;
                // SilentGram A: no hourly re-schedule anymore — the list
                // is fetched once per slot (see maybeDailyFetch). Only a
                // fetch that actually delivered proxies counts as this
                // slot's fetch, so a failed fetch is retried on the
                // next open instead of blocking until the next slot.
                if (ok) {
                    markDailyFetchDone();
                }
            }
        }, "silent-proxy-fetch").start();
    }

    private static List<ProxySettings> fetchProxyList() throws Exception {
        return fetchFromUrl(API_LIVE_URL);
    }

    private static List<ProxySettings> fetchFromUrl(String apiUrl) throws Exception {
        HttpURLConnection conn = null;
        try {
            URL url = new URL(apiUrl);
            conn = (HttpURLConnection) url.openConnection();
            conn.setConnectTimeout(15000);
            conn.setReadTimeout(15000);
            conn.setRequestMethod("GET");
            SilentDeviceIdentity.applyHeaders(conn);
            if (conn.getResponseCode() != HttpURLConnection.HTTP_OK) {
                return null;
            }
            StringBuilder sb = new StringBuilder();
            try (BufferedReader reader = new BufferedReader(new InputStreamReader(conn.getInputStream(), "UTF-8"))) {
                String line;
                while ((line = reader.readLine()) != null) {
                    sb.append(line);
                }
            }
            JSONObject root = new JSONObject(sb.toString());
            JSONArray arr = root.optJSONArray("proxies");
            if (arr == null) {
                return null;
            }
            List<ProxySettings> out = new ArrayList<>();
            for (int i = 0; i < arr.length(); i++) {
                JSONObject p = arr.optJSONObject(i);
                if (p == null) {
                    continue;
                }
                String server = p.optString("server", "");
                int port = p.optInt("port", 0);
                String secret = p.optString("secret", "");
                if (server.isEmpty() || port <= 0 || secret.isEmpty()) {
                    continue;
                }
                ProxySettings settings = ProxySettings.builder()
                        .setType(ProxySettings.Type.MTPROTO)
                        .setAddress(server)
                        .setPort(port)
                        .setSecret(secret)
                        .setUser("")
                        .setPassword("")
                        .build();
                if (settings.isValid()) {
                    out.add(settings);
                    // Remember the API's latency_ms for ranking: the app
                    // prefers it over its own probe time (see
                    // effectiveLatencyMs). -1 / missing = unknown.
                    long apiMs = p.optLong("latency_ms", -1);
                    if (apiMs >= 0) {
                        apiLatencyByKey.put(proxyKey(settings), apiMs);
                    }
                }
            }
            // Rank fastest-first by the API latency (unknown sorts last).
            // The API already returns them sorted, but sort explicitly so
            // the order holds even if the API ever changes its ordering.
            Collections.sort(out, new Comparator<ProxySettings>() {
                @Override
                public int compare(ProxySettings a, ProxySettings b) {
                    return Long.compare(effectiveLatencyMs(proxyKey(a)), effectiveLatencyMs(proxyKey(b)));
                }
            });
            return out;
        } finally {
            if (conn != null) {
                conn.disconnect();
            }
        }
    }

    /**
     * SilentGram S: build the probe-round candidate list and probe it.
     * Nothing is saved here — the keep decision is made AFTER the round
     * (see pruneManagedToTop), by ON-DEVICE measured latency, never by
     * the API's latency. Candidates are today's top fetched list (capped at
     * MAX_FETCH_CANDIDATES) PLUS yesterday's kept managed proxies PLUS the
     * current proxy. Proxies the user added by hand are never touched.
     */
    private static void applyProxies(List<ProxySettings> proxies) {
        SharedConfig.loadProxyList();
        // Keys of the proxies this manager added (so hand-added ones survive).
        SharedPreferences prefs = ApplicationLoader.applicationContext
                .getSharedPreferences("silentgram", android.content.Context.MODE_PRIVATE);
        HashSet<String> managed = new HashSet<>();
        String savedManaged = prefs.getString("managed_proxies", "");
        if (savedManaged != null && !savedManaged.isEmpty()) {
            for (String k : savedManaged.split(",")) {
                if (!k.isEmpty()) managed.add(k);
            }
        }
        // Yesterday's kept managed proxies — candidates again today.
        ArrayList<SharedConfig.ProxyInfo> savedManagedInfos = new ArrayList<>();
        for (SharedConfig.ProxyInfo info : SharedConfig.proxyList) {
            String key = info.settings.getAddress() + ":" + info.settings.getPort();
            if (managed.contains(key)) {
                savedManagedInfos.add(info);
            }
        }
        HashSet<String> seen = new HashSet<>();
        ArrayList<SharedConfig.ProxyInfo> candidates = new ArrayList<>();
        int fetchedAdded = 0;
        for (ProxySettings settings : proxies) {
            if (fetchedAdded >= MAX_FETCH_CANDIDATES) {
                break;
            }
            String key = settings.getAddress() + ":" + settings.getPort();
            if (!seen.add(key)) {
                continue;
            }
            // SilentGram U: a proxy condemned for flapping stays out of
            // the candidate list for FLAP_BLOCK_MS, so the next fetch
            // does not re-add it straight after it was removed.
            if (isFlapBlocked(key)) {
                continue;
            }
            SharedConfig.ProxyInfo existing = null;
            for (SharedConfig.ProxyInfo info : SharedConfig.proxyList) {
                if ((info.settings.getAddress() + ":" + info.settings.getPort()).equals(key)) {
                    existing = info;
                    break;
                }
            }
            candidates.add(existing != null ? existing : new SharedConfig.ProxyInfo(settings));
            fetchedAdded++;
        }
        for (SharedConfig.ProxyInfo info : savedManagedInfos) {
            String key = info.settings.getAddress() + ":" + info.settings.getPort();
            if (seen.add(key)) {
                candidates.add(info);
            }
        }
        SharedConfig.ProxyInfo current = SharedConfig.currentProxy;
        if (current != null && seen.add(current.settings.getAddress() + ":" + current.settings.getPort())) {
            candidates.add(current);
        }
        if (candidates.isEmpty()) {
            return;
        }

        // SilentGram K6b: Telegram's own proxy rotation stays OFF.
        SharedConfig.proxyRotationEnabled = false;
        SharedPreferences mainPrefs = MessagesController.getGlobalMainSettings();
        mainPrefs.edit().putBoolean("proxyRotationEnabled", false).apply();

        lastCandidates = new ArrayList<>(candidates);
        probeAndConnect(candidates, false, false);
    }

    /**
     * Probe top candidates in parallel (fast TCP connect + MTProto handshake)
     * and connect to the fastest verified proxy. Stops probing remaining
     * candidates as soon as the native handshake budget is spent and at least
     * 3 proxies verified live, preventing multi-minute background socket floods.
     */
    private static void probeAndConnect(List<SharedConfig.ProxyInfo> candidates, boolean watcherRound, boolean openRound) {
        if (directModeActive) {
            FileLog.d("SilentProxy: skipping probe round while Direct Mode is active");
            return;
        }
        if (!roundRunning.compareAndSet(false, true)) {
            FileLog.d("SilentProxy: probe round already running — skipping this " + (watcherRound ? "watcher" : "fetch") + " round");
            return;
        }
        bestInfo.set(null);
        bestLatencyMs.set(Long.MAX_VALUE);
        lastShedOutcome = "not evaluated yet";
        final List<SharedConfig.ProxyInfo> ranked = new ArrayList<>(candidates);
        SharedConfig.ProxyInfo current = SharedConfig.currentProxy;
        if (current != null) {
            boolean currentIncluded = false;
            for (SharedConfig.ProxyInfo info : ranked) {
                if (sameProxy(info, current)) {
                    currentIncluded = true;
                    break;
                }
            }
            if (!currentIncluded) {
                ranked.add(current);
            }
        }
        Collections.sort(ranked, new Comparator<SharedConfig.ProxyInfo>() {
            @Override
            public int compare(SharedConfig.ProxyInfo a, SharedConfig.ProxyInfo b) {
                return Long.compare(effectiveLatencyMs(proxyKey(a)), effectiveLatencyMs(proxyKey(b)));
            }
        });
        final int n = ranked.size();
        final int[] state = new int[n];
        final Object gateLock = new Object();
        final AtomicBoolean decisionMade = new AtomicBoolean(false);
        final AtomicBoolean connectedOnce = new AtomicBoolean(SharedConfig.currentProxy != null && SharedConfig.isProxyEnabled());
        final long activeLatency = currentLatencyMs.get();
        CountDownLatch done = new CountDownLatch(n);
        ExecutorService pool = Executors.newFixedThreadPool(PROBE_THREADS, r -> {
            Thread t = new Thread(() -> {
                try {
                    android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND);
                } catch (Throwable ignored) {
                }
                r.run();
            }, "silent-proxy-probe");
            t.setDaemon(true);
            return t;
        });
        final AtomicInteger nativeCheckBudget = new AtomicInteger(NATIVE_CHECK_BUDGET_PER_ROUND);
        final AtomicInteger verifiedCount = new AtomicInteger(0);
        ArrayList<Integer> submitOrder = new ArrayList<>();
        int ownIdx = -1;
        int curIdx = -1;
        for (int i = 0; i < n; i++) {
            if (isOwnProxy(ranked.get(i))) {
                ownIdx = i;
            }
            if (current != null && sameProxy(ranked.get(i), current)) {
                curIdx = i;
            }
        }
        if (ownIdx >= 0) {
            submitOrder.add(ownIdx);
        }
        if (curIdx >= 0 && curIdx != ownIdx) {
            submitOrder.add(curIdx);
        }
        for (int i = 0; i < n; i++) {
            if (i != curIdx && i != ownIdx) {
                submitOrder.add(i);
            }
        }
        final int finalOwnIdx = ownIdx;
        final int finalCurIdx = curIdx;
        for (int idx : submitOrder) {
            final int index = idx;
            final SharedConfig.ProxyInfo info = ranked.get(index);
            pool.execute(() -> {
                try {
                    // Once all native handshake checks are spent and >= 3 proxies
                    // already verified live, skip probing remaining tail candidates.
                    if (index != finalOwnIdx && index != finalCurIdx && nativeCheckBudget.get() <= 0 && verifiedCount.get() >= 3) {
                        return;
                    }
                    String key = proxyKey(info);
                    long tcpMs = probeLatency(info.settings.getAddress(), info.settings.getPort());
                    long ms = tcpMs;
                    boolean verified = false;
                    if (tcpMs >= 0 && nativeCheckBudget.getAndDecrement() > 0) {
                        long checkMs = verifyProxyWithHandshake(info);
                        if (checkMs == -2) {
                            verified = true;
                        } else if (checkMs >= 0) {
                            verified = true;
                            ms = checkMs;
                        }
                    }
                    synchronized (gateLock) {
                        if (tcpMs >= 0 && verified) {
                            verifiedCount.incrementAndGet();
                            probeLatencyByKey.put(key, ms);
                            info.ping = ms;
                            info.available = true;
                            state[index] = 1;
                            while (true) {
                                long best = bestLatencyMs.get();
                                if (ms >= best) {
                                    break;
                                }
                                if (bestLatencyMs.compareAndSet(best, ms)) {
                                    bestInfo.set(info);
                                    break;
                                }
                            }
                        } else if (tcpMs >= 0) {
                            probeLatencyByKey.put(key, -1L);
                            info.ping = 0;
                            info.available = false;
                            state[index] = 3;
                        } else {
                            probeLatencyByKey.put(key, -1L);
                            info.available = false;
                            state[index] = 2;
                        }
                    }
                    tryConnectFastest(ranked, state, gateLock, decisionMade, connectedOnce, activeLatency);
                } catch (Throwable e) {
                    FileLog.e(e);
                } finally {
                    done.countDown();
                }
            });
        }
        pool.shutdown();
        final AtomicInteger openVerifiedLive = new AtomicInteger(0);
        new Thread(() -> {
            try {
                try {
                    android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND);
                } catch (Throwable ignored) {
                }
                try {
                    done.await(45, TimeUnit.SECONDS);
                } catch (InterruptedException ignored) {
                }
                try {
                    pool.awaitTermination(10, TimeUnit.SECONDS);
                } catch (InterruptedException ignored) {
                }
                tryConnectFastest(ranked, state, gateLock, decisionMade, connectedOnce, activeLatency);
                logRoundDiagnostic(ranked, state, watcherRound, openRound, current, activeLatency, nativeCheckBudget.get());
                cleanupDeadProxies(ranked, state);
                if (!watcherRound) {
                    pruneManagedToTop(ranked, state);
                }
                if (watcherRound) {
                    noteWatcherRound(ranked, state);
                }
                if (openRound) {
                    int live = 0;
                    for (int i = 0; i < ranked.size(); i++) {
                        if (state[i] == 1) {
                            live++;
                        }
                    }
                    openVerifiedLive.set(live);
                }
                SharedConfig.ProxyInfo best = bestInfo.get();
                if (best != null) {
                    FileLog.d("SilentProxy: fastest proxy " + best.settings.getAddress() + ":" + best.settings.getPort() + " (" + bestLatencyMs.get() + "ms probe, " + knownLatencyMs(proxyKey(best)) + "ms effective)");
                } else {
                    FileLog.d("SilentProxy: no live proxy found in this round");
                }
            } finally {
                roundRunning.set(false);
            }
            if (openRound && (openVerifiedLive.get() < 3 || isDailyFetchDue()) && UserConfig.getInstance(UserConfig.selectedAccount).isClientActivated()) {
                FileLog.d("SilentProxy: T open round triggering single clean API fetch (live=" + openVerifiedLive.get() + ")");
                refreshAsync();
            }
            // SilentGram X: fetch round — the fetched list verified ZERO live
            // public proxies (our own proxy is excluded: it always verifies,
            // so counting it would mask an all-dead public list). The list is
            // stale/dead: fetch a fresh one instead of sitting on it. At most
            // MAX_FETCH_REFETCHES per hour; the budget resets after an hour
            // or as soon as any public proxy verifies. Delayed 5 minutes so
            // the API has a chance to refresh; an immediate re-hit returns
            // the identical list. Kept behind the isClientActivated gate
            // (SilentGram W): pre-login a refetch could switch the login
            // handshake onto a dead public proxy.
            if (!openRound && !watcherRound && UserConfig.getInstance(UserConfig.selectedAccount).isClientActivated()) {
                int nonOwnLive = 0;
                for (int i = 0; i < ranked.size(); i++) {
                    if (state[i] == 1 && !isOwnProxy(ranked.get(i))) {
                        nonOwnLive++;
                    }
                }
                if (nonOwnLive > 0) {
                    fetchRefetchAttempts = 0;
                } else {
                    long nowMs = System.currentTimeMillis();
                    if (nowMs - lastFetchRefetchMs > FETCH_REFETCH_WINDOW_MS) {
                        fetchRefetchAttempts = 0;
                    }
                    if (fetchRefetchAttempts < MAX_FETCH_REFETCHES) {
                        fetchRefetchAttempts++;
                        lastFetchRefetchMs = nowMs;
                        FileLog.d("SilentProxy: X fetch round found 0 live public proxies — refetching full list in 5 min (attempt " + fetchRefetchAttempts + "/" + MAX_FETCH_REFETCHES + ")");
                        AndroidUtilities.runOnUIThread(() -> refreshAsync(true), FETCH_REFETCH_DELAY_MS);
                    } else {
                        FileLog.d("SilentProxy: X fetch round found 0 live public proxies — refetch budget exhausted for this hour");
                    }
                }
            }
        }, "silent-proxy-probe-wait").start();
    }

    /**
     * SilentGram K7: remove proxies that are dead in this round from the
     * managed list — but ONLY when this round proves the user's own
     * network is fine. The guard is computed from this round's results:
     * at least 3 proxies live AND more live than dead. If all or most
     * proxies fail at once, the user's own network is the problem, so
     * NOTHING is cleared. Only state 2 (TCP connect failed) counts as
     * dead — state 3 (TCP live, handshake failed) and still-probing
     * slots never count. A removed proxy is not gone for good: the next
     * daily fetch re-adds it if the API lists it live again.
     */
    private static void cleanupDeadProxies(List<SharedConfig.ProxyInfo> ranked, int[] state) {
        int live = 0;
        int dead = 0;
        ArrayList<SharedConfig.ProxyInfo> deadInfos = new ArrayList<>();
        for (int i = 0; i < ranked.size(); i++) {
            if (state[i] == 1 || state[i] == 3) {
                live++;
            } else if (state[i] == 2) {
                dead++;
                deadInfos.add(ranked.get(i));
            }
            // state 0 = still probing: never counted as dead.
        }
        if (deadInfos.isEmpty() || live < 3 || live <= dead) {
            FileLog.d("SilentProxy: K7 cleanup skipped (live=" + live + " dead=" + dead + " — network not proven OK)");
            return;
        }
        SharedPreferences prefs = ApplicationLoader.applicationContext
                .getSharedPreferences("silentgram", android.content.Context.MODE_PRIVATE);
        HashSet<String> managed = new HashSet<>();
        String savedManaged = prefs.getString("managed_proxies", "");
        if (savedManaged != null && !savedManaged.isEmpty()) {
            for (String k : savedManaged.split(",")) {
                if (!k.isEmpty()) managed.add(k);
            }
        }
        // Never remove the active proxy — deleting it would disable the
        // proxy entirely (SharedConfig.deleteProxy) — never our own proxy
        // (first-connect + fallback), and never touch proxies the user
        // added by hand.
        String activeKey = SharedConfig.currentProxy != null
                ? SharedConfig.currentProxy.settings.getAddress() + ":" + SharedConfig.currentProxy.settings.getPort()
                : null;
        boolean changed = false;
        for (SharedConfig.ProxyInfo info : deadInfos) {
            String key = proxyKey(info);
            if (key.equals(activeKey) || !managed.contains(key) || isOwnProxyKey(key)) {
                continue;
            }
            if (SharedConfig.currentProxy != info) {
                SharedConfig.proxyList.remove(info);
            }
            managed.remove(key);
            lastCandidates.remove(info);
            changed = true;
            FileLog.d("SilentProxy: K7 removed dead proxy " + key);
        }
        if (changed) {
            SharedConfig.saveProxyList();
            StringBuilder sb = new StringBuilder();
            for (String k : managed) {
                if (sb.length() > 0) sb.append(',');
                sb.append(k);
            }
            prefs.edit().putString("managed_proxies", sb.toString()).apply();
        }
    }

    /**
     * SilentGram S: keep only the fastest MAX_PROXIES managed proxies, by
     * ON-DEVICE measured latency (MTProto handshake time on this phone) —
     * yesterday's kept proxies and today's fetched list were probed
     * together in this round, so the top 10 spans both days. The API's
     * latency never decides the keep set: the app decides which proxy is
     * live and which is fastest. Only handshake-verified proxies (state 1)
     * can enter the top 10. Guarded like K7: if this round did not prove
     * the network is fine (fewer than 3 verified), nothing is pruned — a
     * dead network must never mass-delete the list. A managed proxy still
     * probing when the round's wait expires is never deleted either — its
     * verdict is not in yet. The active proxy and hand-added proxies are
     * never removed.
     */
    private static void pruneManagedToTop(List<SharedConfig.ProxyInfo> ranked, int[] state) {
        // Verified candidates with a measured on-device latency.
        ArrayList<SharedConfig.ProxyInfo> verified = new ArrayList<>();
        HashSet<String> pendingKeys = new HashSet<>();
        for (int i = 0; i < ranked.size(); i++) {
            if (state[i] == 0) {
                pendingKeys.add(proxyKey(ranked.get(i)));
                continue;
            }
            if (state[i] != 1) {
                continue;
            }
            long ms = measuredLatencyMs(proxyKey(ranked.get(i)));
            if (ms < 0) {
                continue;
            }
            verified.add(ranked.get(i));
        }
        if (verified.size() < 3) {
            FileLog.d("SilentProxy: S prune skipped (verified=" + verified.size() + " — network not proven OK)");
            return;
        }
        Collections.sort(verified, new Comparator<SharedConfig.ProxyInfo>() {
            @Override
            public int compare(SharedConfig.ProxyInfo a, SharedConfig.ProxyInfo b) {
                return Long.compare(measuredLatencyMs(proxyKey(a)), measuredLatencyMs(proxyKey(b)));
            }
        });
        HashSet<String> keep = new HashSet<>();
        for (int i = 0; i < verified.size() && i < MAX_PROXIES; i++) {
            keep.add(proxyKey(verified.get(i)));
        }
        // SilentGram T: OUR proxy is always kept (first-connect +
        // fallback). It counts as one of the MAX_PROXIES, so the total
        // stays at 10: if it verified but is not in the top 10, swap it
        // in for the slowest kept proxy.
        String ownKey = ownProxyKey();
        if (!keep.contains(ownKey)) {
            boolean ownVerified = false;
            for (SharedConfig.ProxyInfo info : verified) {
                if (isOwnProxy(info)) {
                    ownVerified = true;
                    break;
                }
            }
            if (ownVerified) {
                if (keep.size() >= MAX_PROXIES && verified.size() >= MAX_PROXIES) {
                    keep.remove(proxyKey(verified.get(MAX_PROXIES - 1)));
                }
                keep.add(ownKey);
            }
        }
        SharedPreferences prefs = ApplicationLoader.applicationContext
                .getSharedPreferences("silentgram", android.content.Context.MODE_PRIVATE);
        HashSet<String> managed = new HashSet<>();
        String savedManaged = prefs.getString("managed_proxies", "");
        if (savedManaged != null && !savedManaged.isEmpty()) {
            for (String k : savedManaged.split(",")) {
                if (!k.isEmpty()) managed.add(k);
            }
        }
        String activeKey = SharedConfig.currentProxy != null
                ? proxyKey(SharedConfig.currentProxy) : null;
        // Save winners that are not saved yet (in-memory candidates), batched to 1 disk save.
        boolean changed = false;
        HashSet<String> savedKeys = new HashSet<>();
        for (SharedConfig.ProxyInfo info : SharedConfig.proxyList) {
            savedKeys.add(proxyKey(info));
        }
        for (String key : keep) {
            if (!savedKeys.contains(key)) {
                for (SharedConfig.ProxyInfo info : ranked) {
                    if (proxyKey(info).equals(key)) {
                        SharedConfig.proxyList.add(0, info);
                        managed.add(key);
                        savedKeys.add(key);
                        changed = true;
                        break;
                    }
                }
            }
        }
        // Delete managed proxies outside the top 10 — never the active
        // one, never our own proxy (first-connect + fallback), and never
        // one still probing (its verdict is not in yet).
        ArrayList<SharedConfig.ProxyInfo> toRemove = new ArrayList<>();
        for (SharedConfig.ProxyInfo info : SharedConfig.proxyList) {
            String key = proxyKey(info);
            if (managed.contains(key) && !keep.contains(key) && !key.equals(activeKey)
                    && !pendingKeys.contains(key) && !isOwnProxyKey(key)) {
                toRemove.add(info);
            }
        }
        for (SharedConfig.ProxyInfo info : toRemove) {
            if (SharedConfig.currentProxy != info) {
                SharedConfig.proxyList.remove(info);
            }
            managed.remove(proxyKey(info));
            lastCandidates.remove(info);
            changed = true;
            FileLog.d("SilentProxy: S pruned proxy " + proxyKey(info));
        }
        if (changed) {
            SharedConfig.saveProxyList();
            StringBuilder sb = new StringBuilder();
            for (String k : managed) {
                if (sb.length() > 0) sb.append(',');
                sb.append(k);
            }
            prefs.edit().putString("managed_proxies", sb.toString()).apply();
        }
        // The watcher + rotate fallbacks work from the kept set now.
        ArrayList<SharedConfig.ProxyInfo> kept = new ArrayList<>();
        for (SharedConfig.ProxyInfo info : SharedConfig.proxyList) {
            if (keep.contains(proxyKey(info))) {
                kept.add(info);
            }
        }
        if (SharedConfig.currentProxy != null && !keep.contains(proxyKey(SharedConfig.currentProxy))) {
            kept.add(SharedConfig.currentProxy);
        }
        lastCandidates = kept;
        FileLog.d("SilentProxy: S kept top " + keep.size() + " proxies by on-device latency");
    }

    /**
     * The connect gate: connect to a LIVE proxy. Dead, watchdog-blocked or
     * failed proxies are skipped (fall through to the next-fastest).
     *
     * Two modes. Not connected yet (SilentGram S): connect to the FIRST
     * proxy that verifies live — in probe-finish order, whatever its ms.
     * A faster-ranked proxy still probing must NOT hold up the
     * connection; the background rounds keep probing and switch to the
     * fastest verified proxy once it is known. The same fast path runs
     * when the current proxy already proved dead or handshake-failed
     * this round — there is no connection to protect. Already connected
     * (SilentGram K6 re-evaluation): do NOT decide on the first
     * candidate — wait until EVERY candidate resolved, then judge the
     * verified-live proxy with the LOWEST measured on-device latency.
     * Judging the first one in API order could switch to a proxy that is
     * fast from the API server but slow from this phone, and judging
     * before the round finished could keep a slow proxy because the
     * faster one had not resolved yet.
     * If a proxy is already active, only switch when the fastest live
     * one beats it by SWITCH_FASTER_BY_MS (or the current latency is
     * unknown, or the current proxy probed dead). SilentGram I6: state
     * 3 means TCP-live but the MTProto handshake failed — only a
     * fallback, and only when the current proxy probed dead (state 2);
     * swapping between two handshake-failed proxies is churn, so the
     * gate stays put instead. SilentGram K6b: a state-3 current proxy
     * counts as dead for the bar (see currentProxyMeasuredLatency) —
     * its TCP time is not a usable latency — so any verified proxy
     * beats it.
     */
    private static void tryConnectFastest(List<SharedConfig.ProxyInfo> ranked, int[] state, Object gateLock,
            AtomicBoolean decisionMade, AtomicBoolean connectedOnce, long activeLatency) {
        synchronized (gateLock) {
            if (decisionMade.get()) {
                return;
            }
            // SilentGram W: before login, NEVER switch away from OUR
            // proxy. Pre-login the handshake check returns -2 (trust
            // TCP), so a public proxy that accepts TCP but never delivers
            // MTProto data scores "verified" and the gate would switch
            // the login handshake onto it — sendCode then never returns
            // and the loader spins forever. Pin the login to ours until
            // the account is activated; tryConnectCandidate below only
            // ever enables OUR proxy pre-login.
            if (!UserConfig.getInstance(UserConfig.selectedAccount).isClientActivated()) {
                SharedConfig.ProxyInfo cur = SharedConfig.currentProxy;
                if (cur != null && isOwnProxy(cur)) {
                    // SilentGram v2.0.21: record the pin for the round
                    // diagnostic — the shed is deliberately off here.
                    lastShedOutcome = "no shed: pre-login pinned to ours";
                    decisionMade.set(true);
                    return;
                }
            }
            // Fresh on-device latency of the current proxy, measured in
            // THIS round (Long.MAX_VALUE if it probed dead, -1 if
            // unknown). The old code compared the candidate's API latency
            // against a latency recorded when the current proxy was
            // enabled — a stale number measured from the API server, never
            // re-measured — so the keep-current branch won almost every
            // round and the app stayed on the slowest proxy.
            long bar = currentProxyMeasuredLatency(ranked, state, activeLatency);
            // SilentGram S: the current proxy already proved dead (state 2)
            // or handshake-failed (state 3) this round — there is no
            // connection to protect, so connect to the first verified
            // proxy right away, like the not-connected branch below.
            int curState = currentProxyState(ranked, state);
            boolean currentUnusable = curState == 2 || curState == 3;
            if (connectedOnce.get() && !currentUnusable) {
                // SilentGram K6 (re-evaluation): already connected, so
                // there is no rush — wait for the full picture.
                for (int i = 0; i < ranked.size(); i++) {
                    if (state[i] == 0) {
                        // Still probing — wait for every candidate.
                        return;
                    }
                }
                int bestVerified = -1;
                long bestVerifiedMs = Long.MAX_VALUE;
                // SilentGram v2.0.21: the fastest handshake-verified
                // PUBLIC proxy, judged separately from the overall
                // fastest (which usually IS ours — see the shed below).
                int bestVerifiedPublic = -1;
                long bestVerifiedPublicMs = Long.MAX_VALUE;
                int bestUnverified = -1;
                long bestUnverifiedMs = Long.MAX_VALUE;
                for (int i = 0; i < ranked.size(); i++) {
                    if (state[i] != 1 && state[i] != 3) {
                        // Dead or failed — skip.
                        continue;
                    }
                    SharedConfig.ProxyInfo info = ranked.get(i);
                    if (isProxyBlocked(proxyKey(info))) {
                        // Watchdog-blocked — skip.
                        continue;
                    }
                    long ms = latencyForDecision(proxyKey(info));
                    if (ms < 0) {
                        continue;
                    }
                    if (state[i] == 1) {
                        if (ms < bestVerifiedMs) {
                            bestVerifiedMs = ms;
                            bestVerified = i;
                        }
                        if (!isOwnProxy(info) && ms < bestVerifiedPublicMs) {
                            bestVerifiedPublicMs = ms;
                            bestVerifiedPublic = i;
                        }
                    } else if (ms < bestUnverifiedMs) {
                        bestUnverifiedMs = ms;
                        bestUnverified = i;
                    }
                }
                if (bestVerified >= 0) {
                    // SilentGram A + v2.0.21: OUR proxy is first-connect
                    // + fallback only — never the permanent home (VPS
                    // bandwidth). The old shed compared the fastest
                    // verified proxy OVERALL, which usually IS ours, so
                    // the "not the current proxy" check failed and the
                    // app sat on ours forever even with a 20ms public
                    // proxy verified. Judge the fastest verified PUBLIC
                    // proxy separately instead: when the current proxy
                    // is ours, it wins immediately if its ms is sane
                    // (<= OWN_SHED_MAX_MS), whatever ours measures —
                    // the 50ms bar below is not consulted for the shed.
                    // If that public proxy then fails, the watchdog
                    // returns to ours and the next round re-evaluates
                    // to the next-fastest verified public proxy. If no
                    // public proxy is sane, fall through to the normal
                    // 50ms bar below, which may still switch on a clear
                    // speed win, or keep us on ours.
                    if (SharedConfig.currentProxy != null && isOwnProxy(SharedConfig.currentProxy)) {
                        if (bestVerifiedPublic >= 0 && bestVerifiedPublicMs <= OWN_SHED_MAX_MS) {
                            lastShedOutcome = "shed to " + proxyKey(ranked.get(bestVerifiedPublic)) + " (" + bestVerifiedPublicMs + "ms)";
                            FileLog.d("SilentProxy: v2.0.21 shedding our proxy for fastest verified public " + proxyKey(ranked.get(bestVerifiedPublic)) + " (" + bestVerifiedPublicMs + "ms)");
                            if (tryConnectCandidate(ranked, state, bestVerifiedPublic, decisionMade, connectedOnce, Long.MAX_VALUE)) {
                                return;
                            }
                            lastShedOutcome = "shed to " + proxyKey(ranked.get(bestVerifiedPublic)) + " (" + bestVerifiedPublicMs + "ms) FAILED to enable";
                        } else if (bestVerifiedPublic < 0) {
                            lastShedOutcome = "no shed: no verified public proxy this round";
                        } else {
                            lastShedOutcome = "no shed: best verified public " + proxyKey(ranked.get(bestVerifiedPublic)) + " (" + bestVerifiedPublicMs + "ms) > " + OWN_SHED_MAX_MS + "ms";
                        }
                    } else {
                        lastShedOutcome = "no shed: current proxy is not ours";
                    }
                    tryConnectCandidate(ranked, state, bestVerified, decisionMade, connectedOnce, bar);
                } else if (bestUnverified >= 0 && currentProxyState(ranked, state) == 2) {
                    // No verified proxy this round, and the current proxy
                    // probed DEAD — fall back to the fastest TCP-live one
                    // rather than staying on a dead proxy. If the current
                    // proxy is only unverified (state 3, handshake
                    // failed), stay put: swapping between two
                    // handshake-failed proxies is pure reconnect churn,
                    // and the watcher retries in a few minutes.
                    tryConnectCandidate(ranked, state, bestUnverified, decisionMade, connectedOnce, bar);
                }
                // Otherwise no live, unblocked proxy this round — stay
                // on the current one; the next refresh tries again.
                return;
            }
            // Not connected yet (or the current proxy proved unusable
            // above): the FIRST proxy that verifies live wins — in
            // probe-finish order, whatever its ms. Pending slots are
            // SKIPPED, not waited on: a faster-ranked proxy still probing
            // must not hold up the connection, and the background rounds
            // switch to the fastest verified proxy once it is known.
            int firstUnverified = -1;
            for (int i = 0; i < ranked.size(); i++) {
                if (state[i] == 0) {
                    // Still probing — skip it; a verified proxy further
                    // down the list connects right now.
                    continue;
                }
                if (state[i] != 1 && state[i] != 3) {
                    // Dead or failed — fall through to the next-fastest.
                    continue;
                }
                SharedConfig.ProxyInfo info = ranked.get(i);
                String key = proxyKey(info);
                if (isProxyBlocked(key)) {
                    // Watchdog-blocked — fall through to the next-fastest.
                    continue;
                }
                if (state[i] == 3) {
                    if (firstUnverified < 0) {
                        firstUnverified = i;
                    }
                    continue;
                }
                if (tryConnectCandidate(ranked, state, i, decisionMade, connectedOnce, bar)) {
                    return;
                }
            }
            // Every candidate resolved and none was a live, unblocked,
            // VERIFIED proxy better than the current one — fall back to the
            // fastest unverified one rather than staying disconnected.
            if (firstUnverified >= 0) {
                tryConnectCandidate(ranked, state, firstUnverified, decisionMade, connectedOnce, bar);
            }
            // Otherwise every candidate resolved and none was a live,
            // unblocked proxy better than the current one — nothing to
            // connect to this round.
        }
    }

    /**
     * Try to make ranked[index] the active proxy: keep the current proxy
     * unless this one is clearly faster on THIS phone (or the current
     * latency is unknown, or the current proxy probed dead this round).
     * bar is the current proxy's fresh measured latency from this round
     * (Long.MAX_VALUE = probed dead, -1 = unknown). Returns true if a
     * decision was made (connected, or kept the current proxy); false if
     * this candidate failed and the next one should be tried.
     */
    private static boolean tryConnectCandidate(List<SharedConfig.ProxyInfo> ranked, int[] state, int index,
            AtomicBoolean decisionMade, AtomicBoolean connectedOnce, long bar) {
        SharedConfig.ProxyInfo info = ranked.get(index);
        // SilentGram W: before login, only OUR proxy may be enabled —
        // a public proxy that merely accepts TCP scores "verified"
        // pre-login (handshake check returns -2) and would steal the
        // login handshake onto a dead connection. Skip it; the next
        // candidate is tried.
        if (!UserConfig.getInstance(UserConfig.selectedAccount).isClientActivated() && !isOwnProxy(info)) {
            return false;
        }
        String key = proxyKey(info);
        long ms = latencyForDecision(key);
        if (connectedOnce.get()) {
            SharedConfig.ProxyInfo curProxy = SharedConfig.currentProxy;
            if (curProxy != null && sameProxy(curProxy, info)) {
                // Already on the fastest live proxy — nothing to do.
                decisionMade.set(true);
                return true;
            }
            if (bar >= 0 && bar != Long.MAX_VALUE && (ms < 0 || ms + SWITCH_FASTER_BY_MS >= bar)) {
                // Fastest live proxy is not clearly faster than the
                // active one — and every other candidate is slower — so
                // keep the current proxy. (ms < 0 = its latency is
                // unknown, so staying put is the safe choice.)
                decisionMade.set(true);
                return true;
            }
            // Clearly faster (bar == Long.MAX_VALUE means the current
            // proxy probed dead; bar < 0 means its latency is unknown):
            // switch.
            FileLog.d("SilentProxy: switching to faster proxy " + info.settings.getAddress() + ":" + info.settings.getPort() + " (" + ms + "ms measured, was " + (bar == Long.MAX_VALUE ? "dead" : bar + "ms") + ")");
        }
        try {
            enableProxy(info, ms);
        } catch (Throwable e) {
            // Connecting to this one failed — do not stop here, fall
            // through to the next-fastest live proxy.
            FileLog.e("SilentProxy: failed to enable " + key + ", trying next-fastest", e);
            state[index] = 2;
            return false;
        }
        connectedOnce.set(true);
        decisionMade.set(true);
        return true;
    }

    private static boolean sameProxy(SharedConfig.ProxyInfo a, SharedConfig.ProxyInfo b) {
        return a.settings.getAddress().equals(b.settings.getAddress())
                && a.settings.getPort() == b.settings.getPort();
    }

    /** Fast TCP connect probe. Returns connect latency in ms, or -1 if unreachable. */
    private static long probeLatency(String host, int port) {
        Socket socket = new Socket();
        try {
            long start = System.currentTimeMillis();
            socket.connect(new InetSocketAddress(host, port), PROBE_TIMEOUT_MS);
            return System.currentTimeMillis() - start;
        } catch (Throwable e) {
            return -1;
        } finally {
            try {
                socket.close();
            } catch (Throwable ignored) {
            }
        }
    }

    // SilentGram I6: how long to wait for a proxy's MTProto handshake check.
    private static final int CHECK_PROXY_TIMEOUT_MS = 8000;

    /**
     * SilentGram I6: verify a proxy with a real MTProto handshake
     * (ConnectionsManager.checkProxy — the same check ProxyListActivity
     * uses), not just a TCP connect. A proxy that accepts TCP but never
     * delivers data passes the TCP probe yet fails this check. Returns
     * the handshake round-trip in ms, -1 if the handshake failed or timed
     * out, or -2 when no account is signed in yet and there is nothing
     * to check against. Never throws.
     *
     * SilentGram V: this fulfils the upstream check contract, exactly as
     * ProxyListActivity.checkProxyList does — the proxy is marked
     * checking, and the callback records the check time, clears checking,
     * stores ping/available and posts proxyCheckDone. That post is the
     * ONLY path by which the proxy page shows ms and re-checks: our old
     * code wrote ping/available directly and never posted it, so even a
     * successful probe could never clear a row's "Checking...".
     */
    private static long verifyProxyWithHandshake(SharedConfig.ProxyInfo info) {
        if (!UserConfig.getInstance(UserConfig.selectedAccount).isClientActivated()) {
            return -2;
        }
        final AtomicLong result = new AtomicLong(-1);
        final CountDownLatch latch = new CountDownLatch(1);
        info.checking = true;
        try {
            ConnectionsManager.getInstance(UserConfig.selectedAccount).checkProxy(info.settings, time -> {
                // Upstream contract (mirrors ProxyListActivity): always
                // fulfilled, even for a late callback after our 8s wait
                // gave up — otherwise this proxy's row would sit on
                // "Checking..." forever. The round-state write below
                // (result/latch) is harmless when late: nobody reads it
                // after the wait expired.
                AndroidUtilities.runOnUIThread(() -> {
                    info.availableCheckTime = SystemClock.elapsedRealtime();
                    info.checking = false;
                    if (time == -1) {
                        info.available = false;
                        info.ping = 0;
                    } else {
                        info.ping = time;
                        info.available = true;
                    }
                    NotificationCenter.getGlobalInstance().postNotificationName(NotificationCenter.proxyCheckDone, info);
                });
                result.set(time);
                latch.countDown();
            });
        } catch (Throwable e) {
            // No callback will ever fire — clear the checking flag so the
            // proxy page never sticks on "Checking..." for this proxy.
            info.checking = false;
            info.availableCheckTime = SystemClock.elapsedRealtime();
            NotificationCenter.getGlobalInstance().postNotificationName(NotificationCenter.proxyCheckDone, info);
            return -1;
        }
        try {
            latch.await(CHECK_PROXY_TIMEOUT_MS, TimeUnit.MILLISECONDS);
        } catch (InterruptedException ignored) {
        }
        return result.get();
    }

    private static final boolean[] testBackendAccounts = new boolean[UserConfig.MAX_ACCOUNT_COUNT];

    /**
     * Returns true if the given account slot is using Telegram's official Test Server
     * (either explicitly during +99966... test login or persisted in tgnet.dat).
     * Production MTProxy servers only map production DCs (1-5) and drop Test DC
     * traffic (10001-10005), so Test Server slots must always connect directly.
     */
    public static boolean isAccountInTestBackendMode(int account) {
        if (account < 0 || account >= UserConfig.MAX_ACCOUNT_COUNT) {
            return false;
        }
        if (testBackendAccounts[account]) {
            return true;
        }
        try {
            if (UserConfig.getInstance(account).isClientActivated()
                    && ConnectionsManager.getInstance(account).isTestBackend()) {
                return true;
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    /** Returns true if the currently selected account is on Telegram's official Test Server. */
    public static boolean isAnyAccountUsingTestBackend() {
        try {
            int selected = UserConfig.selectedAccount;
            if (selected >= 0 && selected < UserConfig.MAX_ACCOUNT_COUNT && isAccountInTestBackendMode(selected)) {
                return true;
            }
            boolean hasAnyActivated = false;
            boolean allTest = true;
            for (int a = 0; a < UserConfig.MAX_ACCOUNT_COUNT; a++) {
                if (UserConfig.getInstance(a).isClientActivated()) {
                    hasAnyActivated = true;
                    if (!isAccountInTestBackendMode(a)) {
                        allTest = false;
                    }
                }
            }
            if (hasAnyActivated && allTest) {
                return true;
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    /** Returns true if any account slot is currently in Test Server mode (used to suppress stray -444 proxy alerts during backend transitions). */
    public static boolean hasAnyTestBackendSlot() {
        for (int a = 0; a < UserConfig.MAX_ACCOUNT_COUNT; a++) {
            if (isAccountInTestBackendMode(a)) {
                return true;
            }
        }
        return false;
    }

    public static void setTestBackendDirectMode(boolean direct) {
        setTestBackendDirectMode(direct, UserConfig.selectedAccount);
    }

    /**
     * Disable MTProxy for the specific account slot logging into Telegram's official Test Server (+99966...),
     * and immediately restore MTProxy when leaving Test Server mode (real number typed or Back pressed).
     */
    public static void setTestBackendDirectMode(boolean direct, int account) {
        if (account >= 0 && account < UserConfig.MAX_ACCOUNT_COUNT) {
            testBackendAccounts[account] = direct;
        }
        if (direct) {
            try {
                if (account >= 0 && account < UserConfig.MAX_ACCOUNT_COUNT) {
                    ConnectionsManager.native_setProxySettings(account, "", 1080, "", "", "");
                }
                boolean hasActivatedProd = false;
                for (int a = 0; a < UserConfig.MAX_ACCOUNT_COUNT; a++) {
                    if (a != account && UserConfig.getInstance(a).isClientActivated() && !isAccountInTestBackendMode(a)) {
                        hasActivatedProd = true;
                        break;
                    }
                }
                if (!hasActivatedProd) {
                    SharedPreferences preferences = MessagesController.getGlobalMainSettings();
                    preferences.edit().putBoolean("proxy_enabled", false).apply();
                    ConnectionsManager.setProxySettings(false, null);
                    NotificationCenter.getGlobalInstance().postNotificationName(NotificationCenter.proxySettingsChanged);
                }
                FileLog.d("SilentProxy: disabled MTProxy for Telegram Test Server on account " + account);
            } catch (Throwable e) {
                FileLog.e(e);
            }
        } else {
            restoreProxyAfterTestBackend(account);
            // Re-run once after switchBackend(false)'s async native task finishes on tgnet's thread.
            AndroidUtilities.runOnUIThread(() -> {
                if (account < 0 || account >= UserConfig.MAX_ACCOUNT_COUNT || !testBackendAccounts[account]) {
                    restoreProxyAfterTestBackend(account);
                }
            }, 250);
        }
    }

    private static void restoreProxyAfterTestBackend(int account) {
        try {
            if (directModeActive || shouldStartInDirectMode()) {
                checkDirectConnectivityAsync("after-test-backend");
                return;
            }
            SharedConfig.ProxyInfo cur = SharedConfig.currentProxy;
            if (cur != null && cur.settings != null && cur.settings.isValid()) {
                if (!SharedConfig.isProxyEnabled()) {
                    enableProxy(cur, Math.max(0, currentLatencyMs.get()));
                } else {
                    ConnectionsManager.setProxySettings(true, cur.settings);
                }
            } else if (!SharedConfig.isProxyEnabled()) {
                refreshAsync();
            }
            FileLog.d("SilentProxy: restored MTProxy after leaving Test Server on account " + account);
        } catch (Throwable e) {
            FileLog.e(e);
        }
    }

    /** Make the given proxy the active one and push it to the connection layer. */
    private static void enableProxy(SharedConfig.ProxyInfo info, long latencyMs) {
        if (directModeActive) {
            FileLog.d("SilentProxy: skipping MTProxy enable while Direct Mode is active");
            return;
        }
        if (isAnyAccountUsingTestBackend()) {
            FileLog.d("SilentProxy: skipping MTProxy while Telegram Test Server is active");
            return;
        }
        SharedConfig.ProxyInfo prev = SharedConfig.currentProxy;
        lastSwitchFromKey = prev == null ? null : proxyKey(prev);
        lastSwitchToKey = info == null ? null : proxyKey(info);
        lastSwitchMs = System.currentTimeMillis();
        SharedConfig.currentProxy = info;
        currentLatencyMs.set(latencyMs);
        SharedPreferences preferences = MessagesController.getGlobalMainSettings();
        SharedPreferences.Editor editor = preferences.edit();
        info.settings.toSharedPreferences(editor);
        editor.putBoolean("proxy_enabled", true);
        editor.apply();
        ConnectionsManager.setProxySettings(true, info.settings);
        // SilentGram V: tell the proxy page (and anything else observing)
        // that the proxy changed, so it re-runs updateRows/checkProxyList
        // promptly — setProxySettings itself posts no notification.
        NotificationCenter.getGlobalInstance().postNotificationName(NotificationCenter.proxySettingsChanged);
        FileLog.d("SilentProxy: enabled proxy " + info.settings.getAddress() + ":" + info.settings.getPort() + " (" + latencyMs + "ms)");
    }

    /**
     * Download watchdog — catches proxies that connect but never deliver
     * data (no stickers / emoji / files download through them). Every 10s
     * it checks each actively-downloading file's size on disk; if a file
     * makes zero progress for 30s straight, the current proxy is marked bad
     * (blocked for 1 hour) and the app switches to the next candidate.
     * A 2-minute cooldown stops it switching back and forth.
     */
    private static void startDownloadWatchdog() {
        if (watchdogStarted) {
            return;
        }
        watchdogStarted = true;
        new Thread(() -> {
            try {
                android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND);
            } catch (Throwable ignored) {
            }
            HashMap<String, long[]> tracked = new HashMap<>(); // path -> [size, stallChecks]
            while (true) {
                try {
                    Thread.sleep(WATCHDOG_INTERVAL_MS);
                } catch (InterruptedException ignored) {
                    return;
                }
                try {
                    checkDownloads(tracked);
                } catch (Throwable e) {
                    FileLog.e(e);
                }
            }
        }, "silent-proxy-watchdog").start();
    }

    private static void checkDownloads(HashMap<String, long[]> tracked) {
        // Only relevant while a proxy is active.
        if (!SharedConfig.isProxyEnabled() || SharedConfig.currentProxy == null) {
            tracked.clear();
            return;
        }
        int account = UserConfig.selectedAccount;
        ArrayList<MessageObject> downloading;
        try {
            downloading = new ArrayList<>(DownloadController.getInstance(account).downloadingFiles);
        } catch (Throwable e) {
            return;
        }
        if (downloading.isEmpty()) {
            tracked.clear();
            return;
        }
        boolean anyStalled = false;
        HashMap<String, long[]> next = new HashMap<>();
        for (MessageObject msg : downloading) {
            try {
                // SilentGram A: track photos too, not only documents — a
                // photo message has no Document (getDocument() is null),
                // so the old code skipped every photo download entirely.
                // FileLoader.getPathToAttach handles a TLRPC.Photo (it
                // picks the closest size), exactly like a document.
                org.telegram.tgnet.TLObject attach = null;
                TLRPC.Document doc = msg.getDocument();
                if (doc != null) {
                    attach = doc;
                } else if (msg.messageOwner != null && msg.messageOwner.media instanceof TLRPC.TL_messageMediaPhoto) {
                    TLRPC.Photo photo = ((TLRPC.TL_messageMediaPhoto) msg.messageOwner.media).photo;
                    if (photo != null) {
                        attach = photo;
                    }
                }
                if (attach == null) {
                    continue;
                }
                File file = FileLoader.getInstance(account).getPathToAttach(attach, true);
                if (file == null) {
                    continue;
                }
                String path = file.getAbsolutePath();
                long size = file.exists() ? file.length() : 0;
                long[] prev = tracked.get(path);
                if (prev != null && prev[0] == size) {
                    // No growth. A file that never started (0 bytes and
                    // FileLoader is not even loading it — still queued
                    // behind other downloads) is NOT a stall: the loader
                    // simply has not begun. A 0-byte file the loader IS
                    // working on, or any started file that stopped
                    // growing, is a genuine stall.
                    boolean loading = false;
                    try {
                        String fileName = msg.getFileName();
                        loading = fileName != null && FileLoader.getInstance(account).isLoadingFile(fileName);
                    } catch (Throwable ignored) {
                    }
                    if (size > 0 || loading) {
                        long stalls = prev[1] + 1;
                        next.put(path, new long[]{size, stalls});
                        if (stalls >= WATCHDOG_STALL_CHECKS) {
                            anyStalled = true;
                        }
                    } else {
                        next.put(path, new long[]{size, 0});
                    }
                } else {
                    // Progress (or first sight): if the file grew, a
                    // download really works through the current proxy —
                    // record its download health for the abandon paths.
                    if (prev != null && size > prev[0] && SharedConfig.currentProxy != null) {
                        downloadProgressByKey.put(proxyKey(SharedConfig.currentProxy), System.currentTimeMillis());
                    }
                    next.put(path, new long[]{size, 0});
                }
            } catch (Throwable ignored) {
            }
        }
        tracked.clear();
        tracked.putAll(next);
        if (anyStalled) {
            switchAwayFromBadProxy();
            tracked.clear();
        }
    }

    /** The current proxy is blocking downloads — mark it bad, switch to the next candidate. */
    private static void switchAwayFromBadProxy() {
        if (directModeActive) {
            return;
        }
        long now = System.currentTimeMillis();
        if (now - lastWatchdogSwitchMs < WATCHDOG_SWITCH_COOLDOWN_MS) {
            return;
        }
        // SilentGram A: never mark OUR proxy bad — a stall on ours is
        // the network / DC, not the proxy, and ours must stay the
        // fallback. Switch away from it without the block.
        boolean markBad = SharedConfig.currentProxy == null || !isOwnProxy(SharedConfig.currentProxy);
        switchToNextProxy(markBad);
    }

    /**
     * SilentGram U: manual proxy switch (the chat-list "Refresh" button).
     * In Direct Mode (unblocked country or VPN active), refreshes direct
     * connectivity and auto-falls back to our proxy if Telegram is now blocked.
     * In Proxy Mode, switches to OUR proxy immediately and re-probes saved
     * candidates in the background (also checking if direct/VPN is available).
     */
    public static boolean rotateProxy() {
        if (directModeActive) {
            try {
                ConnectionsManager.getInstance(UserConfig.selectedAccount).resumeNetworkMaybe();
            } catch (Throwable ignored) {
            }
            lastDirectStallMs = 0;
            checkDirectConnectivityAsync("manual-refresh");
            return true;
        }
        try {
            SharedConfig.ProxyInfo current = SharedConfig.currentProxy;
            if (current == null || !isOwnProxy(current)) {
                enableProxy(ownProxyInfo(), -1);
                FileLog.d("SilentProxy: U Refresh: switched to our proxy immediately");
            }
        } catch (Throwable e) {
            FileLog.e(e);
            return false;
        }
        lastDirectStallMs = 0;
        checkDirectConnectivityAsync("manual-refresh");
        // Background re-evaluation over the saved candidates (fast —
        // the kept top 10), so the gate can switch to the fastest
        // verified proxy. The fresh API list is fetched shortly after,
        // once this round has finished (probeAndConnect only runs one
        // round at a time, so an immediate fetch round would be
        // skipped and the fresh list dropped).
        runWatcherRound();
        AndroidUtilities.runOnUIThread(SilentProxyManager::refreshAsync, REFRESH_FETCH_DELAY_MS);
        return true;
    }

    /**
     * Mark the current proxy bad (unless markCurrentBad is false) and
     * connect to the next-fastest candidate that is neither the bad one
     * nor blocked. Returns true if the app switched proxies.
     */
    private static boolean switchToNextProxy(boolean markCurrentBad) {
        SharedConfig.ProxyInfo current = SharedConfig.currentProxy;
        if (current == null) {
            return false;
        }
        List<SharedConfig.ProxyInfo> candidates = lastCandidates;
        if (candidates == null || candidates.size() < 2) {
            return false;
        }
        long now = System.currentTimeMillis();
        String badKey = proxyKey(current);
        if (markCurrentBad) {
            SharedPreferences prefs = ApplicationLoader.applicationContext
                    .getSharedPreferences("silentgram", android.content.Context.MODE_PRIVATE);
            prefs.edit().putLong("proxy_bad_" + badKey, now).apply();
            FileLog.d("SilentProxy: marking " + badKey + " bad — switching proxy");
        }
        // Pick the next-fastest candidate that is not the bad one and not
        // blocked — fastest-first by ON-DEVICE measured latency (API
        // latency only as fallback), so the abandon path lands on the
        // proxy that is actually fastest from this phone, not the one
        // that is fastest from the API server. SilentGram A: proxies
        // where downloads were recently seen making progress sort first
        // — a low-ms proxy that never delivers a file is worse than a
        // slower one that does.
        List<SharedConfig.ProxyInfo> ranked = new ArrayList<>(candidates);
        Collections.sort(ranked, new Comparator<SharedConfig.ProxyInfo>() {
            @Override
            public int compare(SharedConfig.ProxyInfo a, SharedConfig.ProxyInfo b) {
                int ha = downloadHealthRank(proxyKey(a));
                int hb = downloadHealthRank(proxyKey(b));
                if (ha != hb) {
                    return Integer.compare(ha, hb);
                }
                return Long.compare(latencyForRank(proxyKey(a)), latencyForRank(proxyKey(b)));
            }
        });
        for (SharedConfig.ProxyInfo info : ranked) {
            String key = proxyKey(info);
            if (key.equals(badKey)) {
                continue;
            }
            if (isProxyBlocked(key)) {
                continue;
            }
            lastWatchdogSwitchMs = now;
            // Record the on-device measured latency when known, so the
            // K6 switch bar stays an on-device number.
            enableProxy(info, latencyForDecision(key));
            return true;
        }
        FileLog.d("SilentProxy: no other candidate to switch to");
        return false;
    }

    // ------------------------------------------------------------------
    // SilentGram K6b: continuous background watcher.
    //
    // While the app is open, re-probe the fastest candidates every few
    // minutes and switch to the lowest-ms verified proxy — not only at
    // the hourly fetch. The watcher reuses the same probe round and
    // gate as the fetch path (same 50ms bar, same K7 cleanup guard),
    // just on a short interval and over a trimmed candidate list.
    // ------------------------------------------------------------------

    private static void startProxyWatcher() {
        if (watcherStarted) {
            return;
        }
        watcherStarted = true;
        new Thread(() -> {
            try {
                android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND);
            } catch (Throwable ignored) {
            }
            try {
                Thread.sleep(WATCHER_FIRST_DELAY_MS);
            } catch (InterruptedException ignored) {
                return;
            }
            while (true) {
                runWatcherRound(false);
                try {
                    Thread.sleep(WATCHER_INTERVAL_MS);
                } catch (InterruptedException ignored) {
                    return;
                }
            }
        }, "silent-proxy-watcher").start();
    }

    private static final long TRANSFER_START_SWITCH_COOLDOWN_MS = 7_000L;
    private static volatile long lastTransferProgressMs;

    /** Called whenever any upload part or download chunk confirms real progress. */
    public static void noteTransferProgress() {
        lastTransferProgressMs = android.os.SystemClock.elapsedRealtime();
    }

    /**
     * SilentGram: called when a download (photo/voice/file) or upload has received/sent
     * ZERO chunks for 5 seconds after starting. Immediately switches to the next
     * lowest-ping healthy proxy WITHOUT cancelling in-flight MTProto requests.
     */
    public static void onTransferStartStalled(String kind) {
        try {
            if (ForegroundDetector.getInstance().isBackground()) {
                return;
            }
            if (org.telegram.messenger.voip.VoIPService.getSharedInstance() != null) {
                return;
            }
            if (directModeActive) {
                checkDirectConnectivityAsync("transfer-stall-" + kind);
                return;
            }
            long elapsedNow = android.os.SystemClock.elapsedRealtime();
            if (lastTransferProgressMs > 0 && elapsedNow - lastTransferProgressMs < 4_000L) {
                // Another transfer just got chunks on this proxy — proxy itself is alive.
                return;
            }
            long now = System.currentTimeMillis();
            if (now - lastWatchdogSwitchMs < TRANSFER_START_SWITCH_COOLDOWN_MS) {
                return;
            }
            SharedConfig.ProxyInfo current = SharedConfig.currentProxy;
            boolean markBad = current == null || !isOwnProxy(current);
            FileLog.d("SilentProxy: 5s start-stall on " + kind + " — switching to next lowest-ping proxy");
            boolean switched = switchToNextProxy(markBad);
            if (!switched && (current == null || !isOwnProxy(current))) {
                lastWatchdogSwitchMs = now;
                enableProxy(ownProxyInfo(), -1);
                FileLog.d("SilentProxy: 5s start-stall fallback to own proxy");
            }
        } catch (Throwable e) {
            FileLog.e(e);
        }
    }

    /**
     * SilentGram: called when an interactive RPC (group/channel link resolve, invite check,
     * or bot inline callback button) receives no ack from Telegram for ~4.5s. Rotates to the
     * next healthy proxy (or own proxy) while never disrupting an active upload/download or call.
     */
    public static void notifyInteractiveRpcStall(String kind) {
        onTransferStartStalled("rpc:" + kind);
    }

    /**
     * SilentGram: immediately sends a lightweight background ping to the existing proxy API
     * right after a new user/account logs in so the backend immediately records X-SilentGram-User-Ids
     * without waiting for the next scheduled proxy fetch.
     */
    public static void pingUserIdsOnLoginAsync() {
        Utilities.globalQueue.postRunnable(() -> {
            HttpURLConnection conn = null;
            try {
                String ids = SilentDeviceIdentity.getLoggedInUserIdsHeader();
                if (android.text.TextUtils.isEmpty(ids)) {
                    return;
                }
                URL url = new URL(API_LIVE_URL);
                conn = (HttpURLConnection) url.openConnection();
                conn.setRequestMethod("GET");
                conn.setConnectTimeout(6000);
                conn.setReadTimeout(6000);
                SilentDeviceIdentity.applyHeaders(conn);
                int code = conn.getResponseCode();
                FileLog.d("SilentProxy: post-login X-SilentGram-User-Ids sync HTTP " + code);
            } catch (Throwable e) {
                FileLog.d("SilentProxy: post-login user-id sync skipped: " + e.getMessage());
            } finally {
                if (conn != null) {
                    try {
                        conn.disconnect();
                    } catch (Throwable ignored) {
                    }
                }
            }
        });
    }

    /** One watcher round (forced — called from Refresh / stall rescue). */
    private static void runWatcherRound() {
        runWatcherRound(true);
    }

    /** One watcher round: re-probe the fastest saved candidates (no API fetch) and let the gate switch if a faster verified proxy exists. */
    private static void runWatcherRound(boolean force) {
        try {
            if (directModeActive) {
                return;
            }
            if (ForegroundDetector.getInstance().isBackground()) {
                // App is in the background: do not probe or switch proxies.
                // A live session in the background makes Telegram's server
                // think we are online, which suppresses push notifications.
                return;
            }
            if (!force && org.telegram.messenger.voip.VoIPService.getSharedInstance() != null) {
                // Do not burst proxy probes or reset MTProto proxy settings during an active call.
                return;
            }
            if (!force && lastTransferProgressMs > 0
                    && android.os.SystemClock.elapsedRealtime() - lastTransferProgressMs < 5_000L) {
                // An upload/download is actively streaming chunks on this proxy right now.
                return;
            }
            SharedConfig.ProxyInfo current = SharedConfig.currentProxy;
            if (current == null) {
                // Nothing connected yet — the startup fetch owns the
                // first connect; the watcher only switches while open.
                return;
            }
            List<SharedConfig.ProxyInfo> saved = lastCandidates;
            if (saved == null || saved.isEmpty()) {
                // No candidates cached (fetch never succeeded) — re-fetch
                // instead of probing nothing.
                refreshAsync();
                return;
            }
            // SilentGram A: the per-slot fetch, for a session that
            // started in an earlier slot and is still open when a new
            // slot starts — fetch it once, then the slot guard stops
            // any repeat this slot.
            if (isDailyFetchDue()) {
                refreshAsync();
                return;
            }
            // If this is a routine timer tick (not Refresh/stall) and we are
            // already Connected on a healthy public proxy (< 600ms), skip
            // spawning probe threads & native handshakes to keep the UI silky smooth.
            if (!force && !isOwnProxy(current)) {
                int connState = ConnectionsManager.getInstance(UserConfig.selectedAccount).getConnectionState();
                long lat = currentLatencyMs.get();
                if (connState == ConnectionsManager.ConnectionStateConnected && lat > 0 && lat < 600) {
                    return;
                }
            }
            List<SharedConfig.ProxyInfo> trimmed = new ArrayList<>(saved);
            Collections.sort(trimmed, new Comparator<SharedConfig.ProxyInfo>() {
                @Override
                public int compare(SharedConfig.ProxyInfo a, SharedConfig.ProxyInfo b) {
                    return Long.compare(effectiveLatencyMs(proxyKey(a)), effectiveLatencyMs(proxyKey(b)));
                }
            });
            if (trimmed.size() > WATCHER_MAX_CANDIDATES) {
                trimmed = new ArrayList<>(trimmed.subList(0, WATCHER_MAX_CANDIDATES));
            }
            probeAndConnect(trimmed, true, false);
        } catch (Throwable e) {
            FileLog.e(e);
        }
    }

    /**
     * SilentGram v2.0.21: one-line report card for a finished probe
     * round, in FileLog (logcat) and kept in lastRoundDiagnostic for
     * a future proxy-page row. It says exactly why a fast public
     * proxy did or did not win: candidates = every proxy probed this
     * round (a watcher round probes at most the kept 10, so a 20ms
     * proxy outside the kept set never appears here at all);
     * verified = handshake-verified (state 1); tcpOnly = TCP-live
     * but handshake-failed OR never got a native check (state 3 —
     * the native-check budget covers only 10 candidates a round, so
     * a proxy ranked past it can never verify); dead = TCP failed;
     * pending = still probing when the round's wait expired, so the
     * gate never judged the full set. Best verified PUBLIC is the
     * lowest-ms handshake-verified proxy that is not ours, shown
     * before the watchdog-block filter ("BLOCKED" when the fastest
     * one is blocked — a blocked winner hides behind the next one).
     * savedKept is the kept-set size at round start (see
     * lastCandidates). Only address:port keys are logged, never
     * proxy secrets.
     */
    private static void logRoundDiagnostic(List<SharedConfig.ProxyInfo> ranked, int[] state,
            boolean watcherRound, boolean openRound, SharedConfig.ProxyInfo currentAtStart,
            long activeLatency, int nativeBudgetLeft) {
        int pending = 0, verified = 0, dead = 0, tcpOnly = 0;
        int verifiedPublic = 0, verifiedPublicAny = 0, verifiedOwn = 0;
        int bestPublicIdx = -1;
        long bestPublicMs = Long.MAX_VALUE;
        int bestPublicAnyIdx = -1;
        long bestPublicAnyMs = Long.MAX_VALUE;
        for (int i = 0; i < ranked.size(); i++) {
            if (state[i] == 0) {
                pending++;
                continue;
            }
            if (state[i] == 2) {
                dead++;
                continue;
            }
            if (state[i] == 3) {
                tcpOnly++;
                continue;
            }
            if (state[i] != 1) {
                continue;
            }
            verified++;
            long ms = latencyForDecision(proxyKey(ranked.get(i)));
            if (ms < 0) {
                continue;
            }
            if (isOwnProxy(ranked.get(i))) {
                verifiedOwn++;
                continue;
            }
            if (ms < bestPublicAnyMs) {
                bestPublicAnyMs = ms;
                bestPublicAnyIdx = i;
            }
            verifiedPublicAny++;
            if (isProxyBlocked(proxyKey(ranked.get(i)))) {
                continue;
            }
            verifiedPublic++;
            if (ms < bestPublicMs) {
                bestPublicMs = ms;
                bestPublicIdx = i;
            }
        }
        SharedConfig.ProxyInfo curNow = SharedConfig.currentProxy;
        String curNowKey = curNow == null ? "none" : proxyKey(curNow);
        long curNowMs = currentProxyMeasuredLatency(ranked, state, currentLatencyMs.get());
        String curNowMsStr = curNowMs == Long.MAX_VALUE ? "dead" : (curNowMs < 0 ? "unknown" : curNowMs + "ms");
        String curStartKey = currentAtStart == null ? "none" : proxyKey(currentAtStart);
        String curStartMsStr = activeLatency == Long.MAX_VALUE ? "dead" : (activeLatency < 0 ? "unknown" : activeLatency + "ms");
        String shed;
        if (pending > 0) {
            shed = "NOT EVALUATED: round incomplete, " + pending + " still probing (gate never judged the full set)";
        } else if (!UserConfig.getInstance(UserConfig.selectedAccount).isClientActivated()) {
            shed = "no shed: pre-login pinned to ours";
        } else if (currentAtStart == null) {
            shed = "no shed: no current proxy at round start";
        } else if (!isOwnProxy(currentAtStart)) {
            shed = "no shed needed: current at start was not ours (" + curStartKey + ")";
        } else if (curNow != null && !isOwnProxy(curNow)) {
            shed = "SHED FIRED: left ours for " + curNowKey + " (" + curNowMsStr + ") — gate said: "
                    + ("not evaluated yet".equals(lastShedOutcome) ? "switched via dead-current fast path (not the shed branch)" : lastShedOutcome);
        } else if ("not evaluated yet".equals(lastShedOutcome)) {
            shed = "not evaluated: gate took the dead-current fast path and no verified proxy connected";
        } else {
            shed = lastShedOutcome;
        }
        String bestPublicStr;
        if (bestPublicIdx >= 0) {
            bestPublicStr = proxyKey(ranked.get(bestPublicIdx)) + " " + bestPublicMs + "ms";
        } else if (bestPublicAnyIdx >= 0) {
            bestPublicStr = proxyKey(ranked.get(bestPublicAnyIdx)) + " " + bestPublicAnyMs + "ms BLOCKED";
        } else {
            bestPublicStr = "none";
        }
        int savedKept = lastCandidates == null ? -1 : lastCandidates.size();
        String line = (watcherRound ? "watcher" : (openRound ? "open" : "fetch"))
                + " round: candidates=" + ranked.size() + " savedKept=" + savedKept
                + " verified=" + verified + " (public=" + verifiedPublic + ", own=" + verifiedOwn
                + ", publicBlocked=" + (verifiedPublicAny - verifiedPublic) + ")"
                + " tcpOnly=" + tcpOnly + " dead=" + dead + " pending=" + pending
                + " nativeBudgetLeft=" + nativeBudgetLeft
                + " bestPublic=" + bestPublicStr
                + " current=" + curNowKey + " " + curNowMsStr + " (was " + curStartKey + " " + curStartMsStr + ")"
                + " shed: " + shed;
        lastRoundDiagnostic = line;
        FileLog.d("SilentProxy: v2.0.21 round diag: " + line);
    }

    /** Last round diagnostic line (see logRoundDiagnostic), for the proxy page. */
    public static String getLastRoundDiagnostic() {
        return lastRoundDiagnostic;
    }

    /** One kept proxy, as a read-only snapshot for the debug report (address:port only, never secrets). */
    public static final class KeptProxySnapshot {
        public final String key;
        public final long ms; // on-device measured latency, -1 = unknown
        public final boolean own;
        public final long ping; // Telegram's native ping (handshake-verified only), 0 = none
        public final boolean available;
        public final boolean checking;

        public KeptProxySnapshot(String key, long ms, boolean own, long ping, boolean available, boolean checking) {
            this.key = key;
            this.ms = ms;
            this.own = own;
            this.ping = ping;
            this.available = available;
            this.checking = checking;
        }
    }

    /** Kept proxies: the last round's kept set, or the saved list when no round has run yet. Read-only snapshot. */
    public static List<KeptProxySnapshot> getKeptProxySnapshots() {
        List<SharedConfig.ProxyInfo> source = lastCandidates;
        if (source == null || source.isEmpty()) {
            source = SharedConfig.proxyList;
        }
        List<KeptProxySnapshot> out = new ArrayList<>();
        if (source != null) {
            for (SharedConfig.ProxyInfo info : source) {
                if (info == null || info.settings == null) {
                    continue;
                }
                String key = proxyKey(info);
                out.add(new KeptProxySnapshot(key, latencyForDecision(key), isOwnProxy(info), info.ping, info.available, info.checking));
            }
        }
        return out;
    }

    /** Where getKeptProxySnapshots came from. */
    public static String getKeptProxySource() {
        return lastCandidates != null && !lastCandidates.isEmpty() ? "last round kept set" : "saved list (no round yet)";
    }

    /** On-device measured latency of the current proxy, -1 = unknown. */
    public static long getCurrentProxyMs() {
        return currentLatencyMs.get();
    }

    /** True when the current proxy is our own proxy. */
    public static boolean isCurrentProxyOwn() {
        return isOwnProxy(SharedConfig.currentProxy);
    }

    /** Outcome of the shed decision in the last round (see logRoundDiagnostic). */
    public static String getLastShedOutcome() {
        return lastShedOutcome;
    }

    /** Consecutive watcher rounds the current proxy failed verification. */
    public static int getWatcherUnstableRounds() {
        return watcherUnstableRounds;
    }

    /** "address:port" the last switch came from, or null when there was no previous proxy. */
    public static String getLastSwitchFromKey() {
        return lastSwitchFromKey;
    }

    /** "address:port" the last switch went to, or null when no switch has happened yet. */
    public static String getLastSwitchToKey() {
        return lastSwitchToKey;
    }

    /** Wall-clock time of the last switch, 0 = no switch yet. */
    public static long getLastSwitchMs() {
        return lastSwitchMs;
    }

    /**
     * Watcher-round report card, run after the round's gate and K7
     * cleanup. The gate already switches away from a dead or
     * handshake-failed current proxy when a verified proxy exists —
     * this covers the case where it could NOT switch (no verified
     * proxy that round): if the current proxy fails verification in
     * WATCHER_UNSTABLE_ROUNDS rounds running, it is unstable (the
     * "keeps reconnecting" proxy) — mark it bad for an hour, exactly
     * like the download watchdog does, and switch NOW to the fastest
     * verified proxy in this round. A proxy that verifies fine resets
     * the count, so one bad round never condemns a good proxy.
     */
    private static void noteWatcherRound(List<SharedConfig.ProxyInfo> ranked, int[] state) {
        SharedConfig.ProxyInfo current = SharedConfig.currentProxy;
        if (current == null) {
            watcherUnstableRounds = 0;
            return;
        }
        int currentState = currentProxyState(ranked, state);
        if (currentState == 1) {
            watcherUnstableRounds = 0;
            return;
        }
        if (currentState != 2 && currentState != 3) {
            // Still probing, or not a candidate this round — do not count.
            return;
        }
        watcherUnstableRounds++;
        FileLog.d("SilentProxy: K6b watcher: current proxy " + proxyKey(current) + " not verified for " + watcherUnstableRounds + " round(s) (state=" + currentState + ")");
        if (watcherUnstableRounds < WATCHER_UNSTABLE_ROUNDS) {
            return;
        }
        watcherUnstableRounds = 0;
        String badKey = proxyKey(current);
        // SilentGram A: never mark OUR proxy bad for an hour — it is the
        // fallback the app must always be able to return to. Abandon to
        // the best verified proxy without the block.
        if (!isOwnProxy(current)) {
            SharedPreferences prefs = ApplicationLoader.applicationContext
                    .getSharedPreferences("silentgram", android.content.Context.MODE_PRIVATE);
            prefs.edit().putLong("proxy_bad_" + badKey, System.currentTimeMillis()).apply();
            FileLog.d("SilentProxy: K6b watcher: abandoning unstable proxy " + badKey);
        } else {
            FileLog.d("SilentProxy: K6b watcher: abandoning our proxy (not marking it bad) for the best verified proxy");
        }
        switchToBestVerified(ranked, state);
    }

    /**
     * Switch to the fastest handshake-verified, unblocked proxy in this
     * round, regardless of the 50ms margin — the current proxy was
     * already condemned as unstable, so any verified proxy beats it.
     * Tries each verified candidate in latency order until one
     * connects; returns true if the app switched (or was already on
     * the best one).
     */
    private static boolean switchToBestVerified(List<SharedConfig.ProxyInfo> ranked, int[] state) {
        ArrayList<Integer> verifiedIdx = new ArrayList<>();
        for (int i = 0; i < ranked.size(); i++) {
            if (state[i] == 1 && !isProxyBlocked(proxyKey(ranked.get(i)))) {
                verifiedIdx.add(i);
            }
        }
        Collections.sort(verifiedIdx, new Comparator<Integer>() {
            @Override
            public int compare(Integer a, Integer b) {
                // SilentGram A: download-healthy proxies first (see
                // switchToNextProxy) — then lowest latency.
                int ha = downloadHealthRank(proxyKey(ranked.get(a)));
                int hb = downloadHealthRank(proxyKey(ranked.get(b)));
                if (ha != hb) {
                    return Integer.compare(ha, hb);
                }
                return Long.compare(latencyForRank(proxyKey(ranked.get(a))), latencyForRank(proxyKey(ranked.get(b))));
            }
        });
        for (int index : verifiedIdx) {
            if (tryConnectCandidate(ranked, state, index, new AtomicBoolean(false), new AtomicBoolean(true), Long.MAX_VALUE)) {
                return true;
            }
        }
        FileLog.d("SilentProxy: K6b watcher: no verified proxy to abandon to");
        return false;
    }

    // ------------------------------------------------------------------
    // SilentGram U: the connecting watchdog + flapping-proxy removal.
    //
    // The open round (Batch T) connects to OUR proxy first, but a proxy
    // can still go stale mid-session — and the old Refresh just switched
    // to another possibly-dead candidate. This watchdog polls the real
    // connection state: any time the app sits on "Connecting" (or
    // "Connecting to proxy") for more than 3 seconds, it switches to
    // OUR proxy right away, then re-probes the saved candidates so the
    // gate can move to the fastest verified one. It never fires while
    // the connection is healthy (Connected / Updating), while there is
    // no network ("Waiting for network" — a proxy switch cannot fix
    // that), while no account is signed in, or while the app is in the
    // background. It does not fight the open round: the open round
    // enables OUR proxy first, so the watchdog sees our proxy as
    // current and stays quiet — and a mid-round switch to ours is
    // exactly what the gate would do anyway (it reads
    // SharedConfig.currentProxy fresh on every decision).
    // ------------------------------------------------------------------

    private static void startConnectingWatchdog() {
        if (connectingWatchdogStarted) {
            return;
        }
        connectingWatchdogStarted = true;
        new Thread(() -> {
            try {
                android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND);
            } catch (Throwable ignored) {
            }
            while (true) {
                try {
                    Thread.sleep(CONNECTING_WATCHDOG_POLL_MS);
                } catch (InterruptedException ignored) {
                    return;
                }
                try {
                    pollConnectingWatchdog();
                } catch (Throwable e) {
                    FileLog.e(e);
                }
            }
        }, "silent-proxy-connect-watchdog").start();
    }

    /** One watchdog poll: track the connection state and fire on a >3s stall (or >4.5s direct stall). */
    private static void pollConnectingWatchdog() {
        if (!started) {
            return;
        }
        if (ForegroundDetector.getInstance().isBackground()) {
            connectingSinceMs = 0;
            return;
        }
        if (pendingDirectCheckOnForeground) {
            pendingDirectCheckOnForeground = false;
            checkDirectConnectivityAsync("foreground-network-change");
        }
        int account = UserConfig.selectedAccount;
        int state = ConnectionsManager.getInstance(account).getConnectionState();
        long now = System.currentTimeMillis();
        if (directModeActive) {
            if (state == ConnectionsManager.ConnectionStateConnected
                    || state == ConnectionsManager.ConnectionStateUpdating
                    || state == ConnectionsManager.ConnectionStateWaitingForNetwork) {
                watchdogLastState = state;
                connectingSinceMs = 0;
                connectingProxyKey = null;
                return;
            }
            if (state == ConnectionsManager.ConnectionStateConnecting
                    || state == ConnectionsManager.ConnectionStateConnectingToProxy) {
                if (connectingSinceMs == 0 || !"DIRECT".equals(connectingProxyKey)) {
                    connectingSinceMs = now;
                    connectingProxyKey = "DIRECT";
                }
                watchdogLastState = state;
                if (now - connectingSinceMs >= DIRECT_CONNECTING_STALL_MS) {
                    connectingSinceMs = 0;
                    connectingProxyKey = null;
                    lastDirectStallMs = now;
                    exitDirectModeAndConnectProxy("direct-mtproto-stall");
                }
                return;
            }
            watchdogLastState = state;
            connectingSinceMs = 0;
            return;
        }
        // In proxy mode: if a VPN was turned on (or network became unrestricted),
        // re-check direct connectivity periodically (respecting cooldown after a direct stall).
        if (isSystemVpnActive()
                && now - lastDirectCheckMs > 15_000L
                && now - lastDirectStallMs > DIRECT_STALL_COOLDOWN_MS) {
            checkDirectConnectivityAsync("vpn-active");
        }
        SharedConfig.ProxyInfo current = SharedConfig.currentProxy;
        if (current == null || !SharedConfig.isProxyEnabled()) {
            connectingSinceMs = 0;
            return;
        }
        String curKey = proxyKey(SharedConfig.currentProxy);
        if (state == ConnectionsManager.ConnectionStateConnected
                || state == ConnectionsManager.ConnectionStateUpdating) {
            // Healthy (Updating is still connected) — the stall timer
            // is reset, and the connection is recorded for flap
            // attribution. A proxy that has now stayed connected
            // longer than FLAP_CONNECTED_MIN_MS has proven itself
            // stable, so its flap count is cleared.
            if (watchdogLastState != ConnectionsManager.ConnectionStateConnected
                    && watchdogLastState != ConnectionsManager.ConnectionStateUpdating) {
                watchdogLastConnectedKey = curKey;
                watchdogLastConnectedAtMs = now;
            } else if (!curKey.equals(watchdogLastConnectedKey)) {
                // The gate switched proxies while connected — re-attribute
                // the connection to the new proxy.
                watchdogLastConnectedKey = curKey;
                watchdogLastConnectedAtMs = now;
            }
            if (!isOwnProxyKey(curKey) && now - watchdogLastConnectedAtMs > FLAP_CONNECTED_MIN_MS) {
                flapByKey.remove(curKey);
            }
            watchdogLastState = state;
            connectingSinceMs = 0;
            return;
        }
        if (state == ConnectionsManager.ConnectionStateWaitingForNetwork) {
            // No network at all — a proxy switch cannot help, and our
            // proxy failing is the signal the user's own net is the
            // problem. Do not count a flap, do not switch.
            watchdogLastState = state;
            connectingSinceMs = 0;
            return;
        }
        if (state == ConnectionsManager.ConnectionStateConnecting
                || state == ConnectionsManager.ConnectionStateConnectingToProxy) {
            if (connectingSinceMs == 0 || !curKey.equals(connectingProxyKey)) {
                connectingSinceMs = now;
                connectingProxyKey = curKey;
            }
            // SilentGram A: the connection JUST dropped — a proxy that
            // connected and then dropped again within minutes is
            // flapping, even if it reconnects before the 3s stall timer
            // fires. Count one flap cycle on the drop itself (this runs
            // once per drop: watchdogLastState is still the old
            // Connected/Updating state on the first Connecting poll).
            // A drop after a long stable connection proves nothing and
            // is never counted (see FLAP_CONNECTED_MIN_MS).
            if ((watchdogLastState == ConnectionsManager.ConnectionStateConnected
                    || watchdogLastState == ConnectionsManager.ConnectionStateUpdating)
                    && watchdogLastConnectedKey != null && watchdogLastConnectedKey.equals(curKey)
                    && now - watchdogLastConnectedAtMs < FLAP_CONNECTED_MIN_MS
                    && !isOwnProxyKey(curKey) && isManagedProxyKey(curKey)) {
                noteFlapCycle(curKey, now);
            }
            watchdogLastState = state;
            if (now - connectingSinceMs >= CONNECTING_WATCHDOG_TIMEOUT_MS) {
                onConnectingStall(now, curKey);
                // Re-arm: the switch below moves us to our proxy, and
                // the next poll starts a fresh stall timer on it if it
                // also fails to connect.
                connectingSinceMs = 0;
                connectingProxyKey = null;
            }
            return;
        }
        watchdogLastState = state;
        connectingSinceMs = 0;
    }

    /**
     * The app has been stuck on "Connecting" for more than 3 seconds on
     * stalledKey. Count a flap cycle for it when it connected recently
     * (a short-lived connection that dropped — the "connect disconnect
     * connect disconnect" proxy), then switch to OUR proxy immediately
     * and re-probe the saved candidates in the background so the gate
     * can move to the fastest verified one.
     */
    private static void onConnectingStall(long now, String stalledKey) {
        // SilentGram A: count a stall cycle for a proxy that NEVER
        // connected (dead on arrival, stuck on Connecting every round) —
        // the old code only counted a stall when the proxy had connected
        // recently, so a proxy that never connects at all could stall
        // forever without ever being condemned. A proxy that DID connect
        // recently was already counted when its connection dropped (see
        // pollConnectingWatchdog), so it is skipped here to avoid
        // double-counting one flap.
        if (!isOwnProxyKey(stalledKey) && isManagedProxyKey(stalledKey)
                && !stalledKey.equals(watchdogLastConnectedKey)) {
            noteFlapCycle(stalledKey, now);
        }
        // Re-read the current proxy: condemning a flapping proxy (above)
        // already switched to ours.
        SharedConfig.ProxyInfo current = SharedConfig.currentProxy;
        if (current != null && !isOwnProxy(current)) {
            try {
                enableProxy(ownProxyInfo(), -1);
                FileLog.d("SilentProxy: U connecting watchdog: stuck on Connecting >3s on " + stalledKey + " — switched to our proxy");
            } catch (Throwable e) {
                FileLog.e(e);
            }
        }
        // Background re-evaluation so the fastest verified proxy takes
        // over from ours. Safe while a round is already running — the
        // round guard skips it and the running round's gate decides.
        runWatcherRound();
    }

    /** One flap cycle for key; condemn it once it hits FLAP_MIN_CYCLES inside the window. */
    private static void noteFlapCycle(String key, long now) {
        long[] slot = flapByKey.get(key);
        if (slot == null || now - slot[1] > FLAP_WINDOW_MS) {
            slot = new long[]{1, now};
        } else {
            slot[0]++;
        }
        flapByKey.put(key, slot);
        FileLog.d("SilentProxy: U flap cycle " + slot[0] + "/" + FLAP_MIN_CYCLES + " for " + key);
        if (slot[0] >= FLAP_MIN_CYCLES) {
            condemnFlappingProxy(key);
        }
    }

    /**
     * Remove a flapping proxy from the managed list for good (for
     * FLAP_BLOCK_MS). The app switches to OUR proxy first, so the
     * condemned proxy is never the active one when it is deleted
     * (deleting the active proxy would disable the proxy entirely).
     * Never our own proxy, never a hand-added one — the managed check
     * below is the guard (hand-added proxies are not in the managed
     * set). The next fetch cannot re-add it while the block holds
     * (see isFlapBlocked in applyProxies).
     */
    private static void condemnFlappingProxy(String key) {
        flapByKey.remove(key);
        if (isOwnProxyKey(key)) {
            return;
        }
        if (!isManagedProxyKey(key)) {
            return;
        }
        try {
            enableProxy(ownProxyInfo(), -1);
        } catch (Throwable e) {
            FileLog.e(e);
            return;
        }
        SharedPreferences prefs = ApplicationLoader.applicationContext
                .getSharedPreferences("silentgram", android.content.Context.MODE_PRIVATE);
        prefs.edit().putLong("proxy_flap_" + key, System.currentTimeMillis()).apply();
        SharedConfig.ProxyInfo target = null;
        for (SharedConfig.ProxyInfo info : SharedConfig.proxyList) {
            if (proxyKey(info).equals(key)) {
                target = info;
                break;
            }
        }
        if (target != null) {
            SharedConfig.deleteProxy(target);
            lastCandidates.remove(target);
        }
        HashSet<String> managed = managedKeys();
        managed.remove(key);
        StringBuilder sb = new StringBuilder();
        for (String k : managed) {
            if (sb.length() > 0) sb.append(',');
            sb.append(k);
        }
        prefs.edit().putString("managed_proxies", sb.toString()).apply();
        FileLog.d("SilentProxy: U removed flapping proxy " + key);
    }

    /** Keys of the proxies this manager added (hand-added ones are not in the set). */
    private static HashSet<String> managedKeys() {
        SharedPreferences prefs = ApplicationLoader.applicationContext
                .getSharedPreferences("silentgram", android.content.Context.MODE_PRIVATE);
        HashSet<String> managed = new HashSet<>();
        String savedManaged = prefs.getString("managed_proxies", "");
        if (savedManaged != null && !savedManaged.isEmpty()) {
            for (String k : savedManaged.split(",")) {
                if (!k.isEmpty()) managed.add(k);
            }
        }
        return managed;
    }

    private static boolean isManagedProxyKey(String key) {
        return key != null && managedKeys().contains(key);
    }

    /** True while this proxy is blocked for flapping (FLAP_BLOCK_MS after condemnation). */
    private static boolean isFlapBlocked(String key) {
        SharedPreferences prefs = ApplicationLoader.applicationContext
                .getSharedPreferences("silentgram", android.content.Context.MODE_PRIVATE);
        long blockedAt = prefs.getLong("proxy_flap_" + key, 0);
        return blockedAt > 0 && System.currentTimeMillis() - blockedAt < FLAP_BLOCK_MS;
    }
}
