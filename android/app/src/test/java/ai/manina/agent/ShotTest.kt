package ai.manina.agent

import ai.manina.agent.capture.Shot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ShotTest {
    private val n = Shot.THUMB_W * Shot.THUMB_H

    @Test fun uploadSize() {
        assertEquals(540 to 960, Shot.uploadSize(1080, 1920))
        assertEquals(540 to 1200, Shot.uploadSize(1080, 2400))
        assertEquals(480 to 800, Shot.uploadSize(480, 800))
    }

    @Test fun changed() {
        val a = ByteArray(n) { 100 }
        assertFalse(Shot.changed(a, a.copyOf()))
        val clock = a.copyOf().also { for (i in 0 until Shot.THUMB_W * 5) it[i] = 0 } // status bar only
        assertFalse(Shot.changed(a, clock))
        val b = a.copyOf().also { for (i in n / 2 until n / 2 + 40) it[i] = 0 }
        assertTrue(Shot.changed(a, b))
        assertTrue(Shot.changed(a, ByteArray(10)))
    }

    /** A landscape frame (a game): what moves beside a button isn't the button. Was: the window was 4x too wide there. */
    @Test fun aTargetOnALandscapeFrameIgnoresWhatMovesBesideIt() {
        fun land(g: ByteArray) = Shot("img", 540, 243, 2400, 1080, 1, g, ByteArray(0))
        val before = ByteArray(n) { 100 }
        val x = 948; val y = 925 // the middle of a 247 x 162 px button at the bottom right, per mille
        val cx = x * (Shot.THUMB_W - 1) / 1000
        val cy = y * (Shot.THUMB_H - 1) / 1000
        // bands moving 107-133 px left and right of the point (beside the button), every row
        val beside = before.copyOf().also { for (j in 0 until Shot.THUMB_H) for (d in listOf(-5, -4, 4, 5)) it[j * Shot.THUMB_W + (cx + d).coerceIn(0, Shot.THUMB_W - 1)] = 0 }
        assertFalse(land(before).targetChanged(land(beside), x, y))
        // the button itself changed: still a change
        val under = before.copyOf().also { for (j in cy - 3..cy + 3) for (i in cx - 1..cx + 1) it[j * Shot.THUMB_W + i] = 0 }
        assertTrue(land(before).targetChanged(land(under), x, y))
        // portrait 1080 x 2400: the window stays 5 cells each way
        assertEquals(5 to 5, Shot.targetWindow(1080, 2400))
        assertEquals(2 to 11, Shot.targetWindow(2400, 1080))
    }

    @Test fun black() {
        assertTrue(Shot.allBlack(ByteArray(n)))
        val bars = ByteArray(n).also { for (i in 0 until Shot.THUMB_W * 5) it[i] = 0xff.toByte() } // white status bar
        assertTrue(Shot.allBlack(bars))
        val content = ByteArray(n).also { it[n / 2] = 0x80.toByte() }
        assertFalse(Shot.allBlack(content))
    }

    @Test fun blurred() {
        val w = Shot.DETAIL_W
        val h = 390
        fun frame(f: (Int, Int) -> Int) = ByteArray(w * h) { f(it % w, it / w).coerceIn(0, 255).toByte() }
        // smeared shapes: every pixel a few levels from its neighbours, none far
        assertTrue(Shot.blurred(frame { x, y -> (128 + 60 * Math.sin(x / 8.0) * Math.cos(y / 10.0)).toInt() }))
        // a plain page, and a splash (one sharp square on a plain page), are not
        assertFalse(Shot.blurred(frame { _, _ -> 245 }))
        assertFalse(Shot.blurred(frame { x, y -> if (x in 60..120 && y in 160..220) 30 else 245 }))
        // text-like stripes over the same smear: sharp edges, a normal screen
        assertFalse(Shot.blurred(frame { x, y -> if (y % 12 < 3 && x % 9 < 6) 20 else (128 + 60 * Math.sin(x / 8.0) * Math.cos(y / 10.0)).toInt() }))
    }

    @Test fun toDevice() {
        val s = Shot("", 540, 960, 1080, 1920, 0, ByteArray(0), ByteArray(0))
        assertEquals(1080.0 to 1920.0, s.toDevice(540.0, 960.0))
    }
}
