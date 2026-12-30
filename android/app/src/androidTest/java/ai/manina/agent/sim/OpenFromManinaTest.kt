// OPEN with Manina's own screen in front, usage access not granted (an emulator's default), on a phone that may drop
// the app's starts. A scripted model asks for Settings, as a model does on Manina's screen; on the launcher it taps
// the Settings icon or opens the app drawer. The simulated board does the taps. A blocking ActivityMonitor stands in
// for a phone that silently drops the app's launcher starts (the app's startActivity returns, nothing opens).
package ai.manina.agent.sim

import ai.manina.agent.board.Board
import ai.manina.agent.board.Boards
import ai.manina.agent.run.RunState
import ai.manina.agent.service.TaskService
import android.app.Instrumentation
import android.content.Intent
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.rule.GrantPermissionRule
import androidx.test.uiautomator.By
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.regex.Pattern

@RunWith(AndroidJUnit4::class)
class OpenFromManinaTest {
    @get:Rule val permissions: GrantPermissionRule = GrantPermissionRule.grant(*SimRunTest.runPermissions())

    private var monitor: Instrumentation.ActivityMonitor? = null

    @After fun tearDown() {
        monitor?.let { Sim.instrumentation.removeMonitor(it) }
        TaskService.stop(Sim.app)
        Boards.sim = null
        Boards.simBrain = null
        Sim.device.pressHome()
    }

    @Test fun opens() = run("open", dropStarts = false, stuckHome = false)

    @Test fun startsDropped() = run("dropped", dropStarts = true, stuckHome = false)

    /** Starts dropped and the board's Home key doing nothing while Manina's screen is in front. */
    @Test fun startsDroppedHomeKeyIgnored() = run("dropped-home", dropStarts = true, stuckHome = true)

    /** As above, with Manina's own screen brought back in front before the first step: OPEN asked on Manina's screen. */
    @Test fun openOnManinaScreen() = run("on-manina", dropStarts = true, stuckHome = true, backToManina = true)

    private fun run(name: String, dropStarts: Boolean, stuckHome: Boolean, backToManina: Boolean = false) {
        Sim.onboarded()
        assumeTrue("no sandbox session on the device (run android/tools/simtest.sh)", Sim.signIn())
        val pm = Sim.app.packageManager
        val settings = "com.android.settings"
        val label = pm.getApplicationLabel(pm.getApplicationInfo(settings, 0)).toString()
        val sim = Sim.simBoard()
        val ignored = mutableListOf<String>()
        if (stuckHome) Boards.sim = object : Board by sim {
            override suspend fun home(): Boolean {
                if (Sim.device.currentPackageName == Sim.pkg) { ignored += "home"; Log.i("ManinaSim", "home ignored"); return true }
                return sim.home()
            }
        }
        val calls = mutableListOf<String>()
        var broughtBack = !backToManina
        Boards.simBrain = object : ai.manina.agent.run.Brain {
            override suspend fun plan(goal: String, image: String, runId: String, ask: ai.manina.agent.api.Ask) = "1. Open $label"
            override suspend fun act(goal: String, image: String, plan: String, history: String, runId: String): ai.manina.agent.act.ActResult {
                val (w, h) = ai.manina.agent.model.jpegSize(image)
                if (!broughtBack) { broughtBack = true; Sim.backToApp(); calls += "manina brought back" }
                val front = Sim.device.currentPackageName
                val icon = Sim.device.findObject(By.text(label).pkg(Pattern.compile("(?!${Pattern.quote(Sim.pkg)}).*")))
                val reply = when {
                    front == settings -> """{"op":"DONE","op_prob":0.9,"step":"done"}"""
                    front != Sim.pkg && icon != null -> {
                        val b = icon.visibleBounds
                        "THINK: Manina - Open $label\nDO: tap ${b.centerX() * 1000 / Sim.device.displayWidth} ${b.centerY() * 1000 / Sim.device.displayHeight}"
                    }
                    front != Sim.pkg && front != null && front.contains("launcher") -> """{"op":"SWIPE","direction":"up","op_prob":0.9,"step":"Open $label"}"""
                    else -> """{"op":"OPEN","op_prob":1,"step":"step 1","step_text":"Open $label","app":"$label"}"""
                }
                calls += "$front ${reply.lineSequence().last()}"
                val step = ai.manina.agent.model.LlmBrain.parseStep(reply) ?: error("unreadable: $reply")
                return ai.manina.agent.model.LlmBrain.toActResult(step, w, h)
            }
        }
        if (dropStarts) monitor = object : Instrumentation.ActivityMonitor() {
            override fun onStartActivity(intent: Intent): Instrumentation.ActivityResult? {
                val launcher = intent.hasCategory(Intent.CATEGORY_HOME) || intent.hasCategory(Intent.CATEGORY_LAUNCHER)
                if (!launcher || intent.component?.packageName == Sim.pkg) return null
                Log.i("ManinaSim", "start dropped: ${intent.component ?: intent}")
                return Instrumentation.ActivityResult(0, null)
            }
        }.also { Sim.instrumentation.addMonitor(it) }
        val goal = "Open $label"
        val started = android.os.SystemClock.elapsedRealtime()
        // Debug builds: the goal extra opens the task consent (MainActivity.harnessGoal); its Start starts the run.
        Sim.app.startActivity(Intent(Sim.app, ai.manina.agent.MainActivity::class.java).putExtra("goal", goal)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
        Sim.find(By.text(Sim.str(ai.manina.agent.R.string.task_consent_title)))
        Sim.tapText(Sim.str(ai.manina.agent.R.string.start))
        Sim.acceptCapture()
        val run: RunState? = Sim.awaitRun(goal, 120_000L)
        val ms = android.os.SystemClock.elapsedRealtime() - started
        val front = Sim.device.currentPackageName
        Log.i("ManinaSim", "OPENCASE $name: status=${run?.status} front=$front steps=${run?.steps?.size} calls=${calls.size} " +
            "ms=$ms dropped=${monitor?.hits ?: 0} homeIgnored=${ignored.size} message=${run?.message}")
        Sim.shot("open-$name-end")
        assertEquals("${Sim.describe(run)}\nmodel: $calls\nboard: ${sim.log}", "done", run?.status)
        assertEquals("${Sim.describe(run)}\nmodel: $calls", settings, front)
    }
}
