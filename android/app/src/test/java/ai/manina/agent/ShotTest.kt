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

    @Test fun toDevice() {
        val s = Shot("", 540, 960, 1080, 1920, 0, ByteArray(0), ByteArray(0))
        assertEquals(1080.0 to 1920.0, s.toDevice(540.0, 960.0))
    }
}
