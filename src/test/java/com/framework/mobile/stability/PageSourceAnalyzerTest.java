package com.framework.mobile.stability;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.*;

class PageSourceAnalyzerTest {

    // Shape of a UiAutomator2 page source: tag = class name, bounds as [x1,y1][x2,y2].
    static String android(String body) {
        return "<?xml version='1.0' encoding='UTF-8' standalone='yes' ?>"
                + "<hierarchy index=\"0\" class=\"hierarchy\" rotation=\"0\" width=\"1080\" height=\"2400\">"
                + "<android.widget.FrameLayout index=\"0\" class=\"android.widget.FrameLayout\" package=\"com.ncba.app\" "
                + "displayed=\"true\" bounds=\"[0,0][1080,2400]\" resource-id=\"\" text=\"\">"
                + body
                + "</android.widget.FrameLayout></hierarchy>";
    }

    static final String LOGIN_FORM =
            "<android.widget.EditText class=\"android.widget.EditText\" resource-id=\"com.ncba.app:id/username\" text=\"\" "
          + "displayed=\"true\" focused=\"true\" bounds=\"[40,600][1040,720]\"/>"
          + "<android.widget.Button class=\"android.widget.Button\" resource-id=\"com.ncba.app:id/login\" text=\"Login\" "
          + "displayed=\"true\" bounds=\"[40,800][1040,920]\"/>";

    static final String CUSTOM_LOADER =
            "<android.view.ViewGroup class=\"android.view.ViewGroup\" resource-id=\"com.ncba.app:id/overlay_container\" "
          + "displayed=\"true\" bounds=\"[0,0][1080,2400]\"/>";

    @Test
    void existingTeamXpathDetectsLoaderLocally() {
        StabilityConfig c = new StabilityConfig();
        c.useGenericLoaderHeuristics = false;
        c.loaderXpaths = List.of("//android.view.ViewGroup[@resource-id='com.ncba.app:id/overlay_container']");
        PageSourceAnalyzer a = new PageSourceAnalyzer(c);

        assertTrue(a.analyze(android(LOGIN_FORM + CUSTOM_LOADER)).loaderVisible());
        assertFalse(a.analyze(android(LOGIN_FORM)).loaderVisible());
    }

    @Test
    void hiddenOrZeroSizeLoaderIsIgnored() {
        StabilityConfig c = new StabilityConfig();
        PageSourceAnalyzer a = new PageSourceAnalyzer(c);
        String hidden = "<android.widget.ProgressBar class=\"android.widget.ProgressBar\" displayed=\"false\" bounds=\"[500,1100][580,1180]\"/>";
        String zero = "<android.widget.ProgressBar class=\"android.widget.ProgressBar\" displayed=\"true\" bounds=\"[500,1100][500,1100]\"/>";
        assertFalse(a.analyze(android(LOGIN_FORM + hidden)).loaderVisible());
        assertFalse(a.analyze(android(LOGIN_FORM + zero)).loaderVisible());
    }

    @Test
    void genericHeuristicsCatchSpinnerIdAndText() {
        PageSourceAnalyzer a = new PageSourceAnalyzer(new StabilityConfig());
        String spinner = "<android.widget.ProgressBar class=\"android.widget.ProgressBar\" displayed=\"true\" bounds=\"[500,1100][580,1180]\"/>";
        String lottie = "<android.widget.ImageView class=\"android.widget.ImageView\" resource-id=\"com.ncba.app:id/lottie_loader\" displayed=\"true\" bounds=\"[400,1000][680,1280]\"/>";
        String webText = "<android.view.View class=\"android.view.View\" text=\"Please wait...\" displayed=\"true\" bounds=\"[100,1000][980,1100]\"/>";
        assertTrue(a.analyze(android(LOGIN_FORM + spinner)).loaderVisible());
        assertTrue(a.analyze(android(LOGIN_FORM + lottie)).loaderVisible());
        assertTrue(a.analyze(android(LOGIN_FORM + webText)).loaderVisible());
    }

    @Test
    void ignoreLoaderIdExcludesPermanentProgressBars() {
        StabilityConfig c = new StabilityConfig();
        c.ignoreLoaderIdPattern = Pattern.compile(".*onboarding_steps.*");
        PageSourceAnalyzer a = new PageSourceAnalyzer(c);
        String stepper = "<android.widget.ProgressBar class=\"android.widget.ProgressBar\" resource-id=\"com.ncba.app:id/onboarding_steps\" displayed=\"true\" bounds=\"[0,200][1080,220]\"/>";
        assertFalse(a.analyze(android(LOGIN_FORM + stepper)).loaderVisible());
    }

    @Test
    void fingerprintChangesWithContentButNotWithFocus() {
        PageSourceAnalyzer a = new PageSourceAnalyzer(new StabilityConfig());
        String base = a.analyze(android(LOGIN_FORM)).fingerprint;
        assertEquals(base, a.analyze(android(LOGIN_FORM)).fingerprint);
        assertEquals(base, a.analyze(android(LOGIN_FORM.replace("focused=\"true\"", "focused=\"false\""))).fingerprint,
                "focus/caret must not count as a page change");
        assertNotEquals(base, a.analyze(android(LOGIN_FORM.replace("text=\"Login\"", "text=\"Continue\""))).fingerprint);
        assertNotEquals(base, a.analyze(android(LOGIN_FORM.replace("[40,800][1040,920]", "[40,820][1040,940]"))).fingerprint,
                "layout still moving must count as a change");
    }

    @Test
    void ignoreChangeIdExcludesCountdowns() {
        StabilityConfig c = new StabilityConfig();
        c.ignoreChangeIdPattern = Pattern.compile(".*otp_timer.*");
        PageSourceAnalyzer a = new PageSourceAnalyzer(c);
        String t1 = "<android.widget.TextView class=\"android.widget.TextView\" resource-id=\"com.ncba.app:id/otp_timer\" text=\"00:59\" displayed=\"true\" bounds=\"[0,0][100,50]\"/>";
        String t2 = t1.replace("00:59", "00:58");
        assertEquals(a.analyze(android(LOGIN_FORM + t1)).fingerprint, a.analyze(android(LOGIN_FORM + t2)).fingerprint);
    }

    @Test
    void iosSourceIsSupported() {
        PageSourceAnalyzer a = new PageSourceAnalyzer(new StabilityConfig());
        String ios = "<?xml version=\"1.0\" encoding=\"UTF-8\"?><AppiumAUT>"
                + "<XCUIElementTypeApplication type=\"XCUIElementTypeApplication\" name=\"NCBA\" visible=\"true\" x=\"0\" y=\"0\" width=\"390\" height=\"844\">"
                + "<XCUIElementTypeButton type=\"XCUIElementTypeButton\" name=\"login\" label=\"Login\" visible=\"true\" x=\"20\" y=\"500\" width=\"350\" height=\"44\"/>"
                + "%s</XCUIElementTypeApplication></AppiumAUT>";
        String indicator = "<XCUIElementTypeActivityIndicator type=\"XCUIElementTypeActivityIndicator\" name=\"In progress\" visible=\"true\" x=\"180\" y=\"400\" width=\"30\" height=\"30\"/>";
        assertTrue(a.analyze(String.format(ios, indicator)).loaderVisible());
        assertFalse(a.analyze(String.format(ios, "")).loaderVisible());
    }

    @Test
    void invalidTeamXpathIsReportedNotFatal() {
        StabilityConfig c = new StabilityConfig();
        c.loaderXpaths = List.of("//*[@id='ok']", "//*[[broken");
        PageSourceAnalyzer a = new PageSourceAnalyzer(c);
        assertTrue(a.invalidXpaths().contains("//*[[broken"));
        assertFalse(a.analyze(android(LOGIN_FORM)).loaderVisible());
    }

    @Test
    void combinedXpathUnionsAllLoaders() {
        StabilityConfig c = new StabilityConfig();
        c.loaderXpaths = List.of("//a", "//b");
        String u = new PageSourceAnalyzer(c).combinedLoaderXpath(false);
        assertTrue(u.startsWith("//a | //b | "));
    }
}
