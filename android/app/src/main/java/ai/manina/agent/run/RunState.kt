package ai.manina.agent.run

import ai.manina.agent.act.ActResult
import ai.manina.agent.api.ApiError
import ai.manina.agent.api.Ask

interface Brain {
    val nativePlan: Boolean get() = false
    suspend fun plan(goal: String, image: String, runId: String, ask: Ask): String
    suspend fun act(goal: String, image: String, plan: String, history: String, runId: String): ActResult
    /** Learned repeat flows on the Manina service (Flow.kt); null: this brain has none (an own model). */
    val flows: Flows? get() = null
}

/** One step as kept in the run: the model's op and text, what was done (action, tap point in 0-1000 of the frame). */
data class Step(
    val n: Int,
    val op: String,
    val text: String,
    val value: String = "",
    val confidence: Double? = null,
    val action: String = "",
    val x: Int? = null,
    val y: Int? = null,
    /** Whether the screen changed after it (known once the next frame is in). */
    val changed: Boolean? = null,
    /** When its frame was taken, seconds since 1970 (iOS "t"); null in runs saved before it was kept. */
    val t: Double? = null,
    /** Where its time went (iOS "timing"); null for old runs and rows that aren't steps. */
    val timing: StepTiming? = null,
    /** Its model calls (ModelCalls.line: route, request id, UTC time); empty for old runs. */
    val calls: List<String> = emptyList(),
)

/** status: running, done, needs, error, stopped, max_steps, secure, board, capture. For error: [error] has the API's kind. */
data class RunState(
    val id: String,
    val goal: String,
    val status: String = "running",
    val plan: String = "",
    val steps: List<Step> = emptyList(),
    val message: String = "",
    val error: ApiError? = null,
    /** For error: what failed when it wasn't the API (TrialWire.faultOf: pointer, stale_frame, ...); "" otherwise. */
    val fault: String = "",
    /** While running: why Manina waits for the person ("" = it doesn't), whether they hold the phone, paused. */
    val help: String = "",
    val takingOver: Boolean = false,
    val paused: Boolean = false,
    /** While running: when the model stopped answering (ms since 1970) and the run began asking again (0 = it answers). */
    val waitingSince: Long = 0,
    /** What the run found for the person: the DONE step's answer ("" when it gave none). */
    val answer: String = "",
)

/** The person's say during a run (iOS: steer, pause, the help panel). The defaults never wait: tests and harness. */
interface RunControl {
    /** Persist a delivery boundary without retaining typed text. Empty after a fresh frame. */
    fun delivery(pending: String) {}
    /** Returns once the run isn't paused; true when it had to wait. */
    suspend fun gate(): Boolean = false
    /** Words added since the last call (iOS AgentLoop+Steer). */
    fun steering(): List<String> = emptyList()
    /** Waits for the help panel's answer: resume, skip, takeover or stop. */
    suspend fun help(reason: String, takingOver: Boolean): String = "stop"
    /** A phone action failed (the board dropped): true once it can go on (iOS RunRecovery), false to end the run. */
    suspend fun recover(e: Exception): Boolean = false
}
