package com.bench.tanaw.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GamePadModelTest {
    private val cfg = GamePadConfig()
    private val r = 100f

    @Test fun centreHoldsNothing() {
        assertTrue(Joystick.keysFor(0f, 0f, r, cfg).isEmpty())
        assertTrue(Joystick.keysFor(10f, -10f, r, cfg).isEmpty()) // inside dead zone
    }

    @Test fun fourDirectionsMapToWasd() {
        assertEquals(setOf("w"), Joystick.keysFor(0f, -80f, r, cfg)) // up (screen y is down)
        assertEquals(setOf("s"), Joystick.keysFor(0f, 80f, r, cfg))
        assertEquals(setOf("a"), Joystick.keysFor(-80f, 0f, r, cfg))
        assertEquals(setOf("d"), Joystick.keysFor(80f, 0f, r, cfg))
    }

    @Test fun diagonalsHoldTwoKeys() {
        assertEquals(setOf("w", "d"), Joystick.keysFor(60f, -60f, r, cfg))
        assertEquals(setOf("s", "a"), Joystick.keysFor(-60f, 60f, r, cfg))
    }

    @Test fun customKeysAreUsed() {
        val arrows = cfg.copy(up = "up", left = "left", down = "down", right = "right")
        assertEquals(setOf("up"), Joystick.keysFor(0f, -80f, r, arrows))
    }

    @Test fun heldKeysSendOnlyChangesAndReleaseAll() {
        val log = mutableListOf<String>()
        val h = HeldKeys { k, d -> log += (if (d) "+" else "-") + k }
        h.set(setOf("w"))
        h.set(setOf("w"))           // no repeat press
        h.set(setOf("w", "d"))      // add d
        h.set(setOf("d"))           // release w
        h.press("space"); h.press("space")
        h.releaseAll()
        assertEquals(listOf("+w", "+d", "-w", "+space", "-d", "-space"), log)
        assertTrue(h.current.isEmpty())
    }

    @Test fun configRoundTrips() {
        val c = GamePadConfig(up = "i", stickX = 0.3f, buttons = listOf(PadButton("b1", "Atake", "j", 0.9f, 0.8f, 90)))
        assertEquals(c, GamePadConfig.decode(c.encode()))
        assertEquals(GamePadConfig(), GamePadConfig.decode("garbage"))
        assertEquals(2, GamePadConfig.decode(null).buttons.size)
    }

    /** No two default controls may overlap on a typical phone (dp sizes). */
    private fun assertNoOverlap(c: GamePadConfig, w: Float, h: Float) {
        val circles = listOf(Triple(c.stickX * w, c.stickY * h, c.stickSizeDp / 2f)) +
            c.buttons.map { Triple(it.x * w, it.y * h, it.sizeDp / 2f) } +
            listOf(Triple(c.recX * w, c.recY * h, GamePadConfig.REC_SIZE_DP / 2f))
        for (i in circles.indices) for (j in i + 1 until circles.size) {
            val (x1, y1, r1) = circles[i]; val (x2, y2, r2) = circles[j]
            val d = kotlin.math.hypot(x1 - x2, y1 - y2)
            assertTrue("controls $i and $j overlap (d=$d, r=${r1 + r2})", d >= r1 + r2)
        }
        // And all inside the screen.
        for ((x, y, r) in circles) assertTrue(x - r >= 0 && x + r <= w && y - r >= 0 && y + r <= h)
    }

    @Test fun portraitDefaultsDontPileUp() = assertNoOverlap(GamePadConfig.PORTRAIT_DEFAULT, 392f, 780f)

    @Test fun landscapeDefaultsDontPileUp() = assertNoOverlap(GamePadConfig(), 780f, 360f)

    @Test fun oldSavedPortraitGetsPortraitRecSpot() {
        // A layout saved before the Record button existed has no rx/ry keys.
        val old = """{"up":"w","left":"a","down":"s","right":"d","sx":0.24,"sy":0.8,"ss":140,"buttons":[]}"""
        val c = GamePadConfig.decode(old, GamePadConfig.PORTRAIT_DEFAULT)
        assertEquals(GamePadConfig.PORTRAIT_DEFAULT.recX, c.recX)
        assertEquals(GamePadConfig.PORTRAIT_DEFAULT.recY, c.recY)
        assertTrue(c.showRec)
    }
}
