// Saved tasks ("intents", iOS Services/Stores.swift SavedTask): a name, the instruction, an icon and color, a
// checklist, optionally the steps to run instead of asking the planner, and steps recorded on an iPhone (kept so a
// .intent file goes back to an iPhone whole; Android doesn't replay them yet).
package ai.manina.agent.data

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

/** One step recorded on an iPhone: its action as a JSON object in a string, and the screen before it (a file in [IntentStore.folder]). */
data class RecordedStep(val action: String, val sure: Boolean, val frame: String? = null)

data class SavedIntent(
    val id: String = UUID.randomUUID().toString(),
    val name: String,
    val prompt: String,
    /** One step per line; empty: the planner writes them each run. */
    val steps: String = "",
    /** An SF Symbols name, as on iOS (shown with the closest Material icon); null: bolt.fill. */
    val icon: String? = null,
    /** One of IntentTints.NAMES; null: the accent. */
    val color: String? = null,
    /** The checklist: hints the agent keeps in mind every run. */
    val hints: List<String> = emptyList(),
    /** The run it was saved from. */
    val refRun: String? = null,
    val recorded: List<RecordedStep> = emptyList(),
    val until: String? = null,
    val maxLoops: Int? = null,
    /** Reuse Plan (iOS planReuse): off, every run plans afresh and no plan is saved for it. */
    val planReuse: Boolean = true,
    /** The run its recorded steps were last learned from (IntentLearner). */
    val learnedFrom: String? = null,
    /** The recorded steps before the last learned ones, for Undo (their screens are in the frames folder's .prev). */
    val previous: List<RecordedStep>? = null,
) {
    val symbol: String get() = icon ?: "bolt.fill"

    /** What a run of it is asked to do: the instruction, then the checklist (iOS gives the checklist to the actor as hints). */
    fun goal(): String = if (hints.isEmpty()) prompt else prompt + "\n\n" + hints.joinToString("\n") { "- $it" }
}

/** Reads and writes the list as JSON through [load]/[store] (SharedPreferences in the app, memory in tests). */
class IntentStore(private val load: () -> String?, private val store: (String) -> Unit, private val frames: File? = null) {
    fun list(): List<SavedIntent> = runCatching {
        val arr = JSONArray(load() ?: "[]")
        (0 until arr.length()).map { read(arr.getJSONObject(it)) }
    }.getOrDefault(emptyList())

    /** Replaces the intent with the same id where it is, or adds it at the top (as iOS). */
    fun upsert(i: SavedIntent) {
        val items = list()
        write(if (items.any { it.id == i.id }) items.map { if (it.id == i.id) i else it } else listOf(i) + items)
    }

    fun delete(id: String) {
        folder(id)?.let { it.deleteRecursively(); File(it.parentFile, it.name + ".prev").deleteRecursively() }
        write(list().filter { it.id != id })
    }

    /** Where an intent's recorded screens are kept (iOS IntentFrames). */
    fun folder(id: String): File? = frames?.let { File(it, id) }

    fun frame(id: String, name: String?): ByteArray? =
        name?.takeIf { !it.contains('/') }?.let { folder(id)?.let { d -> File(d, it) } }?.takeIf { it.exists() }?.readBytes()

    private fun write(items: List<SavedIntent>) {
        val arr = JSONArray()
        items.forEach { arr.put(json(it)) }
        store(arr.toString())
    }

    companion object {
        fun json(i: SavedIntent): JSONObject = JSONObject().put("id", i.id).put("name", i.name).put("prompt", i.prompt).put("steps", i.steps)
            .put("icon", i.icon).put("color", i.color).put("hints", JSONArray(i.hints)).put("refRun", i.refRun)
            .put("until", i.until).put("maxLoops", i.maxLoops).put("planReuse", i.planReuse).put("learnedFrom", i.learnedFrom)
            .put("recorded", steps(i.recorded)).put("previousRecorded", i.previous?.let(::steps))

        private fun steps(l: List<RecordedStep>) = JSONArray().apply { l.forEach { put(JSONObject().put("action", it.action).put("sure", it.sure).put("frame", it.frame)) } }
        private fun steps(a: JSONArray?) = (0 until (a?.length() ?: 0)).map { a!!.getJSONObject(it) }.map {
            RecordedStep(it.optString("action"), it.optBoolean("sure"), if (it.isNull("frame")) null else it.optString("frame"))
        }

        fun read(o: JSONObject): SavedIntent {
            fun str(k: String) = if (o.isNull(k)) null else o.optString(k).ifEmpty { null }
            val hints = o.optJSONArray("hints")
            return SavedIntent(
                id = o.getString("id"), name = o.optString("name"), prompt = o.optString("prompt"), steps = o.optString("steps"),
                icon = str("icon"), color = str("color"), refRun = str("refRun"), until = str("until"),
                planReuse = o.optBoolean("planReuse", true), learnedFrom = str("learnedFrom"),
                maxLoops = if (o.has("maxLoops") && !o.isNull("maxLoops")) o.optInt("maxLoops") else null,
                hints = (0 until (hints?.length() ?: 0)).map { hints!!.optString(it) },
                recorded = steps(o.optJSONArray("recorded")),
                previous = if (o.isNull("previousRecorded")) null else steps(o.optJSONArray("previousRecorded")),
            )
        }

        /** The Examples menu (task text in the person's language comes from strings). */
        val EXAMPLES_EN = listOf(
            "Turn on Wi-Fi" to "Open Settings and turn on Wi-Fi",
            "Set a timer" to "Set a 10 minute timer",
            "Calculator" to "Open the calculator and work out 12 × 34",
            "Write a note" to "Write a note that says: buy milk",
        )
        val EXAMPLES_ZH = listOf(
            "打开 WLAN" to "打开设置，把 WLAN 打开",
            "定个计时器" to "设一个 10 分钟的计时器",
            "计算器" to "打开计算器，算 12 × 34",
            "写便签" to "写一条便签：买牛奶",
        )
    }
}
