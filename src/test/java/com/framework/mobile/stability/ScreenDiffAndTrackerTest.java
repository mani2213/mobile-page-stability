package com.framework.mobile.stability;

import org.junit.jupiter.api.Test;

import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.util.List;

import static com.framework.mobile.stability.StabilityTracker.Verdict.*;
import static org.junit.jupiter.api.Assertions.*;

class ScreenDiffAndTrackerTest {

    /** A 1080x2400 "screen" with a status-bar clock, a text caret and an optional spinner. */
    static BufferedImage screen(String clock, boolean caretOn, Integer spinnerAngle) {
        BufferedImage img = new BufferedImage(1080, 2400, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = img.createGraphics();
        g.setColor(Color.WHITE);
        g.fillRect(0, 0, 1080, 2400);
        g.setColor(Color.BLACK);
        g.drawString(clock, 20, 40);                       // status bar
        g.setColor(new Color(0, 90, 160));
        g.fillRect(40, 800, 1000, 120);                    // a button
        if (caretOn) {
            g.setColor(Color.BLACK);
            g.fillRect(60, 610, 4, 60);                    // text caret
        }
        if (spinnerAngle != null) {
            g.setColor(new Color(200, 0, 0));
            g.fillArc(470, 1130, 140, 140, spinnerAngle, 90);  // spinner, 140 px
        }
        g.dispose();
        return img;
    }

    double diff(BufferedImage a, BufferedImage b, StabilityConfig c) {
        return ScreenDiff.changedRatio(ScreenDiff.fromImage(a, c.compareWidth), ScreenDiff.fromImage(b, c.compareWidth),
                c.pixelTolerance, c.maskTopPercent, c.maskBottomPercent, c.ignoreRegionsPercent);
    }

    @Test
    void statusBarClockAndCaretAreToleratedSpinnerIsNot() {
        StabilityConfig c = new StabilityConfig();
        assertTrue(diff(screen("10:41", true, null), screen("10:42", true, null), c) <= c.screenshotDiffThreshold,
                "status bar is masked");
        assertTrue(diff(screen("10:41", true, null), screen("10:41", false, null), c) <= c.screenshotDiffThreshold,
                "blinking caret must not block");
        assertTrue(diff(screen("10:41", true, 0), screen("10:41", true, 90), c) > c.screenshotDiffThreshold,
                "spinning loader must be detected");
    }

    @Test
    void ignoreRegionMasksBanner() {
        StabilityConfig c = new StabilityConfig();
        c.ignoreRegionsPercent = List.of(new double[]{40, 45, 20, 15});
        assertTrue(diff(screen("x", true, 0), screen("x", true, 90), c) <= c.screenshotDiffThreshold);
    }

    @Test
    void trackerNeedsAFullQuietPeriod() {
        StabilityConfig c = new StabilityConfig(); // quiet 700 ms, min 2 samples
        StabilityTracker t = new StabilityTracker(c, 0, 30_000);
        assertEquals(WAITING, t.observe(new StabilityTracker.Sample(null, "A", null), 0));
        assertEquals(WAITING, t.observe(new StabilityTracker.Sample(null, "A", 0.0), 400));
        assertEquals(STABLE, t.observe(new StabilityTracker.Sample(null, "A", 0.0), 750));
    }

    @Test
    void lateLoaderResetsTheQuietWindow() {
        StabilityConfig c = new StabilityConfig();
        StabilityTracker t = new StabilityTracker(c, 0, 30_000);
        t.observe(new StabilityTracker.Sample(null, "A", null), 0);
        // loader pops up 300 ms after the tap
        assertEquals(WAITING, t.observe(new StabilityTracker.Sample("heuristic -> ProgressBar", "B", 0.0), 300));
        assertEquals(WAITING, t.observe(new StabilityTracker.Sample(null, "C", 0.0), 2_000)); // tree changed
        assertEquals(WAITING, t.observe(new StabilityTracker.Sample(null, "C", 0.0), 2_400));
        assertEquals(STABLE, t.observe(new StabilityTracker.Sample(null, "C", 0.0), 2_750));
        assertTrue(t.busyReasonsSeen().iterator().next().contains("ProgressBar"));
    }

    @Test
    void screenChangeBlocksAndTimeoutReported() {
        StabilityConfig c = new StabilityConfig();
        StabilityTracker t = new StabilityTracker(c, 0, 2_000);
        t.observe(new StabilityTracker.Sample(null, "A", 1.0), 0);
        assertEquals(WAITING, t.observe(new StabilityTracker.Sample(null, "A", 0.05), 1_000));
        assertEquals(TIMED_OUT, t.observe(new StabilityTracker.Sample(null, "A", 0.05), 2_100));
        assertTrue(t.lastReason().startsWith("screen still changing"));
    }
}
