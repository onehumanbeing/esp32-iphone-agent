// The review's edits and the iOS trace format. Marks (✓ / ✗), notes and deleted steps are kept in the run folder as
// review.json in the iOS app's own layout (ios/IPhoneAgent/Review/ReviewModel.swift Edits), and a run is written as
// iOS's steps.jsonl when it leaves the phone, so runs and their reviews open on either platform (docs/run-data-export.md).
package ai.manina.agent.data

import ai.manina.agent.act.AUTO_MIN_OP_PROB
import ai.manina.agent.run.Step
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * One step in the review: what was done, the person's verdict and note, where it should have tapped ([fix], 0-1000 of
 * the screen, iOS DraftStep.fix), and (from an iPhone's review) its frame's file name.
 */
data class DraftStep(val step: Step, val verdict: Boolean? = null, val note: String = "", val uncertain: Boolean = false, val frame: String? = null,
                     val fix: Pair<Int, Int>? = null) {
    fun frameFile(run: SavedRun): File = frame?.takeIf { !it.contains('/') }?.let { File(run.dir, it) } ?: run.frame(step.n)
}

object RunReview {
    const val FILE = "review.json"

    /** A step the model wasn't sure of, or one it handed back: "Next unsure" jumps to these. */
    fun unsure(s: Step) = (s.confidence != null && s.confidence < AUTO_MIN_OP_PROB) || (s.action.isEmpty() && s.op != "DONE")

    /** [run]'s steps so far when [live] is that run going on, else null: shown as they come, not edited. */
    fun liveSteps(run: SavedRun, live: ai.manina.agent.run.RunState?): List<DraftStep>? =
        live?.takeIf { it.id == run.id && it.status == "running" }?.steps?.map { DraftStep(it, uncertain = unsure(it)) }

    /** The edited steps if there are edits, else the run's own. */
    fun load(run: SavedRun): List<DraftStep> {
        val f = File(run.dir, FILE)
        val saved = if (f.exists()) runCatching { read(f.readText()) }.getOrNull() else null
        return saved ?: run.steps.map { DraftStep(it, uncertain = unsure(it)) }
    }

    fun read(text: String): List<DraftStep> {
        val arr = JSONObject(text).getJSONArray("steps")
        return (0 until arr.length()).map { arr.getJSONObject(it) }.mapIndexedNotNull { i, s ->
            val action = runCatching { JSONObject(s.getString("action")) }.getOrNull() ?: return@mapIndexedNotNull null
            val step = TraceFormat.step(action, i + 1)
            val fix = s.optJSONArray("fix")?.takeIf { it.length() == 2 }?.let { Math.round(it.optDouble(0)).toInt() to Math.round(it.optDouble(1)).toInt() }
            DraftStep(
                if (s.has("t") && !s.isNull("t")) step.copy(t = s.optDouble("t")) else step,
                verdict = if (s.isNull("verdict") || !s.has("verdict")) null else s.optBoolean("verdict"),
                note = s.optString("note"), uncertain = s.optBoolean("uncertain"), frame = if (s.isNull("frame")) null else s.optString("frame"), fix = fix,
            )
        }
    }

    fun save(run: SavedRun, steps: List<DraftStep>) {
        runCatching { File(run.dir, FILE).writeText(json(run, steps).toString()) }
    }

    /** iOS Edits: steps (action as a JSON string; fix as iOS's CGPoint, [x, y]), name, prompt, hints, icon. */
    fun json(run: SavedRun, steps: List<DraftStep>): JSONObject = JSONObject()
        .put("steps", JSONArray().apply {
            steps.forEach { d ->
                put(JSONObject().put("action", TraceFormat.action(d.step).toString()).put("frame", d.frameFile(run).takeIf { it.exists() }?.name ?: JSONObject.NULL)
                    .put("verdict", d.verdict ?: JSONObject.NULL).put("note", d.note).put("uncertain", d.uncertain).put("inserted", false)
                    .apply { d.step.t?.let { put("t", it) }; d.fix?.let { (x, y) -> put("fix", JSONArray().put(x).put(y)) } })
            }
        })
        .put("name", "").put("prompt", run.goal).put("hints", JSONArray()).put("icon", "bolt.fill").put("hasRepeat", true)
}

/** Android steps as iOS actions ({"action": "tap", "x": 500, "y": 800, "thought": …}) and back. */
object TraceFormat {
    /** iOS names the end of a run by its last step. */
    private val ENDS = setOf("stopped", "error", "fail")

    fun action(s: Step): JSONObject {
        val name = when {
            s.action.isNotEmpty() -> s.action
            s.op == "DONE" -> "done"
            else -> "help"
        }
        val o = JSONObject().put("action", name).put("n", s.n).put("op", s.op)
        if (s.text.isNotEmpty()) o.put("thought", s.text)
        if (s.value.isNotEmpty()) o.put("value", s.value)
        if (name == "type") o.put("text", s.value)
        if (name == "open") o.put("app", s.value)
        s.x?.let { o.put("x", it) }
        s.y?.let { o.put("y", it) }
        s.confidence?.let { o.put("confidence", it) }
        s.changed?.let { o.put("changed", it) }
        if (s.op == ai.manina.agent.run.RunLoop.REPLAY) o.put("replay", true)
        s.timing?.let { o.put("timing", it.json()).put("think_s", it.llm / 1000.0).put("act_s", it.hid / 1000.0) }
        if (s.calls.isNotEmpty()) o.put("calls", org.json.JSONArray(s.calls))
        return o
    }

    fun step(o: JSONObject, n: Int): Step {
        val name = o.optString("action")
        fun num(k: String) = if (o.has(k) && !o.isNull(k)) o.optDouble(k).takeIf { !it.isNaN() }?.toInt() else null
        val value = listOf("value", "text", "app").firstNotNullOfOrNull { k -> o.optString(k).ifEmpty { null } } ?: ""
        return Step(
            n = if (o.has("n")) o.optInt("n", n) else n,
            op = o.optString("op").ifEmpty { name.uppercase() },
            text = listOf("thought", "reason", "label").firstNotNullOfOrNull { k -> o.optString(k).ifEmpty { null } } ?: "",
            value = value,
            confidence = if (o.has("confidence") && !o.isNull("confidence")) o.optDouble("confidence") else null,
            action = if (name == "done" || name == "help") "" else name,
            x = num("x"), y = num("y"),
            changed = if (o.has("changed") && !o.isNull("changed")) o.optBoolean("changed") else null,
            t = if (o.has("t") && !o.isNull("t")) o.optDouble("t").takeIf { !it.isNaN() } else null,
            timing = ai.manina.agent.run.StepTiming.from(o.optJSONObject("timing")),
            calls = o.optJSONArray("calls")?.let { a -> (0 until a.length()).map { a.optString(it) } }.orEmpty(),
        )
    }

    /** The run as iOS's steps.jsonl: the task, one step record per step with its frame, and how it ended. */
    fun jsonl(run: SavedRun, steps: List<Step> = run.steps): String {
        val t0 = run.startedAt / 1000.0
        val dt = if (steps.isEmpty()) 0.0 else run.seconds / steps.size
        var n = 0
        val lines = mutableListOf<JSONObject>()
        fun rec(kind: String, t: Double) = JSONObject().put("n", ++n).put("t", t).put("kind", kind)
        lines += rec("task", t0).put("task", run.goal).apply { run.intent?.let { put("intent", it) } }
        steps.forEachIndexed { i, s ->
            val o = rec("step", s.t ?: (t0 + dt * (i + 1)))
            action(s).let { a -> a.keys().forEach { k -> if (k != "n") o.put(k, a.get(k)) } }
            run.frame(s.n).takeIf { it.exists() }?.let { o.put("frame", it.name) }
            lines += o
        }
        val last = steps.lastOrNull()?.let { action(it).optString("action") }
        val end = when (run.status) {
            "done" -> "done"
            "stopped" -> "stopped"
            else -> "fail"
        }
        if (last != end) lines += rec("step", t0 + run.seconds).put("action", end).apply {
            if (end == "fail") put("reason", run.message.ifEmpty { run.status })
            if (end == "done" && run.answer.isNotEmpty()) put("answer", run.answer)
        }
        return lines.joinToString("\n") { it.toString() } + "\n"
    }

    /** An iOS run read back: the task, the steps with the frame each was decided on, how it ended. */
    data class Parsed(val goal: String, val steps: List<Pair<Step, String?>>, val status: String, val message: String,
                      val answer: String, val startedAt: Long, val seconds: Double, val intent: String?)

    fun parse(text: String): Parsed {
        var goal = ""
        var intent: String? = null
        var frame: String? = null
        var first: Double? = null
        var lastT = 0.0
        val steps = mutableListOf<Pair<Step, String?>>()
        var endName = ""
        var reason = ""
        var answer = ""
        for (line in text.lines()) {
            val r = runCatching { JSONObject(line) }.getOrNull() ?: continue
            val t = r.optDouble("t", Double.NaN)
            if (!t.isNaN()) { if (first == null) first = t; lastT = t }
            if (r.has("frame")) frame = r.optString("frame")
            when (r.optString("kind")) {
                "task" -> { goal = r.optString("task"); intent = r.optString("intent").ifEmpty { null } }
                "step" -> {
                    val name = r.optString("action")
                    endName = name
                    reason = r.optString("reason")
                    if (name == "done") answer = r.optString("answer")
                    if (name in ENDS) continue
                    steps += step(r, steps.size + 1).copy(n = steps.size + 1) to frame
                }
            }
        }
        val status = when (endName) {
            "done" -> "done"
            "stopped" -> "stopped"
            else -> "error"
        }
        val start = first ?: 0.0
        return Parsed(goal, steps, status, if (status == "error") reason else status, answer, (start * 1000).toLong(),
            (lastT - start).coerceAtLeast(0.0), intent)
    }
}
