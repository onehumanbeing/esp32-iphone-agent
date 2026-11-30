// Notes on how one app's screens work, kept on the Manina AI gateway (GET /trial/guides, iOS Agent/AppGuides.swift). A
// run lists which apps have one; the model loads a guide (GUIDE) when its goal is done in that app and the notes stay
// in its prompt for the rest of the run. The gateway lets a Manina key (hsk_…) or an enrolled install (iOS App Attest,
// Android Play Integrity: trial/Trial.kt) read them; a manina.ai account's sign-in token is not accepted there yet, so
// accounts stay behind [FOR_ACCOUNTS] (off) until the gateway takes them.
package ai.manina.agent.model

import ai.manina.agent.BuildConfig
import ai.manina.agent.api.Auth
import ai.manina.agent.api.Credentials
import ai.manina.agent.trial.Trial
import ai.manina.agent.trial.TrialWire
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

data class AppGuide(val id: String, val names: List<String>, val text: String? = null) {
    companion object {
        fun from(j: JSONObject): AppGuide? {
            val names = j.optJSONArray("names") ?: JSONArray()
            return AppGuide(j.optString("id").ifEmpty { return null }, (0 until names.length()).map { names.optString(it) }.filter { it.isNotEmpty() }
                .ifEmpty { return null }, j.optString("text").ifEmpty { null })
        }
    }
}

/** The gateway client: the guide list (asked again after 10 min) and one guide's notes. Empty when it can't be read. */
class AppGuides(private val auth: Auth, private val trial: Trial) {
    /** A Manina key, else this install's device token (never enrolls here), else an account's token when the gateway takes it. */
    private suspend fun headers(): Map<String, String>? {
        val c = auth.credentials()
        if (c is Credentials.Key) return mapOf("Authorization" to "Bearer ${c.key}")
        trial.deviceHeaders()?.let { return it }
        if (c is Credentials.Account && FOR_ACCOUNTS) return runCatching { auth.bearer() }.getOrNull()?.let { mapOf("Authorization" to "Bearer $it") }
        return null
    }

    suspend fun list(): List<AppGuide> {
        if (System.currentTimeMillis() - listedAt < 600_000 && listed.isNotEmpty()) return listed
        val body = get("/trial/guides") ?: return listed
        val arr = runCatching { JSONObject(body).getJSONArray("guides") }.getOrNull() ?: return listed
        listed = (0 until arr.length()).mapNotNull { arr.optJSONObject(it)?.let(AppGuide::from) }
        listedAt = System.currentTimeMillis()
        return listed
    }

    suspend fun load(guide: AppGuide): AppGuide? = get("/trial/guides/" + guide.id)?.let { runCatching { AppGuide.from(JSONObject(it)) }.getOrNull() }

    private suspend fun get(path: String): String? {
        val headers = headers() ?: return null
        return withContext(Dispatchers.IO) {
            val conn = URL(ORIGIN + path).openConnection() as HttpURLConnection
            try {
                conn.connectTimeout = 5_000; conn.readTimeout = 5_000
                headers.forEach { (k, v) -> conn.setRequestProperty(k, v) }
                conn.setRequestProperty("User-Agent", "manina-android/${BuildConfig.VERSION_NAME}")
                val code = conn.responseCode
                if (code != 200) { android.util.Log.i("Manina", "guides: HTTP $code for $path"); null }
                else conn.inputStream.bufferedReader().use { it.readText() }
            } catch (e: java.io.IOException) {
                android.util.Log.i("Manina", "guides: ${e.message}"); null
            } finally {
                conn.disconnect()
            }
        }
    }

    companion object {
        const val ORIGIN = TrialWire.ORIGIN
        /** Off: the gateway refuses a manina.ai account's Firebase token on /trial/guides. Turn on once it accepts it. */
        const val FOR_ACCOUNTS = false
        const val PER_RUN = 2
        private var listed: List<AppGuide> = emptyList()
        private var listedAt = 0L

        /** The guide named by any of its names ("美团外卖", "Meituan Waimai") or its id. */
        fun match(name: String, guides: List<AppGuide>): AppGuide? {
            val want = name.trim('"', ' ').lowercase()
            return guides.firstOrNull { g -> g.id == want || g.names.any { it.lowercase() == want } }
        }

        /** Guides for apps the goal names, loaded before the first step (iOS guideAtStart). */
        fun named(goal: String, guides: List<AppGuide>): List<AppGuide> =
            guides.filter { g -> g.names.any { it.length >= 2 && goal.contains(it, ignoreCase = true) } }.take(PER_RUN)

        /** The system prompt's part (JSON op); empty without any guide. */
        fun prompt(guides: List<AppGuide>): String {
            if (guides.isEmpty()) return ""
            return "\n\nApp guides: {\"op\": \"GUIDE\", \"app\": \"APP\"} loads notes on how that app's screens work (e.g. which " +
                "part of a card opens what); they appear under \"Guide\" from the next step on (it moves nothing on screen). Load " +
                "one when the goal is done in an app listed here, before acting in it or as soon as you are in it. Never load one " +
                "for an app the goal does not use. At most $PER_RUN per task. Guides for: " +
                guides.joinToString("; ") { it.names.joinToString(" / ") }
        }
    }
}

/**
 * One run's tools and guides (fixed at its start: same system prompt all run), what was looked up and the guides
 * loaded. LlmBrain puts [system] in its system prompt and [section] in every question.
 */
class Lookups(
    val tools: List<ToolSpec> = emptyList(),
    private val callTool: suspend (ToolSpec, String) -> String = { _, _ -> "" },
    val guides: List<AppGuide> = emptyList(),
    private val fetchGuide: suspend (AppGuide) -> AppGuide? = { null },
) {
    private val lookedUp = mutableListOf<String>()
    private val guided = mutableListOf<AppGuide>()
    private var started = false

    val system: String get() = ToolStore.prompt(tools) + AppGuides.prompt(guides)

    val section: String get() = buildString {
        guided.forEach { append("\n\nGuide for ${it.names.joinToString(" / ")}:\n${it.text.orEmpty()}") }
        if (lookedUp.isNotEmpty()) append("\n\nLooked up:\n").append(lookedUp.takeLast(3).joinToString("\n\n"))
    }

    /** `TOOL name query`: the answer for the model, or why there is none. */
    suspend fun tool(name: String, query: String): String {
        val t = tools.firstOrNull { it.id == name.trim().lowercase() }
            ?: return "no tool \"$name\" here; tools: " + tools.joinToString(", ") { it.id }.ifEmpty { "none" }
        if (lookedUp.size >= ToolStore.PER_RUN) return "not looked up: this task already used its ${ToolStore.PER_RUN} tool calls; go on with what is on screen"
        val answer = callTool(t, query.trim('"', ' '))
        lookedUp += "${t.id} \"${query.trim('"', ' ')}\"\n$answer"
        return answer
    }

    /** `GUIDE app`: loads the app's notes into every later question. */
    suspend fun guide(name: String): String {
        AppGuides.match(name, guided)?.let { return "already loaded: the guide for ${it.names[0]} is in the question" }
        val g = AppGuides.match(name, guides)
            ?: return "no guide for $name; guides: " + guides.joinToString(", ") { it.names[0] }.ifEmpty { "none" }
        if (guided.size >= AppGuides.PER_RUN) return "not loaded: this task already has ${AppGuides.PER_RUN} guides"
        val loaded = fetchGuide(g)?.takeIf { !it.text.isNullOrEmpty() } ?: return "the guide for $name could not be loaded; go on without it"
        guided += loaded
        return "loaded: the guide for ${loaded.names[0]} is in the question from now on"
    }

    /** Once, before the first plan: the guides for apps the goal names. */
    suspend fun start(goal: String) {
        if (started) return
        started = true
        AppGuides.named(goal, guides).forEach { guide(it.id) }
    }
}
