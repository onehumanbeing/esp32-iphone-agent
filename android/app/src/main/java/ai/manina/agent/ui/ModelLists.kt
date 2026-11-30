// The two lists Settings › Model opens (iOS sheets): ProviderSelectionView (all providers, recommended first, a filter
// for the configured ones) and ModelSelectionView (tested models first, then the endpoint's GET /models, a custom ID).
package ai.manina.agent.ui

import ai.manina.agent.R
import ai.manina.agent.model.Provider
import ai.manina.agent.model.TestedModels
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

/** A list page over Settings › Model: the inline bar with ‹ Cancel, scrolling sections. */
@Composable
private fun ListPage(title: String, onClose: () -> Unit, actions: @Composable androidx.compose.foundation.layout.RowScope.() -> Unit = {},
                     content: @Composable androidx.compose.foundation.layout.ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxSize().background(p.grouped)) {
        TitleBar(title, stringResource(R.string.cancel), onClose, actions = actions)
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
            content()
            BottomSpace()
        }
    }
}

@Composable
fun ProviderListScreen(view: ModelView, onClose: () -> Unit) {
    var configuredOnly by remember { mutableStateOf(false) }
    val presets = Provider.entries.filter { it != Provider.Manina && it != Provider.Others && (!configuredOnly || view.configured(it)) }
    val recommended = presets.filter { it.recommended }
    val more = presets.filter { !it.recommended }
    fun pick(p: Provider) { view.choose(p); onClose() }
    ListPage(stringResource(R.string.m_choose_provider), onClose) {
        Segmented(listOf(stringResource(R.string.m_show_all), stringResource(R.string.m_configured)), if (configuredOnly) 1 else 0) {
            configuredOnly = it == 1
        }
        if (!configuredOnly) Section {
            ProviderRow(Provider.Manina, Provider.Manina.title, stringResource(R.string.m_manina_subtitle), false,
                view.provider == Provider.Manina, first = true) { pick(Provider.Manina) }
        }
        if (recommended.isNotEmpty()) Section(stringResource(R.string.m_recommended)) {
            recommended.forEachIndexed { i, p -> ProviderRow(p, p.title, p.host, view.configured(p), view.provider == p, i == 0) { pick(p) } }
        }
        if (more.isNotEmpty()) Section(stringResource(R.string.m_more_providers)) {
            more.forEachIndexed { i, p -> ProviderRow(p, p.title, p.host, view.configured(p), view.provider == p, i == 0) { pick(p) } }
        }
        val custom = view.configured(Provider.Others)
        if (!configuredOnly || custom) Section(stringResource(R.string.m_custom_endpoint)) {
            val url = if (view.provider == Provider.Others) view.baseUrl else ""
            ProviderRow(Provider.Others, stringResource(R.string.m_custom_endpoint), url.ifEmpty { stringResource(R.string.m_custom_subtitle) },
                custom, view.provider == Provider.Others, first = true) { pick(Provider.Others) }
        }
        if (configuredOnly && presets.isEmpty() && !custom)
            EmptyState(Mood.Idle, stringResource(R.string.m_no_configured), stringResource(R.string.m_no_configured_hint))
    }
}

/** One provider: logo, name and address; "Configured", or the check on the one in use (like Settings.app). */
@Composable
private fun ProviderRow(logo: Provider, title: String, subtitle: String, configured: Boolean, selected: Boolean, first: Boolean, onClick: () -> Unit) =
    ListRow(onClick, first) {
        ProviderLogo(logo, 34)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, style = Type.body, color = p.ink, maxLines = 1)
            Text(subtitle, style = Type.footnote, color = p.muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (configured && !selected) Text(stringResource(R.string.m_configured), style = Type.footnote, color = p.muted)
        if (selected) Icon(Icons.Filled.Check, null, tint = p.accent, modifier = Modifier.size(20.dp))
    }

/** iOS segmented Picker. */
@Composable
private fun Segmented(labels: List<String>, selected: Int, onSelect: (Int) -> Unit) {
    Row(Modifier.fillMaxWidth().padding(horizontal = Space.l, vertical = Space.s).height(32.dp).clip(RoundedCornerShape(9.dp))
        .background(p.fill).padding(2.dp)) {
        labels.forEachIndexed { i, label ->
            Box(Modifier.weight(1f).fillMaxSize().clip(RoundedCornerShape(7.dp)).background(if (i == selected) p.surface else p.fill.copy(alpha = 0f))
                .clickable { onSelect(i) }, contentAlignment = Alignment.Center) {
                Text(label, style = Type.footnote, color = p.ink)
            }
        }
    }
}

@Composable
fun ModelListScreen(view: ModelView, selection: String, allowsDefault: Boolean, forPlanner: Boolean,
                    onChoose: (String) -> Unit, onClose: () -> Unit) {
    var search by remember { mutableStateOf("") }
    var customOpen by remember { mutableStateOf(false) }
    var customId by remember { mutableStateOf("") }
    LaunchedEffect(Unit) { if (view.models.isEmpty() && !view.loading) view.load() }
    LaunchedEffect(view.modelsError) { if (view.modelsError != null) customOpen = true } // no list: the ID can still be typed
    val auto = stringResource(R.string.m_auto_free) to stringResource(R.string.m_auto_openrouter)
    fun matches(id: String) = search.isEmpty() || id.contains(search, true) ||
        (id == "openrouter/free" && auto.first.contains(search, true)) || (id == "openrouter/auto" && auto.second.contains(search, true))
    val tested = TestedModels.list(view.provider)
    val testedShown = tested.filter { matches(it.id) }
    val rest = (view.models + listOfNotNull(selection.takeIf { it.isNotEmpty() })).toSet() - tested.map { it.id }.toSet()
    val visible = rest.filter(::matches).sorted()

    ListPage(stringResource(R.string.m_choose_model), onClose, actions = {
        IconButton({ view.load() }, enabled = !view.loading) { Icon(Icons.Filled.Refresh, stringResource(R.string.m_refresh), tint = p.accent) }
    }) {
        SearchField(search, { search = it }, stringResource(R.string.m_search))
        Section {
            if (allowsDefault && search.isEmpty()) ListRow({ onChoose("") }, first = true) {
                Text(stringResource(R.string.m_use_default), style = Type.body, color = p.accent, modifier = Modifier.weight(1f))
            }
            ListRow({ customOpen = !customOpen }, first = !(allowsDefault && search.isEmpty())) {
                Text(stringResource(R.string.m_custom_model), style = Type.body, color = p.ink, modifier = Modifier.weight(1f))
                Icon(Icons.Filled.KeyboardArrowDown, null, tint = p.accent, modifier = Modifier.size(22.dp).rotate(if (customOpen) 0f else -90f))
            }
            if (customOpen) {
                Column { androidx.compose.material3.HorizontalDivider(Modifier.padding(start = Space.l), thickness = 0.5.dp, color = p.line)
                    Field(customId, { customId = it }, stringResource(R.string.m_model_id), single = true) }
                ActionRow(stringResource(R.string.m_use_model_id), enabled = customId.isNotBlank()) { onChoose(customId.trim()) }
            }
        }
        if (testedShown.isNotEmpty()) Section(stringResource(R.string.m_tested)) {
            testedShown.forEachIndexed { i, m ->
                ModelRow(m.id, selection, if (forPlanner) m.forPlanner else m.recommended, i == 0, onChoose)
            }
        }
        if (view.provider == Provider.OpenRouter) {
            val free = visible.filter { it in view.free || it == "openrouter/free" }.sortedBy { if (it == "openrouter/free") "" else it }
            val paid = (visible - free.toSet()).sortedBy { if (it == "openrouter/auto") "" else it }
            if (free.isNotEmpty()) Section(stringResource(R.string.m_free), footer = stringResource(R.string.m_free_list_footer)) {
                free.forEachIndexed { i, id -> ModelRow(id, selection, false, i == 0, onChoose) }
            }
            if (paid.isNotEmpty()) Section("OpenRouter", footer = stringResource(R.string.m_openrouter_footer)) {
                paid.forEachIndexed { i, id -> ModelRow(id, selection, false, i == 0, onChoose) }
            }
        } else if (visible.isNotEmpty()) Section(stringResource(R.string.m_models)) {
            visible.forEachIndexed { i, id -> ModelRow(id, selection, false, i == 0, onChoose) }
        }
        when {
            view.loading -> Row(Modifier.fillMaxWidth().padding(Space.xl), horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(Modifier.size(18.dp), color = p.muted, strokeWidth = 2.dp)
                Text(stringResource(R.string.m_loading), style = Type.subheadline, color = p.muted, modifier = Modifier.padding(start = Space.s))
            }
            visible.isEmpty() && testedShown.isEmpty() && search.isEmpty() ->
                EmptyState(Mood.Idle, stringResource(R.string.m_none_loaded), stringResource(R.string.m_none_loaded_hint))
            visible.isEmpty() && testedShown.isEmpty() -> EmptySearch(search)
        }
        view.modelsError?.let { Text(it, style = Type.footnote, color = p.muted, modifier = Modifier.padding(horizontal = Space.xxl)) }
    }
}

@Composable
private fun ModelRow(id: String, selection: String, recommended: Boolean, first: Boolean, onChoose: (String) -> Unit) =
    ListRow({ onChoose(id) }, first) {
        Column(Modifier.weight(1f)) {
            Text(modelName(id), style = Type.body, color = p.ink)
            if (id == "openrouter/free" || id == "openrouter/auto") Text(id, style = Type.footnote, color = p.muted)
        }
        if (recommended) Text(stringResource(R.string.m_recommended), style = Type.footnote, color = p.muted)
        if (selection == id) Icon(Icons.Filled.Check, null, tint = p.accent, modifier = Modifier.size(20.dp))
    }
