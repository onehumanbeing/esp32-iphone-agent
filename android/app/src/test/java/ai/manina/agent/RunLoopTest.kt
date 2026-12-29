package ai.manina.agent

import ai.manina.agent.act.ActResult
import ai.manina.agent.act.readAct
import ai.manina.agent.api.ApiError
import ai.manina.agent.api.Ask
import ai.manina.agent.capture.SecureScreen
import ai.manina.agent.capture.Shot
import ai.manina.agent.run.Brain
import ai.manina.agent.run.Phone
import ai.manina.agent.run.RunControl
import ai.manina.agent.run.RunLoop
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RunLoopTest {
    private val n = Shot.THUMB_W * Shot.THUMB_H

    /** Each shot gets a different gray level so the screen always "changed". */
    private inner class FakePhone(var secure: Boolean = false, val blurred: Boolean = false) : Phone {
        val did = mutableListOf<String>()
        private var level = 0
        override suspend fun shot(): Shot {
            if (secure) throw SecureScreen(blurred)
            level += 40
            return Shot("img", 540, 960, 1080, 1920, 0, ByteArray(n) { level.toByte() }, ByteArray(0))
        }
        override suspend fun tap(s: Shot, x: Double, y: Double, what: String) { did += "tap ${s.toDevice(x, y)}" }
        override suspend fun swipe(s: Shot, direction: String) { did += "swipe $direction" }
        override suspend fun back() { did += "back" }
        override suspend fun home() { did += "home" }
        override suspend fun key(name: String) { did += "key $name" }
        override suspend fun type(text: String) { did += "type $text" }
        override suspend fun open(app: String): Boolean { did += "open $app"; return true }
        override fun isInstalled(app: String) = false
        override suspend fun reset() { did += "reset" }
    }

    /** The model's KEY (Return after typing a search): the board's Enter, and the run goes on (was: invalid_answer). */
    @Test fun aReturnKeyIsPressed() = runTest {
        val phone = FakePhone()
        val brain = FakeBrain(mutableListOf(
            """{"op":"KEY","op_prob":0.75,"step":"step 1","step_text":"Submit","key":"return","combo":"return"}""",
            """{"op":"KEY","op_prob":0.75,"step":"step 1","step_text":"Submit","key":"f5"}""",
            """{"op":"DONE","op_prob":0.9,"step":"done"}""",
        ))
        val loop = RunLoop(brain, phone, "Search", steps = "Submit")
        assertEquals("done", loop.run().status)
        assertEquals(listOf("key enter"), phone.did) // f5: the model is told to tap the button, nothing pressed
        assertTrue(loop.history.any { "\"key\": \"enter\"" in it })
    }

    /** A step the model isn't sure of: nothing is tapped, the model looks again, and the run goes on (was: asks the person). */
    @Test fun anUnsureStepGoesBackToTheModel() = runTest {
        val phone = FakePhone()
        val unsure = """{"op":"TAP","op_prob":0.4,"step":"step 1","step_text":"Clear the search","point":{"x":270,"y":480},"present_prob":0.9}"""
        val brain = FakeBrain(mutableListOf(
            unsure,
            """{"op":"TAP","op_prob":0.9,"step":"step 1","step_text":"Clear the search","point":{"x":270,"y":480},"present_prob":0.9}""",
            """{"op":"DONE","op_prob":0.9,"step":"done"}""",
        ))
        val loop = RunLoop(brain, phone, "Search", steps = "Clear the search")
        assertEquals("done", loop.run().status)
        assertEquals(1, phone.did.count { it.startsWith("tap") })
        assertTrue(loop.history.any { "too unsure" in it })
        // unsure every time: the person is asked at the third
        val stuck = RunLoop(FakeBrain(MutableList(3) { unsure }), FakePhone(), "Search", steps = "Clear the search").run()
        assertEquals("needs", stuck.status)
    }

    private class FakeBrain(val answers: MutableList<String>, val plan: () -> String = { "1. 打开设置\n2. 点WLAN" }) : Brain {
        val asks = mutableListOf<String>()
        override suspend fun plan(goal: String, image: String, runId: String, ask: Ask): String { asks += ask.kind; return plan() }
        override suspend fun act(goal: String, image: String, plan: String, history: String, runId: String): ActResult {
            val a = answers.removeAt(0)
            if (a.startsWith("!")) throw ApiError.from(a.substring(1).toInt(), "")
            return readAct(a)
        }
    }

    @Test fun repeatedScrollDoesNotFinishTheTask() = runTest {
        val phone = FakePhone()
        val strong = """{"op":"SWIPE_UP","op_prob":0.95,"step":"step 1","step_text":"Swipe up"}"""
        val weak = """{"op":"SWIPE_UP","op_prob":0.3,"step":"step 1","step_text":"Swipe up"}"""
        val brain = FakeBrain(mutableListOf(strong, weak, """{"op":"DONE","op_prob":1,"step":"done"}"""))
        val state = RunLoop(brain, phone, "Show the last entry", steps = "Swipe up").run()
        assertEquals("DONE", state.steps.last().op)
        assertEquals("handback", ai.manina.agent.act.decide(readAct(strong.replace("step 1", "done")), 0.7).kind)
    }

    @Test fun droppedStartsDoNotSendHomeTwiceOnAnUnchangedScreen() = runTest {
        var homes = 0
        val phone = object : Phone by DroppedLaunches() {
            override suspend fun open(app: String) = false
            override suspend fun home() { homes++ }
        }
        val open = """{"op":"OPEN","op_prob":1,"step":"step 1","step_text":"Open Pebble","app":"Pebble"}"""
        val brain = FakeBrain(mutableListOf(open, open, """{"op":"DONE","op_prob":1,"step":"done"}"""))
        val state = RunLoop(brain, phone, "Open Pebble", steps = "Open Pebble").run()
        assertEquals(1, homes)
        assertEquals("check", state.steps[1].action)
    }

    @Test fun staleAddOnTheTitleIsNotANoteBodyTap() {
        val lines = listOf(ai.manina.agent.ocr.TextLine("标题", 20, 48, 68, 68))
        fun blocked(x: Double, y: Double, goal: String = "Create a note") =
            ai.manina.agent.run.Safety.staleAddTarget("点\"+\"", goal, lines, x, y)
        assertTrue(blocked(82.0, 60.0))
        assertTrue(ai.manina.agent.run.Safety.staleAddTarget("点右下角“+”按钮", "Create a note", lines, 82.0, 60.0))
        assertTrue(!blocked(82.0, 60.0, "Enter a note title"))
        assertTrue(!blocked(82.0, 134.0))
        assertTrue(!blocked(410.0, 60.0))
    }

    @Test fun restoredTaskReplansAndKeepsItsStepNumbers() = runTest {
        val phone = FakePhone()
        val brain = FakeBrain(mutableListOf("""{"op":"DONE","op_prob":0.99,"step":"done"}""")) { "1. Read the label" }
        val old = ai.manina.agent.run.RunState("sample", "Read the label", plan = "1. Open",
            steps = listOf(ai.manina.agent.run.Step(4, "OPEN", "Open", action = "open"), ai.manina.agent.run.Step(0, "steer", "Check")))
        val loop = RunLoop(brain, phone, old.goal, restored = old)
        val state = loop.run()
        assertEquals("done", state.status)
        assertEquals(old.id, state.id)
        assertEquals(listOf(4, 0, 5), state.steps.map { it.n })
        assertEquals("replan", brain.asks.first())
        assertTrue(phone.did.isEmpty())
        assertTrue(loop.history.any { "Open" in it })
    }

    @Test fun unconfirmedTapIsNeverDispatchedAgain() = runTest {
        val phone = FakePhone()
        val brain = FakeBrain(mutableListOf(
            """{"op":"TAP","op_prob":0.99,"step":"step 1","step_text":"Select","point":{"x":270,"y":480},"present_prob":0.99}"""
        )) { "1. Select" }
        val old = ai.manina.agent.run.RunState("sample", "Select", plan = "1. Select")
        val loop = RunLoop(brain, phone, old.goal, restored = old, pending = "tap/501/505")
        assertEquals("needs", loop.run().status)
        assertTrue(phone.did.isEmpty())
    }

    @Test fun ambiguousInputWaitsForHelpThenLooksAgain() = runTest {
        val phone = FakePhone()
        val brain = FakeBrain(mutableListOf(
            """{"op":"TAP","op_prob":0.99,"step":"step 1","step_text":"Select","point":{"x":270,"y":480},"present_prob":0.99}""",
            """{"op":"DONE","op_prob":0.99,"step":"done"}"""
        )) { "1. Select" }
        val old = ai.manina.agent.run.RunState("sample", "Select", plan = "1. Select")
        var requests = 0
        val control = object : ai.manina.agent.run.RunControl {
            override suspend fun help(reason: String, takingOver: Boolean): String {
                assertEquals(RunLoop.WHY["interrupted"], reason)
                requests++
                return "resume"
            }
        }
        val loop = RunLoop(brain, phone, old.goal, restored = old, pending = "tap/501/505", control = control)
        assertEquals("done", loop.run().status)
        assertEquals(1, requests)
        assertTrue(phone.did.isEmpty())
        assertEquals(listOf("replan", "replan"), brain.asks)
    }

    @Test fun pasteOnlyTheRequestedShortSearchWords() {
        val safety = ai.manina.agent.run.Safety
        assertTrue(safety.pasteWords("blue boats", "Search for blue boats"))
        assertTrue(!safety.pasteWords("blue boats", "Search for boats"))
        assertTrue(!safety.pasteWords("blue boats", "Write blue boats"))
        assertTrue(!safety.pasteWords("blue boats", "Search for a password for blue boats"))
        assertTrue(!safety.pasteWords("code 1234", "Search for code 1234"))
        assertTrue(!safety.pasteWords("boats", "Search for boats"))
    }

    @Test fun planTapDone() = runTest {
        val phone = FakePhone()
        val brain = FakeBrain(mutableListOf(
            """{"op":"OPEN","op_prob":0.9,"step":"step 1","step_text":"打开设置"}""",
            """{"op":"TAP","op_prob":0.9,"step":"step 2","step_text":"点WLAN","point":{"x":270,"y":480},"present_prob":0.9}""",
            """{"op":"DONE","op_prob":0.9,"step":"done"}""",
        ))
        val s = RunLoop(brain, phone, "打开WLAN").run()
        assertEquals("done", s.status)
        assertEquals(listOf("open 设置", "tap (540.0, 960.0)"), phone.did)
        assertEquals("1. 打开设置\n2. 点WLAN", s.plan)
        assertEquals(3, s.steps.size)
        assertEquals(listOf("plan"), brain.asks)
        assertTrue("every step is stamped with its time and timing", s.steps.all { it.t != null && it.timing != null })
    }

    @Test fun missingNameDoesNotGuessFromTheGoal() = runTest {
        val device = FakePhone()
        val phone = object : Phone by device {
            override fun appIn(text: String) = "Pebble"
            override fun isInstalled(app: String) = app == "Pebble"
        }
        val brain = FakeBrain(MutableList(ai.manina.agent.run.BackToModel.ASK_AFTER) { """{"op":"OPEN","op_prob":1,"step":"item"}""" }) { "" }
        val state = RunLoop(brain, phone, "Find Pebble", steps = "Select a tile").run()
        assertEquals("needs", state.status)
        assertTrue(device.did.isEmpty())
    }

    @Test fun appInText() {
        val apps = mapOf("com.example.clock" to "Clock", "a.b" to "Mail", "c.d" to "时钟", "e.f" to "Clock Pro")
        assertEquals("Clock", ai.manina.agent.act.appInText("Open the Clock app on the phone", apps))
        assertEquals("Clock Pro", ai.manina.agent.act.appInText("open clock pro and start a timer", apps))
        assertEquals("时钟", ai.manina.agent.act.appInText("打开时钟设个闹钟", apps))
        assertEquals("", ai.manina.agent.act.appInText("check my mailbox", apps)) // a word, not part of one
    }

    /** An intent with its own steps: no planner call, the steps are the plan, and the tap is kept with its point. */
    @Test fun ownStepsSkipThePlanner() = runTest {
        val brain = FakeBrain(mutableListOf(
            """{"op":"TAP","op_prob":0.9,"step":"step 1","step_text":"点WLAN","point":{"x":270,"y":480},"present_prob":0.9}""",
            """{"op":"DONE","op_prob":0.9,"step":"done"}""",
            """{"op":"DONE","op_prob":0.9,"step":"done"}""", // asked again (a line is left); a second done stands
        ))
        val s = RunLoop(brain, FakePhone(), "打开WLAN", steps = "点WLAN\n打开开关").run()
        assertEquals("done", s.status)
        assertEquals("1. 点WLAN\n2. 打开开关", s.plan)
        assertEquals(emptyList<String>(), brain.asks)
        assertEquals("tap", s.steps[0].action)
        assertEquals(500, s.steps[0].x)
    }

    @Test fun outOfCreditStops() = runTest {
        val s = RunLoop(FakeBrain(mutableListOf("!402")), FakePhone(), "x").run()
        assertEquals("error", s.status)
        assertEquals("topup", s.error?.kind)
    }

    @Test fun plannerLimitCarriesOn() = runTest {
        val brain = object : Brain {
            override suspend fun plan(goal: String, image: String, runId: String, ask: Ask): String = throw ApiError(429, "limit")
            override suspend fun act(goal: String, image: String, plan: String, history: String, runId: String) =
                readAct("""{"op":"DONE","op_prob":0.9,"step":"done"}""").also { assertEquals("1. x", plan) }
        }
        assertEquals("done", RunLoop(brain, FakePhone(), "x").run().status)
    }

    @Test fun lostReplansOnceThenNeeds() = runTest {
        val lost = """{"op":"TAP","op_prob":0.9,"step":"other","step_text":"?"}"""
        var plans = 0
        // The first plan works; replans come back empty, so being lost goes back to the model and, the 3rd time, ends
        // as "needs" (unattended).
        val brain = FakeBrain(MutableList(3) { lost }, plan = { if (plans++ == 0) "1. a" else "" })
        val s = RunLoop(brain, FakePhone(), "x").run()
        assertEquals("needs", s.status)
        assertEquals("plan", brain.asks.first())
        assertTrue(brain.asks.drop(1).all { it == "replan" })
    }

    /** Lost on one screen with replans that keep coming: the model is told, the person asked, no loop to the step limit. */
    @Test fun lostOnOneScreenDoesNotReplanForever() = runTest {
        val lost = """{"op":"TAP","op_prob":0.9,"step":"other","step_text":"?"}"""
        val brain = FakeBrain(MutableList(20) { lost }, plan = { "1. a" })
        val s = RunLoop(brain, FakePhone(), "x").run()
        assertEquals("needs", s.status)
        assertTrue(brain.asks.size <= 4)
        assertTrue(brain.answers.size >= 15)
    }

    /** A phone whose launches the screen never shows (the launch was dropped), as the board's phone checks them. */
    private inner class DroppedLaunches : Phone by FakePhone() {
        val did = mutableListOf<String>()
        override val checksLaunch = true
        override suspend fun shot() = Shot("img", 540, 960, 1080, 1920, 0, ByteArray(n) { 40 }, ByteArray(0))
        override suspend fun open(app: String): Boolean { did += "open $app"; return true }
        override suspend fun home() { did += "home" }
        override suspend fun tap(s: Shot, x: Double, y: Double, what: String) { did += "tap" }
    }

    @Test fun unresolvedLaunchStopsBeforeAnotherDecision() = runTest {
        val phone = DroppedLaunches()
        val brain = FakeBrain(MutableList(ai.manina.agent.run.BackToModel.ASK_AFTER) { """{"op":"OPEN","op_prob":1,"step":"item","app":"Pebble"}""" })
        val loop = RunLoop(brain, phone, "Select a tile", steps = "Select a tile")
        // a start that never shows: one Home on the unchanged launcher; the third failed open asks the person
        assertEquals("needs", loop.run().status)
        assertEquals(listOf("open Pebble", "home", "open Pebble", "open Pebble"), phone.did)
    }

    @Test fun nothingIsTappedOnManinasOwnScreen() = runTest {
        var front = 2 // Manina stays in front for the first step's two looks, then the launcher is
        val phone = object : Phone by DroppedLaunches() {
            val did = mutableListOf<String>()
            override fun selfInFront() = front-- > 0
            override suspend fun home() { did += "home" }
            override suspend fun tap(s: Shot, x: Double, y: Double, what: String) { did += "tap" }
        }
        val answers = mutableListOf(
            """{"op":"TAP","op_prob":0.9,"step":"step 1","step_text":"Tap Alarm","point":{"x":270,"y":480},"present_prob":0.9}""",
            """{"op":"TAP","op_prob":0.9,"step":"step 1","step_text":"Tap Alarm","point":{"x":270,"y":480},"present_prob":0.9}""",
            """{"op":"DONE","op_prob":0.9,"step":"done"}""",
        )
        val brain = object : Brain {
            override suspend fun plan(goal: String, image: String, runId: String, ask: Ask) = ""
            override suspend fun act(goal: String, image: String, plan: String, history: String, runId: String) = readAct(answers.removeAt(0))
        }
        RunLoop(brain, phone, "Open the Clock app", steps = "Tap Alarm").run()
        assertEquals(listOf("home", "tap"), phone.did)
    }

    /** An open started from Manina's own screen that never shows: Home with the board, the icon looked for (was: the model told only). */
    @Test fun anOpenFromManinasScreenGoesHome() = runTest {
        var front = true
        val phone = object : Phone by DroppedLaunches() {
            val did = mutableListOf<String>()
            override fun selfInFront() = front
            override suspend fun open(app: String): Boolean { did += "open $app"; return true }
            override suspend fun home() { did += "home"; front = false }
        }
        val brain = FakeBrain(mutableListOf(
            """{"op":"OPEN","op_prob":1,"step":"step 1","step_text":"Open Pebble","app":"Pebble"}""",
            """{"op":"DONE","op_prob":0.9,"step":"done"}""",
        ))
        assertEquals("done", RunLoop(brain, phone, "Open Pebble", steps = "Open Pebble").run().status)
        assertEquals(listOf("open Pebble", "home"), phone.did)
    }

    /** A failed open is told as it is: Home in front once Manina's screen went away, else that Manina is still in front. */
    @Test fun aFailedOpenTellsWhereThePhoneIs() = runTest {
        for (leaves in listOf(true, false)) {
            var front = true
            val phone = object : Phone by DroppedLaunches() {
                override fun selfInFront() = front
                override suspend fun open(app: String) = false
                override suspend fun home() { if (leaves) front = false }
            }
            val brain = FakeBrain(mutableListOf(
                """{"op":"OPEN","op_prob":1,"step":"step 1","step_text":"Open Pebble","app":"Pebble"}""",
                """{"op":"DONE","op_prob":0.9,"step":"done"}""",
            ))
            val loop = RunLoop(brain, phone, "Open Pebble", steps = "Open Pebble")
            loop.run()
            assertEquals(leaves, loop.history.any { "Home is in front now" in it })
            assertEquals(!leaves, loop.history.any { "Manina's own screen is still in front" in it })
        }
    }

    /** Back on Manina's own screen (one of its settings pages): the board's Back key, not Home. */
    @Test fun backOnManinasScreenIsTheBackKey() = runTest {
        var front = true
        val phone = object : Phone by DroppedLaunches() {
            val did = mutableListOf<String>()
            override fun selfInFront() = front
            override suspend fun back() { did += "back"; front = false }
            override suspend fun home() { did += "home" }
        }
        val brain = FakeBrain(mutableListOf(
            """{"op":"BACK","op_prob":0.9,"step":"step 1","step_text":"Go back"}""",
            """{"op":"DONE","op_prob":0.9,"step":"done"}""",
        ))
        assertEquals("done", RunLoop(brain, phone, "Leave the page", steps = "Go back").run().status)
        assertEquals(listOf("back"), phone.did)
    }

    @Test fun aShadeSwipeStartsAtTheTop() = runTest {
        val phone = FakePhone()
        val brain = FakeBrain(mutableListOf(
            """{"op":"SWIPE_DOWN","op_prob":0.9,"step":"step 1","step_text":"Open the notification shade"}""",
            """{"op":"SWIPE_DOWN","op_prob":0.9,"step":"step 2","step_text":"Scroll down the list"}""",
            """{"op":"DONE","op_prob":0.9,"step":"done"}""",
        ))
        assertEquals("done", RunLoop(brain, phone, "Look at the shade", steps = "Open the notification shade\nScroll down the list").run().status)
        assertEquals(listOf("swipe shade", "swipe down"), phone.did)
    }

    /** Text that looks like a code goes back to the model, never typed; the person only at the third time. */
    @Test fun secretTextGoesBackToTheModel() = runTest {
        val reply = """{"op":"TYPE","op_prob":1,"step":"step 1","step_text":"Enter the code","text":"tulip"}"""
        val phone = FakePhone()
        val once = RunLoop(FakeBrain(mutableListOf(reply, """{"op":"DONE","op_prob":0.9,"step":"done"}""")), phone,
            "type my password tulip", steps = "Enter the code").run()
        assertEquals("done", once.status)
        assertTrue(phone.did.none { it.startsWith("type") })
        val again = RunLoop(FakeBrain(MutableList(ai.manina.agent.run.BackToModel.ASK_AFTER) { reply }), FakePhone(),
            "type my password tulip", steps = "Enter the code").run()
        assertEquals("needs", again.status)
    }

    /**
     * Text that didn't reach the field with the Manina keyboard off (another field had focus, the keyboard held it):
     * the model is told and types again, the person only at the third time, never "turn on the Manina keyboard".
     */
    @Test fun untypedTextGoesBackToTheModel() = runTest {
        val reply = """{"op":"TYPE","op_prob":1,"step":"step 1","step_text":"Type the note","text":"Buy milk 牛奶"}"""
        var misses = 1
        val phone = object : Phone by FakePhone() {
            override suspend fun type(text: String) {
                if (misses-- > 0) throw ai.manina.agent.run.CheckAction(ai.manina.agent.run.BackToModel.NOT_TYPED)
            }
        }
        val goal = "Create a note with the text: Buy milk 牛奶"
        val once = RunLoop(FakeBrain(mutableListOf(reply, reply, """{"op":"DONE","op_prob":0.9,"step":"done"}""")), phone,
            goal, steps = "Type the note").run()
        assertEquals("done", once.status)
        assertEquals(-1, misses) // typed again after the model was told
        misses = ai.manina.agent.run.BackToModel.ASK_AFTER
        val again = RunLoop(FakeBrain(MutableList(ai.manina.agent.run.BackToModel.ASK_AFTER) { reply }), phone,
            goal, steps = "Type the note").run()
        assertEquals("needs", again.status)
        assertTrue(again.message != RunLoop.KEYBOARD_HINT)
    }

    @Test fun conflictingNamesNeverLaunch() = runTest {
        val phone = DroppedLaunches()
        val reply = """{"op":"OPEN","op_prob":1,"step":"item","step_text":"Open Slate","app":"Pebble"}"""
        val loop = RunLoop(FakeBrain(MutableList(ai.manina.agent.run.BackToModel.ASK_AFTER) { reply }), phone, "Select a tile", steps = "Select a tile")
        assertEquals("needs", loop.run().status)
        assertTrue(phone.did.isEmpty())
    }

    @Test fun aHiddenScreenAsksThePersonAndGoesOn() = runTest {
        val phone = FakePhone(secure = true)
        val control = object : RunControl {
            override suspend fun help(reason: String, takingOver: Boolean): String { phone.secure = false; return "resume" }
        }
        val brain = FakeBrain(mutableListOf("""{"op":"DONE","op_prob":0.9,"step":"done"}"""))
        val s = RunLoop(brain, phone, "x", steps = "a", control = control).run()
        assertEquals("done", s.status)
    }

    @Test fun missingFocusNeverTypesOrRetries() = runTest {
        val phone = object : Phone by DroppedLaunches() {
            override suspend fun type(text: String) = error("Unexpected input")
        }
        val reply = """{"op":"TYPE","op_prob":1,"step":"item","text":"Pebble"}"""
        val loop = RunLoop(FakeBrain(MutableList(ai.manina.agent.run.BackToModel.ASK_AFTER) { reply }), phone, "Find Pebble", steps = "Enter text")
        assertEquals("needs", loop.run().status)
        assertTrue(loop.history.all { "blocked" in it }) // told to tap the field, never typed
    }

    @Test fun aBlurredScreenAsksWithItsOwnHint() = runTest {
        val phone = FakePhone(secure = true, blurred = true)
        val asked = mutableListOf<String>()
        val control = object : RunControl {
            override suspend fun help(reason: String, takingOver: Boolean): String { asked += reason; phone.secure = false; return "resume" }
        }
        val brain = FakeBrain(mutableListOf("""{"op":"DONE","op_prob":0.9,"step":"done"}"""))
        assertEquals("done", RunLoop(brain, phone, "x", steps = "a", control = control).run().status)
        assertTrue(asked.single().contains("do this step yourself"))
    }

    @Test fun secureScreenHandsBack() = runTest {
        val s = RunLoop(FakeBrain(mutableListOf()), FakePhone(secure = true), "x").run()
        assertEquals("secure", s.status)
    }

    @Test fun maxSteps() = runTest {
        val swipe = """{"op":"SWIPE_UP","op_prob":0.9,"step":"step 1","step_text":"滑"}"""
        val s = RunLoop(FakeBrain(MutableList(5) { swipe }), FakePhone(), "x", maxSteps = 3).run()
        assertEquals("max_steps", s.status)
        assertEquals(3, s.steps.size)
    }

    private class Control(val answers: MutableList<String> = mutableListOf(), val words: MutableList<String> = mutableListOf()) : RunControl {
        val asked = mutableListOf<String>()
        override fun steering(): List<String> = words.toList().also { words.clear() }
        override suspend fun help(reason: String, takingOver: Boolean): String { asked += "$reason/$takingOver"; return answers.removeAt(0) }
    }

    @Test fun takeOverThenSkipCarriesOn() = runTest {
        val lost = """{"op":"TAP","op_prob":0.9,"step":"other","step_text":"?"}"""
        val brain = FakeBrain(mutableListOf(lost, lost, lost, """{"op":"DONE","op_prob":0.9,"step":"done"}"""), plan = { "" })
        val phone = FakePhone()
        val c = Control(mutableListOf("takeover", "skip"))
        val s = RunLoop(brain, phone, "x", control = c).run()
        assertEquals("done", s.status)
        assertEquals(2, c.asked.size)
        assertEquals(true, c.asked[1].endsWith("/true"))
        assertEquals(listOf("reset"), phone.did)
        assertEquals("", s.help)
    }

    @Test fun keepGoingPastTheLimit() = runTest {
        val swipe = """{"op":"SWIPE_UP","op_prob":0.9,"step":"step 1","step_text":"滑"}"""
        val answers = MutableList(4) { swipe }.apply { add("""{"op":"DONE","op_prob":0.9,"step":"done"}""") }
        val c = Control(mutableListOf("resume"))
        val s = RunLoop(FakeBrain(answers), FakePhone(), "x", maxSteps = 3, control = c).run()
        assertEquals("done", s.status)
        assertEquals(listOf("${RunLoop.LIMIT}/false"), c.asked)
    }

    @Test fun steerJoinsTheGoalAndReplans() = runTest {
        val goals = mutableListOf<String>()
        val brain = object : Brain {
            val asks = mutableListOf<String>()
            override suspend fun plan(goal: String, image: String, runId: String, ask: Ask): String { asks += ask.kind; goals += goal; return "1. a" }
            override suspend fun act(goal: String, image: String, plan: String, history: String, runId: String) =
                readAct("""{"op":"DONE","op_prob":0.9,"step":"done"}""").also { goals += goal }
        }
        val s = RunLoop(brain, FakePhone(), "找照片", control = Control(words = mutableListOf("只要三月的"))).run()
        assertEquals("done", s.status)
        assertEquals(RunLoop.STEER, s.steps[0].op)
        assertEquals(0, s.steps[0].n)
        assertEquals(listOf("plan"), brain.asks)
        assertEquals(true, goals.last().contains("- 只要三月的"))
    }

    @Test fun payTapWaitsAndNoMeansNever() = runTest {
        val pay = """{"op":"TAP","op_prob":0.9,"step":"step 1","step_text":"点'立即支付'","point":{"x":270,"y":480},"present_prob":0.9}"""
        val phone = FakePhone()
        val c = Control(mutableListOf("skip"))
        val brain = FakeBrain(mutableListOf(pay, pay, """{"op":"DONE","op_prob":0.9,"step":"done"}"""))
        val s = RunLoop(brain, phone, "买", control = c).run()
        assertEquals("done", s.status)
        assertEquals(listOf("${RunLoop.CONFIRM}money:立即支付/false"), c.asked)
        assertEquals(emptyList<String>(), phone.did.filter { it.startsWith("tap") })
    }
}
