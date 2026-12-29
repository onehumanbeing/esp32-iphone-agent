// Run history, kept on this phone only: <files>/runs/<id>/run.json plus each step's frame NN.jpg, for the Runs tab
// and the step-by-step review; review.json holds the person's marks (RunReview), .imported marks a run from a shared
// archive (RunShare). Nothing here is uploaded.
package ai.manina.agent.data

import ai.manina.agent.run.RunState
import ai.manina.agent.run.Step
import ai.manina.agent.run.StepTiming
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

data class SavedRun(
    val id: String,
    val goal: String,
    val status: String,
    val message: String,
    val plan: String,
    val steps: List<Step>,
    val startedAt: Long,
    val seconds: Double,
    val noBoard: Boolean,
    val dir: File,
    /** The saved intent that started it. */
    val intent: String? = null,
    /** From someone else's archive: replay only. */
    val imported: Boolean = false,
    /** What the run found for the person (the done step's answer, iOS Run.result); empty when it gave none. */
    val answer: String = "",
    /** The run this one continues (FollowUp), if any. */
    val previous: String? = null,
    /** Its write-up's folder in Files (RunResults), if any. */
    val result: String? = null,
) {
    fun frame(n: Int): File = File(dir, "%02d.jpg".format(n))
    /** The run's low-fps video (RunVideo, debug builds), oldest first: each frame and its time in seconds since 1970. */
    val video: List<Pair<File, Double>> get() = ai.manina.agent.service.RunVideo.frames(dir)
    /** The last frame: the run's cover. */
    val cover: File? get() = steps.asReversed().map { frame(it.n) }.firstOrNull { it.exists() } ?: frame(1).takeIf { it.exists() }
}

internal data class InterruptedRun(val run: SavedRun, val free: Boolean, val pending: String) {
    fun state() = RunState(run.id, run.goal, plan = run.plan, steps = run.steps)
}

/** Keep the last complete snapshot until its replacement is durable and ready to rename. */
internal fun replaceRunFile(dir: File, name: String = "run.json", write: (java.io.OutputStream) -> Unit) {
    val next = File.createTempFile("run-", ".tmp", dir)
    try {
        next.outputStream().use { write(it); it.fd.sync() }
        check(next.renameTo(File(dir, name)))
    } finally {
        next.delete()
    }
}

class RunStore(root: File) {
    // Outside the run folders so an imported archive can never nominate itself for recovery.
    private val marker = File(root, "active-task")

    internal fun checkpoint(id: String, free: Boolean, pending: String = "") {
        val data = JSONObject().put("id", id).put("free", free).put("pending", pending)
        replaceRunFile(checkNotNull(marker.parentFile), marker.name) { it.write(data.toString().toByteArray()) }
    }

    internal fun interrupted(): InterruptedRun? = runCatching {
        val key = JSONObject(marker.readText())
        val id = key.getString("id")
        require(java.util.UUID.fromString(id).toString() == id)
        val run = read(File(base, id), recovering = true) ?: return null
        require(run.id == id && !run.imported && run.status == "running")
        InterruptedRun(run, key.getBoolean("free"), key.optString("pending"))
    }.getOrNull()

    internal fun clearCheckpoint() { marker.delete() }

    val base = File(root, "runs").apply { mkdirs() }

    fun dir(id: String) = File(base, id).apply { mkdirs() }

    fun frame(id: String, n: Int, jpeg: ByteArray) {
        runCatching { File(dir(id), "%02d.jpg".format(n)).writeBytes(jpeg) }
    }

    fun save(s: RunState, startedAt: Long, noBoard: Boolean, intent: String? = null, previous: String? = null, result: String? = null): Boolean {
        val j = JSONObject().put("id", s.id).put("intent", intent).put("goal", s.goal).put("status", s.status).put("message", s.message)
            .put("answer", s.answer).put("previous", previous).put("result", result)
            .put("plan", s.plan).put("started_at", startedAt).put("seconds", (System.currentTimeMillis() - startedAt) / 1000.0)
            .put("no_board", noBoard).put("steps", JSONArray().apply { s.steps.forEach { put(stepJson(it)) } })
        return runCatching { replaceRunFile(dir(s.id)) { it.write(j.toString().toByteArray()) } }.isSuccess
    }

    /** Newest first. */
    fun list(): List<SavedRun> = (base.listFiles() ?: emptyArray()).mapNotNull { read(it) }.sortedByDescending { it.startedAt }

    fun get(id: String): SavedRun? = read(File(base, id))

    fun delete(id: String) { File(base, id).deleteRecursively() }

    /** Delete All / Delete Failed: never [keep] (the run going on); imported runs have no outcome of their own, so "failed" leaves them. */
    fun deleteAll(failedOnly: Boolean, keep: String? = null) =
        list().filter { it.id != keep && (!failedOnly || (!it.imported && it.status !in setOf("done", "running"))) }.forEach { delete(it.id) }

    /** "running" on disk but not the run going on: the app was killed mid-run (update, crash, swipe away). */
    private fun liveOr(id: String, status: String) =
        if (status == "running" && ai.manina.agent.service.TaskBus.run.value?.let { it.id == id && it.status == "running" } != true) "stopped" else status

    private fun read(d: File, recovering: Boolean = false): SavedRun? = runCatching {
        val j = JSONObject(File(d, "run.json").readText())
        val arr = j.optJSONArray("steps") ?: JSONArray()
        SavedRun(
            id = j.getString("id"), goal = j.optString("goal"), status = when {
                !recovering -> liveOr(j.getString("id"), j.optString("status"))
                j.optString("status") == "needs" && j.has("help") -> "running"
                else -> j.optString("status")
            }, message = j.optString("message"),
            plan = j.optString("plan"), steps = (0 until arr.length()).map { stepFrom(arr.getJSONObject(it)) },
            startedAt = j.optLong("started_at"), seconds = j.optDouble("seconds", 0.0), noBoard = j.optBoolean("no_board"), dir = d,
            intent = j.optString("intent").ifEmpty { null }, imported = File(d, IMPORTED).exists(), answer = j.optString("answer"),
            previous = j.optString("previous").ifEmpty { null }, result = j.optString("result").ifEmpty { null },
        )
    }.getOrNull()

    companion object {
        const val IMPORTED = ".imported"

        fun stepJson(s: Step): JSONObject = JSONObject().put("n", s.n).put("op", s.op).put("text", s.text).put("value", s.value)
            .put("confidence", s.confidence ?: JSONObject.NULL).put("action", s.action)
            .put("x", s.x ?: JSONObject.NULL).put("y", s.y ?: JSONObject.NULL).put("changed", s.changed ?: JSONObject.NULL)
            .apply { s.t?.let { put("t", it) }; s.timing?.let { put("timing", it.json()) }; if (s.calls.isNotEmpty()) put("calls", org.json.JSONArray(s.calls)) }

        fun stepFrom(o: JSONObject) = Step(
            n = o.optInt("n"), op = o.optString("op"), text = o.optString("text"), value = o.optString("value"),
            confidence = if (o.isNull("confidence")) null else o.optDouble("confidence"), action = o.optString("action"),
            x = if (o.isNull("x")) null else o.optInt("x"), y = if (o.isNull("y")) null else o.optInt("y"),
            changed = if (o.isNull("changed")) null else o.optBoolean("changed"),
            t = if (o.has("t") && !o.isNull("t")) o.optDouble("t").takeIf { !it.isNaN() } else null,
            timing = StepTiming.from(o.optJSONObject("timing")),
            calls = o.optJSONArray("calls")?.let { a -> (0 until a.length()).map { a.optString(it) } }.orEmpty(),
        )
    }
}
