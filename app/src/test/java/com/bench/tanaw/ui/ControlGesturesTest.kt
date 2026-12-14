package com.bench.tanaw.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Tests for the one-finger remote-control gesture machine. These cover the
 * v0.15.0 regression Bench reported ("remotes once, then freezes") directly:
 * many taps and drags in a row must each produce input, and a frame-size change
 * during a drag must not stop the cursor from following.
 */
class ControlGesturesTest {

    // A 1000x1000 screen shown 1:1, centred in a 1000x1000 viewport (no zoom).
    private fun geom(dispW: Float = 1000f, dispH: Float = 1000f) = ViewGeom(
        offX = 0f, offY = 0f, dispW = dispW, dispH = dispH,
        pivotX = 500f, pivotY = 500f, zoom = 1f, panX = 0f, panY = 0f,
    )

    private fun machine() = ControlGestures(slop = 10f, longMs = 500L, dblMs = 300L, moveThrottleMs = 25L)

    /** A press immediately moves the PC cursor to the press point (so aiming on a
     *  small screen is not blind), then a tap left-clicks there. */
    @Test
    fun singleTapClicks() {
        val m = machine()
        val down = m.onDown(250f, 750f, 0L, controlOn = true, geom = geom())
        assertEquals("press should move the cursor to the touch point", TouchAction.Move(0.25f, 0.75f), down)
        val act = m.onUp(controlOn = true, geom = geom())
        assertEquals(TouchAction.Click(0.25f, 0.75f, "left"), act)
    }

    /** With control off, a press moves nothing. */
    @Test
    fun pressWithControlOffMovesNothing() {
        val m = machine()
        assertNull(m.onDown(250f, 750f, 0L, controlOn = false, geom = geom()))
    }

    /** A press outside the displayed screen (the black letterbox area) moves nothing. */
    @Test
    fun pressOutsideScreenMovesNothing() {
        val m = machine()
        // Screen 800x450 letterboxed in a 1000x1000 viewport (offY = 275): a touch
        // at y=50 is in the top black bar.
        val letter = ViewGeom(
            offX = 100f, offY = 275f, dispW = 800f, dispH = 450f,
            pivotX = 500f, pivotY = 500f, zoom = 1f, panX = 0f, panY = 0f,
        )
        assertNull(m.onDown(500f, 50f, 0L, controlOn = true, geom = letter))
        // ...but a touch inside the image maps correctly.
        val inside = m.onDown(500f, 500f, 0L, controlOn = true, geom = letter)
        inside as TouchAction.Move
        assertEquals(0.5f, inside.x, 1e-4f)   // (500 - 100) / 800
        assertEquals(0.5f, inside.y, 1e-4f)   // (500 - 275) / 450
    }

    /** The exact regression: tap, drag, tap, drag… in a row — every gesture fires. */
    @Test
    fun manyTapsAndDragsInARowAllProduceInput() {
        val m = machine()
        var clicks = 0
        var moves = 0
        var t = 0L
        repeat(40) { i ->
            if (i % 2 == 0) {
                // A tap — it fires input whether the machine reads it as a single
                // or (when close to the previous tap) a double click.
                m.onDown(100f + i, 100f + i, t, true, geom()); t += 5
                val a = m.onUp(true, geom())
                assertTrue("gesture $i should produce a click", a is TouchAction.Click || a is TouchAction.Double)
                clicks++
            } else {
                // A drag across the screen — several moves.
                m.onDown(100f, 100f, t, true, geom()); t += 5
                var sawMove = false
                for (step in 1..8) {
                    val x = 100f + step * 60f
                    t += 30 // beyond the throttle window
                    if (m.onMove(x, 100f, t, true, geom()) != null) { moves++; sawMove = true }
                }
                assertTrue("drag $i should move the cursor", sawMove)
                assertNull("a drag is not a click", m.onUp(true, geom()))
            }
        }
        assertEquals(20, clicks)
        assertTrue("expected many moves, got $moves", moves >= 20)
    }

    /** Frame size changes mid-drag (host re-streams at a new size): the cursor keeps
     *  following, mapped with the NEW geometry — this is what used to freeze. */
    @Test
    fun geometryChangeDuringDragKeepsMoving() {
        val m = machine()
        m.onDown(500f, 500f, 0L, true, geom())
        // First move under the original 1000-wide geometry (full-viewport frame).
        val a = m.onMove(600f, 500f, 30L, true, geom(dispW = 1000f))
        assertEquals(TouchAction.Move(0.6f, 0.5f), a)
        // A smaller frame now arrives: 500x500 centred in the 1000x1000 viewport
        // (offX = offY = 250). The same finger maps through the NEW geometry, and a
        // move must still be produced — this is exactly what used to freeze.
        val smaller = ViewGeom(
            offX = 250f, offY = 250f, dispW = 500f, dispH = 500f,
            pivotX = 500f, pivotY = 500f, zoom = 1f, panX = 0f, panY = 0f,
        )
        val b = m.onMove(600f, 500f, 60L, true, smaller)
        assertTrue("cursor must keep following after a size change", b is TouchAction.Move)
        b as TouchAction.Move
        assertEquals(0.7f, b.x, 1e-4f) // (600 - 250) / 500 = 0.7
        assertEquals(0.5f, b.y, 1e-4f) // (500 - 250) / 500 = 0.5
    }

    /** Two quick taps at the same spot make a double-click, tracked across gestures. */
    @Test
    fun doubleTap() {
        val m = machine()
        m.onDown(400f, 400f, 0L, true, geom())
        assertTrue(m.onUp(true, geom()) is TouchAction.Click) // first tap: single click
        m.onDown(401f, 401f, 100L, true, geom())              // within 300ms, near same spot
        val act = m.onUp(true, geom())
        assertTrue("second quick tap is a double-click", act is TouchAction.Double)
    }

    /** A held press (longer than longMs) is a right-click. */
    @Test
    fun longPressRightClicks() {
        val m = machine()
        m.onDown(300f, 300f, 0L, true, geom())
        // No movement; release after the long-press timeout.
        val a = m.onMove(300f, 300f, 600L, true, geom()) // same spot, past longMs; not a drag
        assertNull("no drag on a still finger", a)
        val act = m.onUp(true, geom())
        assertEquals(TouchAction.Click(0.3f, 0.3f, "right"), act)
    }

    /** A pinch (multi-touch) never fires a click, even if it ends as one finger. */
    @Test
    fun pinchDoesNotClick() {
        val m = machine()
        m.onDown(500f, 500f, 0L, true, geom())
        m.onMulti()
        assertNull("multi-touch gesture must not click", m.onUp(true, geom()))
    }

    /** With control off, nothing is sent. */
    @Test
    fun controlOffSendsNothing() {
        val m = machine()
        m.onDown(500f, 500f, 0L, false, geom())
        assertNull(m.onMove(700f, 500f, 30L, false, geom()))
        assertNull(m.onUp(false, geom()))
    }

    /** The move throttle drops sends that are too close together but keeps the rest.
     *  The press itself counts as the first send (it moves the cursor to the touch
     *  point), so the next move right after it is throttled. */
    @Test
    fun moveThrottle() {
        val m = machine()
        assertTrue("press moves the cursor", m.onDown(100f, 500f, 0L, true, geom()) is TouchAction.Move)
        // Cross slop, but too soon after the press-move.
        assertNull("too soon after the last send", m.onMove(200f, 500f, 10L, true, geom()))
        assertTrue("far enough apart", m.onMove(300f, 500f, 30L, true, geom()) is TouchAction.Move)
    }
}
