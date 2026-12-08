package com.framework.mobile.network;

import com.framework.mobile.stability.BusySignal;

/**
 * Feeds "API calls in flight" into the page-stability sync, so every step waits for real
 * network idle as well as for the loaders to go and the screen to stop changing:
 *
 * <pre>{@code
 * actions.sync().addBusySignal(new NetworkBusySignal(devTools));
 * }</pre>
 *
 * If the proxy add-on is down, the sync logs it once and carries on with the screen checks.
 */
public final class NetworkBusySignal implements BusySignal {
    private final MobileDevTools devTools;

    public NetworkBusySignal(MobileDevTools devTools) {
        this.devTools = devTools;
    }

    @Override
    public String busyReason() {
        NetworkStatus s = devTools.status();
        if (s.idle()) return null;
        String first = s.pending.isEmpty() ? "" : ": " + s.pending.get(0);
        return "network: " + s.inflight + " API call(s) pending" + first;
    }

    @Override
    public String toString() {
        return "NetworkBusySignal";
    }
}
