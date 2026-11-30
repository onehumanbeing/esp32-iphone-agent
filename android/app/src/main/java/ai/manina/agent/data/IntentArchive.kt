// Saved intents as a shareable .intent file: the iOS app's format exactly (ios/IPhoneAgent/Services/IntentArchive.swift,
// docs/intent-format.md), so intents move between iPhone, Android and the CLI. Screens only when asked for; never run
// history or run ids. Android adds one optional key, planSteps (its own step list); iOS and the CLI ignore it.
package ai.manina.agent.data

import org.json.JSONArray
import org.json.JSONObject
import java.io.File

object IntentArchive {
    const val FORMAT = 1
    const val EXTENSION = "intent"
    val EXTENSIONS = setOf("intent", "esp32intent")
    const val MIME = "application/vnd.esp32agent.intent+json"
    const val MAX_BYTES = 25_000_000

    data class Step(val action: String, val sure: Boolean, val frame: String? = null)

    data class Item(
        val name: String,
        val prompt: String,
        val icon: String? = null,
        val hints: List<String>? = null,
        val steps: List<Step>? = null,
        val until: String? = null,
        val maxLoops: Int? = null,
        val color: String? = null,
        val planSteps: List<String>? = null,
    )

    enum class Problem { TooLarge, NotIntent, Newer }
    class Failure(val problem: Problem) : Exception(problem.name)

    fun isIntentFile(name: String) = name.substringAfterLast('.', "").lowercase() in EXTENSIONS

    fun item(i: SavedIntent, screenshots: Boolean, frame: (String, String?) -> ByteArray?): Item = Item(
        name = i.name, prompt = i.prompt, icon = i.icon, hints = i.hints.ifEmpty { null },
        steps = i.recorded.ifEmpty { null }?.map { Step(it.action, it.sure, if (screenshots) frame(i.id, it.frame)?.let(B64::encode) else null) },
        until = i.until, maxLoops = i.maxLoops, color = i.color,
        planSteps = i.steps.lines().map { it.trim() }.filter { it.isNotEmpty() }.ifEmpty { null },
    )

    fun encode(items: List<Item>, note: String? = null): String = Json.pretty(
        mapOf(
            "format" to FORMAT, "note" to note,
            "intents" to items.map {
                mapOf(
                    "name" to it.name, "prompt" to it.prompt, "icon" to it.icon, "hints" to it.hints, "until" to it.until,
                    "maxLoops" to it.maxLoops, "color" to it.color, "planSteps" to it.planSteps,
                    "steps" to it.steps?.map { s -> mapOf("action" to s.action, "sure" to s.sure, "frame" to s.frame) },
                )
            },
        ),
    )

    /** Checks the format; drops intents without an instruction, steps whose action isn't a JSON object, screens that aren't images. */
    fun decode(data: ByteArray): List<Item> {
        if (data.size > MAX_BYTES) throw Failure(Problem.TooLarge)
        val file = runCatching { JSONObject(String(data, Charsets.UTF_8)) }.getOrNull()
        val intents = file?.optJSONArray("intents")
        if (file == null || intents == null || !file.has("format")) throw Failure(Problem.NotIntent)
        if (file.optInt("format", -1) != FORMAT) throw Failure(Problem.Newer)
        return (0 until intents.length()).mapNotNull { intents.optJSONObject(it) }.mapNotNull { o ->
            val prompt = o.optString("prompt").trim()
            if (prompt.isEmpty()) return@mapNotNull null
            Item(
                name = o.optString("name").trim(), prompt = prompt, icon = str(o, "icon"), hints = strings(o.optJSONArray("hints")),
                steps = o.optJSONArray("steps")?.let { arr ->
                    (0 until arr.length()).mapNotNull { arr.optJSONObject(it) }.mapNotNull { s ->
                        val action = s.optString("action")
                        if (runCatching { JSONObject(action) }.isFailure) null
                        else Step(action, s.optBoolean("sure"), str(s, "frame")?.takeIf { f -> B64.decode(f)?.let(::isImage) == true })
                    }
                },
                until = str(o, "until"), maxLoops = if (o.has("maxLoops") && !o.isNull("maxLoops")) o.optInt("maxLoops") else null,
                color = str(o, "color"), planSteps = strings(o.optJSONArray("planSteps")),
            )
        }
    }

    private fun str(o: JSONObject, k: String) = if (o.isNull(k)) null else o.optString(k).ifEmpty { null }
    private fun strings(a: JSONArray?) = a?.let { (0 until it.length()).map { i -> it.optString(i) } }

    /** JPEG or PNG by their first bytes. */
    fun isImage(b: ByteArray) = (b.size > 3 && b[0] == 0xFF.toByte() && b[1] == 0xD8.toByte()) ||
        (b.size > 8 && b[0] == 0x89.toByte() && b[1] == 'P'.code.toByte() && b[2] == 'N'.code.toByte() && b[3] == 'G'.code.toByte())

    /** The file's name: the intent's, or "Intents" for several (characters files can't have become spaces). */
    fun fileName(items: List<Item>, several: String): String {
        val base = if (items.size == 1) items[0].name else several
        return base.replace(Regex("[/\\\\:?*\"<>|]"), " ").trim().ifEmpty { "Intent" } + "." + EXTENSION
    }

    /** New intents (new ids) for the items not already saved under the same name and instruction; and how many were skipped. */
    fun newIntents(items: List<Item>, existing: List<SavedIntent>, frames: (String) -> File?): Pair<List<SavedIntent>, Int> {
        val seen = existing.map { key(it.name, it.prompt) }.toMutableSet()
        val added = items.filter { seen.add(key(name(it), it.prompt)) }.map { intent(it, frames) }
        return added to items.size - added.size
    }

    /** A new intent for one item, its screens written to [frames] (the intent's folder). */
    fun intent(item: Item, frames: (String) -> File?): SavedIntent {
        val base = SavedIntent(
            name = name(item), prompt = item.prompt, icon = item.icon, color = item.color, hints = item.hints.orEmpty(),
            until = item.until, maxLoops = item.maxLoops, steps = item.planSteps.orEmpty().joinToString("\n"),
        )
        val recorded = item.steps.orEmpty().mapIndexed { i, s ->
            val bytes = s.frame?.let(B64::decode)
            val name = bytes?.let { "s%02d.jpg".format(i + 1) }
            if (bytes != null) frames(base.id)?.let { d -> d.mkdirs(); File(d, name!!).writeBytes(bytes) }
            RecordedStep(s.action, s.sure, name)
        }
        return base.copy(recorded = recorded)
    }

    /** Files carry no ids, so "already saved" is a guess: the same name and words. */
    fun looksSaved(item: Item, existing: List<SavedIntent>) = existing.any { key(it.name, it.prompt) == key(name(item), item.prompt) }

    private fun name(item: Item) = item.name.ifEmpty { item.prompt.take(30) }
    private fun key(name: String, prompt: String) = name.lowercase() + "\u001F" + prompt.lowercase()
}
