package ai.manina.agent.run

import ai.manina.agent.act.Action
import ai.manina.agent.act.ActResult
import ai.manina.agent.act.readAct
import ai.manina.agent.api.Ask
import ai.manina.agent.capture.Shot
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The same round of taps over and over (C, 1, 2, +, 3 on a calculator): told once, then handed back. */
class TapCycleTest {
    private val keys = listOf(Action("tap", 170, 540), Action("tap", 170, 815), Action("tap", 390, 815), Action("tap", 830, 815), Action("tap", 610, 815))

    @Test fun aRoundDoneFourTimesIsHeldOnceThenStuck() {
        val sent = List(4 * 5 - 1) { keys[it % 5] } // three rounds and four taps; the next tap ends the fourth
        assertTrue(TapCycle.repeated(sent, keys[4], null))
        assertFalse(TapCycle.repeated(sent.drop(1), keys[4], null)) // three rounds only
        assertFalse(TapCycle.repeated(sent, keys[0], null)) // not the round's next tap
        val after = sent + keys[4] + keys[0]
        assertFalse(TapCycle.repeated(after, keys[1], 19)) // held at 19: not held again at once...
        assertTrue(TapCycle.again(after, keys[1], 19)) // ...but the round going on is stuck
        assertFalse(TapCycle.again(after, Action("swipe", direction = "up"), 19))
    }

    @Test fun twoMovesAreLeftToPingPongAndTypingIsNotARound() {
        val ab = List(11) { keys[it % 2] }
        assertFalse(TapCycle.repeated(ab, keys[1], null)) // two places: PingPong's
        val withType = List(11) { if (it % 3 == 2) Action("type", text = "x") else keys[it % 3] }
        assertFalse(TapCycle.repeated(withType, Action("type", text = "x"), null))
    }

    @Test fun aGoalThatAsksForRepeatsGetsMoreRounds() {
        assertEquals(TapCycle.ROUNDS, TapCycle.rounds("Use Calculator to compute 12+34"))
        assertEquals(11, TapCycle.rounds("Add 1, 2 and 3 to the total 10 times"))
        val sent = List(4 * 5 - 1) { keys[it % 5] }
        assertFalse(TapCycle.repeated(sent, keys[4], null, rounds = 11))
    }

    private class Phone1 : Phone {
        val taps = mutableListOf<Pair<Double, Double>>()
        private var level = 0
        override suspend fun shot(): Shot { level = (level + 40) % 240; return Shot("img", 540, 1200, 1080, 2400, 0, ByteArray(Shot.THUMB_W * Shot.THUMB_H) { level.toByte() }, ByteArray(0)) }
        override suspend fun tap(s: Shot, x: Double, y: Double, what: String) { taps += x to y }
        override suspend fun swipe(s: Shot, direction: String) {}
        override suspend fun back() {}
        override suspend fun home() {}
        override suspend fun type(text: String) {}
        override suspend fun open(app: String) = true
        override fun isInstalled(app: String) = false
        override suspend fun reset() {}
    }

    /** The model keeps going round C, 1, 2, +, 3: told after four rounds, after four more replanned, then the person is asked. */
    @Test fun aRunGoingRoundIsHandedBack() = runTest {
        val points = listOf(90 to 650, 90 to 980, 200 to 980, 420 to 980, 310 to 980) // C, 1, 2, +, 3 on a 540 x 1200 frame
        val plans = mutableListOf<String>()
        val phone = Phone1()
        val brain = object : Brain { // the next key after the taps sent, as the real model did (a held tap is asked again)
            override suspend fun plan(goal: String, image: String, runId: String, ask: Ask): String { plans += ask.kind; return "1. Tap \"C\"\n2. Tap \"1\"" }
            override suspend fun act(goal: String, image: String, plan: String, history: String, runId: String): ActResult {
                val (x, y) = points[phone.taps.size % 5]
                return readAct("""{"op":"TAP","op_prob":0.9,"step":"step 1","step_text":"Tap a key","point":{"x":$x,"y":$y},"present_prob":0.9}""")
            }
        }
        val loop = RunLoop(brain, phone, "Use Calculator to compute 12+34")
        val s = loop.run()
        assertTrue("${s.status} ${s.message} ${phone.taps.size} ${loop.history.takeLast(3)}", loop.history.any { it.contains(TapCycle.REASON.take(40)) })
        assertTrue("ended at ${phone.taps.size} taps ${s.status} plans=$plans " + loop.history.filter { "blocked" in it }.map { it.take(70) }, phone.taps.size <= 45)
        assertTrue(s.status != "max_steps")
        assertTrue(plans.count { it == "replan" } >= 1)
    }
}
