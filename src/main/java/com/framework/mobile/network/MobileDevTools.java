package com.framework.mobile.network;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;
import java.util.regex.Pattern;
import java.util.logging.Logger;

/**
 * "CDP for mobile": the Network view the web framework gets from Selenium DevTools, for
 * Appium tests, fed by the {@code mobile_devtools.py} mitmproxy add-on the device's traffic
 * goes through.
 *
 * <pre>{@code
 * MobileDevTools devTools = MobileDevTools.connect("http://localhost:8099");
 * devTools.addListener(e -> log.info("network " + e));          // like Network.requestWillBeSent etc.
 * devTools.reset();                                              // at the start of each test case
 * ...
 * devTools.waitForNetworkIdle(Duration.ofMillis(500), Duration.ofSeconds(30));
 * }</pre>
 *
 * Thread-safe. Close it at the end of the run to stop the listener thread.
 */
public final class MobileDevTools implements AutoCloseable {

    private static final Logger LOG = Logger.getLogger(MobileDevTools.class.getName());

    private final String baseUrl;
    private final HttpClient http;
    private final Duration requestTimeout = Duration.ofSeconds(3);
    private final List<Consumer<NetworkEvent>> listeners = new CopyOnWriteArrayList<>();
    private volatile Thread poller;
    private volatile long lastSeq;
    private volatile boolean closed;

    private MobileDevTools(String baseUrl) {
        this.baseUrl = baseUrl.endsWith("/") ? baseUrl.substring(0, baseUrl.length() - 1) : baseUrl;
        // Talk to the add-on directly, never through a system proxy.
        this.http = HttpClient.newBuilder().proxy(HttpClient.Builder.NO_PROXY)
                .connectTimeout(Duration.ofSeconds(2)).build();
    }

    /** Connects and checks the add-on is reachable. */
    public static MobileDevTools connect(String baseUrl) {
        MobileDevTools d = new MobileDevTools(baseUrl);
        Map<String, Object> h = d.get("/health");
        if (!Boolean.TRUE.equals(h.get("ok"))) throw new IllegalStateException("Mobile DevTools not healthy at " + baseUrl);
        d.lastSeq = NetworkEvent.num(d.get("/status").get("seq"));
        return d;
    }

    /** Current in-flight count, pending calls and idle time. */
    public NetworkStatus status() {
        return new NetworkStatus(get("/status"));
    }

    /** TRUE while at least one tracked API call is open (long-running connections excluded). */
    public boolean isApiCallInProgress() {
        return !status().idle();
    }

    /**
     * Sends the framework's state to the live dashboard. Keys: loaderVisible (Boolean),
     * loaderReason, step, waitingFor (String), stable (Boolean), event + eventKind (log line).
     * Normally done for you by {@link LiveReport}.
     */
    public void reportState(Map<String, Object> state) {
        send(HttpRequest.newBuilder(URI.create(baseUrl + "/state")).timeout(requestTimeout)
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(MiniJson.write(state))).build());
    }

    /** Clears counters and history (stale calls from a previous test cannot block the next one). */
    public void reset() {
        Map<String, Object> r = post("/reset");
        lastSeq = NetworkEvent.num(r.get("seq"));
    }

    /** Events after the given sequence number (0 = everything still buffered). */
    @SuppressWarnings("unchecked")
    public List<NetworkEvent> events(long since) {
        Map<String, Object> r = get("/events?since=" + since);
        List<NetworkEvent> out = new ArrayList<>();
        Object raw = r.get("events");
        if (raw instanceof List) {
            for (Object o : (List<Object>) raw) out.add(new NetworkEvent((Map<String, Object>) o));
        }
        return out;
    }

    /**
     * Like {@code devTools.addListener(Network.requestWillBeSent(), ...)}: receives every
     * request start / finish / failure. Events arrive in order, ~100 ms after they happen.
     */
    public synchronized void addListener(Consumer<NetworkEvent> listener) {
        listeners.add(listener);
        if (poller == null) {
            poller = new Thread(this::pollLoop, "mobile-devtools-events");
            poller.setDaemon(true);
            poller.start();
        }
    }

    /**
     * Waits until no API call has been open for {@code quiet}, counted from the moment this is
     * called. So calling it straight after a tap is safe: an API call the app starts a moment
     * later restarts the quiet period. Returns false on timeout (pending calls are logged).
     */
    public boolean waitForNetworkIdle(Duration quiet, Duration timeout) {
        return waitUntilApiDone(null, quiet, timeout);
    }

    /**
     * Waits while any open API call's URL matches {@code urlRegex} (e.g. "/auth/login|/accounts"),
     * then until none has been open for {@code quiet}. Other calls are ignored.
     * A null regex means every tracked call. Returns false on timeout.
     */
    public boolean waitUntilApiDone(String urlRegex, Duration quiet, Duration timeout) {
        Pattern p = urlRegex == null ? null : Pattern.compile(urlRegex);
        long start = System.currentTimeMillis();
        long lastBusy = start;
        while (true) {
            List<String> open = matching(status(), p);
            long now = System.currentTimeMillis();
            if (!open.isEmpty()) lastBusy = now;
            else if (now - lastBusy >= quiet.toMillis()) return true;
            if (now - start >= timeout.toMillis()) {
                LOG.warning("API still running after " + timeout.toMillis() + " ms: " + open);
                return false;
            }
            sleep(100);
        }
    }

    /** TRUE while an open API call's URL matches {@code urlRegex}. */
    public boolean isApiCallInProgress(String urlRegex) {
        return !matching(status(), Pattern.compile(urlRegex)).isEmpty();
    }

    private static List<String> matching(NetworkStatus s, Pattern p) {
        if (p == null) return s.pending;
        List<String> out = new ArrayList<>();
        for (String call : s.pending) if (p.matcher(call).find()) out.add(call);
        return out;
    }

    private void pollLoop() {
        int failures = 0;
        while (!closed) {
            try {
                for (NetworkEvent e : events(lastSeq)) {
                    lastSeq = Math.max(lastSeq, e.seq);
                    for (Consumer<NetworkEvent> l : listeners) {
                        try {
                            l.accept(e);
                        } catch (RuntimeException ex) {
                            LOG.warning("Network listener failed: " + ex);
                        }
                    }
                }
                failures = 0;
            } catch (RuntimeException ex) {
                if (failures++ == 0) LOG.warning("Mobile DevTools event poll failed: " + ex.getMessage());
            }
            sleep(100);
        }
    }

    private Map<String, Object> get(String path) {
        return send(HttpRequest.newBuilder(URI.create(baseUrl + path)).timeout(requestTimeout).GET().build());
    }

    private Map<String, Object> post(String path) {
        return send(HttpRequest.newBuilder(URI.create(baseUrl + path)).timeout(requestTimeout)
                .POST(HttpRequest.BodyPublishers.noBody()).build());
    }

    private Map<String, Object> send(HttpRequest req) {
        try {
            HttpResponse<String> r = http.send(req, HttpResponse.BodyHandlers.ofString());
            if (r.statusCode() != 200) {
                throw new IllegalStateException("Mobile DevTools " + req.uri().getPath() + " returned " + r.statusCode());
            }
            return MiniJson.object(r.body());
        } catch (IOException e) {
            throw new IllegalStateException("Mobile DevTools not reachable at " + baseUrl + ": " + e.getMessage(), e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted", e);
        }
    }

    private static void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    @Override
    public void close() {
        closed = true;
    }
}
