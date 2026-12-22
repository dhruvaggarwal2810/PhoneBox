package com.phonebox.lite;

/**
 * Deterministic animation frame budgets, reduced-motion clamping, and screen/battery demand policy.
 * Enforces: Eco = static/minute-only; Balanced = 12-15 fps; Visual = <= 20 fps (never 60 fps).
 */
public final class MotionPolicy {
    private MotionPolicy() {}

    public static boolean isEffectiveEco(String perfMode, boolean reducedMotion, boolean lowBatteryEco) {
        return "eco".equals(perfMode) || reducedMotion || lowBatteryEco;
    }

    public static boolean isSecondHandClockFace(String face) {
        return "green".equals(face) || "hub".equals(face) || "blush".equals(face);
    }

    public static boolean isAnimatedClockFace(String face) {
        return "liquid".equals(face) || "minimal".equals(face) || "kinetic".equals(face)
            || "matrix".equals(face) || "nightglass".equals(face) || "nightcurve".equals(face);
    }

    public static long clockFrameDelayMs(String face, String perfMode, boolean reducedMotion, boolean lowBatteryEco, long nowMs) {
        boolean eco = isEffectiveEco(perfMode, reducedMotion, lowBatteryEco);
        if (eco) {
            // Eco = static/minute-only: invalidate only at the next minute boundary
            long remMin = 60000L - (nowMs % 60000L) + 40L;
            return Math.max(500L, remMin);
        }
        if (isAnimatedClockFace(face)) {
            return "visual".equals(perfMode) ? 50L : 75L; // 20 fps max in visual, ~13.3 fps in balanced
        }
        if (isSecondHandClockFace(face)) {
            long rem = 1000L - (nowMs % 1000L);
            return Math.max(150L, rem);
        }
        long remMin = 60000L - (nowMs % 60000L) + 40L;
        return Math.max(500L, remMin);
    }

    /** Returns -1 when robot canvas should remain static (no continuous loop). */
    public static long robotFrameDelayMs(String perfMode, boolean reducedMotion, boolean lowBatteryEco, boolean burstActive) {
        if (reducedMotion) return -1L;
        if ("eco".equals(perfMode) || lowBatteryEco) {
            return burstActive ? 180L : -1L; // <= 6 fps only briefly during interaction burst, else static
        }
        return "visual".equals(perfMode) ? 50L : 75L;
    }

    /** Returns -1 when ambient backdrop should draw one static frame. */
    public static long ambientBackdropDelayMs(boolean isCosmic, String perfMode, boolean reducedMotion, boolean lowBatteryEco) {
        if (isEffectiveEco(perfMode, reducedMotion, lowBatteryEco)) {
            return -1L;
        }
        if (isCosmic) {
            return "visual".equals(perfMode) ? 80L : 125L;
        }
        return "visual".equals(perfMode) ? 50L : 80L;
    }

    public static long transitionDurationMs(String perfMode, boolean reducedMotion) {
        if (reducedMotion) return 0L;
        if ("eco".equals(perfMode)) return 60L;
        return 220L;
    }

    /** Distinguishes whether a screen needs Windows SMTC media helper awake. */
    public static String effectiveServerScreen(String tab, boolean homeMediaEnabled) {
        if ("home".equals(tab) && !homeMediaEnabled) return "home_quiet";
        return tab != null ? tab : "clock";
    }
}
