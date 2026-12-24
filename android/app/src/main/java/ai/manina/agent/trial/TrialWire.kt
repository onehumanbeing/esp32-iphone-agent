// The free line's wire format for an Android install (gateway API.md "Android enrollment (Play Integrity)"): ids,
// the Integrity nonce, the device model header and what each refusal means. Pure: no Android classes, so the JVM
// tests run it (android.util.Base64 is a stub there and java.util.Base64 needs API 26).
package ai.manina.agent.trial

import ai.manina.agent.api.ApiError
import org.json.JSONObject

object TrialWire {
    /** The gateway (iOS IATrialOrigin; llm.handsy.tech is its old name). */
    const val ORIGIN = "https://llm.manina.ai"
    /** The free line's step model (iOS TestedModels.handsyTrial); the gateway picks who answers (act arm, Hy).
     *  Was "handsy-qwen" (read as if Qwen answered); the gateway still takes the old ids. */
    const val MODEL = "manina-agent"
    /** The plan and replans go to the gateway's planner, as on iOS (Trial.plannerModel); it falls back to MODEL itself. */
    const val PLANNER = "manina-planner"  // was "handsy-planner"
    /** How sure Manina's own model must be to take a step (iOS JevConfig.defaultThreshold); the server keeps its own floor. */
    const val JEV_THRESHOLD = "0.55"
    /** The server's recording-consent version, sent with every lease claim. */
    const val CONSENT_VERSION = "2026-10-19"
    const val PLATFORM = "android"

    // ---- ids and the nonce

    /** key_id: 32 random bytes once per install, standard base64 (the format of an App Attest key id). */
    fun keyId(random: ByteArray): String { require(random.size == 32); return B64.encode(random, url = false) }

    /** The candidate device token: 32 random bytes, base64url without padding (43 characters), saved before register. */
    fun candidate(random: ByteArray): String { require(random.size == 32); return B64.encode(random, url = true) }

    /** The Integrity nonce: the challenge (standard base64 of 32 bytes) re-encoded base64url, no padding. Null: not a challenge. */
    fun nonce(challenge: String): String? {
        val raw = B64.decode(challenge) ?: return null
        return if (raw.size == 32) B64.encode(raw, url = true) else null
    }

    /** X-Device-Model: MANUFACTURER + " " + MODEL, only [A-Za-z0-9 ._()+-], at most 40, trimmed; null when nothing is left. */
    fun deviceModel(manufacturer: String?, model: String?): String? {
        val m = model.orEmpty().trim()
        val maker = manufacturer.orEmpty().trim()
        val joined = if (maker.isEmpty() || m.startsWith(maker, ignoreCase = true)) m else "$maker $m"
        val clean = joined.replace(NOT_MODEL, "").replace(SPACES, " ").trim().take(40).trim()
        return clean.ifEmpty { null }
    }
    private val NOT_MODEL = Regex("[^A-Za-z0-9 ._()+-]")
    private val SPACES = Regex(" {2,}")

    // ---- refusals

    /** The `reason` of a JSON answer ({"status":"busy","reason":…}), else null. */
    fun reason(body: String): String? = runCatching { JSONObject(body).optString("reason").ifEmpty { null } }.getOrNull()

    /** The `status` of a JSON answer (free, waiting, busy), else null. */
    fun status(body: String): String? = runCatching { JSONObject(body).optString("status").ifEmpty { null } }.getOrNull()

    /** A 503 busy with this reason, else null. */
    fun busyReason(status: Int, body: String): String? = if (status == 503 && status(body) == "busy") reason(body) else null

    /** What one enrollment call's answer means (challenge or register). */
    enum class EnrollAnswer { Ok, Off, IntegrityLater, Refused, Busy }

    fun enrollAnswer(status: Int, body: String): EnrollAnswer = when {
        status in 200..299 -> EnrollAnswer.Ok
        status == 401 -> EnrollAnswer.Refused
        busyReason(status, body) == "enrollment_off" -> EnrollAnswer.Off
        busyReason(status, body) == "integrity_unavailable" -> EnrollAnswer.IntegrityLater
        else -> EnrollAnswer.Busy // enroll_rate, enroll_capacity, device_capacity, 5xx, a 400: not now
    }

    /** The lease's own end on the server: every further call of this run is refused too. */
    fun runEnded(reason: String?) = reason != null && (reason.startsWith("lease_") || reason in setOf("admin_paused", "run_mismatch", "task_call_limit"))

    /**
     * A free-line refusal that asking again can't change, as the ApiError the run stops with (kind [KIND], code below);
     * null when the call may be retried (other 5xx, 429) or is the request's own fault (400).
     */
    fun finalRefusal(status: Int, body: String): ApiError? {
        val reason = reason(body)
        val code = when {
            reason == "platform_off" -> PLATFORM_OFF
            reason == "quota" -> USED_UP
            reason == "rate_limit_day" -> USED_UP_TODAY
            reason == "lease_interrupted" -> INTERRUPTED
            reason in setOf("lease_ended", "lease_time_exhausted", "lease_expired") -> TIME_UP
            runEnded(reason) || status == 401 -> RUN_ENDED
            else -> return null
        }
        return ApiError(status, KIND, code, reason.orEmpty())
    }

    /** Any refusal of the free line, final or after its retries: [finalRefusal], a cooldown, else busy. */
    fun refusal(status: Int, body: String): ApiError {
        finalRefusal(status, body)?.let { return it }
        val reason = reason(body)
        if (status == 429 || (reason != null && reason.endsWith("cooldown") && reason != "global_cooldown")) return ApiError(status, KIND, COOLDOWN, reason.orEmpty())
        return ApiError(status, KIND, BUSY, reason.orEmpty())
    }

    /** ApiError.kind of every free-line refusal; the code says which (AppViewModel.describe). */
    const val KIND = "free"
    const val BUSY = "busy"
    const val COOLDOWN = "cooldown"
    const val USED_UP = "used_up"
    const val USED_UP_TODAY = "used_up_today"
    const val RUN_ENDED = "run_ended"
    const val TIME_UP = "time_up"
    const val INTERRUPTED = "interrupted"
    const val PLATFORM_OFF = "platform_off"
    const val UNAVAILABLE = "unavailable"
    const val OPTIMIZE_OFF = "optimize_off"

    // ---- the run's end, sent when the lease is given back (validation.run_end)

    /**
     * RunState.status as the gateway's closed reason list; outcome done | failed | stopped. An error with [fault] (the
     * app's own exception, RunState.fault) is `app_error`, not `model_error`; `error` carries one short word: the
     * API error's [apiKind], the [fault], or for a help stop which check asked the person ([helpWord]).
     */
    fun runEnd(status: String?, steps: Int, appVersion: String, message: String? = null, fault: String = "", apiKind: String? = null): JSONObject {
        val reason = when (status) {
            "done" -> "done"
            "stopped" -> "user_stop"
            "needs" -> "help_stop"
            "max_steps" -> "step_limit"
            "board" -> "board_lost"
            "capture", "secure" -> "blind_mirroring"
            "error" -> if (fault.isNotEmpty() && apiKind == null) "app_error" else "model_error"
            else -> "other"
        }
        val outcome = when (reason) { "done" -> "done"; "user_stop", "help_stop" -> "stopped"; else -> "failed" }
        val j = JSONObject().put("outcome", outcome).put("reason", reason).put("stage", "running").put("steps", steps.coerceIn(0, 10_000))
        // which blind part (the gateway keeps one short word, as iOS sends its own): screen black, or sharing stopped
        when (status) { "secure" -> j.put("error", "secure"); "capture" -> j.put("error", "capture_stopped") }
        // a help stop at a typing step (the text couldn't be confirmed in the field): "typing", not just help_stop
        if (status == "needs") helpWord(message)?.let { j.put("error", it) }
        if (status == "error") word(if (reason == "app_error") fault else apiKind.orEmpty())?.let { j.put("error", it) }
        Regex("""^\d{1,3}(\.\d{1,3}){0,3}""").find(appVersion)?.let { j.put("app_version", it.value) } // "0.1.0-debug" -> "0.1.0"
        return j
    }

    /**
     * The run of a process that ended mid-run, given back at the next launch (iOS RunEnd.restart): `app_restart`, how
     * the process ended ([exit], [exitKind]) as `error`, and the steps it had done. It had been sent as "other" with 0
     * steps, which read as an unexplained failure even when the person had swiped the app away.
     */
    private val TYPING_MESSAGES = setOf(ai.manina.agent.run.RunLoop.KEYBOARD_HINT, ai.manina.agent.run.RunLoop.TYPE_MANUAL,
        ai.manina.agent.run.BackToModel.SECRET_TEXT, ai.manina.agent.run.BackToModel.NOT_TYPED, ai.manina.agent.run.BackToModel.SECRET_FIELD)

    /** One word the gateway keeps (validation NEW_WORD: [a-z][a-z0-9_]{0,23}), or null. */
    private fun word(s: String): String? = s.lowercase().replace(Regex("[^a-z0-9_]+"), "_").trim('_').take(24).trimEnd('_')
        .takeIf { Regex("[a-z][a-z0-9_]{0,23}").matches(it) }

    /** The app's own exception as one word: pointer, stale_frame, capture_stopped, else its class (null_pointer, ...). */
    fun faultOf(e: Throwable): String = when {
        e is ai.manina.agent.board.PointerUnseen -> "pointer"
        e is ai.manina.agent.capture.StaleFrame -> "stale_frame"
        e is IllegalStateException && e.message == "screen capture stopped" -> "capture_stopped"
        else -> word((e::class.java.simpleName ?: "").removeSuffix("Exception").replace(Regex("([a-z0-9])([A-Z])"), "$1_$2")) ?: "exception"
    }

    /** Which check asked the person when a run ended at a help stop, as one word; null: none we name. */
    fun helpWord(message: String?): String? {
        val m = message ?: return null
        val loop = ai.manina.agent.run.RunLoop
        loop.WHY.entries.firstOrNull { it.value == m }?.let { return it.key }
        return when {
            m in TYPING_MESSAGES || m.startsWith(loop.TYPE_HELP) -> "typing"
            m.startsWith(loop.OPEN_HELP) -> "open"
            m.startsWith(loop.CONFIRM) -> "confirm"
            m.startsWith(loop.APP_LIMIT) -> "app_limit"
            m == "Open the Home screen." -> "home"
            m == "Handle the system prompt before continuing." -> "system_prompt"
            m.startsWith("Check the last action") -> "last_action"
            m.startsWith("Perform this") -> "manual"
            m == ai.manina.agent.run.NoProgress.REASON -> "no_progress"
            else -> null
        }
    }

    fun restartEnd(exit: String?, steps: Int, appVersion: String): JSONObject =
        runEnd(null, steps, appVersion).put("reason", "app_restart").apply { exit?.let { put("error", it) } }

    /**
     * ApplicationExitInfo.getReason() of the previous process as one word: user_quit (swiped away or stopped in
     * Settings; counted as the person stopping), crash, anr, low_memory, killed (the system or the phone's own task
     * killer), exit (the app ended itself), other. null: no record (Android 10 and older).
     */
    fun exitKind(reason: Int?): String? = when (reason) {
        null -> null
        10 -> "user_quit"           // REASON_USER_REQUESTED
        4, 5 -> "crash"             // REASON_CRASH, REASON_CRASH_NATIVE
        6 -> "anr"                  // REASON_ANR
        3 -> "low_memory"           // REASON_LOW_MEMORY
        2, 9, 13, 14 -> "killed"    // REASON_SIGNALED, REASON_EXCESSIVE_RESOURCE_USAGE, REASON_OTHER, REASON_FREEZER
        1 -> "exit"                 // REASON_EXIT_SELF
        else -> "other"
    }
}

/** RFC 4648 base64, standard (padded) or url-safe (unpadded). */
internal object B64 {
    private const val STD = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"
    private const val URL = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_"

    fun encode(bytes: ByteArray, url: Boolean): String {
        val table = if (url) URL else STD
        val out = StringBuilder()
        var i = 0
        while (i < bytes.size) {
            val n = minOf(3, bytes.size - i)
            var v = 0
            for (k in 0 until 3) v = (v shl 8) or (if (k < n) bytes[i + k].toInt() and 0xff else 0)
            for (k in 0..n) out.append(table[(v shr (18 - 6 * k)) and 0x3f])
            if (!url) repeat(3 - n) { out.append('=') }
            i += 3
        }
        return out.toString()
    }

    /** Strict standard base64 (padded); null when it isn't. */
    fun decode(s: String): ByteArray? {
        if (s.isEmpty() || s.length % 4 != 0) return null
        val pad = s.takeLast(2).count { it == '=' }
        val body = s.dropLast(pad)
        if (body.any { STD.indexOf(it) < 0 }) return null
        val out = java.io.ByteArrayOutputStream()
        var v = 0
        var bits = 0
        for (c in body) {
            v = (v shl 6) or STD.indexOf(c)
            bits += 6
            if (bits >= 8) { bits -= 8; out.write((v shr bits) and 0xff) }
        }
        val bytes = out.toByteArray()
        return if (encode(bytes, url = false) == s) bytes else null
    }
}
