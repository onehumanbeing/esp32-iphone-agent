// JSON written the way the iOS app writes .intent files (JSONEncoder: pretty, sorted keys, slashes not escaped), and
// base64 that runs in unit tests too (android.util.Base64 is a stub on the JVM; java.util.Base64 needs API 26).
package ai.manina.agent.data

import org.json.JSONArray
import org.json.JSONObject

object Json {
    /** Maps (keys sorted, null values left out), lists, strings, numbers, booleans. Two-space indent, " : " like iOS. */
    fun pretty(v: Any?): String = StringBuilder().also { write(it, v, 0) }.toString()

    private fun write(b: StringBuilder, v: Any?, depth: Int) {
        val pad = "  ".repeat(depth + 1)
        when (v) {
            null -> b.append("null")
            is String -> quote(b, v)
            is Boolean -> b.append(v)
            is Int, is Long -> b.append(v)
            is Number -> v.toDouble().let { b.append(if (it == Math.floor(it) && !it.isInfinite()) it.toLong().toString() else it.toString()) }
            is Map<*, *> -> {
                val entries = v.entries.filter { it.value != null }.sortedBy { it.key.toString() }
                if (entries.isEmpty()) { b.append("{}"); return }
                b.append("{\n")
                entries.forEachIndexed { i, e ->
                    b.append(pad); quote(b, e.key.toString()); b.append(" : "); write(b, e.value, depth + 1)
                    b.append(if (i < entries.lastIndex) ",\n" else "\n")
                }
                b.append("  ".repeat(depth)).append('}')
            }
            is List<*> -> {
                if (v.isEmpty()) { b.append("[\n\n").append("  ".repeat(depth)).append(']'); return }
                b.append("[\n")
                v.forEachIndexed { i, x ->
                    b.append(pad); write(b, x, depth + 1)
                    b.append(if (i < v.lastIndex) ",\n" else "\n")
                }
                b.append("  ".repeat(depth)).append(']')
            }
            else -> quote(b, v.toString())
        }
    }

    private fun quote(b: StringBuilder, s: String) {
        b.append('"')
        for (c in s) when (c) {
            '"' -> b.append("\\\"")
            '\\' -> b.append("\\\\")
            '\n' -> b.append("\\n")
            '\r' -> b.append("\\r")
            '\t' -> b.append("\\t")
            '\b' -> b.append("\\b")
            '\u000C' -> b.append("\\f")
            else -> if (c < ' ') b.append("\\u%04x".format(c.code)) else b.append(c)
        }
        b.append('"')
    }

    /** org.json values as plain maps and lists (JSONObject.NULL becomes null). */
    fun plain(v: Any?): Any? = when (v) {
        is JSONObject -> v.keys().asSequence().associateWith { plain(v.opt(it)) }
        is JSONArray -> (0 until v.length()).map { plain(v.opt(it)) }
        JSONObject.NULL -> null
        else -> v
    }

    /** Plain maps and lists back to org.json, for a compact one-line dump. */
    fun obj(m: Map<String, Any?>): JSONObject = JSONObject().apply { m.forEach { (k, v) -> put(k, org(v)) } }

    private fun org(v: Any?): Any = when (v) {
        null -> JSONObject.NULL
        is Map<*, *> -> JSONObject().apply { v.forEach { (k, x) -> put(k.toString(), org(x)) } }
        is List<*> -> JSONArray().apply { v.forEach { put(org(it)) } }
        else -> v
    }
}

/** Standard base64 (RFC 4648, with padding); decoding skips whitespace and returns null on anything else. */
object B64 {
    private const val ABC = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"
    private val INDEX = IntArray(128) { -1 }.also { a -> ABC.forEachIndexed { i, c -> a[c.code] = i } }

    fun encode(data: ByteArray): String {
        val b = StringBuilder((data.size + 2) / 3 * 4)
        var i = 0
        while (i < data.size) {
            val n = (data[i].toInt() and 0xFF shl 16) or
                ((if (i + 1 < data.size) data[i + 1].toInt() and 0xFF else 0) shl 8) or
                (if (i + 2 < data.size) data[i + 2].toInt() and 0xFF else 0)
            b.append(ABC[n shr 18 and 63]).append(ABC[n shr 12 and 63])
            b.append(if (i + 1 < data.size) ABC[n shr 6 and 63] else '=')
            b.append(if (i + 2 < data.size) ABC[n and 63] else '=')
            i += 3
        }
        return b.toString()
    }

    fun decode(s: String): ByteArray? {
        val out = java.io.ByteArrayOutputStream(s.length * 3 / 4)
        var acc = 0
        var bits = 0
        var pad = false
        for (c in s) {
            if (c.isWhitespace()) continue
            if (c == '=') { pad = true; continue }
            if (pad) return null
            val v = if (c.code < 128) INDEX[c.code] else -1
            if (v < 0) return null
            acc = (acc shl 6) or v
            bits += 6
            if (bits >= 8) { bits -= 8; out.write(acc shr bits and 0xFF) }
        }
        return out.toByteArray()
    }
}
