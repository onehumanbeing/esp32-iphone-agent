package ai.manina.agent

import ai.manina.agent.service.RemoteLog
import ai.manina.agent.service.RemoteLogConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar

class RemoteLogTest {
    @Test fun offUnlessHttpsAndToken() {
        assertNull(RemoteLogConfig("https://logs.example.com", "").endpoint)
        assertNull(RemoteLogConfig("http://logs.example.com", "t").endpoint)
        assertNull(RemoteLogConfig("https://u:p@logs.example.com", "t").endpoint)
        assertEquals("https://logs.example.com/x", RemoteLogConfig(" https://logs.example.com/x/ ", "t").endpoint)
    }

    @Test fun tailByLinesAndMinutes() {
        val now = Calendar.getInstance().apply { set(2026, 10, 30, 12, 0, 0) }
        val log = listOf("11-30 11:40:00.000  1  1 I Manina: old", "  more old", "11-30 11:55:00.000  1  1 I Manina: new", "  more new")
        assertEquals("  more new\n", RemoteLog.tail(log, 1, 10, now))
        assertEquals(log.takeLast(2).joinToString("\n") + "\n", RemoteLog.tail(log, null, 10, now))
    }

    @Test fun cleansSecrets() {
        val out = RemoteLog.clean("Authorization: Bearer abcdefghijkl key=supersecret 10.0.0.2 mykey123", listOf("mykey123"))
        assertFalse(out.contains("abcdefghijkl") || out.contains("supersecret") || out.contains("10.0.0.2") || out.contains("mykey123"))
        assertTrue(RemoteLog.capped("a\n".repeat(1_000_000)).toByteArray().size <= RemoteLog.MAX_BYTES)
    }
}
