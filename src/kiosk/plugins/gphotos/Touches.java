// SPDX-License-Identifier: Apache-2.0
package kiosk.plugins.gphotos;

/**
 * Turns one finger's touch, from down to up, into a slideshow action, the way Kiosk Satellite's own slideshows read
 * taps: the left or right fifth of the screen steps back or forward, and the middle closes the screensaver. A swipe
 * steps too: to the left for the next photo, to the right for the previous one.
 */
final class Touches {
    private Touches() {}

    enum Action { NONE, PREVIOUS, NEXT, CLOSE }

    /** A tap moves less than this, in dp, and lasts less than TAP_MS. */
    static final float SLOP_DP = 16;
    static final long TAP_MS = 600;
    /** A swipe travels at least this far sideways, in dp or a share of the width, whichever is more. */
    static final float SWIPE_DP = 48;
    static final float SWIPE_SHARE = 0.08f;
    static final long SWIPE_MS = 1500;

    /**
     * The action for a touch that went down at downX, downY and up at upX, upY, durationMs later, on a view width
     * by height pixels with density pixels per dp. With tapCloses false, a tap in the middle does nothing, for when
     * Kiosk Satellite closes the screensaver on a double tap instead.
     */
    static Action classify(float downX, float downY, float upX, float upY, long durationMs, int width, int height,
                           float density, boolean tapCloses) {
        if (width <= 0 || height <= 0) return Action.NONE;
        float dx = upX - downX, dy = upY - downY, slop = SLOP_DP * Math.max(density, 0.5f);
        if (Math.abs(dx) <= slop && Math.abs(dy) <= slop) {
            if (durationMs > TAP_MS) return Action.NONE;
            if (upX < width / 5f) return Action.PREVIOUS;
            if (upX > width * 4 / 5f) return Action.NEXT;
            return tapCloses ? Action.CLOSE : Action.NONE;
        }
        float swipe = Math.max(SWIPE_DP * Math.max(density, 0.5f), width * SWIPE_SHARE);
        if (durationMs <= SWIPE_MS && Math.abs(dx) >= swipe && Math.abs(dx) > 1.5f * Math.abs(dy)) {
            return dx < 0 ? Action.NEXT : Action.PREVIOUS;
        }
        return Action.NONE;
    }
}
