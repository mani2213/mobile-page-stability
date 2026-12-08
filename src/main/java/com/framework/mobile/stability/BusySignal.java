package com.framework.mobile.stability;

/**
 * An extra "still loading" signal for {@link MobilePageStability}, checked on every sample next
 * to the loader / screen checks. Example: {@code NetworkBusySignal} (API calls in flight).
 */
@FunctionalInterface
public interface BusySignal {
    /**
     * @return a short reason when busy (e.g. "2 API calls pending: POST /transfer"), or null when idle.
     * Throwing is allowed: the sync logs it once and ignores the signal, so an outage of the
     * signal's source never blocks the tests.
     */
    String busyReason();
}
