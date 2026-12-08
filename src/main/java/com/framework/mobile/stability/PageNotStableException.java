package com.framework.mobile.stability;

/** Thrown on timeout when {@link StabilityConfig#failOnTimeout} is true. */
public class PageNotStableException extends RuntimeException {
    private final StabilityResult result;

    public PageNotStableException(StabilityResult result) {
        super("Screen did not become stable: " + result);
        this.result = result;
    }

    public StabilityResult result() {
        return result;
    }
}
