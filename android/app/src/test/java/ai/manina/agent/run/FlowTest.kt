package ai.manina.agent.run

import ai.manina.agent.act.ActResult
import ai.manina.agent.act.readAct
import ai.manina.agent.api.Ask
import ai.manina.agent.capture.Shot
import ai.manina.agent.data.FlowStore
import kotlinx.coroutines.test.runTest
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Learned repeat flows (Flow.kt): what is learned, how a saved step is taken, and when the normal loop takes over. */
class FlowTest {
    private val n = Shot.THUMB_W * Shot.THUMB_H
    private fun shot() = Shot("img", 540, 960, 1080, 1920, 0, ByteArray(n), ByteArray(0))

    private fun step(n: Int, action: String, text: String, value: String = "", x: Int? = null, y: Int? = null) =
        Step(n, action.uppercase(), text, value = value, action = action, x = x, y = y)

    private val run = listOf(
        step(1, "open", "Open Settings", "Settings"),
        step(2, "tap", "Tap \"My device\"", x = 500, y = 250),
        step(3, "swipe", "Swipe up", "up"),
        step(4, "tap", "Tap \"All specs\"", x = 300, y = 800),
        step(5, "done", "done"),
    )

    @Test fun onlyACheckedDoneOnAPlainNavigationIsLearned() {
        val goal = "Open Settings, My device, All specs"
        assertTrue(Flow.verified("done", goal, run, doneChecked = true))
        assertFalse("not checked", Flow.verified("done", goal, run, doneChecked = false))
        assertFalse("not done", Flow.verified("needs", goal, run, doneChecked = true))
        assertFalse("a goal that pays", Flow.verified("done", "Open Taobao and pay the order", run, doneChecked = true))
        assertFalse("a step the app refused", Flow.verified("done", goal, run + step(6, "check", "refused") + step(7, "done", "done"), true))
        assertFalse("a step that sends", Flow.verified("done", goal, listOf(step(1, "tap", "Tap \"Send\"", x = 1, y = 1), step(2, "done", "done")), true))
        val sentBack = run.toMutableList().also { it.add(4, Step(5, "DONE", "done", action = RunLoop.DONE_CHECK)); it.add(2, Step(3, "TAP", "Tap", value = "replanned")) }
        assertNull("a sent-back done and a replan are left out", Flow.unlearnable("done", goal, sentBack, doneChecked = true))
        assertEquals(4, Flow.compileSteps(sentBack, goal) { "b" to (540 to 960) }!!.first.length())
        assertFalse("Home is not learned", Flow.verified("done", goal, listOf(step(1, "home", "Go home"), step(2, "done", "done")), true))
    }

    @Test fun aDetourIsLeftOutOfWhatIsLearned() {
        fun page(v: Int, digits: Int = 0) = ByteArray(n) { i -> if (i >= n - digits) 0 else v.toByte() }
        assertTrue("each move goes somewhere new", Flow.detours(listOf(1 to page(10), 2 to page(80), 3 to page(150))).isEmpty())
        // 2 → 3 → (back) 4 shows step 2's screen again: steps 2 and 3 led nowhere, 4 goes on from the same screen
        assertEquals(setOf(2, 3), Flow.detours(listOf(1 to page(10), 2 to page(80), 3 to page(150), 4 to page(80), 5 to page(220))))
        val d = n / 100 // a digit: 1% of the picture
        assertTrue("calculator digits", Flow.detours(listOf(1 to page(200), 2 to page(200, d), 3 to page(200, 2 * d), 4 to page(200, 3 * d))).isEmpty())
        val refused = Step(3, "", "lost", value = "Nothing was done", action = "check")
        assertTrue("a refusal where nothing happened is left out", Flow.verified("done", "g", run.toMutableList().also { it.add(2, refused) }, true))
        assertFalse("a refusal for a reason is not", Flow.verified("done", "g", run.toMutableList().also { it.add(2, refused.copy(text = "Read the result instead of tapping the answer.")) }, true))
    }

    @Test fun aTapIsLearnedWithItsOwnLabelNotTheGoal() {
        assertEquals("我的设备", Flow.tapLabel("点\"我的设备\"", "打开设置"))
        assertEquals("General", Flow.tapLabel("Tap General.", "Open Settings"))
        assertNull(Flow.tapLabel("向上滑动屏幕", "打开设置，进入“声音与振动”"))
        assertNull(Flow.tapLabel("Scroll down to Sounds", "Open Settings, then Sounds"))
        assertNull(Flow.tapLabel("Open Settings, then General, then About", "Open Settings, then General, then About"))
        assertNull(Flow.tapLabel("open settings then general", "Open Settings then General"))
    }

    @Test fun compileStepsCarryEachTapsPictureAndPixels() {
        val (steps, local) = Flow.compileSteps(run, "Open Settings, My device, All specs") { "b64-$it" to (540 to 960) }!!
        assertEquals(4, steps.length())
        assertEquals("OPEN", steps.getJSONObject(0).getString("op"))
        assertEquals("Settings", steps.getJSONObject(0).getString("app"))
        val tap = steps.getJSONObject(1)
        assertEquals("TAP", tap.getString("op"))
        assertEquals(270.0, tap.getDouble("x"), 0.01)
        assertEquals(240.0, tap.getDouble("y"), 0.01)
        assertEquals("My device", tap.getString("what"))
        assertEquals("b64-2", tap.getString("image"))
        assertEquals("SWIPE_UP", steps.getJSONObject(2).getString("op"))
        assertEquals(0.5, local[2]!!.first!!, 1e-9)
        val idle = run.toMutableList().also { it.add(3, step(9, "tap", "Tap the title", x = 500, y = 90).copy(changed = false)); it.add(4, step(10, "swipe", "Swipe up", "up").copy(changed = false)) }
        assertEquals("a tap or swipe that changed nothing is left out", 4, Flow.compileSteps(idle, "g") { "b64-$it" to (540 to 960) }!!.first.length())
        assertNull("a tap with no picture is not sent", Flow.compileSteps(run, "g") { null })
        assertNull("a second launch is not learned", Flow.compileSteps(run + step(6, "open", "Open Clock", "Clock"), "g") { "x" to (1 to 1) })
    }

    private fun compiled(vararg steps: JSONObject, rate: Any = 1.0) = JSONObject().put("id", "flow_1")
        .put("flow", JSONObject().put("schema", "CompiledReflexFlow.v1").put("steps", JSONArray().also { a -> steps.forEach { a.put(it) } }))
        .put("stats", JSONObject().put("self_check_pass_rate", rate))

    private fun open() = JSONObject().put("kind", "deterministic_op").put("op", "OPEN").put("app", "Settings").put("source_step_n", 1)
    private fun locate(what: String, n: Int) = JSONObject().put("kind", "reflex_locate").put("op", "TAP").put("what", what)
        .put("source_step_n", n).put("self_check", JSONObject().put("passed", true))

    @Test fun theCompiledFlowKeepsTheTapsPlaceAndRefusesALostText() {
        val local = mapOf(2 to (0.5 to null), 3 to (null to "weather"))
        val l = Flow.learned(compiled(open(), locate("My device", 2)), "g", "", "Settings", 4, local, "run")!!
        assertEquals(0.5, l.flow[1].ox!!, 1e-9)
        assertTrue(Flow.usable(l))
        val typed = JSONObject().put("kind", "reflex_type").put("op", "TYPE").put("source_step_n", 9)
        assertNull("a TYPE whose text is not the learned one", Flow.learned(compiled(typed), "g", "", "", 4, local, "run"))
        assertNull("more steps than were sent", Flow.learned(compiled(open(), open()), "g", "", "", 1, local, "run"))
        val unchecked = JSONObject().put("kind", "reflex_locate").put("op", "TAP").put("what", "X")
        assertTrue("a tap the compiler couldn't check is kept (replayed on the stricter gate)", Flow.usable(Flow.learned(compiled(open(), unchecked), "g", "", "", 4, local, "run")!!))
        val fixed = JSONObject().put("kind", "deterministic_op").put("op", "TAP").put("x", 1).put("y", 1)
        assertFalse("a tap at a fixed point", Flow.usable(Flow.learned(compiled(open(), locate("X", 2), fixed), "g", "", "", 4, local, "run")!!))
        assertFalse("half its taps failed the check", Flow.usable(Flow.learned(compiled(open(), locate("X", 2), rate = 0.4), "g", "", "", 4, local, "run")!!))
    }

    @Test fun aRowIsTappedWhereTheLearnedRunTappedIt() {
        val box = listOf(20.0, 100.0, 520.0, 160.0)
        assertEquals(20.0 + 0.88 * 500, Flow.rowPoint(270.0, 130.0, box, 0.95, 540).first, 0.5) // a switch at the right edge stays a switch
        assertEquals(20.0 + 0.22 * 500, Flow.rowPoint(270.0, 130.0, box, null, 540).first, 0.5)
        assertEquals(270.0 to 130.0, Flow.rowPoint(270.0, 130.0, listOf(200.0, 100.0, 340.0, 160.0), null, 540))
        assertEquals(270.0 to 130.0, Flow.rowPoint(270.0, 130.0, null, 0.5, 540))
    }

    /** The service, scripted: each step call takes the next reply. */
    private class Service(vararg replies: Any) : Flows {
        val replies = replies.toMutableList()
        val bodies = mutableListOf<JSONObject>()
        override suspend fun flow(method: String, body: JSONObject, runId: String): JSONObject {
            bodies += body
            val r = replies.removeAt(0)
            if (r is Exception) throw r
            return r as JSONObject
        }
    }

    private fun hit(op: String, present: Double = 0.9, x: Double = 270.0, y: Double = 130.0, app: String? = null) = JSONObject()
        .put("status", "reflex_hit").put("advance_step", true).put("present_prob", present)
        .put("action", JSONObject().put("op", op).put("point", JSONObject().put("x", x).put("y", y)).also { a -> app?.let { a.put("app", it) } })

    private fun recovered(stepText: String) = JSONObject().put("status", "reflex_miss_recovered").put("advance_step", false)
        .put("action", JSONObject().put("op", "TAP").put("op_prob", 0.9).put("present_prob", 0.95).put("step_text", stepText)
            .put("point", JSONObject().put("x", 100).put("y", 200)))

    private fun learned(vararg steps: JSONObject) = Learned("g", "", "Settings", "flow_1", 1.0, steps.map { FlowStep(it) })

    @Test fun aHitNeedsTheServicesGate() = runTest {
        val low = FlowReplay(learned(locate("My device", 2)), Service(hit("TAP", present = 0.74)), "r")
        assertNull(low.next(shot(), "", true))
        assertTrue(low.over)
        val ok = FlowReplay(learned(locate("My device", 2)), Service(hit("TAP", present = 0.75)), "r")
        val c = ok.next(shot(), "", true) as FlowChoice.Act
        assertEquals("TAP", c.result.op)
        assertEquals(1, ok.hits)
    }

    @Test fun aStepLeftToTheModelTakesItsTapAsTheNormalLoopWould() = runTest {
        val dyn = JSONObject().put("kind", "dynamic_act").put("op", "TAP").put("source_step_n", 2)
        fun reply(present: Double) = JSONObject().put("status", "dynamic_act_executed").put("advance_step", true)
            .put("action", JSONObject().put("op", "TAP").put("op_prob", 0.99).put("present_prob", present).put("step_text", "Tap My device")
                .put("point", JSONObject().put("x", 270).put("y", 400)))
        assertTrue(FlowReplay(learned(dyn), Service(reply(0.84)), "r").next(shot(), "", true) is FlowChoice.Act)
        assertNull(FlowReplay(learned(dyn), Service(reply(0.4)), "r").next(shot(), "", true))
    }

    @Test fun aFoundTapTheCompilerCouldNotCheckNeedsTheStricterGate() = runTest {
        val unchecked = JSONObject().put("kind", "reflex_locate").put("op", "TAP").put("what", "X").put("source_step_n", 2)
        assertNull(FlowReplay(learned(unchecked), Service(hit("TAP", present = 0.8)), "r").next(shot(), "", true))
        assertTrue(FlowReplay(learned(unchecked), Service(hit("TAP", present = 0.92)), "r").next(shot(), "", true) is FlowChoice.Act)
    }

    private fun swipe() = JSONObject().put("kind", "deterministic_op").put("op", "SWIPE_UP").put("source_step_n", 3)

    @Test fun movesThatNeedNoLookingAreMadeWithNoRequest() = runTest {
        val service = Service(hit("TAP"))
        val f = FlowReplay(learned(open(), locate("Sound", 4)), service, "r")
        assertEquals("OPEN", (f.next(shot(), "", true) as FlowChoice.Act).result.op)
        assertTrue("the launch asked nothing", service.bodies.isEmpty())
        assertEquals("TAP", (f.next(shot(), "", true) as FlowChoice.Act).result.op)
        assertEquals(1, f.local)
    }

    @Test fun swipesAreLeftOutWhenTheNextTapAlreadyShows() = runTest {
        val shows = Service(hit("TAP"))
        val f = FlowReplay(learned(open(), swipe(), swipe(), locate("Sound", 4)), shows, "r")
        f.next(shot(), "", true)
        val c = f.next(shot(), "", true) as FlowChoice.Act
        assertEquals("TAP", c.result.op)
        assertEquals(2, f.skipped)
        assertEquals("DONE", (f.next(shot(), "", true) as FlowChoice.Act).result.op)
        val missing = JSONObject().put("status", "reflex_miss_recovered").put("advance_step", false).put("action", JSONObject().put("op", "SWIPE_UP"))
        val g = FlowReplay(learned(open(), swipe(), locate("Sound", 3)), Service(missing, hit("TAP")), "r")
        g.next(shot(), "", true)
        assertEquals("not there yet: the swipe", "SWIPE_UP", (g.next(shot(), "", true) as FlowChoice.Act).result.op)
        assertEquals("a look ahead isn't a miss", 0, g.recovered)
        assertEquals("TAP", (g.next(shot(), "", true) as FlowChoice.Act).result.op)
    }

    @Test fun oneRecoveredMissGoesOnTwoInARowLeave() = runTest {
        val f = FlowReplay(learned(locate("A", 1), locate("B", 2), locate("C", 3)),
            Service(recovered("Close the popup"), hit("TAP"), recovered("Close the popup"), recovered("Close it again")), "r")
        assertTrue(f.next(shot(), "", true) is FlowChoice.Act)
        assertFalse(f.over)
        assertTrue("the hit after it resets the count", f.next(shot(), "", true) is FlowChoice.Act)
        assertTrue(f.next(shot(), "", true) is FlowChoice.Act)
        assertTrue(f.next(shot(), "", true) is FlowChoice.Act)
        assertTrue("two misses in a row", f.over)
        assertNull(f.next(shot(), "", true))
    }

    @Test fun aSensitiveStepAsksBeforeAnyCall() = runTest {
        val service = Service()
        val pay = locate("Pay now", 1)
        assertEquals("Pay now", (FlowReplay(learned(pay), service, "r").next(shot(), "", true) as FlowChoice.Ask).label)
        val final = locate("Archive", 1).put("final", true)
        assertTrue(FlowReplay(learned(final), service, "r").next(shot(), "", true) is FlowChoice.Ask)
        assertTrue("nothing was sent", service.bodies.isEmpty())
        val asked = JSONObject().put("status", "approval_required").put("requires_approval", true).put("confirm_reason", "Sends a message")
        assertEquals("Sends a message", (FlowReplay(learned(locate("Next", 1)), Service(asked), "r").next(shot(), "", true) as FlowChoice.Ask).label)
    }

    @Test fun anUnchangedScreenAfterASavedStepLeavesTheFlow() = runTest {
        val f = FlowReplay(learned(open(), locate("B", 2)), Service(hit("OPEN", app = "Settings")), "r")
        assertEquals("OPEN", (f.next(shot(), "", true) as FlowChoice.Act).result.op)
        assertNull(f.next(shot(), "", changed = false))
    }

    @Test fun theEndOfTheSavedStepsIsADone() = runTest {
        val f = FlowReplay(learned(open()), Service(hit("OPEN", app = "Settings")), "r")
        f.next(shot(), "", true)
        assertEquals("DONE", (f.next(shot(), "", true) as FlowChoice.Act).result.op)
        assertFalse("the end isn't asked again when the screen moves", f.undo())
    }

    private class TilePhone : Phone {
        val did = mutableListOf<String>()
        private var page = 10
        private val n = Shot.THUMB_W * Shot.THUMB_H
        override suspend fun shot(): Shot = Shot("img", 540, 960, 1080, 1920, 0, ByteArray(n) { page.toByte() }, ByteArray(0))
        override suspend fun open(app: String): Boolean { did += "open $app"; page += 60; return true }
        override suspend fun tap(s: Shot, x: Double, y: Double, what: String) { did += "tap ${x.toInt()}"; page += 60 }
        override suspend fun swipe(s: Shot, direction: String) { did += "swipe"; page += 60 }
        override suspend fun back() { did += "back" }
        override suspend fun home() { did += "home" }
        override suspend fun type(text: String) { did += "type" }
        override fun isInstalled(app: String) = false
        override suspend fun reset() {}
    }

    private class Model(val service: Flows?, val acts: MutableList<String>, val checks: MutableList<String>) : Brain {
        val asks = mutableListOf<String>()
        var actCalls = 0
        override suspend fun plan(goal: String, image: String, runId: String, ask: Ask): String {
            asks += ask.kind
            return if (ask.kind == "check") checks.removeAt(0) else "1. Tap a tile"
        }
        override suspend fun act(goal: String, image: String, plan: String, history: String, runId: String): ActResult {
            actCalls++
            return readAct(acts.removeAt(0))
        }
        override val flows: Flows? get() = service
    }

    private val tap = """{"op":"TAP","op_prob":0.9,"step":"item","step_text":"Tap a tile","point":{"x":270,"y":480},"present_prob":0.9}"""
    private val done = """{"op":"DONE","op_prob":0.9,"step":"done"}"""

    @Test fun aLearnedRunTakesNoActCallAndItsEndIsChecked() = runTest {
        val service = Service(hit("TAP", x = 270.0, y = 130.0))
        val brain = Model(service, mutableListOf(), mutableListOf("1. DONE"))
        val phone = TilePhone()
        val loop = RunLoop(brain, phone, "g", learned = learned(open(), locate("My device", 2)))
        val s = loop.run()
        assertEquals("done", s.status)
        assertEquals(0, brain.actCalls)
        assertEquals("no planner but the end check", listOf("check"), brain.asks)
        assertEquals(listOf("open Settings", "tap 270"), phone.did)
        assertTrue(loop.doneChecked)
        assertTrue("the launch asks nothing; the locate step sends its picture", service.bodies.size == 1 && service.bodies[0].has("image"))
    }

    @Test fun aReplayEndingOnTheLearnedEndScreenNeedsNoCheck() = runTest {
        val brain = Model(Service(hit("TAP", x = 270.0, y = 130.0)), mutableListOf(), mutableListOf())
        // TilePhone: each move changes the whole picture by 60 levels; after the launch and the tap it shows 130
        val loop = RunLoop(brain, TilePhone(), "g", learned = learned(open(), locate("My device", 2)), learnedEnd = ByteArray(n) { 130.toByte() })
        assertEquals("done", loop.run().status)
        assertTrue("no check", brain.asks.isEmpty())
        assertTrue(loop.doneChecked)
    }

    @Test fun aFailingServiceFallsBackToTheModel() = runTest {
        val service = Service(ai.manina.agent.api.ApiError(503, "unavailable", "busy"))
        val brain = Model(service, mutableListOf(tap, done), mutableListOf())
        val s = RunLoop(brain, TilePhone(), "g", learned = learned(locate("My device", 2))).run()
        assertEquals("done", s.status)
        assertEquals(2, brain.actCalls)
        assertEquals("plan", brain.asks.first())
    }

    @Test fun aSensitiveSavedStepWaitsForThePerson() = runTest {
        val brain = Model(Service(), mutableListOf(done), mutableListOf())
        val asked = mutableListOf<String>()
        val control = object : RunControl { override suspend fun help(reason: String, takingOver: Boolean): String { asked += reason; return "skip" } }
        val s = RunLoop(brain, TilePhone(), "g", control = control, learned = learned(locate("Delete all", 1))).run()
        assertEquals(listOf(RunLoop.CONFIRM + "irreversible:Delete all"), asked)
        assertEquals("done", s.status)
    }

    @Test fun aRepeatThatMayBeLearnedHasItsBlankDoneChecked() = runTest {
        val brain = Model(null, mutableListOf(tap, done), mutableListOf("1. DONE"))
        val loop = RunLoop(brain, TilePhone(), "g", learnable = true)
        assertEquals("done", loop.run().status)
        assertEquals(listOf("plan", "check"), brain.asks)
        assertTrue(loop.doneChecked)
        val plain = Model(null, mutableListOf(tap, done), mutableListOf())
        val once = RunLoop(plain, TilePhone(), "g")
        once.run()
        assertEquals("a first run costs nothing more", listOf("plan"), plain.asks)
        assertFalse(once.doneChecked)
    }

    @Test fun anAnswerTheLastCheckReadIsCheckedWithNoChecksLeft() = runTest {
        fun said(v: String) = """{"op":"DONE","op_prob":0.9,"step":"done","answer":"$v"}"""
        val brain = Model(null, mutableListOf(tap, said("200"), said("200"), said("217")), mutableListOf("1. Tap the equals key", "1. DONE: 217"))
        val loop = RunLoop(brain, TilePhone(), "g", learnable = true)
        assertEquals("done", loop.run().status)
        assertEquals(listOf("plan", "check", "check"), brain.asks)
        assertTrue(loop.doneChecked)
    }

    @Test fun theStoreFindsOnlyTheExactGoalAndSteps() {
        val dir = java.nio.file.Files.createTempDirectory("flows").toFile()
        val store = FlowStore(java.io.File(dir, "flows.json"))
        val l = Learned("  Open Settings ", "", "Settings", "flow_1", 1.0, listOf(FlowStep(open()), FlowStep(locate("A", 2), ox = 0.4)), "run1")
        store.save(l)
        assertNotNull(store.find("Open Settings", ""))
        assertEquals(0.4, store.find("Open Settings", "")!!.flow[1].ox!!, 1e-9)
        assertNull(store.find("Open Settings now", ""))
        assertNull(store.find("Open Settings", "1. Tap A"))
        store.forgetRun("run1")
        assertNull(store.find("Open Settings", ""))
        dir.deleteRecursively()
    }

    @Test fun learnedRepeatsIsOptInAndGatedByLearnFromRuns() {
        val m = mutableMapOf<String, Any?>()
        val settings = ai.manina.agent.data.AppSettings(object : ai.manina.agent.data.KeyValues {
            override fun bool(key: String, default: Boolean) = m[key] as? Boolean ?: default
            override fun putBool(key: String, value: Boolean) { m[key] = value }
            override fun string(key: String) = m[key] as? String
            override fun putString(key: String, value: String?) { m[key] = value }
        })
        assertFalse("opt-in default off", settings.learnedRepeats)
        assertFalse(ai.manina.agent.service.AfterRun.canLearnRepeats(settings))
        settings.learnedRepeats = true
        assertTrue(ai.manina.agent.service.AfterRun.canLearnRepeats(settings))
        settings.learnFromRuns = false
        assertFalse("learnFromRuns off blocks flow learning", ai.manina.agent.service.AfterRun.canLearnRepeats(settings))
    }

    @Test fun compileGateBlocksSaveAfterWrongDeleteOrClear() {
        val gate = ai.manina.agent.service.FlowCompileGate()
        var saved = 0

        // Normal run commits when still allowed.
        val okJob = kotlinx.coroutines.Job()
        assertTrue(gate.track("r-ok", okJob))
        assertTrue(gate.commit("r-ok", stillAllowed = { true }) { saved++ })
        gate.untrack("r-ok", okJob)
        assertEquals(1, saved)

        // Marking wrong or deleting during compile cancels the job and blocks commit.
        val wrongJob = kotlinx.coroutines.Job()
        assertTrue(gate.track("r-wrong", wrongJob))
        var forgot = false
        gate.reject("r-wrong") { forgot = true }
        assertTrue(forgot)
        assertTrue(wrongJob.isCancelled)
        assertFalse(gate.commit("r-wrong", stillAllowed = { true }) { saved++ })
        assertEquals(1, saved)

        // Rejecting before track cancels immediately and refuses to start.
        val lateJob = kotlinx.coroutines.Job()
        assertFalse(gate.track("r-wrong", lateJob))
        assertTrue(lateJob.isCancelled)

        // Bulk delete cancels only missing runs.
        val goneJob = kotlinx.coroutines.Job()
        val keptJob = kotlinx.coroutines.Job()
        assertTrue(gate.track("r-gone", goneJob))
        assertTrue(gate.track("r-kept", keptJob))
        gate.rejectMissing { it == "r-kept" }
        assertTrue(goneJob.isCancelled)
        assertFalse(keptJob.isCancelled)
        assertFalse(gate.commit("r-gone", stillAllowed = { true }) { saved++ })
        assertTrue(gate.commit("r-kept", stillAllowed = { true }) { saved++ })
        assertEquals(2, saved)

        // Direct delete / review-marked-wrong / settings-off checked via stillAllowed blocks commit.
        val deniedJob = kotlinx.coroutines.Job()
        assertTrue(gate.track("r-denied", deniedJob))
        assertFalse(gate.commit("r-denied", stillAllowed = { false }) { saved++ })
        assertEquals(2, saved)

        // Turning off Learned repeats rejects all in-flight compilations.
        val clearedJob = kotlinx.coroutines.Job()
        assertTrue(gate.track("r-cleared", clearedJob))
        gate.rejectAll()
        assertTrue(clearedJob.isCancelled)
        assertFalse(gate.commit("r-cleared", stillAllowed = { true }) { saved++ })
        assertEquals(2, saved)
    }
}
