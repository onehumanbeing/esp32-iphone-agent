// Tools the agent may call before or while it acts (iOS Agent/Tools.swift): a web search on the person's own Exa key and
// tools imported from a JSON file (an HTTPS endpoint that takes a query), in the same handsy-tools.json format as iOS so
// files move between the two. Keys stay in SecureStore. iOS's Manina AI Search (a Manina key's plan) is left out: it is
// App Store only there, and Manina AI Free runs on Android don't go through this loop.
package ai.manina.agent.model

import ai.manina.agent.api.SecureStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/** One tool, field for field as iOS ToolSpec (the JSON keys are its snake_case names). */
data class ToolSpec(
    /** Also the name the model uses: 2-24 lowercase letters, digits, "_". */
    val id: String,
    val title: String,
    /** One line for the model and the list. */
    val about: String,
    val url: String,
    /** POST: JSON body {query_field: query, ...body}; GET: ?query_field=query. */
    val method: String = "POST",
    val keyHeader: String? = "Authorization",
    val keyPrefix: String? = "Bearer ",
    val queryField: String = "query",
    val body: Map<String, String>? = null,
    /** "exa" for the built-in web search; null for an imported tool. */
    val builtin: String? = null,
) {
    val needsKey: Boolean get() = keyHeader != null
    val host: String get() = runCatching { URL(url).host }.getOrNull() ?: url

    /** As iOS encode(to:): a missing key header is written as null (not left out), so a keyless tool reads back keyless. */
    fun json(): JSONObject = JSONObject().apply {
        put("id", id); put("title", title); put("about", about); put("url", url); put("method", method)
        put("key_header", keyHeader ?: JSONObject.NULL); put("key_prefix", keyPrefix ?: JSONObject.NULL)
        put("query_field", queryField)
        body?.let { b -> put("body", JSONObject().apply { b.forEach { (k, v) -> put(k, v) } }) }
        builtin?.let { put("builtin", it) }
    }

    companion object {
        fun validId(id: String) = id.length in 2..24 && id.all { it in 'a'..'z' || it in '0'..'9' || it == '_' }

        /** As iOS init(from:): only id, title, about and url are required; a body is strings only. Null: not a tool. */
        fun from(j: JSONObject): ToolSpec? {
            // a field that is there but not a string (or null) makes the file unreadable, as on iOS
            if (listOf("id", "title", "about", "url", "method", "key_header", "key_prefix", "query_field", "builtin").any { !j.isNull(it) && j.opt(it) !is String }) return null
            fun str(k: String) = if (j.isNull(k)) null else j.getString(k)
            fun keyField(k: String, default: String) = if (j.has(k)) str(k) else default // present null = none
            val b = if (j.isNull("body")) null else j.opt("body") as? JSONObject ?: return null
            val body = b?.keys()?.asSequence()?.toList()?.associateWith { b.opt(it) as? String ?: return null }
            return ToolSpec(
                id = str("id") ?: return null, title = str("title") ?: return null, about = str("about") ?: return null, url = str("url") ?: return null,
                method = str("method")?.uppercase() ?: "POST",
                keyHeader = keyField("key_header", "Authorization"),
                keyPrefix = keyField("key_prefix", "Bearer "),
                queryField = str("query_field") ?: "query",
                body = body,
                builtin = str("builtin"),
            )
        }
    }
}

/** The tools, which are on, and their keys. Plain values through [get]/[put], keys through [secret]/[putSecret]. */
class ToolStore(
    private val get: (String) -> String?,
    private val put: (String, String?) -> Unit,
    private val secret: (String) -> String?,
    private val putSecret: (String, String?) -> Unit,
) {
    sealed interface Problem {
        data object NotToolFile : Problem
        data object BadId : Problem
        data object NotHttps : Problem
    }

    val imported: List<ToolSpec>
        get() = runCatching { JSONArray(get(TOOLS) ?: "[]").let { a -> (0 until a.length()).mapNotNull { ToolSpec.from(a.getJSONObject(it)) } } }
            .getOrDefault(emptyList())

    val enabled: Set<String>
        get() = runCatching { JSONArray(get(TOOLS_ON) ?: return emptySet()).let { a -> (0 until a.length()).map { a.getString(it) }.toSet() } }
            .getOrDefault(emptySet())

    /** Every tool this build can show, the built-in first. */
    val all: List<ToolSpec> get() = listOf(EXA) + imported

    fun usable(t: ToolSpec) = !t.needsKey || key(t.id).isNotEmpty()
    fun ready(t: ToolSpec) = t.id in enabled && usable(t)
    /** Switched on and with its key: what a run may call (fixed at the run's start). */
    val active: List<ToolSpec> get() = all.filter(::ready)

    fun set(id: String, on: Boolean) {
        val next = (if (on) enabled + id else enabled - id).sorted()
        put(TOOLS_ON, JSONArray(next).toString())
    }

    fun key(id: String) = secret(KEY_PREFIX + id).orEmpty()
    fun setKey(id: String, value: String) = putSecret(KEY_PREFIX + id, value.trim().ifEmpty { null })

    /** Tools from a JSON file: one tool or a list of them, as Export writes. All or none; the same id is replaced. */
    fun add(json: String): Problem? {
        val text = json.trim()
        val tools = runCatching {
            if (text.startsWith("[")) JSONArray(text).let { a -> (0 until a.length()).map { ToolSpec.from(a.getJSONObject(it)) } }
            else listOf(ToolSpec.from(JSONObject(text)))
        }.getOrNull()
        if (tools.isNullOrEmpty() || tools.any { it == null }) return Problem.NotToolFile
        for (t in tools.filterNotNull()) {
            if (!ToolSpec.validId(t.id) || t.id == EXA.id || t.id == HANDSY_ID) return Problem.BadId
            if (runCatching { URL(t.url).protocol }.getOrNull() != "https") return Problem.NotHttps
        }
        val added = tools.filterNotNull().map { it.copy(builtin = null) }
        save(imported.filter { old -> added.none { it.id == old.id } } + added)
        put(TOOLS_ON, JSONArray((enabled + added.map { it.id }).sorted()).toString())
        return null
    }

    /** The imported tools as one JSON list (handsy-tools.json), to share or import on another phone. No keys in it. */
    fun export(): String = JSONArray().apply { imported.forEach { put(it.json()) } }.toString(2).replace("\\/", "/")

    fun remove(id: String) {
        save(imported.filter { it.id != id })
        set(id, false)
        setKey(id, "")
    }

    private fun save(list: List<ToolSpec>) = put(TOOLS, JSONArray().apply { list.forEach { put(it.json()) } }.toString())

    companion object {
        const val TOOLS = "tools"
        const val TOOLS_ON = "toolsOn"
        const val KEY_PREFIX = "tool-key-"
        const val FILE_NAME = "handsy-tools.json"
        /** iOS's Manina AI Search id, kept free so a file from an iPhone can't shadow it there. */
        private const val HANDSY_ID = "search"
        val EXA = ToolSpec("web", "Web Search (Exa)", "Search the web: titles, links and snippets.", "https://api.exa.ai/search",
            keyHeader = "x-api-key", keyPrefix = "", body = mapOf("numResults" to "5", "type" to "auto"), builtin = "exa")

        /** Calls a run may make, whatever the model asks (iOS ToolStore.perRun). */
        const val PER_RUN = 3

        fun of(store: SecureStore) = ToolStore(store::get, store::put, store::secret, store::putSecret)

        /** The actor's system prompt part for the ready tools (JSON ops); empty when none is. iOS ToolStore.prompt. */
        fun prompt(tools: List<ToolSpec>): String {
            if (tools.isEmpty()) return ""
            return "\n\nTools: {\"op\": \"TOOL\", \"tool\": \"NAME\", \"query\": \"QUERY\"} looks something up off the screen; the " +
                "answer is under \"Looked up\" next step (it moves nothing on screen). Most tasks need none. Use one (1) at the first " +
                "step, before opening anything, when the goal names something you cannot place: a product, brand, model, place, show, " +
                "song, word or service (never a contact to text or call) you do not recognise or that may be misspelt; learn what it " +
                "really is, or that it does not exist. (2) When an app's search shows no match, only loose suggestions (\"no results\", " +
                "\"did you mean\", \"few related\", \"recommended for you\") or nothing like what the goal names: look it up before " +
                "picking anything. If it does not exist, HANDBACK and say so; never take a near match as what was asked for. Never " +
                "to check what the screen already shows. At most $PER_RUN per task.\n" + tools.joinToString("\n") { "- ${it.id}: ${it.about}" }
        }
    }
}

/** One tool call: the request, and its answer cut down to text the model can read (iOS ToolRunner). */
object ToolRunner {
    const val LIMIT = 1_500

    /** Method, URL, headers and body of a call (null body for GET). */
    data class Request(val method: String, val url: String, val headers: Map<String, String>, val body: String?)

    fun request(t: ToolSpec, query: String, key: String): Request {
        val get = t.method == "GET"
        val url = if (!get) t.url else t.url + (if ('?' in t.url) "&" else "?") +
            URLEncoder.encode(t.queryField, "UTF-8") + "=" + URLEncoder.encode(query, "UTF-8").replace("+", "%20")
        val headers = mutableMapOf<String, String>()
        if (t.keyHeader != null && key.isNotEmpty()) headers[t.keyHeader] = t.keyPrefix.orEmpty() + key
        if (get) return Request("GET", url, headers, null)
        val body = JSONObject().put(t.queryField, query)
        t.body?.forEach { (k, v) -> body.put(k, v.toIntOrNull() ?: v) }
        if (t.builtin == "exa") body.put("contents", JSONObject().put("text", JSONObject().put("maxCharacters", 600))) // snippets, not just links
        headers["Content-Type"] = "application/json"
        return Request("POST", url, headers, body.toString())
    }

    /** Search-shaped JSON (`results` with title/url/content or snippet, an `answer`) as lines; anything else as text. */
    fun text(data: String): String {
        val j = runCatching { JSONObject(data) }.getOrNull()
        if (j != null) {
            val lines = mutableListOf<String>()
            j.optString("answer").takeIf { it.isNotEmpty() }?.let { lines += it }
            val results = j.optJSONArray("results") ?: JSONArray()
            for (i in 0 until minOf(6, results.length())) {
                val item = results.optJSONObject(i) ?: continue
                val snippet = listOf("content", "text", "snippet", "description").firstNotNullOfOrNull { item.opt(it) as? String }.orEmpty()
                lines += "- ${item.optString("title")}: ${snippet.take(220)} (${item.optString("url")})"
            }
            if (lines.isEmpty()) ((j.opt("result") ?: j.opt("text")) as? String)?.let { lines += it }
            if (lines.isNotEmpty()) return lines.joinToString("\n").take(LIMIT)
        }
        return data.take(LIMIT)
    }

    /** Runs [tool] with [query]; the answer, or why there is none (the run goes on either way). */
    suspend fun run(tool: ToolSpec, query: String, key: String): String = withContext(Dispatchers.IO) {
        if (query.isBlank()) return@withContext "tool ${tool.id}: nothing to look up"
        val r = request(tool, query, key)
        val conn = runCatching { URL(r.url).openConnection() as HttpURLConnection }.getOrNull()
            ?: return@withContext "tool ${tool.id}: bad address"
        try {
            conn.connectTimeout = 20_000; conn.readTimeout = 20_000
            conn.requestMethod = r.method
            r.headers.forEach { (k, v) -> conn.setRequestProperty(k, v) }
            if (r.body != null) { conn.doOutput = true; conn.outputStream.use { it.write(r.body.toByteArray(Charsets.UTF_8)) } }
            val code = conn.responseCode
            android.util.Log.i("Manina", "tool ${tool.id}: HTTP $code")
            if (code !in 200..299) return@withContext "tool ${tool.id} failed (HTTP $code); go on without it"
            text(conn.inputStream.bufferedReader().use { it.readText() }).ifEmpty { "tool ${tool.id}: nothing found" }
        } catch (e: java.io.IOException) {
            "tool ${tool.id} failed (${e.message ?: e.javaClass.simpleName}); go on without it"
        } finally {
            conn.disconnect()
        }
    }
}
