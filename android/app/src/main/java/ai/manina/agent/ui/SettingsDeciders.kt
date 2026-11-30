// The own-model parts of Settings › Model (iOS AIConsentView, SendConsentSheet, DecidersPanel, DecidersSheets): the yes
// to send to the provider's host, who decides each step (Jev and the model, order and switches, Ask Both), and the
// Jev page (TypeSafe key, model, how sure it must be). iOS's drag handle is a Swap Order row here; Jev runs only on
// the person's TypeSafe key on Android (Manina AI's Jev server needs an iOS-only ticket).
package ai.manina.agent.ui

import ai.manina.agent.App
import ai.manina.agent.R
import ai.manina.agent.model.AIConsent
import ai.manina.agent.model.Decider
import ai.manina.agent.model.Deciders
import ai.manina.agent.model.JevSettings
import ai.manina.agent.model.TypeSafeJev
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.automirrored.filled.CallSplit
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.GppGood
import androidx.compose.material.icons.filled.GppMaybe
import androidx.compose.material.icons.filled.Psychology
import androidx.compose.material.icons.filled.SwapVert
import androidx.compose.material3.Icon
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt

private val App.consent get() = AIConsent.of(store)
private val App.jev get() = JevSettings.of(store)

/** The host's yes (a red blocker until given) and the deciders, for a configured own provider. [onConsent]: a yes given. */
@Composable
fun OwnModelSections(vm: AppViewModel, host: String, baseUrl: String, consented: Boolean, onConsent: () -> Unit) {
    val app = LocalContext.current.applicationContext as App
    var deciders by remember { mutableStateOf(app.jev.deciders) }
    var race by remember { mutableStateOf(app.jev.race) }
    var jevGranted by remember { mutableStateOf(app.consent.jevGranted) }
    var asking by remember { mutableStateOf<Pair<Boolean, Boolean>?>(null) } // (model, jev)
    fun save(d: Deciders) { deciders = d; app.jev.deciders = d }
    val jevPending = deciders.isOn(Decider.Jev) && !jevGranted

    Section {
        if (consented) ListRow(first = true) {
            Icon(Icons.Filled.GppGood, null, tint = p.muted, modifier = Modifier.size(22.dp))
            Text(stringResource(R.string.consent_allowed_to, host), style = Type.body, color = p.ink, modifier = Modifier.weight(1f))
        } else ListRow(first = true) {
            Column(verticalArrangement = Arrangement.spacedBy(Space.s)) {
                Row(horizontalArrangement = Arrangement.spacedBy(Space.s), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Filled.GppMaybe, null, tint = p.stop, modifier = Modifier.size(20.dp))
                    Text(stringResource(R.string.consent_not_allowed, host), style = Type.subheadline, color = p.stop)
                }
                BigButton(stringResource(R.string.consent_review), null, { asking = true to jevPending })
            }
        }
    }

    Section(stringResource(R.string.deciders_header), footer = decidersFooter(deciders, race), trailing = if (deciders.mode == Deciders.Mode.JevFirst) ({
        TintedChip(stringResource(R.string.deciders_ask_both), race) { race = !race; app.jev.race = race }
    }) else null) {
        deciders.order.forEachIndexed { i, d ->
            DeciderRow(d, deciders.isOn(d), i == 0, value = if (d == Decider.Jev) jevName(app) else vm.modelName(app),
                onOpen = if (d == Decider.Jev) ({ vm.push(Route.Settings(SettingsPage.Jev)) }) else null) { on ->
                save(deciders.set(d, on))
                if (d == Decider.Jev && on && app.jev.apiKey.isEmpty()) vm.push(Route.Settings(SettingsPage.Jev))
            }
        }
        ActionRow(stringResource(R.string.deciders_swap), icon = Icons.Filled.SwapVert) { save(deciders.swapped()) }
        if (jevPending && consented) ListRow {
            Column(verticalArrangement = Arrangement.spacedBy(Space.s)) {
                Text(stringResource(R.string.consent_jev_first), style = Type.subheadline, color = p.ink)
                BigButton(stringResource(R.string.consent_review), null, { asking = false to true })
            }
        }
    }

    asking?.let { (model, jev) ->
        SendConsentDialog(host, model, jev, onAgree = {
            if (model) { app.consent.grant(baseUrl); onConsent() }
            if (jev) { app.consent.grantJev(); jevGranted = true }
            asking = null
        }, onClose = { asking = null })
    }
}

private fun AppViewModel.modelName(app: App): String =
    ai.manina.agent.model.ModelSettings.of(app.store).let { it.model().ifEmpty { it.provider.title } }

@Composable
private fun jevName(app: App) = if (app.jev.apiKey.isEmpty()) stringResource(R.string.jev_needs_key) else "TypeSafe · ${app.jev.model}"

@Composable
private fun decidersFooter(d: Deciders, race: Boolean): String = stringResource(when (d.mode) {
    Deciders.Mode.JevFirst -> R.string.deciders_jev_first
    Deciders.Mode.ModelFirst -> R.string.deciders_model_first
    Deciders.Mode.JevOnly -> R.string.deciders_jev_only
    Deciders.Mode.ModelOnly -> R.string.deciders_model_only
}) + if (d.mode == Deciders.Mode.JevFirst && race) "\n" + stringResource(R.string.deciders_ask_both_footer) else ""

@Composable
private fun DeciderRow(d: Decider, on: Boolean, first: Boolean, value: String, onOpen: (() -> Unit)?, onChange: (Boolean) -> Unit) =
    ListRow(onOpen, first) {
        SettingsIcon(if (d == Decider.Jev) Icons.Filled.Bolt else Icons.Filled.Psychology, if (d == Decider.Jev) SettingsColors.Orange else SettingsColors.Teal)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(stringResource(if (d == Decider.Jev) R.string.deciders_jev else R.string.deciders_llm), style = Type.body, color = p.ink, maxLines = 1)
            Text(value, style = Type.footnote, color = p.muted, maxLines = 1)
        }
        if (onOpen != null) Chevron()
        Switch(on, onChange, colors = SwitchDefaults.colors(
            checkedThumbColor = Color.White, checkedTrackColor = p.ok, checkedBorderColor = p.ok,
            uncheckedThumbColor = Color.White, uncheckedTrackColor = p.fill, uncheckedBorderColor = p.fill,
        ))
    }

/** iOS's small bordered capsule toggle in a section header. */
@Composable
private fun TintedChip(text: String, on: Boolean, onClick: () -> Unit) {
    val c = if (on) p.accent else p.muted
    androidx.compose.foundation.layout.Row(
        Modifier.clip(androidx.compose.foundation.shape.CircleShape).background(c.copy(alpha = 0.15f)).clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 4.dp),
        verticalAlignment = androidx.compose.ui.Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Icon(Icons.AutoMirrored.Filled.CallSplit, null, tint = c, modifier = Modifier.size(14.dp))
        Text(text, style = Type.footnote.copy(fontWeight = androidx.compose.ui.text.font.FontWeight.Medium), color = c)
    }
}

/** One yes for what a run still needs: the model's host and/or Jev (iOS SendConsentSheet). Nothing is sent before it. */
@Composable
fun SendConsentDialog(host: String, model: Boolean, jev: Boolean, onAgree: () -> Unit, onClose: () -> Unit) =
    Alert(stringResource(if (model && jev) R.string.consent_title_both else R.string.consent_title), onClose,
        stringResource(if (model && jev) R.string.consent_allow_both else R.string.consent_allow), onAgree, dismiss = stringResource(R.string.not_now), text = {
            Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(Space.s)) {
                Text(stringResource(R.string.consent_hero), style = Type.subheadline, color = p.muted)
                if (model) {
                    Text(stringResource(R.string.deciders_llm), style = Type.headline, color = p.ink)
                    Text(host, style = Type.footnote.copy(fontFamily = FontFamily.Monospace), color = p.muted)
                    listOf(R.string.consent_screenshot, R.string.consent_task, R.string.consent_key, R.string.consent_when).forEach { Bullet(stringResource(it)) }
                    Bullet(stringResource(R.string.consent_policy, host))
                }
                if (jev) {
                    Text(stringResource(R.string.deciders_jev), style = Type.headline, color = p.ink)
                    Text(stringResource(R.string.consent_jev_to), style = Type.footnote, color = p.muted)
                    Bullet(stringResource(R.string.consent_jev_screenshot)); Bullet(stringResource(R.string.consent_jev_task))
                }
                Text(stringResource(R.string.consent_footer), style = Type.footnote, color = p.muted)
            }
        })

@Composable
private fun Bullet(text: String) = Row(horizontalArrangement = Arrangement.spacedBy(Space.s)) {
    Text("•", style = Type.subheadline, color = p.muted)
    Text(text, style = Type.subheadline, color = p.ink)
}

/** Settings › Model › Jev: the TypeSafe key and model, and how sure Jev must be to take a step. */
@Composable
fun JevScreen(vm: AppViewModel, a: SettingsActions) {
    val jev = (LocalContext.current.applicationContext as App).jev
    var key by remember { mutableStateOf(jev.apiKey) }
    var model by remember { mutableStateOf(jev.model) }
    var threshold by remember { mutableStateOf(jev.threshold.toFloat()) }
    fun pct(v: Double) = "${(v * 100).roundToInt()}%"
    SubPage(stringResource(R.string.jev_title), vm::pop, back = stringResource(R.string.m_model)) {
        Section(stringResource(R.string.jev_runs_on), footer = stringResource(R.string.jev_footer)) {
            ValueRow(stringResource(R.string.jev_runs_on), stringResource(R.string.jev_typesafe), first = true)
            FieldRow(stringResource(R.string.m_api_key), key, { key = it; jev.apiKey = it }, stringResource(R.string.m_required), KeyboardType.Password, secret = true)
            FieldRow(stringResource(R.string.m_model), model, { model = it; jev.model = it }, TypeSafeJev.DEFAULT_MODEL, KeyboardType.Ascii)
        }
        Section(footer = stringResource(R.string.jev_threshold_footer)) {
            ListRow(first = true) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Space.xs)) {
                    Row { Text(stringResource(R.string.jev_threshold), style = Type.body, color = p.ink, modifier = Modifier.weight(1f))
                        Text(pct(threshold.toDouble()), style = Type.body, color = p.muted) }
                    Slider(threshold, { threshold = ((it * 20).roundToInt() / 20f); jev.threshold = threshold.toDouble() },
                        valueRange = JevSettings.MIN_THRESHOLD.toFloat()..JevSettings.MAX_THRESHOLD.toFloat(), steps = 7,
                        colors = SliderDefaults.colors(thumbColor = p.accent, activeTrackColor = p.accent))
                    Text(stringResource(R.string.jev_suggested, pct(JevSettings.SUGGESTED.start), pct(JevSettings.SUGGESTED.endInclusive)),
                        style = Type.footnote, color = p.muted)
                }
            }
            if (kotlin.math.abs(threshold - JevSettings.DEFAULT_THRESHOLD) > 0.001) ActionRow(stringResource(R.string.jev_reset)) {
                threshold = JevSettings.DEFAULT_THRESHOLD.toFloat(); jev.threshold = JevSettings.DEFAULT_THRESHOLD
            }
        }
        Section { LinkRow(stringResource(R.string.jev_get_key), Icons.Filled.Bolt, SettingsColors.Orange, first = true) { a.openUrl("https://typesafe.ai") } }
    }
}
