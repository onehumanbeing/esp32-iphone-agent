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
        override suspend fun type(text: String) { did += "type $text" }
        override suspend fun open(app: String): Boolean { did += "open $app"; return true }
        override fun isInstalled(app: String) = false
        override suspend fun reset() { did += "reset" }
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

    @Test fun openWithoutAnAppNameOpensTheGoalsApp() = runTest {
        // The plan line names no app ("tap the icon to open the app") and the planner gives none: the goal's app is
        // opened instead of asking the person to open it.
        val phone = object : Phone by FakePhone() {
            val opened = mutableListOf<String>()
            override suspend fun open(app: String): Boolean { opened += app; return true }
            override fun appIn(text: String) = if ("Clock" in text) "Clock" else ""
        }
        val answers = mutableListOf(
            """{"op":"OPEN","op_prob":0.9,"step":"step 2","step_text":"Tap the icon to open the app"}""",
            """{"op":"DONE","op_prob":0.9,"step":"done"}""",
        )
        val brain = object : Brain {
            override suspend fun plan(goal: String, image: String, runId: String, ask: Ask) =
                if (ask.kind == "plan") "1. Find the Clock icon\n2. Tap the icon to open the app" else ""
            override suspend fun act(goal: String, image: String, plan: String, history: String, runId: String) = readAct(answers.removeAt(0))
        }
        val s = RunLoop(brain, phone, "Open the Clock app and leave it on screen").run()
        assertEquals("done", s.status)
        assertEquals(listOf("Clock"), phone.opened)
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
        // The first plan works; replans come back empty, so being lost ends as "needs" (unattended).
        val brain = FakeBrain(mutableListOf(lost), plan = { if (plans++ == 0) "1. a" else "" })
        val s = RunLoop(brain, FakePhone(), "x").run()
        assertEquals("needs", s.status)
        assertEquals(listOf("plan", "replan", "replan"), brain.asks)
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

    @Test fun anOpenTheScreenDoesNotShowIsToldOnceThenAsked() = runTest {
        val phone = DroppedLaunches()
        val histories = mutableListOf<String>()
        val brain = object : Brain {
            override suspend fun plan(goal: String, image: String, runId: String, ask: Ask) = ""
            override suspend fun act(goal: String, image: String, plan: String, history: String, runId: String): ActResult {
                histories += history
                return readAct("""{"op":"OPEN","op_prob":0.9,"step":"step 1","step_text":"Open Clock"}""")
            }
        }
        val s = RunLoop(brain, phone, "Open the Clock app", steps = "Open Clock\nTap Alarm").run()
        // no Home pressed on its own; the model hears why, then the second failed open asks the person
        assertEquals(listOf("open Clock", "open Clock"), phone.did)
        assertTrue(histories[1].contains("the screen did not change"))
        assertEquals("needs", s.status)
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

    @Test fun aFailedOpenNoLongerForcesTheModelsTap() = runTest {
        val phone = DroppedLaunches()
        val answers = mutableListOf(
            """{"op":"OPEN","op_prob":0.9,"step":"step 1","step_text":"Open Clock"}""",
            """{"op":"TAP","op_prob":0.9,"step":"step 1","step_text":"Open Clock","point":{"x":270,"y":480},"present_prob":0.9}""",
            """{"op":"DONE","op_prob":0.9,"step":"done"}""",
        )
        val brain = object : Brain {
            override suspend fun plan(goal: String, image: String, runId: String, ask: Ask) = ""
            override suspend fun act(goal: String, image: String, plan: String, history: String, runId: String) = readAct(answers.removeAt(0))
        }
        RunLoop(brain, phone, "Open the Clock app", steps = "Open Clock").run()
        // the plan line still says "Open Clock", but the model's tap on the icon is what is done
        assertEquals(listOf("open Clock", "tap"), phone.did)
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

    @Test fun typingThatDidNotLandIsRetypedThenPasted() = runTest {
        var landed = false
        val phone = object : Phone by DroppedLaunches() {
            val did = mutableListOf<String>()
            override suspend fun shot() = Shot("img", 540, 960, 1080, 1920, 0, ByteArray(n) { if (landed) 90 else 40 }, ByteArray(0))
            override suspend fun type(text: String) { did += "type $text" }
            override suspend fun retype(text: String, paste: Boolean) { did += if (paste) "paste $text" else "retype $text"; landed = paste }
        }
        val answers = mutableListOf(
            """{"op":"TYPE","op_prob":0.9,"step":"step 1","step_text":"Type hello","text":"hello"}""",
            """{"op":"DONE","op_prob":0.9,"step":"done"}""",
        )
        val brain = object : Brain {
            override suspend fun plan(goal: String, image: String, runId: String, ask: Ask) = if (ask.kind == "type") "hello" else "1. Type hello"
            override suspend fun act(goal: String, image: String, plan: String, history: String, runId: String) = readAct(answers.removeAt(0))
        }
        val s = RunLoop(brain, phone, "Type hello in the search box").run()
        // keys lost while the field took focus: select all and type again, then paste
        assertEquals(listOf("type hello", "retype hello", "paste hello"), phone.did)
        assertEquals("done", s.status)
    }

    @Test fun aBlurredScreenAsksWithItsOwnHint() = runTest {
        val phone = FakePhone(secure = true, blurred = true)
        val asked = mutableListOf<String>()
        val control = object : RunControl {
            override suspend fun help(reason: String, takingOver: Boolean): String { asked += reason; phone.secure = false; return "resume" }
        }
        val brain = FakeBrain(mutableListOf("""{"op":"DONE","op_prob":0.9,"step":"done"}"""))
        assertEquals("done", RunLoop(brain, phone, "x", steps = "a", control = control).run().status)
        assertTrue(asked.single().contains("screen-sharing protection off"))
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
        val brain = FakeBrain(mutableListOf(lost, """{"op":"DONE","op_prob":0.9,"step":"done"}"""), plan = { "" })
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
