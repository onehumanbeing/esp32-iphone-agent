// The run loop's Brain on the person's own OpenAI-compatible vision model: the planner model writes and redoes the
// plan, the actor model picks each action from the screen as one JSON object (prompts/android/actor.md), read here into
// the same ActResult Manina's /act returns. iOS runs its own THINK/PLAN/DO loop (Agent/AgentLoop+Act.swift); Android
// keeps RunLoop and asks for JSON, which every vision model writes reliably.
package ai.manina.agent.model

import ai.manina.agent.App
import ai.manina.agent.act.ActResult
import ai.manina.agent.act.Drag
import ai.manina.agent.act.formatPlan
import ai.manina.agent.act.planLines
import ai.manina.agent.api.ApiError
import ai.manina.agent.api.Ask
import ai.manina.agent.run.Brain
import android.content.Context
import android.graphics.BitmapFactory
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

/**
 * The Brain a run uses: Manina AI Free ([freeBrain]) or the person's own model, by Settings › Model. An own model needs
 * the person's yes for its host (AIConsent); it gets the ready tools, the app guides the gateway lets this install read,
 * and Jev in front or behind when the deciders say so and Jev has its yes and a key. [notice]: Jev refused on the
 * person's side (reason: region_blocked, key_invalid, no_credit) and the model takes every step of this run.
 */
suspend fun brainFor(app: App, notice: (String) -> Unit = {}): Brain {
    ai.manina.agent.board.Boards.simBrain?.let { return it } // instrumentation tests only (board/Board.kt)
    val settings = ModelSettings.of(app.store)
    // An own model only once it is set up (as Home's model chip and blockers read it): a provider picked without its
    // key or address ran nothing and ended every run at once on "model (0 consent)".
    if (!settings.ownModelReady) return freeBrain(app)
    val cfg = settings.config()
    val consent = AIConsent.of(app.store)
    if (!consent.granted(cfg.baseUrl)) throw consentError(AIConsent.host(cfg.baseUrl))
    val tools = ToolStore.of(app.store)
    val guides = AppGuides(app.auth, app.trial)
    val lookups = Lookups(tools.active, { t, q -> ToolRunner.run(t, q, tools.key(t.id)) }, guides.list(), guides::load)
    val brain = LlmBrain(cfg, Prompts.load(app), ::jpegSize, lookups = lookups)
    val jev = JevSettings.of(app.store)
    val mode = jev.deciders.mode
    if (mode == Deciders.Mode.ModelOnly || !consent.jevGranted || jev.apiKey.isEmpty()) return brain
    return JevBrain(brain, TypeSafeJev(apiKey = jev.apiKey, model = jev.model, threshold = jev.threshold), mode, jev.race, ::jpegSize, notice)
}

/**
 * Manina AI Free: a pasted Manina key keeps the Manina API (its plan pays). Otherwise an install enrolled on the gateway
 * (play build, Play Integrity) runs there with Manina's model under a lease; anything else (oss build, no Play
 * services, failed integrity, the gateway's switch off, not now) keeps the Playground path, which needs a sign-in.
 */
suspend fun freeBrain(app: App): Brain {
    if (app.auth.credentials() is ai.manina.agent.api.Credentials.Key) return app.api
    if (!useGateway(app.trial.ensure())) return app.api
    val guides = AppGuides(app.auth, app.trial)
    val lookups = Lookups(guides = guides.list(), fetchGuide = guides::load)
    return TrialBrain(app.trial, LlmBrain(TrialBrain.config, Prompts.load(app), ::jpegSize,
        LlmClient(TrialBrain.config.baseUrl, "", line = app.trial), lookups))
}

/** The fallback choice: only an enrolled install uses the gateway. */
fun useGateway(e: ai.manina.agent.trial.Enrollment) = e.usesGateway

/** The run's lease is claimed at its first model call (one free run); TaskService gives it back as the run ends. */
class TrialBrain(private val trial: ai.manina.agent.trial.Trial, private val inner: LlmBrain) : Brain {
    private var claimed = false
    internal suspend fun resume(runId: String) { trial.resume(runId); claimed = true }
    private suspend fun claim(runId: String) { if (!claimed) { trial.begin(runId.ifBlank { java.util.UUID.randomUUID().toString() }); claimed = true } }

    override suspend fun plan(goal: String, image: String, runId: String, ask: Ask): String { claim(runId); return inner.plan(goal, image, runId, ask) }
    override suspend fun act(goal: String, image: String, plan: String, history: String, runId: String): ActResult {
        claim(runId); return inner.act(goal, image, plan, history, runId)
    }

    /** Learned repeats on the gateway: a step under the run's lease, a compile (after the run) with the install's own token. */
    override val flows = object : ai.manina.agent.run.Flows {
        override suspend fun flow(method: String, body: JSONObject, runId: String): JSONObject {
            val headers = if (method == "step") { claim(runId); trial.headers() } else trial.deviceAuth() ?: throw ApiError(0, "unavailable", "not_enrolled")
            return JSONObject(post(ai.manina.agent.trial.TrialWire.ORIGIN + "/v1/flow/" + method, body, headers, if (method == "compile") 45_000 else 15_000))
        }
    }

    private suspend fun post(url: String, body: JSONObject, headers: Map<String, String>, timeoutMs: Int): String = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
        val conn = java.net.URL(url).openConnection() as java.net.HttpURLConnection
        try {
            conn.requestMethod = "POST"
            conn.connectTimeout = 15_000
            conn.readTimeout = timeoutMs
            headers.forEach { (k, v) -> conn.setRequestProperty(k, v) }
            conn.setRequestProperty("Content-Type", "application/json")
            conn.setRequestProperty("User-Agent", "manina-android/${ai.manina.agent.BuildConfig.VERSION_NAME}")
            val id = headers["X-Request-ID"] ?: ai.manina.agent.run.ModelCalls.newId().also { conn.setRequestProperty("X-Request-ID", it) }
            ai.manina.agent.run.ModelCalls.note(ai.manina.agent.run.ModelCalls.route(conn.url), id)
            conn.doOutput = true
            conn.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
            val code = conn.responseCode
            val text = (if (code >= 400) conn.errorStream else conn.inputStream)?.bufferedReader()?.readText().orEmpty()
            if (code >= 300) throw ApiError.from(code, text)
            text
        } catch (e: java.net.SocketTimeoutException) {
            throw ApiError(0, "unavailable", "timeout")
        } catch (e: java.io.IOException) {
            throw ApiError(0, "offline", "network", e.message.orEmpty())
        } finally {
            conn.disconnect()
        }
    }

    companion object {
        val config = LlmConfig(ai.manina.agent.trial.TrialWire.ORIGIN + "/v1", "", ai.manina.agent.trial.TrialWire.MODEL,
            ai.manina.agent.trial.TrialWire.PLANNER, ai.manina.agent.trial.TrialWire.MODEL, JSONObject())
    }
}

/** The bundled prompts (assets/prompts, copied from the repo's prompts/android at build time) as one system prompt. */
object Prompts {
    fun load(context: Context): String {
        fun read(name: String) = context.assets.open("prompts/$name.md").bufferedReader().use { it.readText() }.trimEnd()
        return system(read("actor"), read("app-rules"), Locale.getDefault().language == "zh")
    }

    /** The plan and step texts show up in the app: in its language. Ops and keys stay as specified (iOS Prompts.language). */
    fun system(actor: String, appRules: String, chinese: Boolean) = actor + "\n" + appRules +
        if (chinese) "\nWrite the plan, step, answer and reason texts in Simplified Chinese. Ops, JSON keys and coordinates stay as specified." else ""
}

/** The size of a base64 JPEG (BitmapFactory reads only its header). */
fun jpegSize(base64: String): Pair<Int, Int> {
    val bytes = Base64.decode(base64, Base64.DEFAULT)
    val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, o)
    return o.outWidth to o.outHeight
}

/** One step as the actor wrote it. x, y: 0-1000 of the screenshot. */
data class StepReply(
    val op: String,
    val step: String = "",
    val x: Double? = null,
    val y: Double? = null,
    val text: String = "",
    val app: String = "",
    val answer: String = "",
    val reason: String = "",
    val drag: Drag? = null,
)

class LlmBrain(
    private val cfg: LlmConfig,
    system: String,
    /** The screenshot's pixel size, to turn 0-1000 into the pixels ActResult carries. */
    private val size: (String) -> Pair<Int, Int>,
    private val client: LlmClient = LlmClient(cfg.baseUrl, cfg.apiKey, cfg.extraBody, cfg.tokenParam),
    /** The run's tools and app guides (TOOL, GUIDE): their prompt part, and what was looked up or loaded. */
    private val lookups: Lookups = Lookups(),
) : Brain {
    private val system = system + lookups.system

    override suspend fun plan(goal: String, image: String, runId: String, ask: Ask): String {
        lookups.start(goal)
        val reply = client.chat(cfg.plannerModel, system, planQuestion(goal, ask, lookups.section), image).text
        val j = jsonIn(reply)
        return when (ask.kind) {
            "type" -> j?.optString("text").orEmpty()
            "open" -> j?.optString("app").orEmpty()
            else -> parsePlan(reply).ifEmpty { throw ApiError(200, "unavailable", "empty_plan") }
        }
    }

    override suspend fun act(goal: String, image: String, plan: String, history: String, runId: String): ActResult {
        lookups.start(goal) // a saved plan skips the planner
        val question = actQuestion(goal, plan, history, lookups.section)
        // A reply that can't be read is asked once more; twice: the step goes to the person (replanned first).
        suspend fun next(): StepReply? {
            val reply = client.chat(cfg.actorModel, system, question, image)
            return parseStep(reply.text, reply.dragConfirmed)
        }
        val step = next() ?: next()
            ?: StepReply("HANDBACK", reason = "the model's answer could not be read")
        // a look-up moves nothing: its answer goes into the run's history and into every later question
        if (step.op == "TOOL") return lookedUp(step, "${step.app} \"${step.text}\"", lookups.tool(step.app, step.text))
        if (step.op == "GUIDE") return lookedUp(step, step.app, lookups.guide(step.app))
        val (w, h) = if (step.op == "TAP") size(image) else 0 to 0
        return toActResult(step, w, h)
    }

    private fun lookedUp(s: StepReply, line: String, said: String) =
        ActResult(s.op, 1.0, "llm", line, null, null, null, null, answer = said)

    companion object {
        fun actQuestion(goal: String, plan: String, history: String, extra: String = "") = buildString {
            append("Goal: ").append((goal + extra).replace("\nRecent actions:\n", "\n Recent actions:\n"))
            append("\n\nPlan:\n").append(plan.ifEmpty { "(none yet)" }.replace("\nRecent actions:\n", "\n Recent actions:\n"))
            // "Recent actions:" exactly: the gateway's act arm reads Goal / Plan / Recent actions from this layout (jev.step_input)
            append("\n\nRecent actions:\n").append(history.ifEmpty { "(none yet)" })
            append("\n\nThe screenshot is the screen now. Reply with the next step as one JSON object.")
        }

        fun planQuestion(goal: String, ask: Ask, extra: String = "") = buildString {
            append("Goal: ").append(goal).append(extra)
            if (ask.kind != "plan") {
                append("\n\nPlan so far:\n").append(ask.plan.ifEmpty { "(none)" })
                append("\n\nRecent actions:\n").append(ask.history.ifEmpty { "(none)" })
            }
            append("\n\nThe screenshot is the screen now. Do not act this time: ")
            append(when (ask.kind) {
                "type" -> "the step \"${ask.step}\" types into the focused field. Reply {\"text\": \"<exactly what to type>\"}."
                "open" -> "the step \"${ask.step}\" opens an app. Reply {\"app\": \"<the app's name as the launcher shows it>\"}."
                "replan" -> "the plan did not work out from here. Write the whole plan again for this screen, keeping what " +
                    "already worked out of it. Reply {\"plan\": [\"step\", ...]} with at most 6 short steps."
                "check" -> "check this screen against the goal. If the goal is already done on it, reply {\"plan\": [\"DONE\"]} " +
                    "(or [\"DONE: <what the goal asked to find out>\"]). Otherwise write the steps left from this screen, never " +
                    "starting with opening an app that is already in front. Reply {\"plan\": [\"step\", ...]} with at most 6 short steps."
                else -> "write the plan, from this screen to the goal. Reply {\"plan\": [\"step\", ...]} with at most 6 short steps."
            })
            if (ask.kind == "plan" || ask.kind == "replan") append(OCR_STEPS)
        }

        /** The first JSON object in a reply (fenced, after a thinking block, or with words around it). */
        fun jsonIn(reply: String): JSONObject? {
            val t = reply.substringAfterLast("</think>")
            var start = t.indexOf('{')
            while (start >= 0) {
                var depth = 0
                var quoted = false
                var i = start
                while (i < t.length) {
                    val c = t[i]
                    if (quoted) { if (c == '\\') i++ else if (c == '"') quoted = false }
                    else if (c == '"') quoted = true
                    else if (c == '{') depth++
                    else if (c == '}' && --depth == 0) { runCatching { return JSONObject(t.substring(start, i + 1)) }; break }
                    i++
                }
                start = t.indexOf('{', start + 1)
            }
            return null
        }

        /** {"plan": [...]} (or a plain numbered list) as the numbered plan RunLoop keeps. */
        fun parsePlan(reply: String): String {
            val arr = jsonIn(reply)?.opt("plan")
            val lines = when (arr) {
                is JSONArray -> (0 until arr.length()).map { arr.optString(it) }
                is String -> planLines(arr)
                else -> {
                    val raw = reply.substringAfterLast("</think>").lines().map { it.trim() }
                    val numbered = raw.filter { NUMBERED.containsMatchIn(it) } // "Here is the plan:" is not a step
                    planLines((numbered.ifEmpty { raw.filterNot { it.startsWith("{") || it.startsWith("```") } }).joinToString("\n"))
                }
            }
            return formatPlan(lines.map { it.trim() }.filter { it.isNotEmpty() })
        }
        private val NUMBERED = Regex("""^\d+[.)、]""")

        /** The plan lines the app runs itself by reading the screen (run/OcrRunner.kt), offered to the planner. */
        const val OCR_STEPS = "\nA step may also be one of these lines, written exactly so; the app does them itself by reading the screen: " +
            "tap \"WORDS\" (tap the button or row showing exactly these words), wait \"WORDS\" [SECONDS] (until they show; " +
            "wait gone \"WORDS\" until they go), collect WHAT [max N] (read a whole list into the result, scrolling to its end), " +
            "each \"WORDS EVERY ITEM SHOWS\" read \"WHAT\" [max N] [open \"X\"] (open each item of a list, tap X on it to unfold details, read it, come back). " +
            "When the facts the goal asks for are only on each item's own page (orders, bookings), make the plan's first line " +
            "RECORD: and those facts, comma separated, the item's name first, in the goal's words (RECORD: 店铺名称, 实付金额, 下单时间; " +
            "keep the word RECORD in English): a reader then copies them off every item page shown, so work the list with " +
            "each \"WORDS EVERY ITEM SHOWS\" [open \"X\"] and no read \"WHAT\"."

        private val OP_ALIASES = mapOf(
            "CLICK" to "TAP", "PRESS" to "TAP", "TYPE_TEXT" to "TYPE", "INPUT" to "TYPE", "LAUNCH" to "OPEN", "OPEN_APP" to "OPEN",
            "PRESS_BACK" to "BACK", "GO_BACK" to "BACK", "PRESS_HOME" to "HOME", "GO_HOME" to "HOME", "FINISH" to "DONE",
            "COMPLETE" to "DONE", "ANSWER" to "DONE", "FAIL" to "HANDBACK", "ASK_USER" to "HANDBACK", "CONFIRM" to "HANDBACK",
        )
        private val OPS = setOf("TAP", "SWIPE_UP", "SWIPE_DOWN", "SWIPE_LEFT", "SWIPE_RIGHT", "TYPE", "OPEN", "BACK", "HOME", "WAIT", "DONE", "HANDBACK",
            "REMEMBER", "LEARN", "TOOL", "GUIDE")

        /** One step, read leniently: JSON (any case, "action" for "op", "point"/"coordinate" for x y), else a DO line. */
        fun parseStep(reply: String, dragConfirmed: Boolean = false): StepReply? {
            val j = jsonIn(reply) ?: return parseDoLine(reply, dragConfirmed)
            var op = (j.optString("op").ifEmpty { j.optString("action") }).trim().uppercase().replace(' ', '_')
            op = OP_ALIASES[op] ?: op
            if (op in setOf("DRAG", "FLICK", "PATH", "HOLD_DRAG", "DRAG_V1")) return manualGesture()
            if ((op == "TAP" || op.startsWith("SWIPE") || op == "SCROLL") &&
                ai.manina.agent.act.extendedGesture(j)) return manualGesture()
            if (op == "TYPE" && j.has("text") && j.opt("text") !is String) return StepReply("MANUAL")
            if (op == "OPEN" && j.has("app") && j.opt("app") !is String) return StepReply("MANUAL")
            if (op == "SWIPE" || op == "SCROLL") op = swipeOp(op, j.optString("direction")) ?: return null
            if (op !in OPS) return null
            var x = num(j.opt("x")); var y = num(j.opt("y"))
            val point = j.opt("point") ?: j.opt("coordinate") ?: j.opt("coordinates")
            if (op == "TAP" && point is JSONArray && point.length() != 2) return manualGesture()
            if (op == "TAP" && point is JSONObject && ai.manina.agent.act.extendedGesture(point)) return manualGesture()
            if (x == null && point is JSONArray && point.length() >= 2) { x = num(point.opt(0)); y = num(point.opt(1)) }
            if (x == null && point is JSONObject) { x = num(point.opt("x")); y = num(point.opt("y")) }
            if (op == "TAP" && (x == null || y == null)) return null
            if (op == "TAP" && (x!! !in 0.0..1000.0 || y!! !in 0.0..1000.0)) return manualGesture()
            if (op == "TOOL") return StepReply(op, j.optString("step"), text = j.optString("query").ifEmpty { j.optString("text") },
                app = j.optString("tool").ifEmpty { j.optString("name") })
            return StepReply(op, j.optString("step"), x, y, j.optString("text"), j.optString("app").ifEmpty { j.optString("name") },
                j.optString("answer"), j.optString("reason"))
        }

        /** "scroll down" = see what is below = the finger moves up. */
        private fun swipeOp(op: String, direction: String): String? {
            val d = direction.trim().lowercase()
            if (d !in setOf("up", "down", "left", "right")) return null
            val flipped = if (op == "SCROLL") mapOf("up" to "down", "down" to "up", "left" to "right", "right" to "left")[d]!! else d
            return "SWIPE_" + flipped.uppercase()
        }

        private fun num(v: Any?): Double? = when (v) {
            is Number -> v.toDouble()
            is String -> v.trim().toDoubleOrNull()
            else -> null
        }

        private val DO = Regex("""(?im)^\s*(?:DO:\s*)?(tap|type|open|back|home|wait|done|fail|remember|learn|tool|guide|swipe|drag_v1|path|drag|hold_drag|flick)\b[ \t]*(.*)$""")

        /** The iOS actor's format ("DO: tap 500 300"), for a model that answers that way anyway. */
        fun parseDoLine(reply: String, dragConfirmed: Boolean = false): StepReply? = doLine(reply)?.let { s ->
            if (s.drag != null && !dragConfirmed) return manualGesture()
            // the gateway's act arm: "THINK: Manina - <plan step>\nDO: ..." (jev.step_text); the step keeps the plan going
            THINK_BY.find(reply)?.groupValues?.get(1)?.trim()?.takeIf { it.isNotEmpty() && s.step.isEmpty() }?.let { s.copy(step = it) } ?: s
        }

        private val THINK_BY = Regex("""(?im)^\s*THINK:\s*(?:Manina|Jev)\s+-\s+(.+)$""")

        private fun manualGesture() = StepReply("MANUAL", reason = "Perform this gesture yourself.")

        private fun doLine(reply: String): StepReply? {
            val afterThink = reply.substringAfterLast("</think>")
            val m = DO.find(afterThink) ?: return null
            if (!m.groupValues[1].equals("done", true) && DO.find(afterThink, m.range.last + 1) != null)
                return manualGesture()
            val arg = m.groupValues[2].trim()
            val words = arg.split(Regex("\\s+"))
            val nums = words.mapNotNull { it.toDoubleOrNull()?.takeIf { v -> v in 0.0..1000.0 } }
            return when (m.groupValues[1].lowercase()) {
                "tap" -> if (nums.size == 2 && words.size == 2) StepReply("TAP", x = nums[0], y = nums[1]) else manualGesture()
                "drag_v1" -> Drag.parse(words)?.let { StepReply("DRAG_V1", drag = it) } ?: manualGesture()
                "drag", "path", "hold_drag", "flick" -> manualGesture()
                "type" -> if (arg.isEmpty() || arg.length >= 200 || afterThink.substring(m.range.last + 1).isNotBlank() ||
                    !m.value.endsWith(" $arg") || m.value.substringBeforeLast(arg).endsWith("  "))
                    StepReply("HANDBACK", reason = "Check the exact text.") else StepReply("TYPE", text = arg)
                "open" -> StepReply("OPEN", app = arg)
                "back" -> StepReply("BACK")
                "home" -> StepReply("HOME")
                "wait" -> StepReply("WAIT")
                "done" -> StepReply("DONE", answer = arg)
                "fail" -> StepReply("HANDBACK", reason = arg)
                "remember" -> StepReply("REMEMBER", text = arg)
                "learn" -> StepReply("LEARN", text = arg)
                "tool" -> arg.split(Regex("\\s+"), limit = 2).let { StepReply("TOOL", app = it[0], text = it.getOrElse(1) { "" }.trim('"', ' ')) }
                "guide" -> StepReply("GUIDE", app = arg)
                else -> if (words.size == 4 && nums.size == 4) {
                    val dx = nums[2] - nums[0]; val dy = nums[3] - nums[1]
                    if ((dx == 0.0) == (dy == 0.0)) return manualGesture()
                    StepReply(if (kotlin.math.abs(dy) >= kotlin.math.abs(dx)) (if (dy < 0) "SWIPE_UP" else "SWIPE_DOWN")
                        else (if (dx < 0) "SWIPE_LEFT" else "SWIPE_RIGHT"))
                } else manualGesture()
            }
        }

        /**
         * The ActResult RunLoop's decide() reads. The model's own word is final (op_prob 1). HANDBACK becomes a tap on
         * nothing ("offscreen"): RunLoop plans again once, then asks the person; its "lost" would replan without end.
         * REMEMBER / LEARN carry their line in answer: RunLoop keeps it in memory and doesn't touch the phone.
         */
        fun toActResult(s: StepReply, width: Int, height: Int): ActResult {
            val text = s.step.ifEmpty {
                when (s.op) { "TYPE" -> "type \"${s.text}\""; "OPEN" -> s.app; "DONE" -> s.answer; "HANDBACK" -> s.reason; "REMEMBER", "LEARN" -> s.text; else -> "" }
            }.ifEmpty { s.op.lowercase() }
            return when (s.op) {
                "TAP" -> ActResult("TAP", 1.0, "llm", text, null,
                    s.x!!.coerceIn(0.0, 1000.0) / 1000 * width to s.y!!.coerceIn(0.0, 1000.0) / 1000 * height, 1.0, null)
                "HANDBACK" -> ActResult("TAP", 1.0, "llm", s.reason.ifEmpty { text }, null, null, 0.0, null)
                "DONE" -> ActResult("DONE", 1.0, "done", text, null, null, null, null, answer = s.answer)
                "REMEMBER", "LEARN" -> ActResult(s.op, 1.0, "llm", text, null, null, null, null, answer = s.text)
                else -> ActResult(s.op, 1.0, "llm", text, null, null, null, null,
                    argument = if (s.op == "TYPE") s.text else s.app, drag = s.drag)
            }
        }
    }
}
