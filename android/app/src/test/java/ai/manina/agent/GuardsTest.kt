package ai.manina.agent

import ai.manina.agent.act.Action
import ai.manina.agent.act.ActResult
import ai.manina.agent.act.readAct
import ai.manina.agent.api.Ask
import ai.manina.agent.capture.Shot
import ai.manina.agent.ocr.Ocr
import ai.manina.agent.ocr.TextLine
import ai.manina.agent.run.Brain
import ai.manina.agent.run.Feed
import ai.manina.agent.run.NoProgress
import ai.manina.agent.run.Phone
import ai.manina.agent.run.PingPong
import ai.manina.agent.run.RateLimit
import ai.manina.agent.run.RepeatGuard
import ai.manina.agent.run.RunControl
import ai.manina.agent.run.RunLoop
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GuardsTest {
    private val a = Action("tap", 500, 300)
    private val b = Action("tap", 200, 800)

    @Test fun rateLimitOnlyWhenNew() {
        assertEquals("操作过于频繁，请稍后再试", RateLimit.shown(listOf("首页", "操作过于频繁，请稍后再试"), listOf("首页")))
        assertNull(RateLimit.shown(listOf("操作过于频繁"), listOf("操作过于频繁"))) // was already there before the move
        assertEquals("Too Many Requests", RateLimit.shown(listOf("Too Many Requests"), emptyList()))
        assertNull(RateLimit.shown(listOf("设置", "蓝牙"), emptyList()))
    }

    @Test fun feedHeaderReached() {
        assertEquals("猜你喜欢", Feed.reached(listOf("商品详情", "猜你喜欢"), listOf("商品详情")))
        assertEquals("为您推荐", Feed.header(listOf("为您推荐"))) // 您 reads as 你
        assertNull(Feed.reached(listOf("猜你喜欢"), listOf("猜你喜欢"))) // already on screen
        assertNull(Feed.header(listOf("这是一段很长的评论，里面提到了猜你喜欢这个栏目"))) // a sentence, not a header
    }

    @Test fun repeatOnlyAfterNoChange() {
        assertTrue(RepeatGuard.repeated(Action("tap", 510, 290), a, lastChanged = false)) // within 30
        assertFalse(RepeatGuard.repeated(a, a, lastChanged = true))
        assertFalse(RepeatGuard.repeated(b, a, lastChanged = false))
        assertFalse(RepeatGuard.repeated(Action("home"), Action("home"), lastChanged = false)) // Home isn't held
    }

    @Test fun pingPongHeldOnceThenStuck() {
        val sent = List(7) { if (it % 2 == 0) a else b } // a b a b a b a, next b = 4 rounds
        assertTrue(PingPong.repeated(sent, b, null))
        assertFalse(PingPong.repeated(sent.drop(1), b, null))
        assertFalse(PingPong.repeated(sent, a, null))
        // Held at 7; the model goes on with the same pair: not held again at once, but stuck.
        val after = sent + b + a
        assertFalse(PingPong.repeated(after, b, 7))
        assertTrue(PingPong.again(after, b, 7))
        assertFalse(PingPong.again(after, Action("swipe", direction = "up"), 7))
    }

    @Test fun noProgressAfterFourRepeats() {
        val p = NoProgress()
        assertEquals(listOf(false, false, false, false, true), List(5) { p.note(a, changed = false) })
        assertFalse(p.note(a, changed = false)) // counted again from zero
        p.reset()
        assertFalse(p.note(a, changed = true))
    }

    // In the loop

    private val n = Shot.THUMB_W * Shot.THUMB_H

    /** [still]: every frame the same (nothing changes); else each one differs. */
    private inner class StillPhone(val still: Boolean = true) : Phone {
        val did = mutableListOf<String>()
        private var level = 0
        override suspend fun shot(): Shot {
            if (!still) level += 40
            return Shot("img", 1000, 1000, 1000, 1000, 0, ByteArray(n) { level.toByte() }, ByteArray(0))
        }
        override suspend fun tap(s: Shot, x: Double, y: Double, what: String) { did += "tap ${x.toInt()},${y.toInt()}" }
        override suspend fun swipe(s: Shot, direction: String) { did += "swipe $direction" }
        override suspend fun back() { did += "back" }
        override suspend fun home() { did += "home" }
        override suspend fun type(text: String) { did += "type $text" }
        override suspend fun open(app: String): Boolean = true
        override fun isInstalled(app: String) = false
        override suspend fun reset() {}
    }

    private class Answers(vararg a: String) : Brain {
        val left = a.toMutableList()
        val histories = mutableListOf<String>()
        override suspend fun plan(goal: String, image: String, runId: String, ask: Ask) = "1. x"
        override suspend fun act(goal: String, image: String, plan: String, history: String, runId: String): ActResult {
            histories += history
            return readAct(left.removeAt(0))
        }
    }

    private fun tap(x: Int, y: Int) = """{"op":"TAP","op_prob":0.9,"step":"step 1","step_text":"x","point":{"x":$x,"y":$y},"present_prob":0.9}"""
    private val done = """{"op":"DONE","op_prob":0.9,"step":"done"}"""

    @Test fun sameTapAfterNoChangeIsAskedAgainTwice() = runTest {
        val phone = StillPhone()
        val brain = Answers(tap(500, 300), tap(500, 300), tap(500, 300), tap(200, 800), done)
        val s = RunLoop(brain, phone, "x", steps = "x").run()
        assertEquals("done", s.status)
        assertEquals(listOf("tap 500,300", "tap 200,800"), phone.did)
        assertTrue(brain.histories[2].contains(RepeatGuard.reason("tap")))
        assertTrue(brain.histories[3].contains("a second time"))
    }

    @Test fun noProgressAsksForHelp() = runTest {
        val brain = Answers(*Array(30) { tap(500, 300) })
        val asked = mutableListOf<String>()
        val c = object : RunControl { override suspend fun help(reason: String, takingOver: Boolean) = "stop".also { asked += reason } }
        val s = RunLoop(brain, StillPhone(), "x", steps = "x", control = c).run()
        assertEquals("needs", s.status)
        assertEquals(listOf(NoProgress.REASON), asked)
        assertTrue(brain.histories.any { "changed nothing" in it }) // the model was told once before the person
    }

    @Test fun appRateLimitOnScreenStops() = runTest {
        var reads = 0
        val ocr = object : Ocr {
            override suspend fun read(s: Shot) = listOf(TextLine(if (++reads == 1) "首页" else "操作过于频繁，请稍后再试", 0, 0, 10, 10))
        }
        val asked = mutableListOf<String>()
        val c = object : RunControl { override suspend fun help(reason: String, takingOver: Boolean) = "stop".also { asked += reason } }
        val phone = StillPhone(still = false)
        val s = RunLoop(Answers(tap(500, 300), done), phone, "x", steps = "x", control = c, ocr = ocr).run()
        assertEquals("needs", s.status)
        assertEquals(listOf("${RunLoop.APP_LIMIT}操作过于频繁，请稍后再试"), asked)
        assertEquals(listOf("tap 500,300"), phone.did)
    }
}
