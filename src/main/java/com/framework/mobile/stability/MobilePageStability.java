package com.framework.mobile.stability;

import io.appium.java_client.HasSettings;
import io.appium.java_client.remote.SupportsContextSwitching;
import org.openqa.selenium.By;
import org.openqa.selenium.Capabilities;
import org.openqa.selenium.HasCapabilities;
import org.openqa.selenium.OutputType;
import org.openqa.selenium.StaleElementReferenceException;
import org.openqa.selenium.TakesScreenshot;
import org.openqa.selenium.WebDriver;
import org.openqa.selenium.WebDriverException;
import org.openqa.selenium.WebElement;

import java.time.Duration;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.logging.Logger;

/**
 * Framework-level "wait until the page is stable" for Appium (Android + iOS, native + hybrid).
 * The mobile counterpart of the web CDP network-idle sync.
 *
 * <p>Appium gives no access to the app's network calls, so instead of "network idle" this waits
 * for what the user would see as "done loading", sampled repeatedly until it holds for a quiet
 * period:
 * <ol>
 *   <li><b>No loader visible</b>: all the team's loader XPaths (evaluated together on one page-source
 *       snapshot) + generic spinner/loader detection.</li>
 *   <li><b>Element tree not changing</b>: structural fingerprint of the page source.</li>
 *   <li><b>Pixels not changing</b>: screenshot diff, which also catches Lottie/canvas loaders
 *       that are invisible to the element tree.</li>
 *   <li><b>Hybrid (WEBVIEW context)</b>: readyState, pending XHR/fetch, jQuery/Angular, web loaders.</li>
 * </ol>
 *
 * <p>Call {@link #waitUntilStable()} before every action; {@link StableMobileActions} and
 * {@link StabilitySyncListener} do this for you so test cases contain no waits.
 */
public final class MobilePageStability {

    private static final Logger LOG = Logger.getLogger(MobilePageStability.class.getName());
    private static final ThreadLocal<Boolean> IN_SYNC = ThreadLocal.withInitial(() -> Boolean.FALSE);

    private final WebDriver driver;
    private final StabilityConfig config;
    private final PageSourceAnalyzer analyzer;
    private final boolean ios;
    private final List<BusySignal> signals = new CopyOnWriteArrayList<>();
    private final Set<BusySignal> failingSignals = ConcurrentHashMap.newKeySet();
    private final List<StabilityObserver> observers = new CopyOnWriteArrayList<>();
    private volatile StabilityResult lastResult;

    public MobilePageStability(WebDriver driver, StabilityConfig config) {
        this.driver = driver;
        this.config = config;
        this.analyzer = new PageSourceAnalyzer(config);
        this.ios = detectIos(driver);
        if (!analyzer.invalidXpaths().isEmpty()) {
            LOG.warning("These loader XPaths are ignored (not XPath 1.0): " + analyzer.invalidXpaths());
        }
    }

    /** Adds an extra busy signal, e.g. {@code new NetworkBusySignal(devTools)} for real network idle. */
    public MobilePageStability addBusySignal(BusySignal signal) {
        signals.add(signal);
        return this;
    }

    /** Adds an observer that sees every check live, e.g. {@code LiveReport} for the dashboard. */
    public MobilePageStability addObserver(StabilityObserver observer) {
        observers.add(observer);
        return this;
    }

    /** True while a sync is running on this thread; listeners use it to avoid re-entering. */
    public static boolean isSyncing() {
        return IN_SYNC.get();
    }

    public StabilityResult waitUntilStable() {
        return waitUntilStable(config.timeoutMs);
    }

    public StabilityResult waitUntilStable(long timeoutMs) {
        if (IN_SYNC.get()) {
            return new StabilityResult(true, 0, 0, "re-entrant call skipped", "", Set.of());
        }
        IN_SYNC.set(Boolean.TRUE);
        try {
            StabilityResult r = doWait(timeoutMs);
            lastResult = r;
            return r;
        } finally {
            IN_SYNC.set(Boolean.FALSE);
        }
    }

    public StabilityResult lastResult() {
        return lastResult;
    }

    /** What one look at the screen found. */
    private static final class ScreenCheck {
        String loaderReason;   // a loader is visible
        String otherBusy;      // webview busy (XHR/readyState) or a sampling error
        String fingerprint;
    }

    private ScreenCheck checkScreen(boolean web, boolean fullSource) {
        ScreenCheck c = new ScreenCheck();
        try {
            if (web) {
                if (config.checkWebView) {
                    WebViewIdleProbe.Result r = WebViewIdleProbe.check(driver, config.webLoaderCss);
                    c.fingerprint = r.fingerprint;
                    if (r.busyReason != null) {
                        if (r.busyReason.contains("web loader")) c.loaderReason = r.busyReason;
                        else c.otherBusy = "webview: " + r.busyReason;
                    }
                }
            } else if (fullSource) {
                PageSourceAnalyzer.Analysis a = analyzer.analyze(driver.getPageSource());
                c.loaderReason = a.loaderVisible() ? a.visibleLoaders.get(0) : null;
                c.fingerprint = a.fingerprint;
            } else {
                c.loaderReason = queryLoaders();
            }
        } catch (WebDriverException e) {
            // Transient while the app switches screens/activities: treat as "not yet stable".
            c.otherBusy = "sampling error: " + firstLine(e.getMessage());
        }
        return c;
    }

    private boolean useFullSource() {
        return config.useFullPageSource != null ? config.useFullPageSource : !ios;
    }

    /**
     * One immediate check, no waiting: is a loader on screen right now?
     * Also reported to observers (live dashboard).
     */
    public boolean isLoaderVisible() {
        return currentLoader() != null;
    }

    /** Like {@link #isLoaderVisible()} but returns which loader (null when none). */
    public String currentLoader() {
        if (IN_SYNC.get()) return null;
        IN_SYNC.set(Boolean.TRUE);
        try {
            String context = currentContext();
            boolean web = context != null && !"NATIVE_APP".equalsIgnoreCase(context);
            boolean fullSource = useFullSource();
            Duration savedImplicit = (!web && !fullSource) ? zeroImplicitWait() : null;
            try {
                ScreenCheck c = checkScreen(web, fullSource);
                notifySample(new StabilityObserver.SampleInfo(c.loaderReason != null, c.loaderReason, null, null, 0));
                return c.loaderReason;
            } finally {
                if (savedImplicit != null) driver.manage().timeouts().implicitlyWait(savedImplicit);
            }
        } finally {
            IN_SYNC.set(Boolean.FALSE);
        }
    }

    private StabilityResult doWait(long timeoutMs) {
        final long start = System.currentTimeMillis();
        final String context = currentContext();
        final boolean web = context != null && !"NATIVE_APP".equalsIgnoreCase(context);
        final boolean fullSource = useFullSource();
        final String mode = web ? "webview" : fullSource ? "page-source" : "loader-query";
        // Query-only mode has no tree fingerprint, so screenshots are the only change signal there.
        final boolean shots = config.screenshotCheck || (!web && !fullSource);

        StabilityTracker tracker = new StabilityTracker(config, start, timeoutMs);
        ScreenDiff.Frame lastFrame = null;
        String prevFp = null;
        Duration savedImplicit = (!web && !fullSource) ? zeroImplicitWait() : null;
        try {
            while (true) {
                ScreenCheck c = checkScreen(web, fullSource);
                String signal = checkSignals();
                String busy = c.loaderReason != null ? c.loaderReason : c.otherBusy != null ? c.otherBusy : signal;
                String fp = c.fingerprint;

                Double change = null;
                boolean treeChanged = fp != null && prevFp != null && !fp.equals(prevFp);
                if (shots && busy == null && !treeChanged) {
                    try {
                        byte[] png = ((TakesScreenshot) driver).getScreenshotAs(OutputType.BYTES);
                        ScreenDiff.Frame f = ScreenDiff.fromPng(png, config.compareWidth);
                        change = lastFrame == null ? 1.0 : ScreenDiff.changedRatio(lastFrame, f,
                                config.pixelTolerance, config.maskTopPercent, config.maskBottomPercent,
                                config.ignoreRegionsPercent);
                        lastFrame = f;
                    } catch (Exception e) {
                        change = 1.0;
                        lastFrame = null;
                    }
                } else if (shots) {
                    lastFrame = null; // something is still moving; restart screenshot comparison
                }
                if (fp != null) prevFp = fp;

                long now = System.currentTimeMillis();
                StabilityTracker.Verdict v = tracker.observe(new StabilityTracker.Sample(busy, fp, change), now);

                String waitingFor = null;
                if (v != StabilityTracker.Verdict.STABLE) {
                    if (busy != null) waitingFor = busy;
                    else if (treeChanged) waitingFor = "element tree still changing";
                    else if (change != null && change > config.screenshotDiffThreshold) waitingFor = "screen still changing";
                    else waitingFor = "confirming the screen has settled (quiet period)";
                }
                notifySample(new StabilityObserver.SampleInfo(c.loaderReason != null, c.loaderReason, signal,
                        waitingFor, now - start));

                if (v == StabilityTracker.Verdict.STABLE) {
                    StabilityResult r = result(true, start, tracker, mode);
                    if (r.waitedMs > 2_000) LOG.info("Mobile sync: " + r);
                    notifyEnd(r);
                    return r;
                }
                if (v == StabilityTracker.Verdict.TIMED_OUT) {
                    StabilityResult r = result(false, start, tracker, mode);
                    notifyEnd(r);
                    if (config.failOnTimeout) throw new PageNotStableException(r);
                    LOG.warning("Mobile sync gave up, continuing: " + r);
                    return r;
                }
                sleep(config.pollIntervalMs);
            }
        } finally {
            if (savedImplicit != null) driver.manage().timeouts().implicitlyWait(savedImplicit);
        }
    }

    private void notifySample(StabilityObserver.SampleInfo s) {
        for (StabilityObserver o : observers) {
            try {
                o.onSample(s);
            } catch (RuntimeException e) {
                LOG.fine("Observer failed: " + e);
            }
        }
    }

    private void notifyEnd(StabilityResult r) {
        for (StabilityObserver o : observers) {
            try {
                o.onSyncEnd(r);
            } catch (RuntimeException e) {
                LOG.fine("Observer failed: " + e);
            }
        }
    }

    private String checkSignals() {
        for (BusySignal s : signals) {
            try {
                String r = s.busyReason();
                if (failingSignals.remove(s)) LOG.info("Busy signal recovered: " + s);
                if (r != null) return r;
            } catch (RuntimeException e) {
                if (failingSignals.add(s)) {
                    LOG.warning("Busy signal " + s + " failed and is ignored until it recovers: "
                            + firstLine(e.getMessage()));
                }
            }
        }
        return null;
    }

    /** Query-only mode: one findElements with the union of every loader XPath. */
    private String queryLoaders() {
        String union = analyzer.combinedLoaderXpath(ios);
        if (union.isEmpty()) return null;
        List<WebElement> found = driver.findElements(By.xpath(union));
        int checked = 0;
        for (WebElement e : found) {
            if (checked++ >= 5) break;
            try {
                if (e.isDisplayed()) return "loader visible (combined loader query)";
            } catch (StaleElementReferenceException ignored) {
                // it just disappeared: fine
            }
        }
        return null;
    }

    /**
     * Optional, call once after session start. Appium's own idle wait (default 10 s) blocks every
     * command while a spinner animates, which makes each sample slow. Our sync replaces it, so it
     * can be shortened. Measure before/after on your devices before making it the default.
     */
    public void applyRecommendedDriverSettings() {
        if (!(driver instanceof HasSettings)) return;
        try {
            if (ios) {
                ((HasSettings) driver).setSetting("waitForIdleTimeout", 1);      // XCUITest: seconds
            } else {
                ((HasSettings) driver).setSetting("waitForIdleTimeout", 100);    // UiAutomator2: ms
            }
        } catch (WebDriverException e) {
            LOG.warning("Could not apply waitForIdleTimeout: " + firstLine(e.getMessage()));
        }
    }

    private String currentContext() {
        if (!(driver instanceof SupportsContextSwitching)) return null;
        try {
            return ((SupportsContextSwitching) driver).getContext();
        } catch (WebDriverException e) {
            return null;
        }
    }

    private Duration zeroImplicitWait() {
        try {
            Duration saved = driver.manage().timeouts().getImplicitWaitTimeout();
            driver.manage().timeouts().implicitlyWait(Duration.ZERO);
            return saved;
        } catch (WebDriverException e) {
            return null;
        }
    }

    private static boolean detectIos(WebDriver driver) {
        if (!(driver instanceof HasCapabilities)) return false;
        Capabilities caps = ((HasCapabilities) driver).getCapabilities();
        Object p = caps.getCapability("platformName");
        return p != null && p.toString().toUpperCase().contains("IOS");
    }

    private static StabilityResult result(boolean ok, long start, StabilityTracker t, String mode) {
        return new StabilityResult(ok, System.currentTimeMillis() - start, t.samples(), mode,
                t.lastReason(), t.busyReasonsSeen());
    }

    private static String firstLine(String s) {
        if (s == null) return "";
        int i = s.indexOf('\n');
        return i < 0 ? s : s.substring(0, i);
    }

    private static void sleep(long ms) {
        if (ms <= 0) return;
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted while waiting for page stability", e);
        }
    }
}
