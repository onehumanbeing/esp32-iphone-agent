// What Settings shows from the board: its status JSON (docs/ble-protocol.md "status"; iOS Board/BoardProtocol.swift)
// and its RAM log, read a page at a time (`logs <off> <max>`, hardware/hid_bridge/logbuf.cpp; iOS BoardLogDump.swift).
package ai.manina.agent.board

import org.json.JSONObject

/** The status fields that mean something on Android (no AirPlay, no Wi-Fi video). Every field may be missing. */
data class BoardStatus(
    val fw: String,
    val up: Long?,
    val rst: String?,
    val heap: Long?,
    val psram: Long?,
    val usb: String?,
    val hid: String?,
    val board: String?,
    val bleMtu: Int?,
    val blePhy: Int?,
    val bleKbps: Double?,
    val bleDrop: Int?,
    val ota: Int? = null, // 1: the board opens its update listener on `ota on` (Firmware.target)
) {
    companion object {
        /** Boards from before OTA don't send `fw`; a number n means 0.0.n (iOS FirmwareVersion). */
        fun parse(json: String?): BoardStatus? {
            val j = runCatching { JSONObject(json ?: return null) }.getOrNull() ?: return null
            val fw = when (val v = j.opt("fw")) {
                is Number -> "0.0.${v.toInt()}"
                is String -> v.ifEmpty { "0.0.1" }
                else -> "0.0.1"
            }
            val ble = j.optJSONObject("ble")
            fun JSONObject?.long(k: String) = this?.takeIf { it.has(k) }?.optLong(k)
            fun JSONObject?.int(k: String) = this?.takeIf { it.has(k) }?.optInt(k)
            fun JSONObject.str(k: String) = optString(k).ifEmpty { null }
            return BoardStatus(
                fw = fw, up = j.long("up"), rst = j.str("rst"), heap = j.long("heap"), psram = j.long("psram"),
                usb = j.str("usb"), hid = j.str("hid"), board = j.str("board"),
                bleMtu = ble.int("mtu"), blePhy = ble.int("phy"),
                bleKbps = ble?.takeIf { it.has("kbps") }?.optDouble("kbps"), bleDrop = ble.int("drop"), ota = j.int("ota"),
            )
        }
    }
}

object BoardLog {
    /** Bytes of log per reply: fits one notify at the MTU Android asks for (247), with the "<id> ok N N " header. */
    const val PAGE = 200

    data class Page(val next: Long, val end: Long, val text: String)

    /** "ok <next> <end> <text>" (the text with '\n' and '\\' escaped by the board); null for `err` (firmware 0.2.2 and older). */
    fun parse(reply: String): Page? {
        if (!reply.startsWith("ok ")) return null
        val parts = reply.substring(3).split(' ', limit = 3)
        val next = parts.getOrNull(0)?.toLongOrNull() ?: return null
        val end = parts.getOrNull(1)?.toLongOrNull() ?: return null
        return Page(next, end, unescape(parts.getOrNull(2).orEmpty()))
    }

    fun unescape(s: String): String {
        val out = StringBuilder(s.length)
        var escaped = false
        for (c in s) {
            when {
                escaped -> { out.append(if (c == 'n') '\n' else c); escaped = false }
                c == '\\' -> escaped = true
                else -> out.append(c)
            }
        }
        return out.toString()
    }

    /** The whole log, page by page until the board says it reached the end; null when the firmware has no `logs`. */
    suspend fun read(send: suspend (String) -> String): String? {
        var from = 0L
        val text = StringBuilder()
        while (true) {
            val p = parse(send("logs $from $PAGE")) ?: return text.toString().ifEmpty { null }
            text.append(p.text)
            if (p.next >= p.end || p.next == from) return text.toString()
            from = p.next
        }
    }
}
