// Demo mode on the phone: plays MockRun through TaskBus, so Home, Runs and the review show it as they show a real
// run. No service, no capture, no board, no network. Entering and leaving are AppViewModel.enterDemo / leaveDemo.
package ai.manina.agent.mock

import ai.manina.agent.App
import ai.manina.agent.run.RunControl
import ai.manina.agent.service.TaskBus
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import java.io.File

object MockRunner {
    private var job: Job? = null

    val running get() = job?.isActive == true

    /** Where demo runs live: apart from the person's runs, removed when demo mode ends. */
    fun root(cacheDir: File) = File(cacheDir, "demo")

    private object Control : RunControl {
        override suspend fun gate(): Boolean {
            if (!TaskBus.paused.value) return false
            TaskBus.paused.first { !it }
            return true
        }

        override fun steering(): List<String> = generateSequence { TaskBus.steer.tryReceive().getOrNull() }.toList()
    }

    private fun mock(app: App) = MockRun(app.runs, app::getString, { i ->
        runCatching { app.resources.openRawResource(MockScript.frames[i - 1]).use { it.readBytes() } }.getOrNull()
    }, publish = { TaskBus.run.value = it.copy(paused = TaskBus.paused.value) }, shot = { n, b -> TaskBus.shots[n] = b }, control = Control)

    fun seed(app: App) = mock(app).seed()

    fun start(app: App, goal: String) {
        if (running) return
        TaskBus.shots.clear()
        TaskBus.paused.value = false
        Control.steering() // words left from an earlier run
        val run = mock(app)
        job = app.scope.launch { run.run(goal) }
    }

    fun stop() {
        job?.cancel()
        job = null
        TaskBus.paused.value = false
    }

    /** Stops and waits until the run has saved itself as stopped (leaving demo mode deletes its runs next). */
    suspend fun stopAndWait() {
        job?.cancelAndJoin()
        stop()
    }

    fun pause() {
        TaskBus.paused.value = !TaskBus.paused.value
        TaskBus.run.value = TaskBus.run.value?.copy(paused = TaskBus.paused.value)
    }
}
