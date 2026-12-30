// Learned repeat flows (run/Flow.kt), kept on this phone only: <files>/flows.json, newest first. A flow is found by the
// exact goal (trimmed, NFC) and the person's own steps; nothing similar matches. Forgotten when the person turns
// Settings › Learned repeats off, or when a run on it fails.
package ai.manina.agent.data

import ai.manina.agent.run.Flow
import ai.manina.agent.run.Learned
import org.json.JSONArray
import java.io.File

class FlowStore(private val file: File) {
    private val lock = Any()

    private fun read(): List<Learned> = runCatching {
        val a = JSONArray(file.readText())
        (0 until a.length()).mapNotNull { Learned.from(a.getJSONObject(it)) }
    }.getOrDefault(emptyList())

    private fun write(items: List<Learned>) {
        runCatching { replaceRunFile(file.parentFile!!, file.name) { out -> out.write(JSONArray().also { a -> items.forEach { a.put(it.toJson()) } }.toString().toByteArray()) } }
    }

    private fun same(l: Learned, goal: String, steps: String) = Flow.normal(l.goal) == Flow.normal(goal) && l.steps.trim() == steps.trim()

    fun find(goal: String, steps: String): Learned? = synchronized(lock) { read().firstOrNull { same(it, goal, steps) } }

    /** Kept first; [KEEP] goals at most (the oldest go), so the file stays small. */
    fun save(item: Learned) = synchronized(lock) { write((listOf(item) + read().filterNot { same(it, item.goal, item.steps) }).take(KEEP)) }

    fun forget(goal: String, steps: String) = synchronized(lock) { write(read().filterNot { same(it, goal, steps) }) }

    /** Wrong on the run it was learned from (the run's review). */
    fun forgetRun(runId: String) = synchronized(lock) { write(read().filterNot { it.runId == runId }) }

    fun clear() = synchronized(lock) { file.delete(); Unit }

    companion object {
        /** Learned goals kept on the phone (as the CLI). A storage bound only: a run never stops on it. */
        const val KEEP = 100
    }
}
