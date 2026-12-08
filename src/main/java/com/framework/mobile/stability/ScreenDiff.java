package com.framework.mobile.stability;

import javax.imageio.ImageIO;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.List;

/**
 * Compares two consecutive screenshots. Used to catch loaders that have no trace in the
 * element tree (Lottie, canvas, Flutter, custom-drawn spinners) and content that is still
 * painting in.
 *
 * <p>Screenshots are reduced to small greyscale frames ({@code compareWidth} px wide), the
 * status bar is masked, and a small fraction of changed pixels is tolerated so a blinking
 * text caret does not count as "changing" while a spinner does. No Appium dependency.
 */
public final class ScreenDiff {

    private ScreenDiff() {
    }

    /** A downscaled greyscale frame. */
    public static final class Frame {
        final int width;
        final int height;
        final byte[] luma;

        Frame(int width, int height, byte[] luma) {
            this.width = width;
            this.height = height;
            this.luma = luma;
        }
    }

    public static Frame fromPng(byte[] png, int compareWidth) throws IOException {
        BufferedImage src = ImageIO.read(new ByteArrayInputStream(png));
        if (src == null) throw new IOException("Screenshot is not a readable image");
        return fromImage(src, compareWidth);
    }

    public static Frame fromImage(BufferedImage src, int compareWidth) {
        int w = Math.min(compareWidth, src.getWidth());
        int h = Math.max(1, (int) Math.round(src.getHeight() * (w / (double) src.getWidth())));
        BufferedImage grey = new BufferedImage(w, h, BufferedImage.TYPE_BYTE_GRAY);
        Graphics2D g = grey.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
        g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_SPEED);
        g.drawImage(src, 0, 0, w, h, null);
        g.dispose();
        byte[] luma = new byte[w * h];
        grey.getRaster().getDataElements(0, 0, w, h, luma);
        return new Frame(w, h, luma);
    }

    /**
     * Fraction (0..1) of compared pixels that changed by more than {@code pixelTolerance}.
     * Different frame sizes (rotation, keyboard resize of screenshot) return 1.0.
     */
    public static double changedRatio(Frame a, Frame b, int pixelTolerance,
                                      double maskTopPct, double maskBottomPct,
                                      List<double[]> ignoreRegionsPct) {
        if (a == null || b == null) return 1.0;
        if (a.width != b.width || a.height != b.height) return 1.0;

        int top = (int) Math.floor(a.height * maskTopPct / 100.0);
        int bottom = a.height - (int) Math.floor(a.height * maskBottomPct / 100.0);
        boolean[] ignored = ignoreMask(a.width, a.height, ignoreRegionsPct);

        long compared = 0, changed = 0;
        for (int y = Math.max(0, top); y < Math.min(a.height, bottom); y++) {
            int row = y * a.width;
            for (int x = 0; x < a.width; x++) {
                int i = row + x;
                if (ignored != null && ignored[i]) continue;
                compared++;
                int d = Math.abs((a.luma[i] & 0xFF) - (b.luma[i] & 0xFF));
                if (d > pixelTolerance) changed++;
            }
        }
        return compared == 0 ? 0.0 : changed / (double) compared;
    }

    private static boolean[] ignoreMask(int w, int h, List<double[]> regions) {
        if (regions == null || regions.isEmpty()) return null;
        boolean[] m = new boolean[w * h];
        for (double[] r : regions) {
            int x0 = clamp((int) Math.floor(w * r[0] / 100.0), w);
            int y0 = clamp((int) Math.floor(h * r[1] / 100.0), h);
            int x1 = clamp((int) Math.ceil(w * (r[0] + r[2]) / 100.0), w);
            int y1 = clamp((int) Math.ceil(h * (r[1] + r[3]) / 100.0), h);
            for (int y = y0; y < y1; y++) for (int x = x0; x < x1; x++) m[y * w + x] = true;
        }
        return m;
    }

    private static int clamp(int v, int max) {
        return Math.max(0, Math.min(max, v));
    }
}
