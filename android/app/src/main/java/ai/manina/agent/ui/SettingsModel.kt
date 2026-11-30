// Settings › Model (iOS ModelSettingsView + ProviderFields + ModelTestTimingView): the provider, its key and model,
// Test Connection with its timing, and Advanced (planner and actor models, extra body JSON). The provider and model
// lists are in ModelLists.kt. iOS's ChatGPT sign-in, pre-warm (Android asks for the screen per task) and short reasons
// (Android's actor already writes one short sentence) are left out; the screenshots are always the small 540-wide ones.
package ai.manina.agent.ui

import ai.manina.agent.App
import ai.manina.agent.R
import ai.manina.agent.api.ApiError
import ai.manina.agent.api.Credentials
import ai.manina.agent.model.AIConsent
import ai.manina.agent.model.LlmClient
import ai.manina.agent.model.ModelSettings
import ai.manina.agent.model.Provider
import android.graphics.Bitmap
import android.util.Base64
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Cancel
import androidx.compose.material.icons.filled.Dns
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.text.font.FontWeight
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.ByteArrayOutputStream

/** The Model page's state: what is stored (ModelSettings) as Compose state, the endpoint's model list and the test. */
@Stable
class ModelView(private val s: ModelSettings, private val scope: CoroutineScope, private val consent: AIConsent) {
    var provider by mutableStateOf(s.provider); private set
    var apiKey by mutableStateOf(s.apiKey()); private set
    var baseUrl by mutableStateOf(s.baseUrl()); private set
    var model by mutableStateOf(s.model()); private set
    var planner by mutableStateOf(s.plannerModel()); private set
    var actor by mutableStateOf(s.actorModel()); private set
    var extraBody by mutableStateOf(s.extraBody()); private set
    var tokenParam by mutableStateOf(s.tokenParam); private set
    /** The person's yes to send to this host: nothing (not even the model list) goes there before it (iOS AIConsent). */
    var consented by mutableStateOf(consent.granted(s.baseUrl())); private set

    var models by mutableStateOf<List<String>>(emptyList()); private set
    var free by mutableStateOf<Set<String>>(emptySet()); private set
    var loading by mutableStateOf(false); private set
    var modelsError by mutableStateOf<String?>(null); private set

    /** Test Connection: running since (ms), its result and timing. */
    var testStarted by mutableStateOf<Long?>(null); private set
    var testOk by mutableStateOf<Boolean?>(null); private set
    var testError by mutableStateOf<String?>(null); private set
    var timing by mutableStateOf<ai.manina.agent.model.ChatReply?>(null); private set
    private var loadJob: Job? = null

    val own get() = provider != Provider.Manina
    fun configured(p: Provider) = s.isConfigured(p)
    val ready get() = own && s.isConfigured(provider) && model.isNotEmpty()

    private fun reload() {
        provider = s.provider; apiKey = s.apiKey(); baseUrl = s.baseUrl(); model = s.model()
        planner = s.plannerModel(); actor = s.actorModel(); extraBody = s.extraBody(); consented = consent.granted(baseUrl)
        models = emptyList(); free = emptySet(); modelsError = null; testOk = null; testError = null; timing = null
    }

    fun choose(p: Provider) { s.provider = p; reload(); loadSoon() }
    fun setKey(v: String) { apiKey = v; s.setApiKey(v); testOk = null; loadSoon() }
    fun setUrl(v: String) { baseUrl = v; s.setBaseUrl(v); testOk = null; consented = consent.granted(v) }
    fun consentGiven() { consented = true; loadSoon() }
    fun chooseModel(id: String) { s.chooseModel(id); model = id; extraBody = s.extraBody(); testOk = null }
    fun pickPlanner(id: String) { s.setPlannerModel(id); planner = id }
    fun pickActor(id: String) { s.setActorModel(id); actor = id }
    fun setExtra(v: String) { extraBody = v; s.setExtraBody(v) }
    fun pickTokenParam(v: String) { s.tokenParam = v; tokenParam = s.tokenParam }

    /** After typing stops (iOS waits 700 ms too), a preset with a key lists its models. */
    fun loadSoon() {
        loadJob?.cancel()
        if (!own || !consented || provider != Provider.Others && apiKey.isBlank()) return
        loadJob = scope.launch { delay(700); load() }
    }

    fun load() {
        if (!own || baseUrl.isBlank() || !consented) return
        loading = true
        modelsError = null
        loadJob = scope.launch {
            try {
                val (ids, f) = LlmClient(baseUrl, apiKey).models(openRouter = provider == Provider.OpenRouter)
                models = ids; free = f
            } catch (e: ApiError) { modelsError = e.detail.ifEmpty { e.message } } catch (e: Exception) { modelsError = e.message }
            loading = false
        }
    }

    /** iOS pingLLM: a red square to the actor model, which must answer "red". */
    fun test(noAnswer: String, inconclusive: String, replyLabel: String) {
        if (testStarted != null || !ready || !consented) return
        testStarted = System.currentTimeMillis(); testOk = null; testError = null; timing = null
        scope.launch {
            try {
                val cfg = s.config()
                val r = LlmClient(cfg.baseUrl, cfg.apiKey, cfg.extraBody, cfg.tokenParam).chat(cfg.actorModel,
                    "Name the dominant color in the image. Reply with one English word.", "What color is this image?", redSquare())
                timing = r
                val answer = r.text.trim()
                val words = answer.lowercase().split(Regex("[^\\p{L}]+")).filter { it.isNotEmpty() }
                testOk = words == listOf("red")
                if (answer.isEmpty()) testError = noAnswer
                else if (testOk == false) testError = "$inconclusive\n$replyLabel ${answer.take(160)}"
            } catch (e: ApiError) {
                testOk = false; testError = e.detail.ifEmpty { e.message }
            } catch (e: Exception) {
                testOk = false; testError = e.message
            }
            testStarted = null
        }
    }

    private fun redSquare(): String {
        val b = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888).apply { eraseColor(android.graphics.Color.RED) }
        val out = ByteArrayOutputStream().also { b.compress(Bitmap.CompressFormat.JPEG, 80, it) }
        return Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
    }
}

/** Which list is open over the page (iOS sheets). */
private sealed interface ModelSheet {
    data object Providers : ModelSheet
    /** role: model, planner, actor. */
    data class Models(val role: String) : ModelSheet
}

@Composable
fun ModelSettingsScreen(vm: AppViewModel, a: SettingsActions) {
    val app = LocalContext.current.applicationContext as App
    val scope = rememberCoroutineScope()
    val view = remember { ModelView(ModelSettings.of(app.store), scope, AIConsent.of(app.store)) }
    var sheet by remember { mutableStateOf<ModelSheet?>(null) }
    var advanced by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { view.loadSoon() }

    when (val open = sheet) {
        ModelSheet.Providers -> {
            BackHandler { sheet = null }
            return ProviderListScreen(view, onClose = { sheet = null })
        }
        is ModelSheet.Models -> {
            BackHandler { sheet = null }
            val selection = when (open.role) { "planner" -> view.planner; "actor" -> view.actor; else -> view.model }
            return ModelListScreen(view, selection, allowsDefault = open.role != "model", forPlanner = open.role == "planner",
                onChoose = { id ->
                    when (open.role) { "planner" -> view.pickPlanner(id); "actor" -> view.pickActor(id); else -> view.chooseModel(id) }
                    sheet = null
                }, onClose = { sheet = null })
        }
        null -> {}
    }

    SubPage(stringResource(R.string.m_model), vm::pop) {
        val prov = view.provider
        Section(stringResource(R.string.m_provider_section), footer = if (prov == Provider.Manina) stringResource(if (ai.manina.agent.BuildConfig.ACCOUNTS) R.string.m_manina_footer else R.string.m_manina_footer_free) else null) {
            ListRow({ sheet = ModelSheet.Providers }, first = true) {
                Text(stringResource(R.string.m_provider), style = Type.body, color = p.ink, modifier = Modifier.weight(1f))
                ProviderLogo(prov, 22)
                Text(providerName(prov), style = Type.body, color = p.muted, maxLines = 1)
                Chevron()
            }
            when (prov) {
                Provider.Manina -> if (ai.manina.agent.BuildConfig.ACCOUNTS || vm.freeEnrolled) {
                    val c = vm.credentials
                    ListRow({ if (ai.manina.agent.BuildConfig.ACCOUNTS) vm.push(Route.Setup(SetupPage.Account, true)) }) {
                        Text(stringResource(R.string.account), style = Type.body, color = p.ink, modifier = Modifier.weight(1f))
                        Text(when (c) {
                            is Credentials.Account -> c.email.ifEmpty { "manina.ai" }
                            is Credentials.Key -> stringResource(R.string.key_title)
                            null -> stringResource(if (vm.freeEnrolled) R.string.m_free_enrolled else R.string.not_signed_in)
                        }, style = Type.body, color = p.muted, maxLines = 1)
                        Chevron()
                    }
                }
                else -> {
                    if (prov == Provider.Others) FieldRow(stringResource(R.string.m_base_url), view.baseUrl, view::setUrl, "https://…/v1", KeyboardType.Uri)
                    FieldRow(stringResource(R.string.m_api_key), view.apiKey, view::setKey,
                        stringResource(if (prov == Provider.Others) R.string.m_optional else R.string.m_required), KeyboardType.Password, secret = true)
                    PickerRow(stringResource(R.string.m_model), view.model.takeIf { it.isNotEmpty() }?.let { modelName(it) }
                        ?: stringResource(R.string.m_choose_a_model)) { sheet = ModelSheet.Models("model") }
                    view.modelsError?.let { ErrorLine(it) }
                }
            }
        }
        if (prov == Provider.OpenRouter && (view.model == "openrouter/free" || view.model.endsWith(":free")))
            Text(stringResource(R.string.m_free_warning), style = Type.footnote, color = p.warning,
                modifier = Modifier.padding(horizontal = Space.xxl, vertical = Space.xs))
        prov.keyUrl?.let { url ->
            Text(stringResource(R.string.m_get_key), style = Type.footnote, color = p.accent,
                modifier = Modifier.padding(horizontal = Space.xxl).clip(RoundedCornerShape(4.dp)).clickable { a.openUrl(url) })
        }
        if (view.own && view.configured(prov)) {
            OwnModelSections(vm, AIConsent.host(view.baseUrl), view.baseUrl, view.consented, view::consentGiven)
            ToolsRow(vm)
        }
        if (view.own) {
            TestSection(view)
            AdvancedSection(view, advanced, { advanced = !advanced }) { sheet = ModelSheet.Models(it) }
        }
    }
}

@Composable
private fun TestSection(view: ModelView) {
    val noAnswer = stringResource(R.string.m_no_answer)
    val inconclusive = stringResource(R.string.m_inconclusive)
    val replyLabel = stringResource(R.string.m_model_reply)
    Section {
        val can = view.ready && view.consented
        ListRow(if (can && view.testStarted == null) ({ view.test(noAnswer, inconclusive, replyLabel) }) else null, first = true) {
            Text(stringResource(R.string.m_test), style = Type.body, color = if (can) p.accent else p.tertiary, modifier = Modifier.weight(1f))
            when {
                view.testStarted != null -> CircularProgressIndicator(Modifier.size(18.dp), color = p.muted, strokeWidth = 2.dp)
                view.testOk == true -> Icon(Icons.Filled.CheckCircle, null, tint = p.ok, modifier = Modifier.size(22.dp))
                view.testOk == false -> Icon(Icons.Filled.Cancel, null, tint = p.stop, modifier = Modifier.size(22.dp))
            }
        }
        val started = view.testStarted
        if (started != null) ListRow {
            var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
            LaunchedEffect(started) { while (true) { now = System.currentTimeMillis(); delay(100) } }
            Text(stringResource(R.string.m_waiting), style = Type.footnote, color = p.muted, modifier = Modifier.weight(1f))
            Text(stringResource(R.string.m_seconds, (now - started) / 1000.0), style = Type.footnote, color = p.muted)
        }
        view.timing?.let { t ->
            TimingRow(stringResource(R.string.m_total_time), t.total)
            t.response?.let { TimingRow(stringResource(R.string.m_server_response), it) }
            t.firstToken?.let { TimingRow(stringResource(R.string.m_first_token), it) }
            ListRow { Text(stringResource(R.string.m_timing_footer), style = Type.footnote, color = p.muted) }
        }
        view.testError?.let { ListRow { Text(it, style = Type.footnote, color = p.stop) } }
    }
}

@Composable
private fun TimingRow(title: String, seconds: Double) = ListRow {
    Text(title, style = Type.footnote, color = p.muted, modifier = Modifier.weight(1f))
    Text(stringResource(R.string.m_seconds, seconds), style = Type.footnote, color = p.muted)
}

/** iOS DisclosureGroup "Advanced": the planner and actor overrides and the extra body. */
@Composable
private fun AdvancedSection(view: ModelView, open: Boolean, toggle: () -> Unit, pick: (String) -> Unit) {
    val same = stringResource(R.string.m_same_as_model)
    var picking by remember { mutableStateOf(false) }
    Section(footer = if (open) stringResource(R.string.m_advanced_footer) + "\n\n" + stringResource(R.string.m_token_footer) else null) {
        ListRow(toggle, first = true) {
            Text(stringResource(R.string.m_advanced), style = Type.body, color = p.ink, modifier = Modifier.weight(1f))
            Icon(Icons.Filled.KeyboardArrowDown, null, tint = p.accent, modifier = Modifier.size(22.dp).rotate(if (open) 0f else -90f))
        }
        if (open) {
            PickerRow(stringResource(R.string.m_planner), view.planner.ifEmpty { same }.let { modelName(it) }) { pick("planner") }
            PickerRow(stringResource(R.string.m_actor), view.actor.ifEmpty { same }.let { modelName(it) }) { pick("actor") }
            PickerRow(stringResource(R.string.m_token_param), view.tokenParam) { picking = true }
            FieldRow(stringResource(R.string.m_extra_body), view.extraBody, view::setExtra, "{}", KeyboardType.Ascii, mono = true)
        }
    }
    if (picking) PickerDialog(stringResource(R.string.m_token_param), (listOf("auto") + LlmClient.TOKEN_PARAMS).map { it to it }, view.tokenParam,
        view::pickTokenParam) { picking = false }
}

/** iOS FieldRow: the title, then the field taking the rest of the row. */
@Composable
internal fun FieldRow(title: String, value: String, onChange: (String) -> Unit, hint: String, keyboard: KeyboardType,
                     secret: Boolean = false, mono: Boolean = false) = ListRow {
    Text(title, style = Type.body, color = p.ink, modifier = Modifier.widthIn(min = 80.dp))
    Box(Modifier.weight(1f)) {
        val style = (if (mono) Type.body.copy(fontFamily = FontFamily.Monospace) else Type.body).copy(color = p.ink, textAlign = TextAlign.End)
        if (value.isEmpty()) Text(hint, style = style.copy(color = p.tertiary), modifier = Modifier.fillMaxWidth())
        BasicTextField(value, onChange, singleLine = true, textStyle = style, cursorBrush = SolidColor(p.accent),
            keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, keyboardType = keyboard),
            visualTransformation = if (secret) PasswordVisualTransformation() else VisualTransformation.None,
            modifier = Modifier.fillMaxWidth())
    }
}

/** iOS ModelPicker's row: the title, the choice, a chevron; tapping opens the list. */
@Composable
private fun PickerRow(title: String, value: String, onClick: () -> Unit) = ListRow(onClick) {
    Text(title, style = Type.body, color = p.ink)
    Text(value, style = Type.body, color = p.muted, maxLines = 2, textAlign = TextAlign.End, modifier = Modifier.weight(1f))
    Chevron()
}

@Composable
private fun ErrorLine(text: String) = ListRow {
    Icon(Icons.Filled.ErrorOutline, null, tint = p.muted, modifier = Modifier.size(18.dp))
    Text(text, style = Type.footnote, color = p.muted, maxLines = 2, modifier = Modifier.weight(1f))
}

@Composable
fun Chevron() = Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = p.tertiary)

/** A provider's mark on a quiet rounded square (iOS ProviderLogoView; letters instead of the brand marks). */
@Composable
fun ProviderLogo(provider: Provider, size: Int) {
    Box(Modifier.size(size.dp).clip(RoundedCornerShape((size * 0.27f).dp)).background(p.fill), contentAlignment = Alignment.Center) {
        val letter = provider.letter
        if (letter.isEmpty()) Icon(Icons.Filled.Dns, null, tint = p.ink, modifier = Modifier.size((size * 0.5f).dp))
        else Text(letter, style = Type.caption.copy(fontSize = (size * 0.4f).sp, fontWeight = FontWeight.Bold), color = p.ink, maxLines = 1)
    }
}

@Composable
fun providerName(provider: Provider) = when (provider) {
    Provider.Others -> stringResource(R.string.m_custom_endpoint)
    else -> provider.title
}

@Composable
fun modelName(id: String) = when (id) {
    "openrouter/free" -> stringResource(R.string.m_auto_free)
    "openrouter/auto" -> stringResource(R.string.m_auto_openrouter)
    else -> id
}
