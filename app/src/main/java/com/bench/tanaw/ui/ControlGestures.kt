package com.bench.tanaw.ui

import kotlin.math.hypot

/**
 * Geometry of the remote screen as drawn inside the viewport, plus the current
 * zoom/pan. Passed in on every pointer sample so the gesture logic always uses
 * the live values — the viewer's frame size can change while a drag is in
 * progress, and reading a stale copy was what made remote control freeze after
 * the first input in v0.15.0.
 */
data class ViewGeom(
    val offX: Float,
    val offY: Float,
    val dispW: Float,
    val dispH: Float,
    val pivotX: Float,
    val pivotY: Float,
    val zoom: Float,
    val panX: Float,
    val panY: Float,
) {
    /** Map a viewport point to a 0..1 screen coordinate, undoing zoom/pan, or
     *  null if it falls outside the displayed screen. */
    fun toNorm(px: Float, py: Float): Pair<Float, Float>? {
        if (dispW <= 0f || dispH <= 0f) return null
        val cx = pivotX + (px - panX - pivotX) / zoom
        val cy = pivotY + (py - panY - pivotY) / zoom
        val x = (cx - offX) / dispW
        val y = (cy - offY) / dispH
        if (x < 0f || x > 1f || y < 0f || y > 1f) return null
        return x to y
    }
}

/** An action a processed single-finger gesture asks the client to perform. */
sealed interface TouchAction {
    data class Move(val x: Float, val y: Float) : TouchAction
    data class Click(val x: Float, val y: Float, val button: String) : TouchAction
    data class Double(val x: Float, val y: Float) : TouchAction
}

/**
 * Pure state machine for ONE-FINGER remote control: cursor-follow drag, click,
 * double-click and long-press right-click. It holds no Android or Compose types
 * so it can be unit-tested on the JVM. Two-finger zoom/pan stays in the Compose
 * layer (it needs Compose's gesture math); that layer flags multi-touch here via
 * [onMulti] so a pinch never also fires a click.
 *
 * One instance lives for the whole viewer session (double-tap is tracked across
 * gestures), and it is driven by a pointer handler that is never torn down, so a
 * long stream of taps and drags keeps producing actions.
 */
class ControlGestures(
    private val slop: Float,
    private val longMs: Long,
    private val dblMs: Long,
    private val moveThrottleMs: Long = 25L,
) {
    private var startX = 0f
    private var startY = 0f
    private var downT = 0L
    private var upT = 0L
    private var multi = false
    var dragging = false
        private set
    private var lastMoveSent = Long.MIN_VALUE
    private var lastTapT = Long.MIN_VALUE / 2
    private var lastTapX = 0f
    private var lastTapY = 0f

    /**
     * First finger down — start a fresh gesture. When control is on, this also
     * returns a [TouchAction.Move] to the press point so the PC cursor jumps to
     * exactly where the finger landed BEFORE any click. On a small phone screen
     * that is what makes absolute tapping usable: you see the cursor arrive where
     * you pressed, then the tap clicks there. Returns null when control is off or
     * the press is outside the displayed screen.
     */
    fun onDown(x: Float, y: Float, t: Long, controlOn: Boolean, geom: ViewGeom): TouchAction.Move? {
        startX = x; startY = y
        downT = t; upT = t
        multi = false
        dragging = false
        lastMoveSent = Long.MIN_VALUE
        if (!controlOn) return null
        val n = geom.toNorm(x, y) ?: return null
        lastMoveSent = t
        return TouchAction.Move(n.first, n.second)
    }

    /** A second finger appeared: this gesture is a pinch, not a click/drag. */
    fun onMulti() {
        multi = true
    }

    /**
     * A single-finger move. Returns a [TouchAction.Move] to send (after the
     * touch-slop threshold and throttled to [moveThrottleMs]), or null. The
     * cursor follows the finger so a tap lands exactly where you point.
     */
    fun onMove(x: Float, y: Float, t: Long, controlOn: Boolean, geom: ViewGeom): TouchAction.Move? {
        upT = t
        if (!controlOn || multi) return null
        if (!dragging && hypot((x - startX).toDouble(), (y - startY).toDouble()) > slop) {
            dragging = true
        }
        if (!dragging) return null
        if (lastMoveSent != Long.MIN_VALUE && t - lastMoveSent < moveThrottleMs) return null
        val n = geom.toNorm(x, y) ?: return null
        lastMoveSent = t
        return TouchAction.Move(n.first, n.second)
    }

    /**
     * All fingers lifted. A clean single-finger press (no pinch, no drag) is a
     * click / double-click / long-press right-click; otherwise null.
     */
    fun onUp(controlOn: Boolean, geom: ViewGeom): TouchAction? {
        if (!controlOn || multi || dragging) return null
        val held = upT - downT
        val n = geom.toNorm(startX, startY) ?: return null
        if (held >= longMs) {
            lastTapT = Long.MIN_VALUE / 2
            return TouchAction.Click(n.first, n.second, "right")
        }
        // Keep the double-tap distance tight: on a small, letterboxed screen a
        // generous radius turned two deliberate clicks on nearby buttons into one
        // accidental double-click.
        val isDouble = upT - lastTapT <= dblMs &&
            hypot((startX - lastTapX).toDouble(), (startY - lastTapY).toDouble()) < slop * 2
        return if (isDouble) {
            lastTapT = Long.MIN_VALUE / 2
            TouchAction.Double(n.first, n.second)
        } else {
            lastTapT = upT; lastTapX = startX; lastTapY = startY
            TouchAction.Click(n.first, n.second, "left")
        }
    }
}
