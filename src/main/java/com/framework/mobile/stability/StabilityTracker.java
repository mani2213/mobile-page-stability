package com.framework.mobile.stability;

import java.util.LinkedHashSet;
import java.util.Set;

/**
 * The decision rule, kept separate from Appium so it can be tested with a fake clock.
 *
 * <p>A screen is stable when, for at least {@code quietPeriodMs}:
 * no loader is visible, the element tree has not changed, the screenshot has not changed
 * (beyond tolerance) and, in a webview, the document and network are idle.
 *
 * <p>The quiet period also covers the gap between a tap and the loader appearing: if the
 * app shows its loader 200 ms after the tap, the change resets the quiet window instead of
 * letting the next step run early.
 */
public final class StabilityTracker {

    /** One observation of the screen. Null fields mean "not measured this sample". */
    public static final class Sample {
        public final String busyReason;     // non-null = a loader / pending network was seen
        public final String fingerprint;    // element-tree or DOM fingerprint
        public final Double screenChange;   // changed-pixel ratio vs previous screenshot

        public Sample(String busyReason, String fingerprint, Double screenChange) {
            this.busyReason = busyReason;
            this.fingerprint = fingerprint;
            this.screenChange = screenChange;
        }
    }

    public enum Verdict { WAITING, STABLE, TIMED_OUT }

    private final StabilityConfig config;
    private final long startMs;
    private final long timeoutMs;
    private long quietSinceMs;
    private String lastFingerprint;
    private int samples;
    private String lastReason = "not sampled yet";
    private final Set<String> busyReasonsSeen = new LinkedHashSet<>();

    public StabilityTracker(StabilityConfig config, long startMs, long timeoutMs) {
        this.config = config;
        this.startMs = startMs;
        this.timeoutMs = timeoutMs;
        this.quietSinceMs = startMs;
    }

    public Verdict observe(Sample s, long nowMs) {
        samples++;
        String reason = null;
        if (s.busyReason != null) {
            reason = s.busyReason;
            if (busyReasonsSeen.size() < 20) busyReasonsSeen.add(s.busyReason);
        } else if (s.fingerprint != null && lastFingerprint != null && !s.fingerprint.equals(lastFingerprint)) {
            reason = "element tree still changing";
        } else if (s.screenChange != null && s.screenChange > config.screenshotDiffThreshold) {
            reason = String.format("screen still changing (%.2f%% of pixels)", s.screenChange * 100);
        }
        if (s.fingerprint != null) lastFingerprint = s.fingerprint;

        if (reason != null) {
            quietSinceMs = nowMs;
            lastReason = reason;
        } else if (samples >= config.minSamples && nowMs - quietSinceMs >= config.quietPeriodMs) {
            return Verdict.STABLE;
        }
        return nowMs - startMs >= timeoutMs ? Verdict.TIMED_OUT : Verdict.WAITING;
    }

    public int samples() {
        return samples;
    }

    public String lastReason() {
        return lastReason;
    }

    public Set<String> busyReasonsSeen() {
        return busyReasonsSeen;
    }
}
