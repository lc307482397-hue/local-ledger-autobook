package org.localledger.module;

/**
 * Bounded geometry for the rc60 capsule. The compositor layer is still full-screen so the warm
 * standby renderer can create it before a payment arrives; the capsule itself is painted into
 * the top strip by CapsulePainter. Android-independent for regression testing.
 */
final class CapsuleLayout {
    private CapsuleLayout() { }
    /** Long enough to read a channel and an amount, short enough to never linger. */
    static final long DISPLAY_MILLIS = 3500L;

    // x, y, width, height. Android-independent for regression testing.
    static int[] bounds(int screenWidth, int screenHeight, float density) {
        if (screenWidth < 200 || screenHeight < 200 || !Float.isFinite(density)
                || density < 0.5f || density > 8f) {
            throw new IllegalArgumentException("DISPLAY_METRICS_INVALID");
        }
        if (screenWidth < Math.round(320f * density)
                || screenHeight < Math.round(560f * density)) {
            throw new IllegalArgumentException("DISPLAY_TOO_SMALL");
        }
        return new int[]{0, 0, screenWidth, screenHeight};
    }

    static boolean allowed(boolean interactive, boolean keyguardLocked, int currentUser) {
        return interactive && !keyguardLocked && currentUser == 0;
    }
}
