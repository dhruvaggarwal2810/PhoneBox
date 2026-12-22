package com.phonebox.lite;

/**
 * Pure-Java responsive layout calculations for 1024x600 landscape and 600x1024 portrait.
 * Enables deterministic JVM geometry testing for all grids, clock faces, and 48dp touch targets.
 */
public final class ClockMetrics {
    private ClockMetrics() {}

    public static boolean isPortrait(int widthPx, int heightPx) {
        return heightPx > widthPx && widthPx > 0;
    }

    /**
     * Landscape Apps uses 5x3 only if width >= 840dp and fontScale <= 1.2; otherwise 4 columns.
     * Portrait Apps uses 3 columns.
     */
    public static int appsGridColumns(int widthDp, int heightDp, float fontScale) {
        if (heightDp > widthDp) return 3;
        if (widthDp >= 840 && fontScale <= 1.2f) return 5;
        return 4;
    }

    public static int photosLibraryColumns(int widthDp, int heightDp) {
        return (heightDp > widthDp) ? 2 : 3;
    }

    /**
     * Computes [left, top, right, bottom] for each of the 4 World Clock cards.
     * Landscape: 2x2 grid. Portrait: 1x4 vertical stack to avoid horizontal text clipping.
     */
    public static float[] worldCardBounds(int index, int w, int h, float padH, float topInset, float botInset, float gap) {
        boolean portrait = isPortrait(w, h);
        float availW = Math.max(100f, w - padH * 2f);
        float availH = Math.max(120f, h - topInset - botInset);
        if (portrait) {
            float ch = (availH - gap * 3f) / 4f;
            float left = padH;
            float top = topInset + index * (ch + gap);
            return new float[]{left, top, left + availW, top + ch};
        } else {
            int col = index % 2;
            int row = index / 2;
            float cw = (availW - gap) / 2f;
            float ch = (availH - gap) / 2f;
            float left = padH + col * (cw + gap);
            float top = topInset + row * (ch + gap);
            return new float[]{left, top, left + cw, top + ch};
        }
    }

    /** Computes safe decode target dimensions matching current viewport aspect. */
    public static int[] viewportBitmapTarget(int viewW, int viewH, boolean portraitFallback) {
        if (viewW > 100 && viewH > 100) {
            return new int[]{Math.min(1280, viewW), Math.min(1280, viewH)};
        }
        return portraitFallback ? new int[]{600, 1024} : new int[]{1024, 600};
    }
}
