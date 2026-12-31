package ai.manina.agent

import ai.manina.agent.board.BoardLog
import ai.manina.agent.board.BoardStatus
import ai.manina.agent.data.AppSettings
import ai.manina.agent.data.AskMode
import ai.manina.agent.data.KeyValues
import ai.manina.agent.service.DebugLog
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsTest {
    private class MapKV : KeyValues {
        val m = mutableMapOf<String, Any?>()
        override fun bool(key: String, default: Boolean) = m[key] as? Boolean ?: default
        override fun putBool(key: String, value: Boolean) { m[key] = value }
        override fun string(key: String) = m[key] as? String
        override fun putString(key: String, value: String?) { m[key] = value }
    }

    @Test fun defaultsMatchIos() {
        val s = AppSettings(MapKV())
        assertEquals(AskMode.Payments, s.askMode)
        assertTrue(s.learnFromRuns)
        assertTrue(s.blurReviews)
        assertFalse(s.unattended)
        assertFalse(s.learnedRepeats)
        assertFalse(s.keepRunData)
        assertFalse(s.developerFiles)
        assertNull(s.boardFirmware)
    }

    @Test fun storesUnderIosKeys() {
        val kv = MapKV()
        val s = AppSettings(kv)
        s.askMode = AskMode.Risky
        s.developerFiles = true
        s.blurReviews = false
        assertEquals("risky", kv.m["askMode"])
        assertEquals(true, kv.m["developerFiles"])
        assertEquals(false, kv.m["blurScreens"])
        assertEquals(AskMode.Risky, s.askMode)
        assertEquals(AskMode.Payments, AskMode.from("bogus"))
        assertEquals(AskMode.Never, AskMode.from("never"))
    }

    @Test fun parsesLogPages() {
        val p = BoardLog.parse("ok 120 340 [1.002] boot\\nhid ok \\\\ done")!!
        assertEquals(120L, p.next)
        assertEquals(340L, p.end)
        assertEquals("[1.002] boot\nhid ok \\ done", p.text)
        assertEquals(BoardLog.Page(0, 0, ""), BoardLog.parse("ok 0 0 "))
        assertNull(BoardLog.parse("err unknown command"))
        assertNull(BoardLog.parse("ok x y z"))
    }

    @Test fun readsTheWholeLog() = runTest {
        val pages = mapOf("logs 0 200" to "ok 5 9 abcde", "logs 5 200" to "ok 9 9 fghi")
        val sent = mutableListOf<String>()
        assertEquals("abcdefghi", BoardLog.read { sent += it; pages.getValue(it) })
        assertEquals(2, sent.size)
        assertNull(BoardLog.read { "err unknown command: logs" })
    }

    @Test fun parsesStatus() {
        val s = BoardStatus.parse("""{"fw":"0.2.10","up":123456,"rst":"power-on","heap":81234,"usb":"off","hid":"ok","ble":{"mtu":247,"phy":2,"kbps":350,"drop":1}}""")!!
        assertEquals("0.2.10", s.fw)
        assertEquals(123456L, s.up)
        assertEquals("ok", s.hid)
        assertEquals(247, s.bleMtu)
        assertEquals(350.0, s.bleKbps!!, 0.0)
        assertNull(s.psram)
        assertEquals("0.0.1", BoardStatus.parse("""{"up":1}""")!!.fw)
        assertEquals("0.0.7", BoardStatus.parse("""{"fw":7}""")!!.fw)
        assertNull(BoardStatus.parse("not json"))
    }

    @Test fun redactsLogLines() {
        assertEquals("D Manina: board: type ‹typed› -> ok", DebugLog.redact("D Manina: board: type hello world -> ok"))
        assertEquals("key hsk_‹redacted›", DebugLog.redact("key hsk_live_abcDEF123_-xyz"))
        assertEquals("Authorization: Bearer ‹redacted›", DebugLog.redact("Authorization: Bearer eyJhbGciOi.x.y"))
        assertEquals("url ?refresh_token=‹redacted›&a=1", DebugLog.redact("url ?refresh_token=abc123&a=1"))
        assertEquals("board: abs 100 200 -> ok", DebugLog.redact("board: abs 100 200 -> ok"))
    }
}
