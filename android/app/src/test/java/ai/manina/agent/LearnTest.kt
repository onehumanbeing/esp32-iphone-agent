package ai.manina.agent

import ai.manina.agent.act.ActResult
import ai.manina.agent.act.readAct
import ai.manina.agent.api.Ask
import ai.manina.agent.capture.Shot
import ai.manina.agent.data.DraftStep
import ai.manina.agent.data.IntentLearner
import ai.manina.agent.data.Optimizer
import ai.manina.agent.data.PlanJudge
import ai.manina.agent.data.RecordedStep
import ai.manina.agent.data.Replan
import ai.manina.agent.data.SavedIntent
import ai.manina.agent.data.SavedRun
import ai.manina.agent.run.Brain
import ai.manina.agent.run.Phone
import ai.manina.agent.run.Replay
import ai.manina.agent.run.ReplayStep
import ai.manina.agent.run.RunLoop
import ai.manina.agent.run.Step
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/** Replay, learning from runs, PlanJudge, Replan and Optimize with AI. */
class LearnTest {
    private val n = Shot.THUMB_W * Shot.THUMB_H
    private fun gray(level: Int) = ByteArray(n) { level.toByte() }

    /** Shows [screens] in turn (the last one stays). */
    private class ScreenPhone(val screens: List<ByteArray>) : Phone {
        val did = mutableListOf<String>()
        private var i = 0
        override suspend fun shot() = Shot("img", 540, 960, 1080, 1920, 0, screens[minOf(i, screens.lastIndex)], ByteArray(0))
        private fun next(what: String) { did += what; i++ }
        override suspend fun tap(s: Shot, x: Double, y: Double, what: String) = next("tap ${s.toDevice(x, y)}")
        override suspend fun swipe(s: Shot, direction: String) = next("swipe $direction")
        override suspend fun back() = next("back")
        override suspend fun home() = next("home")
        override suspend fun type(text: String) = next("type $text")
        override suspend fun open(app: String): Boolean { next("open $app"); return true }
        override fun isInstalled(app: String) = false
        override suspend fun reset() {}
    }

    private class Brain1(val answers: MutableList<String>) : Brain {
        val asks = mutableListOf<String>()
        override suspend fun plan(goal: String, image: String, runId: String, ask: Ask): String { asks += ask.kind; return "1. planned" }
        override suspend fun act(goal: String, image: String, plan: String, history: String, runId: String): ActResult = readAct(answers.removeAt(0))
    }

    private val done = """{"op":"DONE","op_prob":0.9,"step":"done"}"""

    @Test fun similarScreens() {
        assertTrue(Shot.similar(gray(100), gray(105)))
        assertFalse(Shot.similar(gray(100), gray(160)))
        val a = gray(100)
        val b = a.copyOf().also { for (i in n / 2 until n / 2 + n / 50) it[i] = 0 } // 2% of pixels off: a badge, a cursor
        assertTrue(Shot.similar(a, b))
    }

    @Test fun decideAndWords() {
        fun step(json: String, sure: Boolean = true, ref: ByteArray? = gray(100)) = ReplayStep(JSONObject(json), sure, ref)
        assertNull(Replay.decide(step("""{"action":"tap","x":500,"y":500}"""), gray(100)))
        assertEquals("miss (screen differs)", Replay.decide(step("""{"action":"tap","x":500,"y":500}"""), gray(200)))
        assertEquals("unsure", Replay.decide(step("""{"action":"tap"}""", sure = false), gray(100)))
        assertEquals("no reference screen", Replay.decide(step("""{"action":"tap"}""", ref = null), gray(100)))
        assertNull(Replay.decide(step("""{"action":"open","app":"Settings"}""", ref = null), gray(0))) // from any screen
        assertEquals("not a move", Replay.decide(step("""{"action":"ai","goal":"x"}"""), gray(100)))
        assertEquals("up", Replay.direction(JSONObject("""{"x1":500,"y1":800,"x2":500,"y2":200}""")))
        assertEquals("Tap \"Wi-Fi\"", Replay.words(JSONObject("""{"action":"tap","x":1,"y":2,"label":"Wi-Fi"}""")))
        assertEquals("Tap an icon or picture (no text names it)", Replay.words(JSONObject("""{"action":"tap","x":1,"y":2}""")))
    }

    /** Recorded steps run without the model while the screen matches; the first miss hands over to it. */
    @Test fun replayThenModel() = runTest {
        val phone = ScreenPhone(listOf(gray(10), gray(60), gray(110)))
        val recorded = listOf(
            ReplayStep(JSONObject("""{"action":"tap","x":500,"y":250}"""), true, gray(10)),
            ReplayStep(JSONObject("""{"action":"tap","x":100,"y":100}"""), true, gray(60)),
            ReplayStep(JSONObject("""{"action":"tap","x":100,"y":100}"""), true, gray(250)), // differs: the model takes over
        )
        val brain = Brain1(mutableListOf(done))
        val s = RunLoop(brain, phone, "x", recorded = recorded).run()
        assertEquals("done", s.status)
        assertEquals(listOf("tap (540.0, 480.0)", "tap (108.0, 192.0)"), phone.did)
        assertEquals(listOf(RunLoop.REPLAY, RunLoop.REPLAY, "DONE"), s.steps.map { it.op })
        assertEquals(listOf(1, 2, 3), s.steps.map { it.n })
        assertEquals(true, s.steps[0].changed)
        assertEquals(listOf("plan"), brain.asks)
    }

    /** A saved plan: no planner call for the first round, and it is the plan PlanCache keeps. */
    @Test fun cachedPlanSkipsThePlanner() = runTest {
        val brain = Brain1(mutableListOf(done))
        val loop = RunLoop(brain, ScreenPhone(listOf(gray(10))), "x", cachedPlan = "1. Open Settings\n2. Tap Wi-Fi")
        val s = loop.run()
        assertEquals(emptyList<String>(), brain.asks)
        assertTrue(loop.usedCachedPlan)
        assertEquals("1. Open Settings\n2. Tap Wi-Fi", loop.firstPlan)
        assertEquals("1. Open Settings\n2. Tap Wi-Fi", s.plan)
        val fresh = RunLoop(Brain1(mutableListOf(done)), ScreenPhone(listOf(gray(10))), "x")
        fresh.run()
        assertFalse(fresh.usedCachedPlan)
        assertEquals("1. planned", fresh.firstPlan)
    }

    private fun run(dir: File, status: String, steps: List<Step>) =
        SavedRun("r1", "x", status, "", "", steps, 0, 1.0, false, dir)

    @Test fun learnRecordsMovesAndUndoes() {
        val root = Files.createTempDirectory("learn").toFile()
        val runDir = File(root, "run").apply { mkdirs() }
        File(runDir, "01.jpg").writeBytes(byteArrayOf(1))
        File(runDir, "02.jpg").writeBytes(byteArrayOf(2))
        val steps = listOf(
            Step(1, "TAP", "tap wifi", action = "tap", x = 500, y = 300, changed = true),
            Step(2, "TAP", "missed", action = "tap", x = 1, y = 1, changed = false),
            Step(3, "SWIPE", "", value = "up", action = "swipe", changed = true),
            Step(4, "DONE", "done"),
        )
        assertTrue(IntentLearner.shouldLearn("done", steps))
        assertFalse(IntentLearner.shouldLearn("needs", steps))
        assertFalse(IntentLearner.shouldLearn("done", steps.map { it.copy(op = RunLoop.REPLAY) }))
        val frames = File(root, "frames/i1")
        val old = listOf(RecordedStep("""{"action":"home"}""", true))
        val learned = IntentLearner.learn(SavedIntent(id = "i1", name = "n", prompt = "p", recorded = old), run(runDir, "done", steps), frames)!!
        assertEquals(2, learned.recorded.size)
        assertEquals("s01.jpg", learned.recorded[0].frame)
        assertTrue(File(frames, "s01.jpg").exists())
        val swipe = JSONObject(learned.recorded[1].action)
        assertEquals("up", swipe.getString("direction"))
        assertEquals(720 to 300, swipe.getInt("y1") to swipe.getInt("y2")) // the path, for the iPhone app
        assertEquals("r1", learned.learnedFrom)
        assertEquals(old, learned.previous)
        val undone = IntentLearner.undo(learned, frames)!!
        assertEquals(old, undone.recorded)
        assertNull(undone.learnedFrom)
        assertNull(IntentLearner.undo(undone, frames))
    }

    @Test fun planJudge() {
        assertEquals(PlanJudge.Next.Skip, PlanJudge.next(false, true, "1. a", false, false, "done"))
        assertEquals(PlanJudge.Next.Drop, PlanJudge.next(true, true, "1. a", true, true, "failed"))
        assertEquals(PlanJudge.Next.Skip, PlanJudge.next(true, true, "1. a", true, true, "stopped"))
        assertEquals(PlanJudge.Next.Keep, PlanJudge.next(true, true, "1. a", false, false, "done"))
        assertEquals(PlanJudge.Next.Skip, PlanJudge.next(true, false, "1. a", false, false, "done")) // learning off
        assertEquals(PlanJudge.Next.Judge("1. a"), PlanJudge.next(true, true, "1. a", false, false, "stopped"))
        assertEquals(true to "right app", PlanJudge.verdict("**YES**: right app"))
        assertEquals(false to "vague", PlanJudge.verdict("Note first\nNO - vague"))
        assertNull(PlanJudge.verdict("NOTE: hmm\nYesterday"))
    }

    @Test fun replanParseAndApply() {
        val item = SavedIntent(name = "Say ok", prompt = "Reply with a comment", steps = "Open WeChat\nTap Send",
            hints = listOf("old hint"), recorded = listOf(RecordedStep("""{"action":"type","text":"ok"}""", true, "s01.jpg")))
        assertEquals(listOf("Type \"ok\"", "Open WeChat", "Tap Send"), Replan.words(item))
        val p = Replan.parse("NAME: Comment\nSTEP 1: ai \"write a comment on what you see\"\nSTEP 3: drop\nHINTS:\n- Be short", 3)!!
        assertEquals(2, p.changes)
        val applied = Replan.apply(p, item)
        assertEquals("Comment", applied.name)
        assertEquals("ai", JSONObject(applied.recorded[0].action).getString("action"))
        assertEquals("s01.jpg", applied.recorded[0].frame)
        assertEquals("Open WeChat", applied.steps)
        assertEquals(listOf("Be short"), applied.hints)
        assertTrue(Replan.changes(p, item))
        assertNull(Replan.parse("I can't help", 3))
        assertTrue(Replan.input("Say ok", item).contains("1. Type \"ok\""))
    }

    @Test fun optimizer() {
        val steps = listOf(DraftStep(Step(1, "TAP", "tap plus", action = "tap", x = 900, y = 80, changed = false), verdict = false, note = "the + is top right"))
        assertEquals(1, Optimizer.corrections(steps))
        val input = Optimizer.input("Set an alarm", listOf("h"), "failed", steps)
        assertTrue(input.contains("[USER: wrong]"))
        assertTrue(input.contains("[USER NOTE: the + is top right]"))
        assertTrue(input.contains("(screen did not change)"))
        assertFalse(input.contains("\"n\""))
        val r = Optimizer.parse("PROMPT: Open Clock › Alarms, tap +\nHINTS:\n- The + is top right\n• Type the time")
        assertNotNull(r)
        assertEquals("Open Clock › Alarms, tap +", r!!.first)
        assertEquals(listOf("The + is top right", "Type the time"), r.second)
        assertNull(Optimizer.parse("HINTS:\n- x"))
    }
}
