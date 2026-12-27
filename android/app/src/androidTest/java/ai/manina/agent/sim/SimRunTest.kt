// Real runs on an emulator: the app's own run loop, screen capture and model path (the sandbox account), with the
// simulated board doing the taps and typing. Skipped when android/tools/simtest.sh pushed no session.
package ai.manina.agent.sim

import ai.manina.agent.board.Boards
import ai.manina.agent.run.RunState
import ai.manina.agent.service.TaskService
import android.Manifest
import android.os.Build
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.rule.GrantPermissionRule
import androidx.test.uiautomator.By
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.regex.Pattern

@RunWith(AndroidJUnit4::class)
class SimRunTest {
    companion object {
        /** One task's wait: these take 2-6 steps of a few seconds; 5 minutes is far above that, and a timeout fails the test. */
        const val RUN_TIMEOUT_MS = 300_000L

        /** What a board run asks for (MainActivity.withPermissions): granted up front here; OnboardingTest taps the dialogs. */
        fun runPermissions(): Array<String> = buildList {
            if (Build.VERSION.SDK_INT >= 31) { add(Manifest.permission.BLUETOOTH_CONNECT); add(Manifest.permission.BLUETOOTH_SCAN) }
            else add(Manifest.permission.ACCESS_FINE_LOCATION) // Bluetooth scans need location up to Android 11
            if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS)
        }.toTypedArray()
    }

    @get:Rule val permissions: GrantPermissionRule = GrantPermissionRule.grant(*runPermissions())

    @After fun tearDown() {
        TaskService.stop(Sim.app)
        Boards.sim = null
        Boards.simBrain = null
        Sim.device.pressHome()
    }

    private fun realRun(name: String, goal: String, timeoutMs: Long = RUN_TIMEOUT_MS): Pair<RunState?, SimBoard> {
        Sim.screenCheck()
        Sim.keyboard()
        Sim.onboarded()
        assumeTrue("no sandbox session on the device (run android/tools/simtest.sh)", Sim.signIn())
        val board = Sim.simBoard()
        Sim.launch()
        Sim.shot("$name-home")
        Sim.startFromHome(goal)
        Sim.acceptCapture()
        val run = Sim.awaitRun(goal, timeoutMs)
        Sim.shot("$name-end")
        return run to board
    }

    @Test fun openSettingsThenNetwork() {
        val goal = "Open Settings, then open Network & internet"
        val (run, board) = realRun("settings", goal)
        val where = Sim.device.currentPackageName
        assertEquals(Sim.describe(run) + "\nboard: ${board.log}", "done", run?.status)
        assertTrue("Settings isn't on screen ($where)\n${Sim.describe(run)}", where == "com.android.settings" ||
            Sim.has(By.pkg("com.android.settings"), 2_000))
        assertTrue("the simulated board never tapped: ${board.log}", board.log.any { it.startsWith("tap") })
        Sim.backToApp()
        Sim.shot("settings-app-after")
    }

    @Test fun calculatorSum() {
        // The image's own calculator when it has one, else the test APK's SimCalculator (also labelled Calculator).
        val calc = listOf("com.google.android.calculator", "com.android.calculator2").firstOrNull { pkgInstalled(it) }
            ?: Sim.instrumentation.context.packageName
        val goal = "Open Calculator and work out 12+34"
        val (run, board) = realRun("calculator", goal)
        assertEquals(Sim.describe(run) + "\nboard: ${board.log}", "done", run?.status)
        val onScreen = Sim.has(By.pkg(calc).text(Pattern.compile(".*\\b46\\b.*")), 3_000)
        assertTrue("46 is neither on the calculator nor in the answer\n${Sim.describe(run)}\nboard: ${board.log}",
            onScreen || run?.answer?.contains("46") == true)
        Sim.backToApp()
        Sim.shot("calculator-app-after")
    }

    /**
     * A landscape game whose screen never holds still: the open turns the screen and never settles, and the tap lands
     * on a landscape frame. Before 0.2.26 the open went to the person ("open the app" / "Check the last action").
     */
    @Test fun landscapeGameStart() {
        val goal = "Open Sky Race and tap Start"
        val (run, board) = onlyGame { realRun("game", goal) }
        val started = Sim.has(By.pkg(Sim.instrumentation.context.packageName).text("Started"), 3_000)
        assertEquals(Sim.describe(run) + "\nboard: ${board.log}", "done", run?.status)
        assertTrue("Start wasn't tapped\n${Sim.describe(run)}\nboard: ${board.log}", started)
        assertTrue("no tap on a landscape frame: ${board.log}", board.log.any { it.startsWith("tap") && !it.endsWith("r0)") })
        Sim.backToApp()
    }

    /**
     * The same game with a scripted model (no account needed): OPEN, then the fast path's reply text
     * ("THINK: Manina - ...\nDO: tap x y", per mille of the frame) on the button where it is on this landscape screen,
     * then DONE once "Started" shows. What runs for real is the phone side: the launch, the open check on a screen
     * that keeps moving and turned, capture, OCR and the tap.
     */
    @Test fun landscapeGameScripted() {
        val pkg = Sim.instrumentation.context.packageName
        val calls = mutableListOf<String>()
        Boards.simBrain = object : ai.manina.agent.run.Brain {
            override suspend fun plan(goal: String, image: String, runId: String, ask: ai.manina.agent.api.Ask) = "1. Open Sky Race\n2. Tap Start"
            override suspend fun act(goal: String, image: String, plan: String, history: String, runId: String): ai.manina.agent.act.ActResult {
                val (w, h) = ai.manina.agent.model.jpegSize(image)
                val started = Sim.device.findObject(By.pkg(pkg).text(Pattern.compile("(?i)started")))
                val start = Sim.device.findObject(By.pkg(pkg).text(Pattern.compile("(?i)start")))
                val reply = when {
                    started != null -> """{"op":"DONE","op_prob":0.9,"step":"done","answer":"started"}"""
                    start != null -> {
                        val b = start.visibleBounds
                        val x = b.centerX() * 1000 / Sim.device.displayWidth
                        val y = b.centerY() * 1000 / Sim.device.displayHeight
                        "THINK: Manina - Tap Start\nDO: tap $x $y"
                    }
                    else -> """{"op":"OPEN","op_prob":1,"step":"step 1","step_text":"Open Sky Race","app":"Sky Race"}"""
                }
                calls += "${w}x$h ${reply.lineSequence().last()}"
                val step = ai.manina.agent.model.LlmBrain.parseStep(reply) ?: error("unreadable: $reply")
                return ai.manina.agent.model.LlmBrain.toActResult(step, w, h)
            }
        }
        val goal = "Open Sky Race and tap Start"
        val (run, board) = onlyGame { realRun("game-scripted", goal) }
        val started = Sim.has(By.pkg(pkg).text("Started"), 3_000)
        val why = "${Sim.describe(run)}\nmodel: $calls\nboard: ${board.log}"
        assertEquals(why, "done", run?.status)
        assertTrue("Start wasn't tapped\n$why", started)
        Sim.backToApp()
    }

    /** The calculator role finds the phone's calculator by a name in another language (its label is "Calculator"). */
    /** The screen turns twice mid-run (SimTurn): each turn must reach the run as new frames, not stale ones. */
    @Test fun turnScripted() = turnRun(lateContent = false)

    /**
     * The same, with the capture's content size held at its size before the turn (as when that report of the turn
     * never comes): the capture must still give frames of the turned screen.
     */
    @Test fun turnContentLate() = turnRun(lateContent = true)

    private fun turnRun(lateContent: Boolean) {
        val pkg = Sim.instrumentation.context.packageName
        val calls = mutableListOf<String>()
        var held = false
        Boards.simBrain = object : ai.manina.agent.run.Brain {
            override suspend fun plan(goal: String, image: String, runId: String, ask: ai.manina.agent.api.Ask) = "1. Open Turn Test\n2. Tap Turn\n3. Tap Next"
            override suspend fun act(goal: String, image: String, plan: String, history: String, runId: String): ai.manina.agent.act.ActResult {
                val (w, h) = ai.manina.agent.model.jpegSize(image)
                val finished = Sim.device.findObject(By.pkg(pkg).text("Finished"))
                val button = Sim.device.findObject(By.pkg(pkg).clazz("android.widget.Button"))
                if (lateContent && !held && button?.text == "Next" && w > h) { held = true; Sim.holdContentSize(h, w) }
                val reply = when {
                    finished != null -> """{"op":"DONE","op_prob":0.9,"step":"done","answer":"finished"}"""
                    button != null -> {
                        val b = button.visibleBounds
                        "THINK: Manina - Tap ${button.text}\nDO: tap ${b.centerX() * 1000 / Sim.device.displayWidth} ${b.centerY() * 1000 / Sim.device.displayHeight}"
                    }
                    else -> """{"op":"OPEN","op_prob":1,"step":"step 1","step_text":"Open Turn Test","app":"Turn Test"}"""
                }
                calls += "${w}x$h ${reply.lineSequence().last()}"
                val step = ai.manina.agent.model.LlmBrain.parseStep(reply) ?: error("unreadable: $reply")
                return ai.manina.agent.model.LlmBrain.toActResult(step, w, h)
            }
        }
        val goal = "Open Turn Test, tap Turn, then Next"
        val started = android.os.SystemClock.elapsedRealtime()
        val (run, board) = only(SimTurn::class.java) { realRun("turn", goal, 60_000L) }
        val why = "${Sim.describe(run)}\nmodel: $calls\nboard: ${board.log}"
        android.util.Log.i("ManinaSim", "turn run (late content: $lateContent): ${run?.status} in ${android.os.SystemClock.elapsedRealtime() - started} ms, ${calls.size} model calls")
        assertEquals(why, "done", run?.status)
        assertTrue("Next wasn't tapped in landscape\n$why", board.log.any { it.startsWith("tap") && (it.endsWith("r1)") || it.endsWith("r3)")) })
        if (lateContent) assertTrue("the content size was never held\n$why", held)
        Sim.backToApp()
    }

    /** An app with several launcher entries: its launch intent first, then each entry by name (BoardPhone.open's fallbacks). */
    @Test fun launchIntentsListEveryLauncherEntry() {
        val pkg = Sim.instrumentation.context.packageName
        val intents = ai.manina.agent.run.launchIntents(Sim.app, pkg)
        assertEquals(Sim.app.packageManager.getLaunchIntentForPackage(pkg)?.component, intents.first().component)
        val names = intents.mapNotNull { it.component?.className }.toSet()
        assertTrue("entries: $names", names.containsAll(listOf(SimCalculator::class.java.name, SimGame::class.java.name, SimTurn::class.java.name)))
        assertTrue(ai.manina.agent.run.launchIntents(Sim.app, "org.example.not.installed").isEmpty())
    }

    /** A scripted model: [next] reads the screen (UiAutomator) and answers as the act model would; calls are logged. */
    private fun scripted(plan: String, calls: MutableList<String>, next: () -> String) {
        Boards.simBrain = object : ai.manina.agent.run.Brain {
            override suspend fun plan(goal: String, image: String, runId: String, ask: ai.manina.agent.api.Ask) = plan
            override suspend fun act(goal: String, image: String, plan: String, history: String, runId: String): ai.manina.agent.act.ActResult {
                val (w, h) = ai.manina.agent.model.jpegSize(image)
                val reply = next()
                calls += "${w}x$h ${reply.lineSequence().last()}"
                val step = ai.manina.agent.model.LlmBrain.parseStep(reply) ?: error("unreadable: $reply")
                return ai.manina.agent.model.LlmBrain.toActResult(step, w, h)
            }
        }
    }

    private fun tapOn(o: androidx.test.uiautomator.UiObject2, what: String): String {
        val b = o.visibleBounds
        return "THINK: Manina - Tap $what\nDO: tap ${b.centerX() * 1000 / Sim.device.displayWidth} ${b.centerY() * 1000 / Sim.device.displayHeight}"
    }

    private fun timed(name: String, goal: String, keep: Class<*>?, calls: List<String>): Pair<RunState?, SimBoard> {
        val started = android.os.SystemClock.elapsedRealtime()
        val r = if (keep == null) realRun(name, goal, 90_000L) else only(keep) { realRun(name, goal, 90_000L) }
        android.util.Log.i("ManinaSim", "set $name: ${r.first?.status} in ${android.os.SystemClock.elapsedRealtime() - started} ms, " +
            "${r.first?.steps?.size} steps, ${calls.size} model calls, message=${r.first?.message}, help=${r.first?.help}")
        return r
    }

    /** Opens the phone's Settings by the name it shows (on a Chinese phone "设置"), through the launcher intent. */
    @Test fun setOpenSettings() {
        val calls = mutableListOf<String>()
        val name = Sim.app.packageManager.getApplicationLabel(Sim.app.packageManager.getApplicationInfo("com.android.settings", 0)).toString()
        scripted("1. Open $name", calls) {
            if (Sim.device.currentPackageName == "com.android.settings") """{"op":"DONE","op_prob":0.9,"step":"done"}"""
            else """{"op":"OPEN","op_prob":1,"step":"step 1","step_text":"Open $name","app":"$name"}"""
        }
        val (run, board) = timed("open-settings", "Open $name", null, calls)
        assertEquals("${Sim.describe(run)}\nmodel: $calls\nboard: ${board.log}", "done", run?.status)
        Sim.backToApp()
    }

    /** Six taps in a row on the test calculator: 12+34=46. */
    @Test fun setCalculatorTaps() {
        val pkg = Sim.instrumentation.context.packageName
        val calls = mutableListOf<String>()
        scripted("1. Open Calculator\n2. Tap 1, 2, +, 3, 4, =", calls) {
            val display = Sim.device.findObjects(By.pkg(pkg).clazz("android.widget.TextView")).firstOrNull()?.text.orEmpty()
            val inFront = Sim.device.findObject(By.pkg(pkg).clazz("android.widget.Button").text("=")) != null
            val next = mapOf("0" to "1", "1" to "2", "12" to "+", "12+" to "3", "12+3" to "4", "12+34" to "=")
            when {
                display == "46" -> """{"op":"DONE","op_prob":0.9,"step":"done","answer":"46"}"""
                !inFront -> """{"op":"OPEN","op_prob":1,"step":"step 1","step_text":"Open Calculator","app":"Calculator"}"""
                else -> { val k = next[display] ?: "C"; tapOn(Sim.device.findObject(By.pkg(pkg).clazz("android.widget.Button").text(k)), k) }
            }
        }
        val (run, board) = timed("calculator", "Open Calculator and work out 12+34", SimCalculator::class.java, calls)
        assertEquals("${Sim.describe(run)}\nmodel: $calls\nboard: ${board.log}", "done", run?.status)
        assertTrue("46 isn't shown\nmodel: $calls", Sim.has(By.pkg(pkg).text("46"), 2_000))
        Sim.backToApp()
    }

    /** A search field: tap it, type mixed Chinese and English (the Manina keyboard when it is on), done once the field has it. */
    @Test fun setSearchTyping() {
        val pkg = Sim.instrumentation.context.packageName
        val text = "蓝牙 Bluetooth"
        val calls = mutableListOf<String>()
        scripted("1. Open Search Test\n2. Tap the search field\n3. type \"$text\"", calls) {
            val field = Sim.device.findObject(By.pkg(pkg).clazz("android.widget.EditText"))
            when {
                field == null -> """{"op":"OPEN","op_prob":1,"step":"step 1","step_text":"Open Search Test","app":"Search Test"}"""
                field.text == text -> """{"op":"DONE","op_prob":0.9,"step":"done"}"""
                !field.isFocused -> tapOn(field, "the search field")
                else -> """{"op":"TYPE","op_prob":0.9,"step":"step 3","step_text":"type \"$text\"","text":"$text"}"""
            }
        }
        val (run, board) = timed("search", "Search for \"$text\" in Search Test", SimSearch::class.java, calls)
        val why = "${Sim.describe(run)}\nmodel: $calls\nboard: ${board.log}"
        assertEquals(why, "done", run?.status)
        assertTrue("the field doesn't have the text\n$why", Sim.has(By.pkg(pkg).text("Results for $text"), 2_000))
        Sim.backToApp()
    }

    @Test fun calculatorRoleByAnotherName() {
        val apps = ai.manina.agent.run.launcherApps(Sim.app)
        val roles = ai.manina.agent.run.roleApps(Sim.app, apps)
        val calc = Sim.instrumentation.context.packageName
        assumeTrue("skipped: the image has a calculator of its own too", roles["android.intent.category.APP_CALCULATOR"] != null)
        assertEquals(calc, roles["android.intent.category.APP_CALCULATOR"])
        assertEquals(calc, ai.manina.agent.act.matchInstalled("Calculadora", apps, roles))
        assertEquals(calc, ai.manina.agent.act.matchInstalled("计算器", apps, roles))
    }

    /** The game is the test APK's only launcher entry while [block] runs: a launch by package opens the first one (else the calculator). */
    private fun <T> onlyGame(block: () -> T): T = only(SimGame::class.java, block)

    /** [keep] is this APK's only launcher entry while [block] runs, so a launch by package opens it. */
    private fun <T> only(keep: Class<*>, block: () -> T): T {
        val pkg = Sim.instrumentation.context.packageName
        fun only(on: Boolean) {
            val out = Sim.shell("am broadcast -n $pkg/${SimGame.Only::class.java.name} --ez on $on --es keep ${keep.name}")
            check("result=1" in out) { "the other launcher entries weren't set aside: $out" }
            val entries = Sim.app.packageManager.queryIntentActivities(android.content.Intent(android.content.Intent.ACTION_MAIN)
                .addCategory(android.content.Intent.CATEGORY_LAUNCHER).setPackage(pkg), 0).map { it.activityInfo.name }
            check(!on || entries == listOf(keep.name)) { "launcher entries: $entries" }
        }
        only(true)
        try { return block() } finally { only(false) }
    }

    private fun pkgInstalled(p: String) = runCatching { Sim.app.packageManager.getPackageInfo(p, 0) }.isSuccess
}
