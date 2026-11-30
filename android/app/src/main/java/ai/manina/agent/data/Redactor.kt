// What must never leave the phone in shared run data (iOS Services/Redactor.swift): secrets (the Manina key or
// sign-in token, the account's email, the board's address), IP addresses and typed text. The screenshots' top band
// (status bar, where notifications drop in) is blacked out by the caller (RunFiles.blackBand), which needs Android.
package ai.manina.agent.data

import org.json.JSONArray
import org.json.JSONObject

class Redactor(secrets: List<String>) {
    private val secrets = secrets.filter { it.length >= 4 }.sortedByDescending { it.length }

    companion object {
        const val MASK = "[redacted]"
        const val TYPED = "•••"
        /** Top share of each screenshot that is blacked out. */
        const val BAND = 0.07
        private val RULES = listOf(
            Regex("""\b(?:\d{1,3}\.){3}\d{1,3}\b""") to MASK,                                      // IPv4
            Regex(""""action": ?"type", ?"text": ?"(?:[^"\\]|\\.)*"""") to """"action": "type", "text": "$TYPED"""",
            Regex("""(DO: type) [^\n]*""") to "$1 $TYPED",
        )
    }

    /** Any text: a message, a goal, a plan. */
    fun text(s: String): String {
        var out = s
        for (x in secrets) out = out.replace(x, MASK)
        for ((re, with) in RULES) out = re.replace(out, with)
        return out
    }

    /** A JSON document (a steps.jsonl line, run.json, review.json): every string redacted, the text of `type` actions replaced. */
    fun json(text: String): String {
        val t = text.trim()
        return runCatching {
            if (t.startsWith("[")) value(JSONArray(t)).toString() else value(JSONObject(t)).toString()
        }.getOrElse { text(text) }
    }

    private fun value(v: Any?): Any? = when (v) {
        is String -> {
            val s = v.trim()
            // review.json keeps each action as JSON in a string: redact inside it too.
            if (s.startsWith("{") && s.endsWith("}")) runCatching { value(JSONObject(s)).toString() }.getOrElse { text(v) } else text(v)
        }
        is JSONArray -> JSONArray().apply { for (i in 0 until v.length()) put(value(v.opt(i))) }
        is JSONObject -> {
            val out = JSONObject()
            v.keys().forEach { k -> out.put(k, value(v.opt(k))) }
            if (out.optString("action") == "type") listOf("text", "value").forEach { if (out.has(it)) out.put(it, TYPED) }
            out
        }
        else -> v
    }
}
