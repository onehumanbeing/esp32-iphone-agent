package ai.manina.agent

import ai.manina.agent.act.AUTO_MIN_OP_PROB
import ai.manina.agent.act.Action
import ai.manina.agent.act.Decision
import ai.manina.agent.act.InvalidAnswer
import ai.manina.agent.act.decide
import ai.manina.agent.act.formatPlan
import ai.manina.agent.act.historyLine
import ai.manina.agent.act.historyText
import ai.manina.agent.act.lastStepDone
import ai.manina.agent.act.lineLeftAfter
import ai.manina.agent.act.planLines
import ai.manina.agent.act.readAct
import ai.manina.agent.act.shouldReplan
import ai.manina.agent.act.tapAction
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Same cases as the CLI's internal/act/act_test.go. */
class ActTest {
    @Test fun readAndDecide() {
        val r = readAct("""{"op":"TAP","op_prob":0.9,"step":"step 1","step_text":"Open Settings","point":{"x":100,"y":200},"present_prob":0.95,"confidence":0.9,"latency_ms":300,"plan":null}""")
        assertEquals(Decision("tap", 100.0, 200.0), decide(r, AUTO_MIN_OP_PROB))
        assertEquals("Open Settings", r.text)
        assertEquals(Decision("handback", reason = "unsure"), decide(r.copy(opProb = 0.5), AUTO_MIN_OP_PROB))
        assertEquals("done", decide(readAct("""{"op":"DONE","op_prob":0.8,"step":"done","latency_ms":1}"""), AUTO_MIN_OP_PROB).kind)
        assertEquals(Decision("swipe", direction = "up"), decide(readAct("""{"op":"SWIPE_UP","op_prob":0.8,"step":"step 2"}"""), AUTO_MIN_OP_PROB))
        assertEquals("lost", decide(readAct("""{"op":"TAP","op_prob":0.9,"step":"other"}"""), AUTO_MIN_OP_PROB).reason)
        assertEquals("offscreen", decide(readAct("""{"op":"TAP","op_prob":0.9,"step":"step 1","present_prob":0.2,"point":{"x":1,"y":2}}"""), AUTO_MIN_OP_PROB).reason)
        assertEquals("home", decide(readAct("""{"op":"HOME","op_prob":0.9,"step":"step 1"}"""), AUTO_MIN_OP_PROB).reason)
        assertEquals("type", decide(readAct("""{"op":"TYPE","op_prob":0.1,"step":"step 1"}"""), AUTO_MIN_OP_PROB).kind)
    }

    @Test fun rejectsMalformed() {
        for (bad in listOf("""{"op":"JUMP","op_prob":0.9,"step":"x"}""", """{"op":"TAP","op_prob":1.5,"step":"x"}""",
            """{"op":"TAP","op_prob":0.9}""", """{"op":"TAP","op_prob":0.9,"step":"x","box":[1,2]}""",
            """{"op":"TAP","op_prob":0.9,"step":"x","present_prob":2}""", "not json")) {
            try { readAct(bad); throw AssertionError("accepted $bad") } catch (e: InvalidAnswer) { }
        }
    }

    @Test fun history() {
        assertEquals("""{"action": "tap", "x": 500, "y": 500} -> screen changed""", historyLine(tapAction(270.0, 600.0, 540.0, 1200.0), true))
        assertEquals("""{"action": "type", "text": "你好"} -> unknown""", historyLine(Action("type", text = "你好"), null))
        assertEquals("""{"action": "open", "app": "设置"} -> screen did NOT change""", historyLine(Action("open", app = "设置"), false))
        // a Back or Home key the screen ignored: the model hears where the on-screen buttons are
        assertTrue(historyLine(Action("back"), false).contains("Back button of the navigation bar"))
        assertTrue(historyLine(Action("home"), false).contains("Home button of the navigation bar"))
        assertEquals("""{"action": "back"} -> screen changed""", historyLine(Action("back"), true))
        assertEquals("2\n3\n4\n5\n6", historyText((1..6).map { "$it" }))
        assertEquals("", historyText(emptyList()))
    }

    @Test fun plan() {
        assertEquals("1. Open Settings\n2. Tap WLAN", formatPlan(planLines("1. Open Settings\n\n2) Tap WLAN\n")))
        assertEquals(listOf("打开设置", "点WLAN"), planLines("1、打开设置\n2. 点WLAN"))
    }

    @Test fun replanAndLastStep() {
        assertTrue(shouldReplan(Decision("handback", reason = "lost"), 0))
        assertTrue(shouldReplan(Decision("tap"), 2))
        assertFalse(shouldReplan(Decision("tap"), 1))
        val plan = "1. 打开时钟\n2. 点\"计时\"\n3. 点\"开始\""
        val unsure = Decision("handback", reason = "unsure")
        assertTrue(lastStepDone(unsure, "点\"开始\"", plan, "点\"开始\"", true))
        assertFalse(lastStepDone(unsure, "点\"开始\"", plan, "点\"开始\"", false))
        assertFalse(lastStepDone(unsure, "点\"计时\"", plan, "点\"计时\"", true))
        assertFalse(lastStepDone(unsure, "点\"开始\"", plan, "点\"计时\"", true))
        assertFalse(lastStepDone(Decision("tap"), "点\"开始\"", plan, "点\"开始\"", true))
    }

    @org.junit.Test
    fun doneWithALineLeftNamesIt() {
        val plan = formatPlan(listOf("打开设置", "tap \"蓝牙\""))
        org.junit.Assert.assertEquals("tap \"蓝牙\"", lineLeftAfter(plan, "打开设置"))
        org.junit.Assert.assertNull(lineLeftAfter(plan, "tap \"蓝牙\""))
        org.junit.Assert.assertNull(lineLeftAfter(plan, ""))
        org.junit.Assert.assertNull(lineLeftAfter(plan, "something else"))
    }
}
