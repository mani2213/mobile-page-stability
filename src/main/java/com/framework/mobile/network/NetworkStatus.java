package com.framework.mobile.network;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;

/** Snapshot of the app's network: how many API calls are open right now, and since when it is idle. */
public final class NetworkStatus {
    public final int inflight;
    public final long idleMs;
    public final List<String> pending;      // "POST https://api.../transfer (1200 ms)"
    public final int longRunning;           // websockets / long-polls, not counted as in-flight
    public final long total;

    @SuppressWarnings("unchecked")
    NetworkStatus(Map<String, Object> m) {
        this.inflight = (int) NetworkEvent.num(m.get("inflight"));
        this.idleMs = NetworkEvent.num(m.get("idleMs"));
        this.total = NetworkEvent.num(m.get("total"));
        List<String> p = new ArrayList<>();
        Object raw = m.get("pending");
        if (raw instanceof List) {
            for (Object o : (List<Object>) raw) {
                Map<String, Object> e = (Map<String, Object>) o;
                p.add(e.get("method") + " " + e.get("url") + " (" + NetworkEvent.num(e.get("ageMs")) + " ms)");
            }
        }
        this.pending = Collections.unmodifiableList(p);
        Object lr = m.get("longRunning");
        this.longRunning = lr instanceof List ? ((List<?>) lr).size() : 0;
    }

    public boolean idle() {
        return inflight == 0;
    }

    @Override
    public String toString() {
        return inflight == 0 ? "network idle for " + idleMs + " ms"
                : inflight + " API call(s) pending: " + pending;
    }
}
