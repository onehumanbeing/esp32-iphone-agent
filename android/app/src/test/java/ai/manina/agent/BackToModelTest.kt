package ai.manina.agent

import ai.manina.agent.capture.Shot
import ai.manina.agent.ocr.TextLine
import ai.manina.agent.run.Safety
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The checks that used to end a run on our test phone, now read the way iOS reads them. */
class BackToModelTest {
    private val n = Shot.THUMB_W * Shot.THUMB_H
    private fun shot(gray: ByteArray = ByteArray(n) { 60 }) = Shot("img", 1000, 2000, 1000, 2000, 0, gray, ByteArray(0))
    private val field = TextLine("", 120, 180, 120, 230)

    @Test fun aResultsListRepeatingTheTextIsNoFailure() {
        val lines = listOf(TextLine("battery", 120, 180, 300, 230), TextLine("Battery saving", 60, 1400, 400, 1450),
            TextLine("Battery", 60, 1500, 300, 1550))
        assertTrue(Safety.exact(field, "battery", shot(), lines))
    }

    @Test fun aKeyboardHoldingTheLettersAsPinyinIsNotTyped() {
        val lines = listOf(TextLine("battery", 120, 180, 300, 230), TextLine("bat'te'ry", 20, 1300, 200, 1340),
            TextLine("巴特瑞", 20, 1360, 160, 1410))
        assertFalse(Safety.exact(field, "battery", shot(), lines))
    }

    @Test fun aNumberFromTheTaskMayBeTyped() {
        assertFalse(Safety.sensitive("2048", "在应用商店里搜索 2048"))
        assertTrue(Safety.sensitive("4921", "search for a game"))
        assertTrue(Safety.sensitive("hello", "type my password"))
    }

    @Test fun aSmallPartMovingUnderATapDoesNotRefuseIt() {
        val before = shot()
        val hint = ByteArray(n) { 60 }.also { g -> for (y in 5..7) for (x in 2..12) g[y * Shot.THUMB_W + x] = 200.toByte() }
        assertTrue(before.targetChanged(shot(hint), 70, 30))
        assertFalse(before.tapMoved(shot(hint), 70, 30)) // the search box's rotating hint
        assertTrue(before.tapMoved(shot(ByteArray(n) { 200.toByte() }), 70, 30)) // a new screen
    }
}
