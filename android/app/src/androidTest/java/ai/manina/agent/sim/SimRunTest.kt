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

    private fun pkgInstalled(p: String) = runCatching { Sim.app.packageManager.getPackageInfo(p, 0) }.isSuccess
}
