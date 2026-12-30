// Learned repeat flows (CompiledReflexFlow.v1): the second time a goal ends with a checked DONE, its steps are compiled
// on the Manina service (flow/compile) and kept on this phone; from the third run on, each saved step is one flow/step
// call on a fresh screenshot (the service finds the step's target with its vision model, or recovers once with the act
// model). A port of the Manina CLI's packages/core/src/learned.ts; keep them in step. No local shortcut skips the model.
package ai.manina.agent.run

import ai.manina.agent.act.ActResult
import ai.manina.agent.act.readAct
import ai.manina.agent.capture.Shot
import org.json.JSONArray
import org.json.JSONObject

/** The service's flow calls (ApiClient: /api/playground/flow/…, TrialBrain: the gateway's /v1/flow/…). */
interface Flows {
    /** [method]: "compile" or "step". [runId]: the run the call belongs to. */
    suspend fun flow(method: String, body: JSONObject, runId: String): JSONObject
}

/** One compiled step as the service sent it, plus what stays on this phone (never sent): the learned run's tap across its row and its typed text. */
class FlowStep(val json: JSONObject, val ox: Double? = null, val literal: String? = null) {
    val kind: String get() = json.optString("kind")
    val op: String get() = json.optString("op").uppercase()
    val what: String get() = json.optString("what").takeIf { !json.isNull("what") }.orEmpty()
    val app: String get() = json.optString("app").takeIf { !json.isNull("app") }.orEmpty()
    val subgoal: String get() = json.optString("subgoal").takeIf { !json.isNull("subgoal") }.orEmpty()
    val sensitive: Boolean get() = json.optBoolean("final") || json.optBoolean("requires_approval") || Flow.risky(what) || Flow.risky(subgoal)
    val checked: Boolean get() = json.optJSONObject("self_check")?.optBoolean("passed") == true
    val source: Int get() = json.optInt("source_step_n", -1)

    fun toJson(): JSONObject = JSONObject().put("step", json).also { o ->
        ox?.let { o.put("ox", it) }
        literal?.let { o.put("literal", it) }
    }

    companion object {
        fun from(o: JSONObject): FlowStep? {
            val step = o.optJSONObject("step") ?: return null
            return FlowStep(step, o.optDouble("ox").takeIf { !it.isNaN() }, o.optString("literal").takeIf { o.has("literal") })
        }
    }
}

/** A goal's learned flow on this phone: the same goal (trimmed, NFC) and the same own steps, nothing similar. */
data class Learned(val goal: String, val steps: String, val app: String, val id: String, val rate: Double?, val flow: List<FlowStep>, val runId: String = "") {
    fun toJson(): JSONObject = JSONObject().put("goal", goal).put("steps", steps).put("app", app).put("id", id)
        .put("rate", rate ?: JSONObject.NULL).put("run", runId).put("flow", JSONArray().also { a -> flow.forEach { a.put(it.toJson()) } })

    companion object {
        fun from(o: JSONObject): Learned? = runCatching {
            val arr = o.getJSONArray("flow")
            val flow = (0 until arr.length()).map { FlowStep.from(arr.getJSONObject(it)) ?: return null }
            Learned(o.getString("goal"), o.optString("steps"), o.optString("app"), o.getString("id"),
                o.optDouble("rate").takeIf { !it.isNaN() }, flow, o.optString("run")).takeIf { it.flow.isNotEmpty() && it.id.isNotEmpty() }
        }.getOrNull()
    }
}

object Flow {
    /** The service's gate for a hit; the act model's tap that clears a miss keeps the stricter [OWN_PRESENT]. */
    const val HIT_PRESENT = 0.75
    const val OWN_PRESENT = 0.9
    /** A step the compiler left to the act model takes its tap as the normal loop would (act/Act.kt). */
    const val DYNAMIC_PRESENT = 0.5
    const val OWN_OP = 0.75
    /** Recovered misses in a row that leave the saved steps (one goes on). */
    const val MISSES = 2

    fun normal(goal: String): String = java.text.Normalizer.normalize(goal.trim(), java.text.Normalizer.Form.NFC)

    /** A goal or a step that pays, sends, posts, confirms or deletes: never learned, never run from a flow without the person. */
    private val RISKY = Regex("""(?i)\b(?:pay|pays|paid|paying|payment|purchase|buy|checkout|check out|place (?:the |an |my |your )?order|send|sends|sent|sending|post|posts|posting|publish|delete|deletes|erase|transfer|submit|confirm|approve)\b|支付(?!宝)|付款|购买|下单|订单|结算|发送|发布|删除|转账|提交|确认|同意""")
    fun risky(text: String?): Boolean = !text.isNullOrBlank() && RISKY.containsMatchIn(java.text.Normalizer.normalize(text, java.text.Normalizer.Form.NFKC))

    /** What a run may be learned from: a move each step, none handed to the person, ended by a DONE the planner checked. */
    private val MOVES = setOf("tap", "swipe", "back")
    private val LEARNABLE = setOf("open", "tap", "type", "swipe", "back", "wait", "done")
    private val SWIPES = setOf("up", "down", "left", "right")

    fun verified(status: String, goal: String, steps: List<Step>, doneChecked: Boolean): Boolean = unlearnable(status, goal, steps, doneChecked) == null

    /**
     * The moves of the run's detours, left out of what is learned: where a frame shows a screen the run had already
     * shown two or more moves before (it went back, or round), the moves from that earlier frame up to this one led
     * nowhere, and the rest of the run goes on from the same screen. [thumbs]: each move's frame (Shot.thumbnail) in
     * order, with its step, and the end frame last. Under [SAME_SCREEN] of pixels moved is the same screen: the mouse
     * arrow alone moves 0.1-0.3%, two calculator digits 0.6% or more.
     */
    fun detours(thumbs: List<Pair<Int, ByteArray>>): Set<Int> {
        val cut = mutableSetOf<Int>()
        var from = 0
        var j = 0
        while (j < thumbs.size) {
            val i = (from until j - 1).firstOrNull { ai.manina.agent.capture.Shot.movedShare(thumbs[it].second, thumbs[j].second) < SAME_SCREEN }
            if (i != null) { (i until j).forEach { cut += thumbs[it].first }; from = j }
            j++
        }
        return cut
    }
    const val SAME_SCREEN = 0.003

    /** A replay that ended on the learned run's checked end screen (the arrow, a pressed row, a clock aside) needs no other check; another page moves its rows of text, far more. */
    const val SAME_END = 0.025

    /** Refusals where nothing happened on the screen: the model was unsure or lost, the screen moved, or no pointer was seen. */
    private val NOTHING_DONE = setOf("unsure", "lost", RunLoop.MOVED, RunLoop.WHY["pointer"])

    /**
     * A row that moved nothing: a done the end check sent back, a replan with nothing done, or a refusal where nothing
     * happened. Left out, not refused.
     */
    fun idle(s: Step) = s.action == RunLoop.DONE_CHECK || (s.action.isEmpty() && s.value == "replanned") ||
        (s.action == "check" && s.op.isEmpty() && s.text in NOTHING_DONE)

    /** Why a run isn't learned (for the log), or null when it may be. */

    fun unlearnable(status: String, goal: String, steps: List<Step>, doneChecked: Boolean): String? {
        val last = steps.lastOrNull()
        return when {
            status != "done" -> "status $status"
            !doneChecked -> "its done wasn't checked"
            last?.action != "done" -> "it didn't end on a done step"
            risky(goal) -> "the goal pays, sends or deletes"
            steps.size !in 2..65 -> "${steps.size} steps"
            else -> steps.filterNot(::idle).firstOrNull { s ->
                !(s.n > 0 && s.op != RunLoop.REPLAY && s.action in LEARNABLE && !risky(s.text) &&
                    (s.action != "type" || s.value.isNotEmpty()) && (s.action != "swipe" || s.value in SWIPES) &&
                    (s.action != "tap" || (s.x != null && s.y != null && s.text.isNotBlank())))
            }?.let { "step ${it.n} (${it.op} ${it.action.ifEmpty { "-" }} ${it.value.take(20)})" }
        }
    }

    /** A tap step's own label: its quoted words (点"我的设备", Tap "General"), else its words without the verb; none when it only repeats the goal. */
    private val QUOTED = Regex("""["“「『]([^"”」』]{1,48})["”」』]""")
    /** A step text naming a move that isn't a tap (the act model tapped what it saw while on a scroll step). */
    private val NOT_A_TAP = Regex("""(?i)滑动|滚动|上滑|下滑|左滑|右滑|翻页|返回|输入|\b(?:scroll|swipe|go back|type)\b""")
    private val VERB = Regex("""(?i)^(?:tap|click|press|open|select|choose|go to|点击?|按|打开|进入|选择)\s*""")
    fun tapLabel(text: String, goal: String): String? {
        if (NOT_A_TAP.containsMatchIn(text)) return null // the plan's step was another move; the service reads the frame
        QUOTED.find(text)?.groupValues?.get(1)?.trim()?.takeIf { it.isNotEmpty() }?.let { return it }
        val bare = text.trim().replace(VERB, "").trimEnd('.', '。').trim()
        val g = normal(goal).lowercase().trimEnd('.', '。')
        val b = bare.lowercase()
        if (bare.isEmpty() || bare.length > 48 || Regex("""[,，;；]|\bthen\b|然后|再""").containsMatchIn(bare) || b == g || (b.length > 24 && g.contains(b))) return null
        return bare
    }

    /**
     * The compile request's steps from a learned run: its moves with each tap's picture (the frame it was chosen on,
     * [frame] gives the upload JPEG in base64 and its size) and position in that picture's pixels. Null when a step
     * can't be sent.
     */
    fun compileSteps(steps: List<Step>, goal: String, frame: (Int) -> Pair<String, Pair<Int, Int>>?): Pair<JSONArray, Map<Int, Pair<Double?, String?>>>? {
        val out = JSONArray()
        val local = mutableMapOf<Int, Pair<Double?, String?>>()
        for (s in steps) {
            if (s.action == "wait" || s.action == "done" || idle(s)) continue
            if (s.action in MOVES && s.changed == false) continue // a move that changed nothing isn't part of the way there
            val base = JSONObject().put("n", s.n).put("plan_step", s.text)
            when (s.action) {
                "open" -> {
                    if (out.length() > 0 || s.value.isBlank()) return null // only one launch, the first move
                    out.put(base.put("op", "OPEN").put("app", s.value))
                }
                "tap" -> {
                    val (image, size) = frame(s.n) ?: return null
                    val (w, h) = size
                    if (w <= 0 || h <= 0) return null
                    val at = JSONObject().put("op", "TAP").put("n", s.n).put("x", w * s.x!! / 1000.0).put("y", h * s.y!! / 1000.0)
                        .put("image", image)
                    tapLabel(s.text, goal)?.let { at.put("what", it).put("plan_step", s.text) }
                    out.put(at)
                    local[s.n] = s.x / 1000.0 to null
                }
                "type" -> { out.put(base.put("op", "TYPE").put("text", s.value)); local[s.n] = null to s.value }
                "swipe" -> out.put(base.put("op", "SWIPE_" + s.value.uppercase()))
                "back" -> out.put(base.put("op", "BACK"))
                else -> return null
            }
        }
        return if (out.length() == 0) null else out to local
    }

    /** The compile reply as a [Learned], or null when it isn't one this phone can run. */
    fun learned(reply: JSONObject, goal: String, steps: String, app: String, sent: Int, local: Map<Int, Pair<Double?, String?>>, runId: String): Learned? {
        val doc = reply.optJSONObject("flow") ?: return null
        val arr = doc.optJSONArray("steps") ?: return null
        val id = reply.optString("id")
        if (doc.optString("schema") != "CompiledReflexFlow.v1" || id.isEmpty() || arr.length() == 0 || arr.length() > sent) return null
        val flow = (0 until arr.length()).map { i ->
            val j = arr.optJSONObject(i) ?: return null
            val extra = local[j.optInt("source_step_n", -1)]
            FlowStep(j, extra?.first, extra?.second)
        }
        // A typed text is only ever replayed as the learned run typed it.
        if (flow.any { it.op == "TYPE" && it.literal.isNullOrEmpty() }) return null
        val rate = reply.optJSONObject("stats")?.let { s -> s.optDouble("self_check_pass_rate").takeIf { !s.isNull("self_check_pass_rate") && !it.isNaN() } }
        return Learned(goal, steps, app, id, rate, flow, runId)
    }

    /**
     * Whether a learned flow is good enough to run: at least half its taps checked by the compiler (or none to check),
     * one learned anchor or typed text, and every tap either a checked anchor or a step left to the model.
     */
    fun usable(l: Learned): Boolean = unusable(l) == null

    /**
     * Why a compiled flow isn't kept (for the log), or null (the CLI's rule): half its checks passed, it finds at least
     * one thing on the screen, and each tap is found or left to the model, never a fixed point. A found tap the
     * compiler couldn't check is replayed only on the stricter [OWN_PRESENT].
     */
    fun unusable(l: Learned): String? = when {
        l.rate != null && l.rate < 0.5 -> "check rate ${l.rate}"
        l.flow.none { it.kind == "reflex_locate" || it.kind == "reflex_type" } -> "nothing found on the screen"
        else -> l.flow.firstOrNull { it.op == "TAP" && it.kind != "dynamic_act" && it.kind != "reflex_locate" }?.let { "a ${it.kind} tap" }
    }

    /** Each tap of a compile reply for the log: the label sent, what the compiler made of it and its own check. */
    fun taps(sent: JSONArray, reply: JSONObject): String {
        val labels = (0 until sent.length()).mapNotNull { sent.optJSONObject(it) }.associate { it.optInt("n") to it.optString("what") }
        val arr = reply.optJSONObject("flow")?.optJSONArray("steps") ?: return ""
        return (0 until arr.length()).mapNotNull { arr.optJSONObject(it) }.filter { it.optString("op") == "TAP" }.joinToString("; ") { j ->
            val n = j.optInt("source_step_n", -1)
            val c = j.optJSONObject("self_check")
            "step $n sent '${labels[n].orEmpty()}' ${j.optString("kind")} '${j.optString("what")}' check ${c?.opt("passed")} ${c?.optString("reason").orEmpty()}".trim()
        }
    }

    /** Inside the picture, not on its edge. */
    fun inside(x: Double, y: Double, s: Shot) = x.isFinite() && y.isFinite() && x > 0 && x < s.width && y > 0 && y < s.height

    /**
     * Where in a found row to tap: across it where the learned run tapped (a switch at the right edge stays a switch),
     * else on a wide row's label at the left; the service gives the box's centre.
     */
    fun rowPoint(x: Double, y: Double, box: List<Double>?, ox: Double?, width: Int): Pair<Double, Double> {
        if (box == null || box.size != 4 || !box.all { it.isFinite() }) return x to y
        val (x1, y1, x2, y2) = box
        val w = x2 - x1
        if (w <= 0 || y < y1 || y > y2) return x to y
        val learnt = ox?.let { it * width } ?: Double.NaN
        val rx = when {
            learnt >= x1 && learnt <= x2 -> ((learnt - x1) / w).coerceIn(0.14, 0.88)
            w >= 0.58 * width -> 0.22
            else -> return x to y
        }
        return Math.round(x1 + rx * w).toDouble() to y
    }
}

/** What the flow says for this screen. */
sealed class FlowChoice {
    /** The action, as /act would have answered. */
    class Act(val result: ActResult) : FlowChoice()
    /** A step that pays, sends, deletes or confirms: the person says yes first. */
    class Ask(val label: String) : FlowChoice()
}

/** One cursor per run. Null from [next]: leave the saved steps, the normal loop goes on from this screen. */
class FlowReplay(val item: Learned, private val flows: Flows, private val runId: String) {
    private var at = 0
    private var stopped = false
    /** Recovered misses in a row (Flow.MISSES leaves the saved steps). */
    private var misses = 0
    private var from: Pair<Int, Int>? = null
    var calls = 0; private set
    var hits = 0; private set
    var recovered = 0; private set
    /** Saved steps made here with no request (a launch, a swipe, Back, the learned text). */
    var local = 0; private set
    /** Swipes left out because what came after them already showed. */
    var skipped = 0; private set
    /** The saved steps were left (or ran out): nothing more comes from them in this run. */
    val over: Boolean get() = stopped

    /** The step after [next]'s answer wasn't made (the screen moved first): the same saved step is asked again. */
    fun undo(): Boolean {
        val f = from ?: return false
        at = f.first; misses = f.second; from = null; stopped = false
        return true
    }

    /** Leave the saved steps for the rest of the run. */
    fun stop() { stopped = true }

    suspend fun next(shot: Shot, history: String, changed: Boolean): FlowChoice? {
        val before = at to misses
        val choice = pick(shot, history, changed)
        from = if (choice is FlowChoice.Act && !stopped) before else null
        return choice
    }

    private fun answer(op: String, text: String, x: Double? = null, y: Double? = null, present: Double? = null, app: String = "", typed: String = "", opProb: Double = 1.0): ActResult {
        val j = JSONObject().put("op", op).put("op_prob", opProb).put("step", if (op == "DONE") "done" else "step 1").put("step_text", text)
        if (x != null && y != null) j.put("point", JSONObject().put("x", x).put("y", y))
        present?.let { j.put("present_prob", it) }
        if (app.isNotEmpty()) j.put("app", app)
        if (op == "TYPE") j.put("text", typed)
        return readAct(j.toString())
    }

    private var reply: JSONObject? = null

    /** The hit gate: the service's, or the stricter one for a found tap the compiler couldn't check. */
    private fun gate(step: FlowStep) = if (step.kind == "reflex_locate" && !step.checked) Flow.OWN_PRESENT else Flow.HIT_PRESENT

    /** A saved move made with no request, or null when it needs the service (anything found on the screen). */
    private fun made(step: FlowStep): ActResult? = when {
        step.op == "OPEN" -> step.app.takeIf { at == 0 && it.isNotEmpty() }?.let { answer("OPEN", "Open $it", app = it) }
        step.op in setOf("SWIPE_UP", "SWIPE_DOWN", "SWIPE_LEFT", "SWIPE_RIGHT") -> answer(step.op, "Swipe " + step.op.removePrefix("SWIPE_").lowercase())
        step.op == "BACK" -> answer("BACK", "Go back")
        step.op == "TYPE" -> step.literal?.takeIf { it.isNotEmpty() }?.let { answer("TYPE", "Type \"$it\"", typed = it) }
        else -> null
    }

    /**
     * At a swipe: the tap after the swipes, when it already shows on [shot] (a clean hit, the same gate as any), else
     * null (the swipe is made). A miss here isn't counted: the swipe is still due. Approval asked for stops as always.
     */
    private suspend fun ahead(shot: Shot, history: String): FlowChoice? {
        val k = (at + 1 until item.flow.size).firstOrNull { !item.flow[it].op.startsWith("SWIPE_") } ?: return null
        val step = item.flow[k]
        if (step.kind != "reflex_locate" || step.op != "TAP" || step.sensitive) return null
        calls++
        val body = JSONObject().put("goal", item.goal).put("flow_id", item.id).put("step", step.json).put("run_id", runId)
            .put("history", history.ifEmpty { JSONObject.NULL }).put("image", shot.base64)
        val r = try { flows.flow("step", body, runId) } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) { return null }
        if (r.optString("status") == "approval_required" || r.optBoolean("requires_approval")) return FlowChoice.Ask(step.what.ifEmpty { step.op })
        val a = r.optJSONObject("action") ?: return null
        if (r.optString("status") != "reflex_hit" || !r.optBoolean("advance_step") || a.optString("op").uppercase() != "TAP") return null
        val p = a.optJSONObject("point") ?: return null
        val x = p.optDouble("x", Double.NaN); val y = p.optDouble("y", Double.NaN)
        val present = r.optDouble("present_prob", Double.NaN)
        if (!Flow.inside(x, y, shot) || !(present >= gate(step) && present <= 1)) return null
        val box = a.optJSONArray("box")?.let { b -> (0 until b.length()).map { b.optDouble(it) } }
        val (tx, ty) = Flow.rowPoint(x, y, box, step.ox, shot.width)
        skipped += k - at
        android.util.Log.i("Manina", "flow: step ${k + 1} already shows; ${k - at} swipe(s) left out")
        hits++; misses = 0; at = k + 1; stopped = false
        return FlowChoice.Act(answer("TAP", "Tap \"${step.what.ifEmpty { step.op }}\"", tx, ty, present))
    }

    /** [choose], with a log line when the service's reply wasn't taken (which gate turned it down shows in the numbers). */
    private suspend fun pick(shot: Shot, history: String, changed: Boolean): FlowChoice? {
        reply = null
        val c = choose(shot, history, changed)
        val r = reply
        if (c == null && r != null) {
            val a = r.optJSONObject("action")
            android.util.Log.i("Manina", "flow: step ${at + 1} reply not taken: ${r.optString("status")} ${a?.optString("op")} present " +
                "${r.optDouble("present_prob", a?.optDouble("present_prob") ?: Double.NaN)} op ${a?.optDouble("op_prob")} advance ${r.optBoolean("advance_step")}")
        }
        return c
    }

    private suspend fun choose(shot: Shot, history: String, changed: Boolean): FlowChoice? {
        if (stopped) return null
        stopped = true
        if (at > 0 && !changed) return null
        val step = item.flow.getOrNull(at) ?: return FlowChoice.Act(answer("DONE", "done"))
        val label = step.what.ifEmpty { step.app }.ifEmpty { step.op }
        // A sensitive step stops for the person before anything is asked, so an unanswered request can't skip the pause.
        if (step.sensitive) return FlowChoice.Ask(label)
        // A move that needs no looking is made here: the service would only send it back (a round trip each). Before a
        // swipe, the next thing to tap is looked for first: when it already shows (the learned run scrolled further than
        // this screen needs), the swipes before it are left out.
        if (step.kind == "deterministic_op" || step.kind == "reflex_type") made(step)?.let { act ->
            if (act.op.startsWith("SWIPE_")) ahead(shot, history)?.let { return it }
            local++; misses = 0; at++; stopped = false
            return FlowChoice.Act(act)
        }
        calls++
        val body = JSONObject().put("goal", item.goal).put("flow_id", item.id).put("step", step.json).put("run_id", runId)
            .put("history", history.ifEmpty { JSONObject.NULL })
        if (step.kind == "reflex_locate" || step.kind == "dynamic_act") body.put("image", shot.base64)
        val r = flows.flow("step", body, runId).also { reply = it }
        val status = r.optString("status")
        val a = r.optJSONObject("action")
        val aOp = a?.optString("op").orEmpty().uppercase()
        if (status == "approval_required" || r.optBoolean("requires_approval") || aOp == "ASK_CONFIRM")
            return FlowChoice.Ask(r.optString("confirm_reason").takeIf { it.isNotBlank() && !r.isNull("confirm_reason") } ?: label)
        if (status == "fast_forward_next" && r.optBoolean("advance_step") && at + 1 < item.flow.size) {
            at++; misses = 0; stopped = false
            return choose(shot, history, true)
        }
        val hit = status == "reflex_hit"
        val recovery = status == "reflex_miss_recovered"
        // A step left to the model takes the model's own answer, whatever its op.
        val dynamic = status == "dynamic_act_executed" && step.kind == "dynamic_act"
        if (a == null || (!hit && !recovery && !dynamic)) return null
        if (!recovery && !r.optBoolean("advance_step")) return null
        if (hit && aOp != step.op) return null
        val opProb = a.optDouble("op_prob", Double.NaN)
        if (dynamic && !(opProb >= Flow.OWN_OP)) return null
        val stepText = a.optString("step_text").takeIf { !a.isNull("step_text") }.orEmpty()
        if (Flow.risky(stepText)) return FlowChoice.Ask(stepText)
        val present = if (hit) r.optDouble("present_prob", Double.NaN) else a.optDouble("present_prob", Double.NaN)
        val result = when {
            aOp == "TAP" -> {
                val p = a.optJSONObject("point") ?: return null
                val x = p.optDouble("x", Double.NaN); val y = p.optDouble("y", Double.NaN)
                if (!Flow.inside(x, y, shot) || !(present >= (if (hit) gate(step) else if (dynamic) Flow.DYNAMIC_PRESENT else Flow.OWN_PRESENT) && present <= 1)) return null
                if (hit && step.kind != "reflex_locate") return null
                if (!hit && (stepText.isBlank() || !(opProb >= Flow.OWN_OP))) return null
                val box = a.optJSONArray("box")?.let { b -> (0 until b.length()).map { b.optDouble(it) } }
                val (tx, ty) = if (hit) Flow.rowPoint(x, y, box, step.ox, shot.width) else x to y
                answer("TAP", if (hit) "Tap \"$label\"" else stepText, tx, ty, present, opProb = if (hit) 1.0 else opProb)
            }
            aOp == "OPEN" -> {
                val app = a.optString("app")
                if (!hit || at > 0 || app.isEmpty() || app != step.app) return null
                answer("OPEN", "Open $app", app = app)
            }
            // Only the literal the learned run typed, for this same goal.
            aOp == "TYPE" -> {
                if (!hit || step.literal.isNullOrEmpty() || a.optString("text") != step.literal) return null
                answer("TYPE", "Type \"${step.literal}\"", typed = step.literal)
            }
            aOp in setOf("SWIPE_UP", "SWIPE_DOWN", "SWIPE_LEFT", "SWIPE_RIGHT", "BACK") && !recovery ->
                answer(aOp, if (aOp == "BACK") "Go back" else "Swipe " + aOp.removePrefix("SWIPE_").lowercase())
            else -> return null
        }
        if (recovery) {
            // One recovered miss goes on with the saved steps; a second in a row leaves them. The step counts as made
            // only by the model's tap on its own label: clearing the way leaves it due.
            recovered++
            misses++
            if (r.optBoolean("advance_step") || (step.what.isNotEmpty() && stepText.lowercase().contains(step.what.lowercase()))) at++
        } else {
            if (hit) hits++
            misses = 0
            at++
        }
        stopped = misses >= Flow.MISSES
        return FlowChoice.Act(result)
    }
}
