package com.framework.mobile.stability;

/**
 * Receives what the sync sees, live: for dashboards and reports (see {@code LiveReport}).
 * Called on the test thread; keep implementations fast and never throw.
 */
public interface StabilityObserver {

    /** One check of the screen. */
    final class SampleInfo {
        /** A loader is on screen right now. */
        public final boolean loaderVisible;
        /** Which loader (XPath / heuristic / web loader), null when none. */
        public final String loaderReason;
        /** Extra busy signal, e.g. "network: 2 API call(s) pending", null when idle. */
        public final String signalReason;
        /** Why the step is still held; null when the screen is stable. */
        public final String waitingFor;
        /** Time since this sync started. */
        public final long waitedMs;

        public SampleInfo(boolean loaderVisible, String loaderReason, String signalReason, String waitingFor, long waitedMs) {
            this.loaderVisible = loaderVisible;
            this.loaderReason = loaderReason;
            this.signalReason = signalReason;
            this.waitingFor = waitingFor;
            this.waitedMs = waitedMs;
        }
    }

    default void onSample(SampleInfo sample) {
    }

    default void onSyncEnd(StabilityResult result) {
    }
}
