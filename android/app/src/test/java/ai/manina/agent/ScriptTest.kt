package ai.manina.agent

import ai.manina.agent.act.ActResult
import ai.manina.agent.act.readAct
import ai.manina.agent.api.Ask
import ai.manina.agent.capture.Shot
import ai.manina.agent.run.Brain
import ai.manina.agent.run.Phone
import ai.manina.agent.run.ReplayStep
import ai.manina.agent.run.RunControl
import ai.manina.agent.run.RunLoop
import ai.manina.agent.run.ScriptRun
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Intent scripts (ScriptRun): AI steps, Repeat until, steps for the person, skipped taps. */
class ScriptTest {
    private val n = Shot.THUMB_W * Shot.THUMB_H
    private fun gray(level: Int) = ByteArray(n) { level.toByte() }

    /** Each move shows the next screen. */
    private inner class Screens : Phone {
        val did = mutableListOf<String>()
        private var level = 10
        override suspend fun shot() = Shot("img", 540, 960, 1080, 1920, 0, gray(level), ByteArray(0))
        private fun next(what: String) { did += what; level = (level + 50) % 250 }
        override suspend fun tap(s: Shot, x: Double, y: Double, what: String) = next("tap")
        override suspend fun swipe(s: Shot, direction: String) = next("swipe $direction")
        override suspend fun back() = next("back")
        override suspend fun home() = next("home")
        override suspend fun type(text: String) = next("type $text")
        override suspend fun open(app: String): Boolean { next("open $app"); return true }
        override fun isInstalled(app: String) = false
        override suspend fun reset() {}
    }

    private class Answers(vararg a: String) : Brain {
        val left = a.toMutableList()
        val goals = mutableListOf<String>()
        val plans = mutableListOf<String>()
        override suspend fun plan(goal: String, image: String, runId: String, ask: Ask): String { plans += ask.kind; return "1. planned" }
        override suspend fun act(goal: String, image: String, plan: String, history: String, runId: String): ActResult {
            goals += goal
            return readAct(left.removeAt(0))
        }
    }

    private val done = """{"op":"DONE","op_prob":0.9,"step":"done"}"""
    private val swipe = """{"op":"SWIPE_UP","op_prob":0.9,"step":"scroll"}"""
    private val wait = """{"op":"WAIT","op_prob":0.9,"step":"check"}"""
    private fun step(json: String, ref: ByteArray? = null) = ReplayStep(JSONObject(json), true, ref)

    /** An AI step each round, then the until check; the second round's check holds and the run is done. */
    @Test fun repeatUntil() = runTest {
        val brain = Answers(swipe, done, wait, done, done)
        val s = RunLoop(brain, Screens(), "collect titles", recorded = listOf(step("""{"action":"ai","goal":"scroll once"}""")),
            until = "the list ends", maxLoops = 3).run()
        assertEquals("done", s.status)
        assertEquals("the list ends", s.answer)
        assertTrue(brain.goals[0].startsWith("scroll once\n(This is one part of: collect titles."))
        assertTrue(brain.goals[2].startsWith("Check only, do not act: is this true on the screen now: the list ends?"))
        assertEquals(emptyList<String>(), brain.plans) // a part asks no planner
        assertEquals(listOf("CHECK", "PROGRESS"), s.steps.map { it.op }.filter { it == "CHECK" || it == "PROGRESS" }.take(2))
    }

    /** Never true: the run ends after maxLoops rounds, not silently. */
    @Test fun roundsRunOut() = runTest {
        val s = RunLoop(Answers(done, wait, done, wait), Screens(), "x", recorded = listOf(step("""{"action":"ai","goal":"next"}""")),
            until = "over", maxLoops = 2).run()
        assertEquals("needs", s.status)
        assertEquals("still not true after 2 rounds: over", s.message)
    }

    /** A step for the person waits for them; skipped, the script goes on and then the model finishes the goal. */
    @Test fun manualStepThenModel() = runTest {
        val asked = mutableListOf<String>()
        val control = object : RunControl {
            override suspend fun help(reason: String, takingOver: Boolean): String { asked += reason; return "skip" }
        }
        val brain = Answers(done)
        val s = RunLoop(brain, Screens(), "x", control = control,
            recorded = listOf(step("""{"action":"manual","reason":"Log in"}"""))).run()
        assertEquals(listOf("Log in"), asked)
        assertEquals("done", s.status)
        assertEquals(listOf("plan"), brain.plans)
        assertEquals("SKIPPED", s.steps.first().op)
    }

    /** In a script, a tap whose screen differs and that nothing names is skipped; a labelled one would be repaired. */
    @Test fun unnamedTapSkipped() = runTest {
        val phone = Screens()
        val s = RunLoop(Answers(done), phone, "x", recorded = listOf(
            step("""{"action":"tap","x":500,"y":500}""", gray(240)),
            step("""{"action":"progress","text":"half way"}"""),
        )).run()
        assertEquals(emptyList<String>(), phone.did)
        assertEquals(listOf("SKIPPED", "PROGRESS", "DONE"), s.steps.map { it.op })
    }

    @Test fun repairGoalHasNoSpot() {
        val g = ScriptRun.repairGoal(JSONObject("""{"action":"tap","x":613,"y":702}"""), 4)
        assertTrue(g.startsWith("Recorded step 4 was: Tap an icon or picture"))
        assertTrue(!g.contains("613"))
    }

    /** Look ahead: the same run, the next look taking the still frame; a screen that moved while the model looked is asked again. */
    @Test fun lookAhead() = runTest {
        val phone = Screens()
        val s = RunLoop(Answers(swipe, done), phone, "x", lookAhead = true).run()
        assertEquals("done", s.status)
        assertEquals(listOf("swipe up"), phone.did)
        val moving = object : Phone by phone {
            var k = 0
            override suspend fun shot() = Shot("img", 540, 960, 1080, 1920, 0, gray(if (k++ == 1) 10 else 200), ByteArray(0))
        }
        val brain = Answers(swipe, done)
        RunLoop(brain, moving, "x", lookAhead = true).run()
        assertEquals(2, brain.goals.size) // the first answer was for a screen that changed: asked again, then done
    }
}
