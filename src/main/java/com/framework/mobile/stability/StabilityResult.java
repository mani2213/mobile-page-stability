package com.framework.mobile.stability;

import java.util.Set;

/** What one sync did: for logs and reports ("waited 2.4 s for loader com.ncba.app:id/progress"). */
public final class StabilityResult {
    public final boolean stable;
    public final long waitedMs;
    public final int samples;
    public final String mode;
    public final String lastReason;
    public final Set<String> loadersSeen;

    StabilityResult(boolean stable, long waitedMs, int samples, String mode, String lastReason, Set<String> loadersSeen) {
        this.stable = stable;
        this.waitedMs = waitedMs;
        this.samples = samples;
        this.mode = mode;
        this.lastReason = lastReason;
        this.loadersSeen = Set.copyOf(loadersSeen);
    }

    @Override
    public String toString() {
        String s = (stable ? "stable" : "NOT stable") + " after " + waitedMs + " ms, " + samples + " samples [" + mode + "]";
        if (!stable) s += ", last reason: " + lastReason;
        if (!loadersSeen.isEmpty()) s += ", waited for: " + loadersSeen;
        return s;
    }
}
