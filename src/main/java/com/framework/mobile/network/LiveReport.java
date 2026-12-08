package com.framework.mobile.network;

import com.framework.mobile.stability.StabilityObserver;
import com.framework.mobile.stability.StabilityResult;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.logging.Logger;

/**
 * Sends what the Appium framework sees to the live dashboard (http://localhost:8099/):
 * loader visible TRUE/FALSE with which loader, the current test step, and what a step is
 * waiting for. API calls are already on the dashboard from the proxy itself.
 *
 * <pre>{@code
 * LiveReport live = new LiveReport(devTools);
 * actions.sync().addObserver(live);
 * actions.onStep(live::step);
 * }</pre>
 *
 * Posts only when something changes (plus a heartbeat every second while waiting), and never
 * throws: if the dashboard is down the tests run as normal.
 */
public final class LiveReport implements StabilityObserver {

    private static final Logger LOG = Logger.getLogger(LiveReport.class.getName());
    private static final long HEARTBEAT_MS = 1_000;
    /** Syncs shorter than this are not written to the sync log (keeps it readable). */
    public long logSyncsLongerThanMs = 1_000;

    private final MobileDevTools devTools;
    private Boolean lastLoader;
    private String lastLoaderReason;
    private String lastWaitingFor;
    private long lastPost;
    private boolean warned;

    public LiveReport(MobileDevTools devTools) {
        this.devTools = devTools;
    }

    /** The test step about to run, e.g. "click By.id: login". */
    public synchronized void step(String name) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("step", name);
        m.put("stable", null);
        post(m);
    }

    /** A free-text line in the dashboard's sync log, e.g. the test case name. */
    public synchronized void note(String text) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("event", text);
        m.put("eventKind", "info");
        post(m);
    }

    @Override
    public synchronized void onSample(SampleInfo s) {
        long now = System.currentTimeMillis();
        boolean changed = !Objects.equals(lastLoader, s.loaderVisible)
                || !Objects.equals(lastLoaderReason, s.loaderReason)
                || !Objects.equals(category(lastWaitingFor), category(s.waitingFor));
        if (!changed && now - lastPost < HEARTBEAT_MS) return;

        Map<String, Object> m = new LinkedHashMap<>();
        m.put("loaderVisible", s.loaderVisible);
        m.put("loaderReason", s.loaderReason);
        m.put("waitingFor", s.waitingFor);
        m.put("stable", s.waitingFor == null);
        post(m);
        lastLoader = s.loaderVisible;
        lastLoaderReason = s.loaderReason;
        lastWaitingFor = s.waitingFor;
    }

    @Override
    public synchronized void onSyncEnd(StabilityResult r) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("stable", r.stable);
        m.put("waitingFor", r.stable ? null : r.lastReason);
        if (!r.stable) {
            m.put("event", "gave up after " + r.waitedMs + " ms, still: " + r.lastReason);
            m.put("eventKind", "timeout");
        } else if (r.waitedMs >= logSyncsLongerThanMs) {
            m.put("event", "stable after " + r.waitedMs + " ms"
                    + (r.loadersSeen.isEmpty() ? "" : ", waited for: " + String.join(" | ", r.loadersSeen)));
            m.put("eventKind", "stable");
        }
        post(m);
    }

    /** "screen still changing (0.41% of pixels)" and "(0.39% …)" are the same thing. */
    private static String category(String waitingFor) {
        if (waitingFor == null) return null;
        int p = waitingFor.indexOf('(');
        return p > 0 ? waitingFor.substring(0, p) : waitingFor;
    }

    private void post(Map<String, Object> m) {
        lastPost = System.currentTimeMillis();
        try {
            devTools.reportState(m);
            warned = false;
        } catch (RuntimeException e) {
            if (!warned) LOG.warning("Live dashboard not reachable, tests continue: " + e.getMessage());
            warned = true;
        }
    }
}
