package ai.manina.agent

import ai.manina.agent.board.Coords
import ai.manina.agent.board.HidCommands
import ai.manina.agent.board.MouseCalibration
import ai.manina.agent.board.PointerModes
import ai.manina.agent.board.looksLikeBoard
import android.view.InputDevice
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BoardTest {
    @Test fun absMapping() {
        assertEquals(0 to 0, Coords.toAbs(0.0, 0.0, 1080, 1920))
        assertEquals(32767 to 32767, Coords.toAbs(1079.0, 1919.0, 1080, 1920))
        assertEquals(16384 to 16384, Coords.toAbs(539.5, 959.5, 1080, 1920))
        assertEquals(32767 to 0, Coords.toAbs(5000.0, -3.0, 1080, 1920)) // clamped
    }

    @Test fun rotation() {
        // Rotated 90°: the screen's top-left is the natural bottom-left.
        assertEquals(1.0 to 0.0, Coords.natural(0.0, 0.0, 1))
        assertEquals(0.0 to 1.0, Coords.natural(0.0, 0.0, 3))
        assertEquals(1.0 to 1.0, Coords.natural(0.0, 0.0, 2))
        assertEquals(0.25 to 0.75, Coords.natural(0.25, 0.75, 0))
    }

    @Test fun commands() {
        assertEquals(listOf("abs 10 20", "click"), HidCommands.tap(10, 20))
        assertEquals(listOf("abs 1 2", "press", "abs 3 4 400", "release"), HidCommands.swipe(1, 2, 3, 4))
        assertEquals("move 5 -6", HidCommands.move(5, -6))
        assertEquals(listOf("key esc"), HidCommands.BACK)
        assertEquals(listOf("key alt+esc"), HidCommands.HOME)
        // Never the Meta key: with it held, a typed N opens the notification shade (Meta+N; checked on our test phone).
        for (c in HidCommands.HOME + HidCommands.BACK + listOf(HidCommands.PASTE)) assertFalse(c, "cmd" in c)
        assertEquals("key ctrl+v", HidCommands.PASTE)
        assertEquals(7, HidCommands.typedCount("err typed 7 of 16: budget"))
        assertNull(HidCommands.typedCount("err unknown command"))
        assertTrue(HidCommands.isTypable("Hello, world!~"))
        assertFalse(HidCommands.isTypable("你好"))
        assertFalse(HidCommands.isTypable(""))
    }

    @Test fun mouseCalibration() {
        // Mi Note: ~1.9 px per unit with a small offset.
        val c = MouseCalibration.from(196f to 194f, 576f to 574f)
        assertEquals(1.9, c.pxPerUnitX, 1e-9)
        assertEquals(6.0, c.offsetX, 1e-9)
        assertEquals(4.0, c.offsetY, 1e-9)
        assertEquals(100, c.unitsX(196.0))
        assertEquals(0, c.unitsX(0.0))
        assertTrue(c.plausible())
        assertEquals(c, MouseCalibration.decode(MouseCalibration.encode(c)))
        assertNull(MouseCalibration.decode("1,2"))
        assertFalse(MouseCalibration.from(0f to 0f, 0f to 0f).plausible())
    }

    @Test fun pointerModes() {
        assertEquals("abs", PointerModes.choose(listOf(InputDevice.SOURCE_MOUSE, InputDevice.SOURCE_TOUCHSCREEN)))
        assertEquals("abs", PointerModes.choose(listOf(InputDevice.SOURCE_STYLUS or InputDevice.SOURCE_KEYBOARD)))
        assertEquals("mouse", PointerModes.choose(listOf(InputDevice.SOURCE_MOUSE, InputDevice.SOURCE_TOUCHPAD)))
        assertEquals("abs", PointerModes.choose(emptyList()))
        assertTrue(PointerModes.matchesBoard("Manina06 21DD Mouse", "Manina06 21DD"))
        assertFalse(PointerModes.matchesBoard("Logitech K380", "Manina06 21DD"))
        assertTrue(PointerModes.matchesBoard("ESP32 Agent 21DD", "Manina06 21DD")) // name back to the default
        assertTrue(PointerModes.matchesBoard("Manina06 21DD", "ESP32 Agent 21DD"))
        assertFalse(PointerModes.matchesBoard("ESP32 Agent 3A4F", "Manina06 21DD"))
        assertFalse(PointerModes.matchesBoard("Speaker 21DD", "Manina06 21DD"))
        assertTrue(looksLikeBoard("ESP32 Agent 1A2B"))
        assertTrue(looksLikeBoard("Manina06 21DD"))
        assertFalse(looksLikeBoard("HC-06"))
    }
}
