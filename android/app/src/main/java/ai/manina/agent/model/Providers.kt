// Bring your own model: the OpenAI-compatible presets, their tested vision models and what the person set up for them.
// After ios/IPhoneAgent/Services/ModelProvider.swift and TestedModels.swift (keep the lists in step); "Manina AI Free"
// is the app's own path (ApiClient: the planner and Manina's act model, signed in). ChatGPT sign-in is iOS-only.
package ai.manina.agent.model

import ai.manina.agent.api.SecureStore
import org.json.JSONObject

enum class Provider(val id: String, val title: String, val baseUrl: String, val keyUrl: String?) {
    Manina("manina", "Manina AI Free", "", null),
    OpenAI("openAI", "OpenAI", "https://api.openai.com/v1", "https://platform.openai.com/api-keys"),
    Gemini("gemini", "Google Gemini", "https://generativelanguage.googleapis.com/v1beta/openai", "https://aistudio.google.com/apikey"),
    Qwen("qwen", "Qwen", "https://dashscope.aliyuncs.com/compatible-mode/v1", "https://bailian.console.aliyun.com/"),
    QwenIntl("qwenInternational", "Qwen · International", "https://dashscope-intl.aliyuncs.com/compatible-mode/v1",
        "https://modelstudio.console.alibabacloud.com/"),
    DeepSeek("deepSeek", "DeepSeek", "https://api.deepseek.com", "https://platform.deepseek.com/api_keys"),
    OpenRouter("openRouter", "OpenRouter", "https://openrouter.ai/api/v1", "https://openrouter.ai/settings/keys"),
    Nvidia("nvidia", "NVIDIA", "https://integrate.api.nvidia.com/v1", "https://build.nvidia.com/settings/api-keys"),
    Nebius("nebius", "Nebius", "https://api.tokenfactory.nebius.com/v1", "https://tokenfactory.nebius.com/"),
    HCompany("hCompany", "H Company", "https://api.hcompany.ai/v1", "https://hub.hcompany.ai/"),
    Zhipu("zhipu", "Zhipu GLM", "https://open.bigmodel.cn/api/paas/v4", "https://open.bigmodel.cn/usercenter/apikeys"),
    Others("others", "Others", "", null);

    val host: String get() = runCatching { java.net.URI(baseUrl).host }.getOrNull().orEmpty()
    /** Listed first (their tested model is preselected). */
    val recommended: Boolean get() = TestedModels.list(this).any { it.recommended }
    /** The provider list's mark: one or two letters on a quiet square (iOS draws the brand marks). */
    val letter: String get() = when (this) {
        Manina -> "M"; OpenAI -> "AI"; Gemini -> "G"; Qwen, QwenIntl -> "Q"; DeepSeek -> "DS"; OpenRouter -> "OR"
        Nvidia -> "N"; Nebius -> "Ne"; HCompany -> "H"; Zhipu -> "Z"; Others -> ""
    }

    companion object {
        fun of(id: String?) = entries.firstOrNull { it.id == id } ?: Manina
    }
}

/** A vision model measured with the app's actor prompt (handsy-benchmark r1), with the parameters it was measured with. */
data class TestedModel(val id: String, val extraBody: String = "{}", val recommended: Boolean = false, val forPlanner: Boolean = false)

object TestedModels {
    private const val NO_REASONING = """{"reasoning": {"enabled": false}}"""
    private const val NO_TEMPLATE_THINKING = """{"chat_template_kwargs": {"enable_thinking": false}}"""

    /** Per provider, best first. */
    fun list(p: Provider): List<TestedModel> = when (p) {
        Provider.Qwen -> listOf(TestedModel("qwen3.8-flash", """{"enable_thinking": false}""", recommended = true))
        Provider.Gemini -> listOf(
            TestedModel("gemini-3.8-flash", """{"reasoning_effort": "none"}""", recommended = true),
            TestedModel("gemini-4-hydrogen", """{"reasoning_effort": "none"}""", forPlanner = true),
            TestedModel("gemini-3.5-flash-lite", """{"reasoning_effort": "minimal"}"""),
        )
        Provider.OpenRouter -> listOf("qwen/qwen3.8-flash", "z-ai/glm-4.5v", "qwen/qwen3.8-27b", "qwen/qwen3.6-35b-a3b", "qwen/qwen3.5-35b-a3b")
            .map { TestedModel(it, NO_REASONING) } +
            listOf("google/gemma-4-26b-a4b-it", "qwen/qwen3-vl-30b-a3b-instruct", "qwen/qwen3-vl-8b-instruct").map { TestedModel(it) }
        Provider.Nvidia -> listOf("nvidia/nemotron-3.5-super-vl-120b-a12b", "nvidia/nemotron-3-nano-omni-30b-a3b-reasoning")
            .map { TestedModel(it, NO_TEMPLATE_THINKING) }
        Provider.Nebius -> listOf(TestedModel("nvidia/Nemotron-3.5-Super-VL", NO_TEMPLATE_THINKING), TestedModel("openbmb/MiniCPM-V-4_5"))
        Provider.HCompany -> listOf("holo4-35b-a3b", "holo3-1-35b-a3b").map { TestedModel(it, NO_TEMPLATE_THINKING) }
        Provider.Zhipu -> listOf(TestedModel("glm-4.6v-flash", """{"thinking": {"type": "disabled"}}"""), TestedModel("glm-4.1v-thinking-flash"))
        else -> emptyList()
    }

    fun find(id: String, p: Provider) = list(p).firstOrNull { it.id == id }
}

/** What a run with the person's own model needs: endpoint, key, the models and the extra request fields. */
data class LlmConfig(
    val baseUrl: String,
    val apiKey: String,
    val model: String,
    val plannerModel: String,
    val actorModel: String,
    val extraBody: JSONObject,
    /** Settings › Model › Advanced › Token parameter (LlmClient.TOKEN_PARAMS or auto). */
    val tokenParam: String = "auto",
)

/**
 * The chosen provider and, per provider, its key (a SecureStore secret), model, overrides and extra body. Plain values
 * through [get]/[put], keys through [secret]/[putSecret]: SecureStore in the app, maps in tests.
 */
class ModelSettings(
    private val get: (String) -> String?,
    private val put: (String, String?) -> Unit,
    private val secret: (String) -> String?,
    private val putSecret: (String, String?) -> Unit,
) {
    var provider: Provider
        get() = Provider.of(get(PROVIDER))
        set(v) = put(PROVIDER, v.id)

    fun apiKey(p: Provider = provider) = secret("llm_key.${p.id}").orEmpty()
    fun setApiKey(value: String, p: Provider = provider) = putSecret("llm_key.${p.id}", value.trim().ifEmpty { null })

    /** The custom endpoint's address (Others); a preset's own otherwise. */
    fun baseUrl(p: Provider = provider) = if (p == Provider.Others) get(CUSTOM_URL).orEmpty() else p.baseUrl
    fun setBaseUrl(value: String) = put(CUSTOM_URL, value.trim().ifEmpty { null })

    /** The model picked for [p]; none picked yet: its recommended (else first) tested model. */
    fun model(p: Provider = provider) = get("llm_model.${p.id}")
        ?: TestedModels.list(p).let { l -> (l.firstOrNull { it.recommended } ?: l.firstOrNull())?.id }.orEmpty()

    /** Picks the model; a tested one also brings the parameters it was measured with (iOS chooseModel). */
    fun chooseModel(id: String, p: Provider = provider) {
        val extra = TestedModels.find(id, p)?.extraBody ?: extraBody(p)
        put("llm_model.${p.id}", id)
        put("llm_extra.${p.id}", extra)
    }

    /** "" = same as the model. */
    fun plannerModel(p: Provider = provider) = get("llm_planner.${p.id}").orEmpty()
    fun setPlannerModel(id: String, p: Provider = provider) = put("llm_planner.${p.id}", id.ifEmpty { null })
    fun actorModel(p: Provider = provider) = get("llm_actor.${p.id}").orEmpty()
    fun setActorModel(id: String, p: Provider = provider) = put("llm_actor.${p.id}", id.ifEmpty { null })

    fun extraBody(p: Provider = provider) = get("llm_extra.${p.id}") ?: TestedModels.find(model(p), p)?.extraBody ?: "{}"
    fun setExtraBody(json: String, p: Provider = provider) = put("llm_extra.${p.id}", json)

    /** iOS tokenParam: one setting for every provider. */
    var tokenParam: String
        get() = get(TOKEN_PARAM)?.takeIf { it in LlmClient.TOKEN_PARAMS } ?: "auto"
        set(v) = put(TOKEN_PARAM, v.takeIf { it in LlmClient.TOKEN_PARAMS })

    /** A key for a preset; an address for Others (whose key is optional). */
    fun isConfigured(p: Provider) = when (p) {
        Provider.Manina -> true
        Provider.Others -> baseUrl(p).isNotEmpty()
        else -> apiKey(p).isNotEmpty()
    }

    /** A run goes to the person's own model: one is chosen and set up. Then no Manina sign-in is needed. */
    val ownModelReady: Boolean get() = provider != Provider.Manina && isConfigured(provider) && model().isNotEmpty()

    fun config(p: Provider = provider): LlmConfig {
        val m = model(p)
        val extra = runCatching { JSONObject(extraBody(p)) }.getOrDefault(JSONObject()) // a bad hand edit sends none
        return LlmConfig(baseUrl(p), apiKey(p), m, plannerModel(p).ifEmpty { m }, actorModel(p).ifEmpty { m }, extra, tokenParam)
    }

    companion object {
        const val PROVIDER = "llm_provider"
        const val CUSTOM_URL = "llm_base_url"
        const val TOKEN_PARAM = "tokenParam"

        fun of(store: SecureStore) = ModelSettings(store::get, store::put, store::secret, store::putSecret)
    }
}
