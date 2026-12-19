// Who decides each step of an own-model run (iOS Agent/Deciders.swift, Breaker.swift, JevDeciderModel in JevStep.swift):
// Jev and the model, in the order the person set, each on or off (Settings › Model). Own-model runs start with Jev
// off: it needs its own yes (AIConsent.jevGranted) and a TypeSafe key. Manina AI Free on Android runs on Manina's
// API, which decides on the server, so it has no deciders here.
package ai.manina.agent.model

import ai.manina.agent.act.ActResult
import ai.manina.agent.api.Ask
import ai.manina.agent.api.SecureStore
import ai.manina.agent.run.Brain
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject

enum class Decider(val raw: String) { Jev("jev"), Model("model") }

data class Deciders(val order: List<Decider>, val off: Set<Decider>) {
    enum class Mode { ModelOnly, JevFirst, ModelFirst, JevOnly }

    val mode: Mode get() = when (order.filter { it !in off }) {
        listOf(Decider.Jev, Decider.Model) -> Mode.JevFirst
        listOf(Decider.Model, Decider.Jev) -> Mode.ModelFirst
        listOf(Decider.Jev) -> Mode.JevOnly
        else -> Mode.ModelOnly
    }

    fun isOn(d: Decider) = d !in off

    /** At least one stays on. */
    fun set(d: Decider, on: Boolean): Deciders = when {
        on -> copy(off = off - d)
        off.size + 1 < Decider.entries.size -> copy(off = off + d)
        else -> this
    }

    fun swapped() = copy(order = order.reversed())

    /** As iOS's Codable: {"order": ["jev", "model"], "off": ["jev"]}. */
    fun json(): String = JSONObject().put("order", JSONArray(order.map { it.raw })).put("off", JSONArray(off.map { it.raw })).toString()

    companion object {
        val STANDARD = Deciders(listOf(Decider.Jev, Decider.Model), setOf(Decider.Jev))

        fun from(json: String?): Deciders {
            val j = runCatching { JSONObject(json ?: return STANDARD) }.getOrNull() ?: return STANDARD
            fun list(k: String) = j.optJSONArray(k)?.let { a -> (0 until a.length()).map { i -> Decider.entries.firstOrNull { it.raw == a.optString(i) } } }
            val order = list("order")?.filterNotNull().orEmpty()
            if (order.toSet() != Decider.entries.toSet() || order.size != Decider.entries.size) return STANDARD
            var off = list("off")?.filterNotNull()?.toSet().orEmpty()
            if (off.size == Decider.entries.size) off = off - Decider.Model
            return Deciders(order, off)
        }
    }
}

/** The deciders and Jev's settings for own-model runs: plain values and the TypeSafe key (a secret). */
class JevSettings(
    private val get: (String) -> String?,
    private val put: (String, String?) -> Unit,
    private val secret: (String) -> String?,
    private val putSecret: (String, String?) -> Unit,
) {
    var deciders: Deciders
        get() = Deciders.from(get(DECIDERS))
        set(v) = put(DECIDERS, v.json())

    /** Ask Jev and the model at once (Jev first): a step Jev leaves then costs no time. */
    var race: Boolean
        get() = get(RACE) != "false"
        set(v) = put(RACE, v.toString())

    var apiKey: String
        get() = secret(KEY).orEmpty()
        set(v) = putSecret(KEY, v.trim().ifEmpty { null })

    var model: String
        get() = get(MODEL) ?: TypeSafeJev.DEFAULT_MODEL
        set(v) = put(MODEL, v.trim().ifEmpty { null })

    /** How sure Jev must be to take a step. */
    var threshold: Double
        get() = (get(THRESHOLD)?.toDoubleOrNull() ?: DEFAULT_THRESHOLD).coerceIn(MIN_THRESHOLD, MAX_THRESHOLD)
        set(v) = put(THRESHOLD, v.coerceIn(MIN_THRESHOLD, MAX_THRESHOLD).toString())

    companion object {
        const val DECIDERS = "deciders.own"
        const val RACE = "jevRace"
        const val KEY = "jev-typesafe-key"
        const val MODEL = "jev.model"
        const val THRESHOLD = "jev.threshold"
        const val DEFAULT_THRESHOLD = 0.55
        const val MIN_THRESHOLD = 0.5
        const val MAX_THRESHOLD = 0.9
        /** Shown under the slider: where Jev's taps were measured right most of the time. */
        val SUGGESTED = 0.55..0.65

        fun of(store: SecureStore) = JevSettings(store::get, store::put, store::secret, store::putSecret)
    }
}

/**
 * Stops waiting on a decider that keeps failing (same rule as the gateway's breaker.py): 3 failures within 60 s open it
 * for 2 min; then one probe goes through. A good probe closes it, a bad one opens it twice as long (at most 10 min).
 */
class Breaker(private val clock: () -> Long = System::currentTimeMillis) {
    private val failures = mutableListOf<Long>()
    private var openUntil = 0L
    private var cooldown = BASE_MS
    private var probing = false

    val isOpen: Boolean get() = openUntil > 0 && (probing || clock() < openUntil)

    @Synchronized fun allow(): Boolean {
        if (openUntil == 0L) return true
        if (probing || clock() < openUntil) return false
        probing = true
        return true
    }

    @Synchronized fun record(ok: Boolean) {
        val now = clock()
        if (ok) { failures.clear(); openUntil = 0; cooldown = BASE_MS; probing = false; return }
        if (probing) { probing = false; cooldown = minOf(CAP_MS, cooldown * 2); openUntil = now + cooldown; return }
        failures.removeAll { now - it > WINDOW_MS }
        failures += now
        if (failures.size >= 3) { failures.clear(); openUntil = now + cooldown }
    }

    /** A call that ended without telling anything (cancelled): let another probe go. */
    @Synchronized fun release() { probing = false }

    private companion object { const val WINDOW_MS = 60_000L; const val BASE_MS = 120_000L; const val CAP_MS = 600_000L }
}

/**
 * The own-model Brain with Jev in front or behind, by the deciders' mode. A step Jev takes becomes the ActResult the
 * model's DO line would ("jev" as its source). Plans always come from the model.
 */
class JevBrain(
    private val inner: Brain,
    private val jev: JevStepping,
    private val mode: Deciders.Mode,
    private val race: Boolean,
    private val size: (String) -> Pair<Int, Int>,
    /** Told once when Jev refuses on the person's side (region, key, credit) and sits out the run. */
    private val onNotice: (reason: String) -> Unit = {},
) : Brain {
    private val jevBreaker = Breaker()
    private val modelBreaker = Breaker()
    private var userBlock: String? = null
    /** The model's call in a race outlives a Jev win (a blocking read can't be cut): it ends on its own here. */
    private val detached = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override val nativePlan get() = inner.nativePlan
    override suspend fun plan(goal: String, image: String, runId: String, ask: Ask) = inner.plan(goal, image, runId, ask)

    override suspend fun act(goal: String, image: String, plan: String, history: String, runId: String): ActResult {
        val model = suspend { inner.act(goal, image, plan, history, runId) }
        if (mode == Deciders.Mode.ModelOnly || JevRules.planSteps(plan).isEmpty()) {
            return if (mode == Deciders.Mode.JevOnly) unsure() else model()
        }
        val ask = suspend { askJev(goal, plan, history.ifEmpty { null }, image, breaker = mode != Deciders.Mode.JevOnly) }
        return when (mode) {
            Deciders.Mode.JevOnly -> ask()?.let { taken(it, image) } ?: unsure()
            Deciders.Mode.JevFirst -> if (race && !jevBreaker.isOpen) {
                val m = detached.async { runCatching { model() } }
                val j = try { ask() } catch (e: CancellationException) { m.cancel(); throw e }
                if (j != null) { m.cancel(); taken(j, image) } else m.await().getOrThrow()
            } else ask()?.let { taken(it, image) } ?: model()
            else -> { // ModelFirst: Jev only when the model fails or is out
                if (modelBreaker.allow()) {
                    try { model().also { modelBreaker.record(true) } } catch (e: Exception) {
                        if (e is CancellationException) { modelBreaker.release(); throw e }
                        modelBreaker.record(false)
                        ask()?.let { taken(it, image) } ?: throw e
                    }
                } else ask()?.let { taken(it, image) } ?: model().also { modelBreaker.record(true) }
            }
        }
    }

    /** Jev's answer when it takes the step; null when it is unsure, out or refused. */
    private suspend fun askJev(goal: String, plan: String, history: String?, image: String, breaker: Boolean): JevAnswer? {
        if (userBlock != null || (breaker && !jevBreaker.allow())) return null
        return try {
            val a = withTimeoutOrNull(TypeSafeJev.TIMEOUT_MS * 2L + 500) { jev.step(goal, plan, history, image) }
                ?: throw java.io.IOException("Jev: timeout")
            when {
                a.userSide -> { if (breaker) jevBreaker.release(); userBlock = a.reason; onNotice(a.reason.orEmpty()); null }
                a.reason == "unavailable" -> { if (breaker) jevBreaker.record(false); null }
                else -> { if (breaker) jevBreaker.record(true); a.takeIf { it.taken } }
            }
        } catch (e: CancellationException) {
            if (breaker) jevBreaker.release(); throw e
        } catch (e: Exception) {
            if (breaker) jevBreaker.record(false)
            android.util.Log.i("Manina", "jev: step failed: ${e.message}")
            null
        }
    }

    private fun taken(a: JevAnswer, image: String): ActResult {
        val s = LlmBrain.parseDoLine(a.doLine.orEmpty())?.copy(step = a.stepText) ?: return unsure()
        (inner as? LlmBrain)?.expect(s)
        val (w, h) = if (s.op == "TAP") size(image) else 0 to 0
        return LlmBrain.toActResult(s, w, h).copy(step = "jev")
    }

    /** Jev only, and Jev isn't sure: the step goes to the person (HANDBACK). */
    private fun unsure() = LlmBrain.toActResult(StepReply("HANDBACK", reason = "Jev is not sure about this step"), 0, 0).copy(step = "jev")
}
