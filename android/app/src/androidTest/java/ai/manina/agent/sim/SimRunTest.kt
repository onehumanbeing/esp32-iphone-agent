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

    private fun realRun(name: String, goal: String): Pair<RunState?, SimBoard> {
        Sim.onboarded()
        assumeTrue("no sandbox session on the device (run android/tools/simtest.sh)", Sim.signIn())
        val board = Sim.simBoard()
        Sim.launch()
        Sim.shot("$name-home")
        Sim.startFromHome(goal)
        Sim.acceptCapture()
        val run = Sim.awaitRun(goal, RUN_TIMEOUT_MS)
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
    private fun <T> onlyGame(block: () -> T): T {
        val pkg = Sim.instrumentation.context.packageName
        fun only(on: Boolean) {
            val out = Sim.shell("am broadcast -n $pkg/${SimGame.Only::class.java.name} --ez on $on")
            check("result=1" in out) { "the calculator wasn't set aside: $out" }
            val calc = Sim.app.packageManager.queryIntentActivities(android.content.Intent(android.content.Intent.ACTION_MAIN)
                .addCategory(android.content.Intent.CATEGORY_LAUNCHER).setPackage(pkg), 0).map { it.activityInfo.name }
            check(on == (SimCalculator::class.java.name !in calc)) { "launcher entries: $calc" }
        }
        only(true)
        try { return block() } finally { only(false) }
    }

    private fun pkgInstalled(p: String) = runCatching { Sim.app.packageManager.getPackageInfo(p, 0) }.isSuccess
}
