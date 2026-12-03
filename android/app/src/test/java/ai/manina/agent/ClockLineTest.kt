package ai.manina.agent

import ai.manina.agent.run.ClockLine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ClockLineTest {
    @Test fun alarm() {
        assertEquals(ClockLine.Alarm(7, 30), ClockLine.parse("设置闹钟 07:30"))
        assertEquals(ClockLine.Alarm(19, 5), ClockLine.parse("Set alarm 19:05"))
        assertEquals(ClockLine.Alarm(6, 0), ClockLine.parse("设置闹钟6：00"))
    }

    @Test fun timer() {
        assertEquals(ClockLine.Timer(600), ClockLine.parse("设置计时器 00:10:00"))
        assertEquals(ClockLine.Timer(3725), ClockLine.parse("Set timer 01:02:05"))
    }

    @Test fun notClockLines() {
        assertNull(ClockLine.parse("设置闹钟 25:00"))
        assertNull(ClockLine.parse("设置计时器 00:00:00"))
        assertNull(ClockLine.parse("点 闹钟"))
        assertNull(ClockLine.parse("✓ 保存"))
    }
}
