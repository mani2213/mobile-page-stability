package com.framework.mobile.stability;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Properties;
import java.util.regex.Pattern;

/**
 * All tunables for the mobile "wait until page is stable" sync.
 *
 * <p>Defaults are chosen so a recorded test runs without any per-step waits. Teams only
 * touch this to (a) drop in their existing loader XPaths and (b) exclude widgets that
 * never stop changing (OTP countdowns, auto-scrolling banners, step progress bars).
 *
 * <p>Load from a properties file with {@link #fromProperties(Path)}; see
 * {@code mobile-stability.properties} for every key.
 */
public final class StabilityConfig {

    // ---- Timing ---------------------------------------------------------------------------
    /** Max time to wait for the screen to settle before giving up. */
    public long timeoutMs = 30_000;
    /** Screen must show no loader and no change for this long before it counts as stable. */
    public long quietPeriodMs = 700;
    /** Extra sleep between samples (each sample already costs one Appium round trip). */
    public long pollIntervalMs = 100;
    /** Minimum number of samples before declaring stable (2 = at least one comparison). */
    public int minSamples = 2;
    /** true = throw {@link PageNotStableException} on timeout; false = log and carry on. */
    public boolean failOnTimeout = false;

    // ---- Loader detection -----------------------------------------------------------------
    /** The team's existing loader XPaths (20-25 of them). Evaluated together, in one pass. */
    public List<String> loaderXpaths = new ArrayList<>();
    /** Also detect loaders generically (spinner classes, loader-ish ids, "Loading..." text). */
    public boolean useGenericLoaderHeuristics = true;
    /** Element class / type that is a loader (Android tag or class, iOS type). */
    public Pattern loaderClassPattern = Pattern.compile(
            "(?i).*(ProgressBar|ProgressIndicator|ActivityIndicator|SpinKit|Shimmer).*");
    /** resource-id (Android) or name (iOS) that looks like a loader. */
    public Pattern loaderIdPattern = Pattern.compile(
            "(?i).*(loader|loading|spinner|progress_?(bar|dialog|view|circle|indicator)|shimmer|busy|lottie_?load).*");
    /** Visible text / content-desc / label that means "still loading". */
    public Pattern loaderTextPattern = Pattern.compile(
            "(?i)^\\s*(loading|please wait|processing|fetching|authenticating)\\b.*");
    /** Never treat these ids as loaders (e.g. a permanent onboarding step progress bar). */
    public Pattern ignoreLoaderIdPattern = null;

    // ---- Change detection -----------------------------------------------------------------
    /**
     * true  = read the full page source each sample (loaders + structural change; best on Android).
     * false = one combined loader query per sample, change detection by screenshot only
     *         (use on iOS screens where page source is slow).
     * null  = auto: true on Android, false on iOS.
     */
    public Boolean useFullPageSource = null;
    /** Ids whose subtree is ignored for change detection (timers, clocks, tickers). */
    public Pattern ignoreChangeIdPattern = null;

    /** Compare consecutive screenshots too. Catches canvas/Lottie/Flutter loaders with no ids. */
    public boolean screenshotCheck = true;
    /** Fraction of compared pixels allowed to differ and still count as "unchanged". */
    public double screenshotDiffThreshold = 0.002;   // 0.2%: a blinking caret passes, a spinner fails
    /** Grey-level difference (0-255) under which a pixel counts as unchanged. */
    public int pixelTolerance = 24;
    /** Screenshots are downscaled to this width before comparing (speed + noise immunity). */
    public int compareWidth = 270;
    /** Percent of screen height masked at the top (status bar: clock, battery, signal). */
    public double maskTopPercent = 4.0;
    /** Percent of screen height masked at the bottom (e.g. a gesture bar that animates). */
    public double maskBottomPercent = 0.0;
    /** Extra regions to ignore, as percent of screen: {xPct, yPct, wPct, hPct}. */
    public List<double[]> ignoreRegionsPercent = new ArrayList<>();

    // ---- Hybrid apps ----------------------------------------------------------------------
    /** When the driver is in a WEBVIEW context, also check document + XHR/fetch idleness. */
    public boolean checkWebView = true;
    /** CSS selectors for web loaders inside the webview (checked for visibility). */
    public List<String> webLoaderCss = new ArrayList<>(List.of("ion-loading", "[aria-busy='true']"));

    // ---- Actions --------------------------------------------------------------------------
    /** How many times an action is retried (after re-syncing) on stale/intercepted/not-interactable. */
    public int actionRetries = 2;
    /** Max time to wait for the element itself once the page is stable. */
    public long elementTimeoutMs = 15_000;

    public static StabilityConfig defaults() {
        return new StabilityConfig();
    }

    /** Reads {@code mobile-stability.properties}-style keys. Unknown keys are ignored. */
    public static StabilityConfig fromProperties(Path file) throws IOException {
        Properties p = new Properties();
        try (InputStream in = Files.newInputStream(file)) {
            p.load(in);
        }
        Path base = file.toAbsolutePath().getParent();
        return fromProperties(p, base);
    }

    public static StabilityConfig fromProperties(Properties p, Path baseDir) throws IOException {
        StabilityConfig c = new StabilityConfig();
        c.timeoutMs = longOf(p, "stability.timeoutMs", c.timeoutMs);
        c.quietPeriodMs = longOf(p, "stability.quietPeriodMs", c.quietPeriodMs);
        c.pollIntervalMs = longOf(p, "stability.pollIntervalMs", c.pollIntervalMs);
        c.minSamples = (int) longOf(p, "stability.minSamples", c.minSamples);
        c.failOnTimeout = boolOf(p, "stability.failOnTimeout", c.failOnTimeout);

        c.useGenericLoaderHeuristics = boolOf(p, "stability.genericLoaders", c.useGenericLoaderHeuristics);
        c.loaderClassPattern = patternOf(p, "stability.loaderClassRegex", c.loaderClassPattern);
        c.loaderIdPattern = patternOf(p, "stability.loaderIdRegex", c.loaderIdPattern);
        c.loaderTextPattern = patternOf(p, "stability.loaderTextRegex", c.loaderTextPattern);
        c.ignoreLoaderIdPattern = patternOf(p, "stability.ignoreLoaderIdRegex", c.ignoreLoaderIdPattern);
        c.ignoreChangeIdPattern = patternOf(p, "stability.ignoreChangeIdRegex", c.ignoreChangeIdPattern);

        String loaderFile = p.getProperty("stability.loaderXpathFile");
        if (loaderFile != null && !loaderFile.isBlank()) {
            Path lf = Path.of(loaderFile.trim());
            if (!lf.isAbsolute() && baseDir != null) lf = baseDir.resolve(lf);
            c.loaderXpaths = readLoaderFile(lf);
        }

        String mode = p.getProperty("stability.useFullPageSource", "auto").trim();
        c.useFullPageSource = "auto".equalsIgnoreCase(mode) ? null : Boolean.valueOf(mode);

        c.screenshotCheck = boolOf(p, "stability.screenshotCheck", c.screenshotCheck);
        c.screenshotDiffThreshold = doubleOf(p, "stability.screenshotDiffThreshold", c.screenshotDiffThreshold);
        c.pixelTolerance = (int) longOf(p, "stability.pixelTolerance", c.pixelTolerance);
        c.compareWidth = (int) longOf(p, "stability.compareWidth", c.compareWidth);
        c.maskTopPercent = doubleOf(p, "stability.maskTopPercent", c.maskTopPercent);
        c.maskBottomPercent = doubleOf(p, "stability.maskBottomPercent", c.maskBottomPercent);
        String regions = p.getProperty("stability.ignoreRegionsPercent", "").trim();
        if (!regions.isEmpty()) {
            for (String r : regions.split(";")) {
                String[] v = r.trim().split(",");
                if (v.length != 4) throw new IllegalArgumentException("ignoreRegionsPercent entry needs x,y,w,h: " + r);
                c.ignoreRegionsPercent.add(new double[]{d(v[0]), d(v[1]), d(v[2]), d(v[3])});
            }
        }

        c.checkWebView = boolOf(p, "stability.checkWebView", c.checkWebView);
        String css = p.getProperty("stability.webLoaderCss");
        if (css != null) {
            c.webLoaderCss = new ArrayList<>();
            for (String s : css.split(";;")) if (!s.isBlank()) c.webLoaderCss.add(s.trim());
        }

        c.actionRetries = (int) longOf(p, "stability.actionRetries", c.actionRetries);
        c.elementTimeoutMs = longOf(p, "stability.elementTimeoutMs", c.elementTimeoutMs);
        return c;
    }

    /** One XPath per line; blank lines and lines starting with # are skipped. */
    public static List<String> readLoaderFile(Path file) throws IOException {
        List<String> out = new ArrayList<>();
        for (String line : Files.readAllLines(file, StandardCharsets.UTF_8)) {
            String t = line.trim();
            if (!t.isEmpty() && !t.startsWith("#")) out.add(t);
        }
        return Collections.unmodifiableList(out);
    }

    private static long longOf(Properties p, String k, long def) {
        String v = p.getProperty(k);
        return v == null || v.isBlank() ? def : Long.parseLong(v.trim());
    }

    private static double doubleOf(Properties p, String k, double def) {
        String v = p.getProperty(k);
        return v == null || v.isBlank() ? def : Double.parseDouble(v.trim());
    }

    private static boolean boolOf(Properties p, String k, boolean def) {
        String v = p.getProperty(k);
        return v == null || v.isBlank() ? def : Boolean.parseBoolean(v.trim());
    }

    private static Pattern patternOf(Properties p, String k, Pattern def) {
        String v = p.getProperty(k);
        if (v == null) return def;
        return v.isBlank() ? null : Pattern.compile(v.trim());
    }

    private static double d(String s) {
        return Double.parseDouble(s.trim());
    }
}
