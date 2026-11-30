// A whole Manina AI Free run on a real phone without the board (android/tools/testlab-freerun.sh, Firebase Test Lab):
// fresh install, the disclosure accepted, anonymous enrollment with Play Integrity (no sign-in), then a short task on
// the production gateway (lease, plan/act, run end) with the simulated board doing the taps. Needs the devrun build
// (store app id, upload key) so the gateway takes the Integrity verdict as a dev phone's.
package ai.manina.agent.sim

import ai.manina.agent.R
import ai.manina.agent.board.Boards
import ai.manina.agent.run.RunState
import ai.manina.agent.service.TaskService
import android.os.Build
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.rule.GrantPermissionRule
import androidx.test.uiautomator.By
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class FreeLineRunTest {
    companion object {
        /** Enrollment is one challenge, one Integrity token and one register (seconds); 3 minutes allows a not-now retry. */
        const val ENROLL_TIMEOUT_MS = 180_000L
        /** A custom task may take many steps (a cross-app one ~20 at ~5 s each): 10 minutes. */
        const val CUSTOM_TIMEOUT_MS = 600_000L
    }

    @get:Rule val permissions: GrantPermissionRule = GrantPermissionRule.grant(*SimRunTest.runPermissions())

    private var board: SimBoard? = null
    private var run: RunState? = null

    @After fun tearDown() {
        runCatching { collect() }.onFailure { Log.w("ManinaSim", "collect: $it") }
        TaskService.stop(Sim.app)
        Boards.sim = null
        Sim.device.pressHome()
    }

    @Test fun freeRunInSettings() {
        val app = Sim.app
        assertTrue("not the play flavor: no Play Integrity attestor", app.trial.available)
        assertNull("an account or key is set: this run must be anonymous", app.auth.credentials())

        // First launch: Welcome, the disclosure accepted, Board and Account left for later.
        Sim.launch()
        Sim.find(By.text(Sim.str(R.string.welcome_title)))
        Sim.shot("free-1-welcome")
        Sim.tapText(Sim.str(R.string.agree))
        Sim.find(By.text(Sim.str(R.string.board_title)))
        Sim.tapText(Sim.str(R.string.setup_later))
        Sim.find(By.text(Sim.str(R.string.account_title)))
        Sim.tapText(Sim.str(R.string.setup_later))
        Sim.find(By.clazz("android.widget.EditText"))
        Sim.shot("free-2-home-unpaired")
        awaitEnrolled()

        // The simulated board as the paired one, then a fresh activity so Home sees it.
        board = Sim.simBoard()
        Sim.launch()
        Sim.shot("free-3-home")
        // A custom task (instrumentation arg "goal", tools/testlab-freerun.sh GOAL=...) checks only that the run is done
        val custom = androidx.test.platform.app.InstrumentationRegistry.getArguments().getString("goal")?.takeIf { it.isNotBlank() }
        val goal = custom ?: goal()
        Sim.startFromHome(goal)
        Sim.acceptCapture()
        val r = Sim.awaitRun(goal, if (custom != null) CUSTOM_TIMEOUT_MS else SimRunTest.RUN_TIMEOUT_MS).also { run = it }
        Sim.shot("free-4-end")
        val log = board!!.log
        val where = Sim.device.currentPackageName

        assertEquals(Sim.describe(r) + "\nboard: $log", "done", r?.status)
        assertTrue("fewer than 2 steps\n${Sim.describe(r)}", r!!.steps.size >= 2)
        assertTrue("the simulated board never tapped: $log", log.any { it.startsWith("tap") })
        if (custom == null) assertTrue("Settings isn't on screen ($where)\n${Sim.describe(r)}",
            where == "com.android.settings" || Sim.has(By.pkg("com.android.settings"), 2_000))
        // The model calls went to the gateway under a lease: the lease is given back with the run's end.
        val released = waitLog(Regex("trial: lease \\w+ released: HTTP 2\\d\\d"), 20_000)
        assertTrue("no lease released on the free line:\n${logcat().takeLast(3000)}", released)
        assertTrue("not enrolled any more after the run", app.trial.enrolled.value)
        Sim.backToApp()
        Sim.shot("free-5-app-after")
    }

    /** Samsung's Settings calls the network page Connections; stock Android, Network & internet. */
    private fun goal(): String = if (Build.MANUFACTURER.equals("samsung", ignoreCase = true))
        "Open the Settings app, then open Connections" else "Open the Settings app, then open Network & internet"

    /** Waits for the enrollment the disclosure started; asks again while the answer is not-now (Enroller's own gap). */
    private fun awaitEnrolled() {
        val trial = Sim.app.trial
        val until = System.currentTimeMillis() + ENROLL_TIMEOUT_MS
        var last: Any? = null
        while (!trial.enrolled.value && System.currentTimeMillis() < until) {
            Thread.sleep(3_000)
            last = runBlocking { trial.ensure() }
            if (last is ai.manina.agent.trial.Enrollment.Refused || last is ai.manina.agent.trial.Enrollment.Off ||
                last is ai.manina.agent.trial.Enrollment.Unsupported) break
        }
        Sim.shot("free-enrolled-${trial.enrolled.value}")
        assertTrue("not enrolled: ${last?.javaClass?.simpleName ?: "no answer"}; gateway: ${trial.lastRefusal ?: "-"}\n" +
            logcat().takeLast(2000), trial.enrolled.value)
    }

    private fun logcat(): String = Sim.shell("logcat -d -v time -s Manina:* ManinaSim:*")

    private fun waitLog(re: Regex, timeoutMs: Long): Boolean {
        val until = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < until) {
            if (re.containsMatchIn(logcat())) return true
            Thread.sleep(1_000)
        }
        return false
    }

    /** The run's trace (frames, result.json), a summary with the board's commands, and the log into <DIR>/freerun. */
    private fun collect() {
        Sim.app.getExternalFilesDir("traces")?.walkTopDown()?.filter { it.isFile }?.forEach { f ->
            Sim.save("freerun/traces/" + f.relativeTo(Sim.app.getExternalFilesDir("traces")!!).path, f.readBytes())
        }
        val r = run
        val summary = JSONObject().put("device", "${Build.MANUFACTURER} ${Build.MODEL} API ${Build.VERSION.SDK_INT}")
            .put("enrolled", Sim.app.trial.enrolled.value).put("gateway_refusal", Sim.app.trial.lastRefusal)
            .put("board", JSONArray(board?.log.orEmpty()))
            .put("run", r?.let { s ->
                JSONObject().put("id", s.id).put("goal", s.goal).put("status", s.status).put("message", s.message)
                    .put("answer", s.answer).put("plan", s.plan)
                    .put("steps", JSONArray(s.steps.map { JSONObject().put("n", it.n).put("op", it.op).put("action", it.action).put("text", it.text) }))
            })
        Sim.save("freerun/summary.json", summary.toString(2).toByteArray())
        Sim.save("freerun/logcat.txt", logcat().toByteArray())
        File(Sim.app.filesDir, "runs").takeIf { it.isDirectory }?.walkTopDown()?.filter { it.isFile }?.forEach { f ->
            Sim.save("freerun/runs/" + f.relativeTo(Sim.app.filesDir).path, f.readBytes())
        }
    }
}
