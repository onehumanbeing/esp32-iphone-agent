package ai.manina.agent.trial

import org.json.JSONObject

/** Encrypted locally with the lease. Process identity is only for matching the Android exit record. */
internal class HeldLease(val id: String, val token: String, private val pid: Int, private val since: Long,
                         private val end: String? = null, val run: String? = null, val generation: Int? = null) {
    fun permits(id: String, reply: JSONObject): Boolean =
        resumable(id) && generation != null && reply.optBoolean("allowed") && reply.optInt("generation", -1) == generation &&
            reply.optDouble("remaining_seconds", 0.0) > 0

    fun resumable(id: String) = end == null && run == id
    fun encode(result: String? = end): String = listOf(id, token, pid, since, result.orEmpty(), run.orEmpty(), generation?.toString().orEmpty()).joinToString("\n")

    fun outcome(steps: Int, version: String, lastExit: (Int, Long) -> String?): JSONObject =
        end?.let { JSONObject(it).put("error", "settlement_interrupted") }
            ?: TrialWire.restartEnd(lastExit(pid, since), steps, version)

    companion object {
        fun decode(raw: String?): HeldLease? {
            val parts = raw?.split('\n', limit = 7) ?: return null
            if (parts.size !in setOf(2, 5, 7) || parts[0].isEmpty() || parts[1].isEmpty()) return null
            // Earlier builds stored just the lease and its proof.
            return HeldLease(parts[0], parts[1], parts.getOrNull(2)?.toIntOrNull() ?: 0,
                parts.getOrNull(3)?.toLongOrNull() ?: 0L, parts.getOrNull(4)?.ifEmpty { null }, parts.getOrNull(5)?.ifEmpty { null }, parts.getOrNull(6)?.toIntOrNull())
        }
    }
}
