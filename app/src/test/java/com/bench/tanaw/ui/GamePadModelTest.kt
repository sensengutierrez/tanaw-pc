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
}
