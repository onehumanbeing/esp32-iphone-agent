// Where one step's time went (iOS Review/ReviewView.swift StepTiming, the trace's "timing" row), in milliseconds:
// taking the screen, checking it (on-device text reading), the model, the phone actions, and the rest. The run loop
// keeps a StepClock per step; time spent waiting for the person (help panel) is left out of every part.
package ai.manina.agent.run

import org.json.JSONObject

data class StepTiming(val frame: Long = 0, val check: Long = 0, val llm: Long = 0, val hid: Long = 0, val other: Long = 0) {
    val total: Long get() = frame + check + llm + hid + other

    operator fun plus(o: StepTiming) = StepTiming(frame + o.frame, check + o.check, llm + o.llm, hid + o.hid, other + o.other)

    /** iOS's keys: frame_ms, verdict_ms, llm_ms, hid_ms, other_ms. */
    fun json(): JSONObject = JSONObject().put("frame_ms", frame).put("verdict_ms", check).put("llm_ms", llm).put("hid_ms", hid).put("other_ms", other)

    companion object {
        /** An iOS or Android timing row; iOS's extra parts are folded in as iOS's review does (StepTiming.read). */
        fun from(o: JSONObject?): StepTiming? {
            if (o == null) return null
            fun n(k: String) = o.optDouble(k, 0.0).takeIf { !it.isNaN() }?.toLong() ?: 0L
            return StepTiming(n("frame_ms"), n("verdict_ms") + n("landing_ms"), n("llm_ms"), n("hid_ms"),
                n("other_ms") + n("lead_ms") + n("housekeeping_ms"))
        }
    }
}

/** One step's stopwatch: [t] is when it began (seconds since 1970, iOS's "t"), the parts add up as they run. */
class StepClock(@PublishedApi internal val now: () -> Long = System::currentTimeMillis) {
    private val start = now()
    val t: Double = start / 1000.0
    @PublishedApi internal var frame = 0L
    @PublishedApi internal var check = 0L
    @PublishedApi internal var llm = 0L
    @PublishedApi internal var hid = 0L
    @PublishedApi internal var waited = 0L

    inline fun <T> frame(block: () -> T): T { val t0 = now(); try { return block() } finally { frame += now() - t0 } }
    inline fun <T> check(block: () -> T): T { val t0 = now(); try { return block() } finally { check += now() - t0 } }
    inline fun <T> model(block: () -> T): T { val t0 = now(); try { return block() } finally { llm += now() - t0 } }
    inline fun <T> waiting(block: () -> T): T { val t0 = now(); try { return block() } finally { waited += now() - t0 } }

    /** The phone's part: the time [block] took less the model and waiting inside it (Type and Open ask the planner). */
    inline fun <T> actions(block: () -> T): T {
        val inner = llm + waited
        val t0 = now()
        try { return block() } finally { hid += (now() - t0 - (llm + waited - inner)).coerceAtLeast(0) }
    }

    /** So far; "other" is what no part covers. */
    fun timing(): StepTiming {
        val total = now() - start - waited
        return StepTiming(frame, check, llm, hid, (total - frame - check - llm - hid).coerceAtLeast(0))
    }
}
