package ai.manina.agent.run

import ai.manina.agent.act.ActResult
import ai.manina.agent.act.readAct
import ai.manina.agent.api.Ask
import ai.manina.agent.capture.Arrow
import ai.manina.agent.capture.Shot
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Whether a move changed the screen: the mouse arrow left out, a swipe compared once the list is at rest. */
class ChangeCheckTest {
    private val w = Shot.THUMB_W
    private val n = Shot.THUMB_W * Shot.THUMB_H

    private fun shot(gray: ByteArray) = Shot("img", 540, 1200, 1080, 2400, 0, gray, ByteArray(0))

    /** A light screen with a dark arrow drawn with its tip at ([fx], [fy]) of the frame. */
    private fun screen(fx: Double? = null, fy: Double? = null, level: Int = 200): ByteArray {
        val g = ByteArray(n) { level.toByte() }
        if (fx != null && fy != null) {
            val x0 = (fx * w).toInt()
            val y0 = (fy * Shot.THUMB_H).toInt()
            for (y in y0 until y0 + 4) for (x in x0 until x0 + 3) g[y * w + x] = 20
        }
        return g
    }

    @Test fun theArrowAloneIsNoChange() {
        val before = screen(0.2, 0.3)
        val after = screen(0.6, 0.7)
        val arrows = listOf(Arrow(0.2, 0.3, 0.92f), Arrow(0.6, 0.7, 0.92f))
        assertTrue(Shot.changed(before, after)) // 24 cells: over the line, the arrow counted
        assertFalse(Shot.changed(before, after, arrows.map { it.cells(1080, 2400) }))
    }

    @Test fun aChangeBesideTheArrowStillCounts() {
        val before = screen(0.6, 0.7)
        val after = screen(0.6, 0.7).also { for (i in 30 * w until 34 * w) it[i] = 20 } // a new row of text higher up
        assertTrue(Shot.changed(before, after, listOf(Arrow(0.6, 0.7, 0.92f).cells(1080, 2400))))
    }

    @Test fun theArrowsBoxIsSmall() {
        val c = Arrow(0.5, 0.5, 1f).cells(1080, 2400)
        assertTrue(c.x1 - c.x0 + 1 <= 6)
        assertTrue(c.y1 - c.y0 + 1 <= 8)
        assertTrue(c.has(45, 98))
        assertFalse(c.has(45, 90))
    }

    /** Frames from a list: the last one repeats. */
    private class Frames(vararg val frames: ByteArray, var arrows: List<Arrow> = emptyList()) : Phone {
        var i = 0
        val did = mutableListOf<String>()
        override suspend fun shot(): Shot = Shot("img", 540, 1200, 1080, 2400, 0, frames[minOf(i++, frames.size - 1)], ByteArray(0))
        override suspend fun tap(s: Shot, x: Double, y: Double, what: String) { did += "tap" }
        override suspend fun swipe(s: Shot, direction: String) { did += "swipe $direction" }
        override fun arrows() = arrows
        override suspend fun back() { did += "back" }
        override suspend fun home() { did += "home" }
        override suspend fun type(text: String) { did += "type" }
        override suspend fun open(app: String) = true
        override fun isInstalled(app: String) = false
        override suspend fun reset() {}
    }

    @Test fun aSwipeIsComparedOnceTheListIsAtRest() = runTest {
        val rest = screen()
        val phone = Frames(screen(level = 100), screen(level = 150), rest, rest, rest)
        assertEquals(rest, LookAhead.still(phone, emptyList()).gray)
        assertEquals(5, phone.i) // the two frames on the way, then two looks alike after the first at rest
    }

    @Test fun aListThatNeverRestsIsTakenAsItIs() = runTest {
        var looks = 0
        val phone = object : Phone by Frames(screen()) {
            override suspend fun shot(): Shot = shot(screen(level = 40 * (++looks % 5)))
        }
        LookAhead.still(phone, emptyList())
        assertEquals(1 + (LookAhead.SWIPE_MS - LookAhead.FIRST_MS) / LookAhead.EVERY_MS, looks.toLong())
    }

    private class Brain1(val answers: MutableList<String>) : Brain {
        override suspend fun plan(goal: String, image: String, runId: String, ask: Ask) = "1. Scroll to the end"
        override suspend fun act(goal: String, image: String, plan: String, history: String, runId: String): ActResult =
            readAct(answers.removeAt(0))
    }

    /**
     * At a list's end a swipe springs back to where it was and the arrow is left at the swipe's end: no change, so the
     * same swipe again is held back and the model is told (it went on swiping, each one read as a change).
     */
    @Test fun aSwipePastTheEndIsNoChange() = runTest {
        val start = screen()
        val bounce = screen(level = 170)
        val rest = screen(0.5, 0.25)
        val phone = Frames(start, bounce, rest, rest, rest, arrows = listOf(Arrow(0.5, 0.25, 0.92f)))
        val swipe = """{"op":"SWIPE_UP","op_prob":0.9,"step":"step 1","step_text":"Scroll"}"""
        val done = """{"op":"DONE","op_prob":0.9,"step":"done"}"""
        val loop = RunLoop(Brain1(mutableListOf(swipe, swipe, done, done)), phone, "Scroll to the end", steps = "Scroll to the end")
        val s = loop.run()
        assertEquals(false, s.steps.first { it.action == "swipe" }.changed)
        // what the model reads: the first frame was on the way back, the row says what the frame at rest says
        assertTrue(loop.history.any { "\"swipe\"" in it && it.endsWith("screen did NOT change") })
        assertFalse(loop.history.any { "\"swipe\"" in it && it.endsWith("screen changed") })
        assertEquals(listOf("swipe up"), phone.did)
    }
}
