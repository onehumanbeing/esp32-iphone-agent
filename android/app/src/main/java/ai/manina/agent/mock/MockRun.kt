// Demo mode's scripted task (ios/IPhoneAgent/Mock/MockMode.swift): a plan, steps with screenshots, a done card and
// a saved run, without a board, a model or the network. The screens are bundled (res/raw/demo_N.jpg, drawn by
// android/tools/demo_frames.py) and show an Android Clock app setting a 7:00 AM alarm that repeats every day.
// Runs go to the demo's own RunStore (App.runs while demo mode is on), never to the person's runs.
package ai.manina.agent.mock

import ai.manina.agent.R
import ai.manina.agent.act.formatPlan
import ai.manina.agent.data.RunStore
import ai.manina.agent.data.SavedRun
import ai.manina.agent.run.RunControl
import ai.manina.agent.run.RunLoop
import ai.manina.agent.run.RunState
import ai.manina.agent.run.Step
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import java.util.UUID

/** One scripted step: what the "model" says (a string id), where it taps in 0-1000 of the frame, and its frame (1-based). */
data class MockStep(val text: Int, val x: Int?, val y: Int?, val frame: Int)

object MockScript {
    val goal = R.string.demo_goal
    val answer = R.string.demo_answer
    val plan = listOf(R.string.demo_plan_1, R.string.demo_plan_2, R.string.demo_plan_3, R.string.demo_plan_4, R.string.demo_plan_5)
    /** Tap points from demo_frames.py; the last step is the done, on the finished screen. */
    val steps = listOf(
        MockStep(R.string.demo_step_1, 162, 577, 1),
        MockStep(R.string.demo_step_2, 500, 812, 2),
        MockStep(R.string.demo_step_3, 377, 628, 3),
        MockStep(R.string.demo_step_4, 833, 765, 4),
        MockStep(R.string.demo_step_5, 500, 346, 5),
        MockStep(R.string.demo_step_6, 370, 765, 6),
        MockStep(R.string.demo_step_7, null, null, 7),
    )
    val frames = listOf(R.raw.demo_1, R.raw.demo_2, R.raw.demo_3, R.raw.demo_4, R.raw.demo_5, R.raw.demo_6, R.raw.demo_7)

    fun planText(text: (Int) -> String) = formatPlan(plan.map(text))

    /** Step [n] (1-based) as a run keeps it: taps with high confidence, the last one DONE. */
    fun step(n: Int, text: (Int) -> String): Step {
        val m = steps[n - 1]
        return if (n == steps.size) Step(n, "DONE", text(m.text), confidence = 0.97, action = "done")
        else Step(n, "TAP", text(m.text), confidence = 0.96, action = "tap", x = m.x, y = m.y, changed = true)
    }
}

/**
 * Plays [MockScript] as a run: [publish] gets each state (the live Home card), [shot] each frame (TaskBus.shots), and
 * [store] keeps the run and its frames as a real run would. [control] gives pause and the person's added words.
 */
class MockRun(
    private val store: RunStore,
    private val text: (Int) -> String,
    private val frame: (Int) -> ByteArray?,
    private val publish: (RunState) -> Unit = {},
    private val shot: (Int, ByteArray) -> Unit = { _, _ -> },
    private val control: RunControl = object : RunControl {},
    private val thinkMs: Long = THINK_MS,
    private val actMs: Long = ACT_MS,
) {
    companion object {
        /** About as long as a real step takes, so a recording looks like a run. */
        const val THINK_MS = 1_800L
        const val ACT_MS = 700L
        const val EXAMPLE_ID = "demo-example"
    }

    suspend fun run(goal: String, id: String = UUID.randomUUID().toString()): RunState {
        val startedAt = System.currentTimeMillis()
        var s = RunState(id, goal)
        fun emit(next: RunState) { s = next; store.save(s, startedAt, noBoard = false); publish(s) }
        try {
            emit(s)
            pause(thinkMs)
            emit(s.copy(plan = MockScript.planText(text)))
            for (n in 1..MockScript.steps.size) {
                frame(MockScript.steps[n - 1].frame)?.let { store.frame(id, n, it); shot(n, it) }
                control.steering().forEach { w -> emit(s.copy(steps = s.steps + Step(0, RunLoop.STEER, w, action = RunLoop.STEER))) }
                pause(thinkMs)
                emit(s.copy(steps = s.steps + MockScript.step(n, text)))
                if (n < MockScript.steps.size) pause(actMs)
            }
            emit(s.copy(status = "done", answer = text(MockScript.answer)))
        } catch (e: CancellationException) {
            emit(s.copy(status = "stopped"))
            throw e
        }
        return s
    }

    private suspend fun pause(ms: Long) { delay(ms); control.gate() }

    /** The labeled sample run the demo opens with (iOS writeMockRun), so Runs and its review aren't empty; once only. */
    fun seed(): SavedRun? {
        store.get(EXAMPLE_ID)?.let { return it }
        val steps = (1..MockScript.steps.size).map { n ->
            frame(MockScript.steps[n - 1].frame)?.let { store.frame(EXAMPLE_ID, n, it) }
            MockScript.step(n, text)
        }
        val s = RunState(EXAMPLE_ID, text(R.string.demo_example).format(text(MockScript.goal)), status = "done",
            plan = MockScript.planText(text), steps = steps, answer = text(MockScript.answer))
        store.save(s, System.currentTimeMillis() - 26_000, noBoard = false)
        return store.get(EXAMPLE_ID)
    }
}
