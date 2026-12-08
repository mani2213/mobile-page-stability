package com.framework.mobile.network;

import java.util.Map;

/** One network event, named after CDP's Network domain events. */
public final class NetworkEvent {

    public enum Type { REQUEST_WILL_BE_SENT, LOADING_FINISHED, LOADING_FAILED }

    public final long seq;
    public final Type type;
    public final String requestId;
    public final String method;
    public final String url;
    public final Integer status;       // LOADING_FINISHED only
    public final String error;         // LOADING_FAILED only
    public final Long durationMs;      // finished / failed only
    public final long timestampMs;

    NetworkEvent(Map<String, Object> m) {
        this.seq = num(m.get("seq"));
        this.type = typeOf(String.valueOf(m.get("type")));
        this.requestId = str(m.get("id"));
        this.method = str(m.get("method"));
        this.url = str(m.get("url"));
        this.status = m.get("status") == null ? null : (int) num(m.get("status"));
        this.error = str(m.get("error"));
        this.durationMs = m.get("durationMs") == null ? null : num(m.get("durationMs"));
        this.timestampMs = num(m.get("ts"));
    }

    private static Type typeOf(String t) {
        switch (t) {
            case "requestWillBeSent": return Type.REQUEST_WILL_BE_SENT;
            case "loadingFinished": return Type.LOADING_FINISHED;
            case "loadingFailed": return Type.LOADING_FAILED;
            default: throw new IllegalArgumentException("Unknown event type " + t);
        }
    }

    static long num(Object o) {
        return o instanceof Number ? ((Number) o).longValue() : 0L;
    }

    static String str(Object o) {
        return o == null ? null : String.valueOf(o);
    }

    @Override
    public String toString() {
        String s = "#" + seq + " " + type + " " + method + " " + url;
        if (status != null) s += " -> " + status;
        if (error != null) s += " -> " + error;
        if (durationMs != null) s += " (" + durationMs + " ms)";
        return s;
    }
}
