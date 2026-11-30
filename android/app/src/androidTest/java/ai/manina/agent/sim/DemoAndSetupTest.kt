// The app's own screens with nothing behind them: first-run setup with Android's permission dialogs, and demo mode
// (the scripted run: no board, no model, nothing sent). Screenshots of each screen go to the shots folder.
package ai.manina.agent.sim

import ai.manina.agent.R
import ai.manina.agent.mock.MockScript
import ai.manina.agent.mock.MockRunner
import android.os.Build
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.uiautomator.By
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.regex.Pattern

@RunWith(AndroidJUnit4::class)
class DemoAndSetupTest {
    @After fun tearDown() {
        MockRunner.stop()
        Sim.device.pressHome()
    }

    /** Welcome (disclosure), Board (Pair a board: Nearby devices and notification dialogs), Account, then Home. */
    @Test fun firstRunSetup() {
        Sim.launch()
        Sim.find(By.text(Sim.str(R.string.welcome_title)))
        Sim.shot("setup-1-welcome")
        Sim.tapText(Sim.str(R.string.agree))
        Sim.find(By.text(Sim.str(R.string.board_title)))
        Sim.shot("setup-2-board")
        Sim.tapText(Sim.str(R.string.pair_board))
        val asked = allowPermissionDialogs()
        if (Build.VERSION.SDK_INT >= 31) assertTrue("no Nearby devices / notifications dialog", asked > 0)
        Sim.shot("setup-3-board-after-permissions")
        // Android 8+: the system's companion picker (no board nearby on an emulator), or the app's "none found".
        if (Sim.device.currentPackageName != Sim.pkg) Sim.device.pressBack()
        Sim.tapText(Sim.str(R.string.setup_later))
        Sim.find(By.text(Sim.str(R.string.account_title)))
        Sim.shot("setup-4-account")
        Sim.tapText(Sim.str(R.string.setup_later))
        Sim.find(By.clazz("android.widget.EditText"))
        Sim.shot("home-signed-out")
        Sim.tapText(Sim.str(R.string.settings))
        Sim.find(By.text(Sim.str(R.string.language))) // the Settings page, not Home with its tab bar
        Sim.shot("settings")
        assertTrue(Sim.app.store.flag("disclosure_v1"))
    }

    /** Demo mode from Setup › Board: the scripted run plays to its end; Runs and the step review show it. */
    @Test fun demoRun() {
        Sim.launch()
        Sim.tapText(Sim.str(R.string.agree))
        Sim.tapText(Sim.str(R.string.demo_try))
        val goal = Sim.str(MockScript.goal)
        Sim.find(By.text(Sim.str(R.string.start)))
        Sim.shot("demo-home")
        Sim.tapText(Sim.str(R.string.start))
        Thread.sleep(4_000)
        Sim.shot("demo-running")
        val run = Sim.awaitRun(goal, 120_000) // the script plays in well under a minute
        Sim.device.waitForIdle()
        Sim.shot("demo-done")
        assertEquals(Sim.describe(run), "done", run?.status)
        assertTrue("the demo ran no steps", run!!.steps.size >= 3)
        Sim.tapText(Sim.str(R.string.tab_runs))
        Sim.find(By.text(goal))
        Sim.shot("demo-runs")
        Sim.device.findObject(By.text(goal))?.click()
        Sim.device.waitForIdle()
        Sim.shot("demo-review")
    }

    /** Taps Allow on each runtime-permission dialog that comes up; how many there were. */
    private fun allowPermissionDialogs(): Int {
        var n = 0
        val allow = By.res(Pattern.compile("com\\.android\\.permissioncontroller:id/permission_allow(_foreground_only)?_button"))
        while (true) {
            val button = Sim.device.wait(androidx.test.uiautomator.Until.findObject(allow), 5_000) ?: break
            Sim.shot("permission-${n + 1}")
            runCatching { button.click() } // stale when the dialog moved on meanwhile: the loop looks again
            Sim.device.waitForIdle()
            n++
        }
        return n
    }
}
