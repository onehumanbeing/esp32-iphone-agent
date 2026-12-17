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
