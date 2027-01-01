// The Settings tab, row for row after ios/IPhoneAgent/UI/SettingsView.swift where the feature exists on Android:
// Account (iOS Model), Board, Calibration, Language · Runs · run switches · Unattended · Diagnostics, Developer, setup ·
// Privacy, About. iOS-only rows (Screen Source, Phone Calls, Listen, Mirroring taps, Standby island, keyboard restore,
// Gentle Home) are left out. Sub-pages: SettingsBoard.kt, SettingsDiagnostics.kt, SettingsAbout.kt.
package ai.manina.agent.ui

import ai.manina.agent.App
import ai.manina.agent.BuildConfig
import ai.manina.agent.R
import ai.manina.agent.api.Credentials
import ai.manina.agent.data.AskMode
import ai.manina.agent.ui.SettingsColors.Blue
import ai.manina.agent.ui.SettingsColors.Gray
import ai.manina.agent.ui.SettingsColors.Green
import ai.manina.agent.ui.SettingsColors.Indigo
import ai.manina.agent.ui.SettingsColors.Orange
import ai.manina.agent.ui.SettingsColors.Purple
import ai.manina.agent.ui.SettingsColors.Red
import ai.manina.agent.ui.SettingsColors.Teal
import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Logout
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.AutoFixHigh
import androidx.compose.material.icons.filled.Bedtime
import androidx.compose.material.icons.filled.Bluetooth
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Language
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.MonitorHeart
import androidx.compose.material.icons.filled.NotificationsActive
import androidx.compose.material.icons.filled.PanTool
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Psychology
import androidx.compose.material.icons.filled.Repeat
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.TrackChanges
import androidx.compose.material.icons.filled.VerifiedUser
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp

class SettingsActions(
    val signIn: () -> Unit,
    val pasteKey: () -> Unit,
    val openUrl: (String) -> Unit,
    val email: () -> Unit,
    val language: (() -> Unit)?,
    val notifications: (() -> Unit)?,
    /** The system board picker (pairs the board chosen there). */
    val findBoard: () -> Unit,
    /** Asks for the Bluetooth permissions if needed, then runs the block. */
    val withBluetooth: (() -> Unit) -> Unit,
    /** Android's capture dialog, then the CLI screen share (ShareService). */
    val shareScreen: () -> Unit = {},
)

@Composable
fun SettingsScreen(vm: AppViewModel, a: SettingsActions) {
    val app = LocalContext.current.applicationContext as App
    val settings = app.settings
    Column(Modifier.fillMaxSize().background(p.grouped)) {
        LargeTitle(stringResource(R.string.settings))
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
            Section(footer = stringResource(if (a.language != null) R.string.s_language_footer else R.string.s_language_footer_old)) {
                if (ai.manina.agent.BuildConfig.ACCOUNTS) AccountRows(vm, a)
                SettingsRow(stringResource(R.string.m_model), Icons.Filled.Memory, Teal, ai.manina.agent.model.ModelSettings.of(app.store).let { m ->
                    if (m.provider == ai.manina.agent.model.Provider.Manina) m.provider.title else m.model().ifEmpty { m.provider.title } },
                    onClick = { vm.push(Route.Settings(SettingsPage.Model)) })
                val board = vm.boardName ?: vm.boardAddress
                SettingsRow(stringResource(R.string.board), Icons.Filled.Bluetooth, Blue,
                    board?.let { n -> settings.boardFirmware?.let { "$n · $it" } ?: n } ?: stringResource(R.string.s_not_set_up),
                    onClick = { vm.push(Route.Settings(SettingsPage.Board)) })
                CalibrationRow(vm)
                KeyboardRow(vm)
                a.language?.let { LinkRow(stringResource(R.string.language), Icons.Filled.Language, Indigo, onClick = it) }
            }
            RunsSections(vm, a)
            Section {
                SettingsRow(stringResource(R.string.s_diagnostics), Icons.Filled.MonitorHeart, Green, first = true,
                    onClick = { vm.push(Route.Settings(SettingsPage.Diagnostics)) })
                SettingsRow(stringResource(R.string.developer), Icons.Filled.Build, Purple,
                    onClick = { vm.push(Route.Settings(SettingsPage.Developer)) })
                SettingsRow(stringResource(R.string.s_run_setup_again), Icons.Filled.RestartAlt, Gray, chevron = false,
                    onClick = { vm.push(Route.Setup(SetupPage.Welcome, false)) })
            }
            Section {
                SettingsRow(stringResource(R.string.privacy), Icons.Filled.PanTool, Blue, first = true,
                    onClick = { vm.push(Route.Settings(SettingsPage.Privacy)) })
                SettingsRow(stringResource(R.string.about), Icons.Filled.Info, Gray, onClick = { vm.push(Route.Settings(SettingsPage.About)) })
            }
            if (vm.credentials != null) Section {
                SettingsRow(stringResource(R.string.sign_out), Icons.AutoMirrored.Filled.Logout, Red, first = true, chevron = false, onClick = vm::signOut)
            }
            Text(stringResource(R.string.version, BuildConfig.VERSION_NAME) + " · Android " + Build.VERSION.RELEASE + "\n" + stringResource(R.string.credit),
                style = Type.footnote, color = p.muted, textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth().padding(horizontal = Space.xl, vertical = Space.l))
            BottomSpace()
        }
    }
}

/** iOS's Model row: here the manina.ai account (or a key), with the ways in while signed out. */
@Composable
private fun AccountRows(vm: AppViewModel, a: SettingsActions) {
    val c = vm.credentials
    val value = when (c) {
        is Credentials.Account -> c.email.ifEmpty { "manina.ai" }
        is Credentials.Key -> stringResource(R.string.key_title)
        null -> stringResource(R.string.not_signed_in)
    }
    SettingsRow(stringResource(R.string.account), Icons.Filled.Person, SettingsColors.Pink, value, first = true,
        onClick = { vm.push(Route.Setup(SetupPage.Account, true)) })
    if (c == null && !vm.signingIn) {
        SettingsRow(stringResource(R.string.sign_in), Icons.Filled.Person, Green, chevron = false, onClick = a.signIn)
        SettingsRow(stringResource(R.string.paste_key), Icons.Filled.Code, Gray, chevron = false, onClick = a.pasteKey)
    }
    // A wait that can't go on (its port is taken, or a day has passed): continue opens the page again, never an error.
    if (vm.signInContinue) SettingsRow(stringResource(R.string.sign_in_continue), Icons.Filled.Person, Green, chevron = false, onClick = a.signIn)
    if (vm.signingIn) SettingsRow(stringResource(if (vm.signInContinue) R.string.sign_in_continue_hint else R.string.signing_in), Icons.Filled.Person,
        Gray, stringResource(R.string.cancel), chevron = false, onClick = vm::cancelSignIn)
}

/** iOS CalibrationRow: the pen (touch) needs none; the mouse fallback calibrates on its own screen. */
@Composable
private fun CalibrationRow(vm: AppViewModel) {
    val paired = vm.boardAddress != null
    val mouse = vm.pointerMode == "mouse"
    ListRow(if (paired && mouse) ({ vm.push(Route.Calibrate) }) else null) {
        SettingsIcon(Icons.Filled.TrackChanges, Orange)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(stringResource(R.string.s_calibration), style = Type.body, color = p.ink)
            if (paired) Text(stringResource(when {
                !mouse -> R.string.s_touch_no_calibration
                vm.mouseCal != null -> R.string.calibrated
                else -> R.string.not_calibrated
            }), style = Type.caption, color = p.muted)
        }
        when {
            !paired -> Text(stringResource(R.string.s_connect_board), style = Type.body, color = p.muted)
            mouse -> Text(stringResource(R.string.s_calibrate), style = Type.body, color = p.accent)
        }
    }
}

/** Runs: notifications, Ask me first; the run switches; Unattended. Stored in AppSettings for the run loop. */
@Composable
private fun RunsSections(vm: AppViewModel, a: SettingsActions) {
    val settings = (LocalContext.current.applicationContext as App).settings
    var askMode by remember { mutableStateOf(settings.askMode) }
    var picking by remember { mutableStateOf(false) }
    var learn by remember { mutableStateOf(settings.learnFromRuns) }
    var blur by remember { mutableStateOf(settings.blurReviews) }
    var unattended by remember { mutableStateOf(settings.unattended) }
    var lookAhead by remember { mutableStateOf(settings.lookAhead) }
    var repeats by remember { mutableStateOf(settings.learnedRepeats) }
    val app = LocalContext.current.applicationContext as App
    val modes = listOf(
        AskMode.Payments to stringResource(R.string.s_ask_payments),
        AskMode.Risky to stringResource(R.string.s_ask_risky),
        AskMode.Never to stringResource(R.string.s_ask_never),
    )
    Section(stringResource(R.string.s_runs), footer = stringResource(R.string.s_runs_footer)) {
        a.notifications?.let {
            ListRow(it, first = true) {
                SettingsIcon(Icons.Filled.NotificationsActive, Red)
                Text(stringResource(R.string.notifications), style = Type.body, color = p.ink, modifier = Modifier.weight(1f))
                Icon(Icons.AutoMirrored.Filled.OpenInNew, null, tint = p.tertiary, modifier = Modifier.size(18.dp))
            }
        }
        SettingsRow(stringResource(R.string.memory_title), Icons.Filled.Psychology, androidx.compose.ui.graphics.Color(0xFF30B0C7), memoryCount(),
            first = a.notifications == null, onClick = { vm.push(Route.Memory) })
        SettingsRow(stringResource(R.string.s_ask_first), Icons.Filled.VerifiedUser, Orange, modes.first { it.first == askMode }.second,
            onClick = { picking = true })
    }
    if (picking) PickerDialog(stringResource(R.string.s_ask_first), modes, askMode, { askMode = it; settings.askMode = it }, { picking = false })
    Section(footer = stringResource(R.string.s_switches_footer)) {
        ToggleRow(stringResource(R.string.s_learn), Icons.Filled.AutoFixHigh, Indigo, learn, { learn = it; settings.learnFromRuns = it }, first = true)
        ToggleRow(stringResource(R.string.s_blur), Icons.Filled.VisibilityOff, Gray, blur, { blur = it; settings.blurReviews = it })
    }
    Section(stringResource(R.string.s_unattended), footer = stringResource(R.string.s_unattended_footer) + " " + stringResource(R.string.s_look_ahead_footer)) {
        ToggleRow(stringResource(R.string.s_unattended), Icons.Filled.Bedtime, Indigo, unattended,
            { unattended = it; settings.unattended = it }, first = true)
        ToggleRow(stringResource(R.string.s_look_ahead), Icons.Filled.Speed, Orange, lookAhead, { lookAhead = it; settings.lookAhead = it })
    }
    Section(footer = stringResource(R.string.s_learned_repeats_footer)) {
        ToggleRow(stringResource(R.string.s_learned_repeats), Icons.Filled.Repeat, Indigo, repeats,
            { repeats = it; settings.learnedRepeats = it; if (!it) { ai.manina.agent.service.AfterRun.cancelAllFlows(); app.flows.clear() } }, first = true)
    }
}

/** Every pushed Settings page. */
@Composable
fun SettingsPageScreen(vm: AppViewModel, page: SettingsPage, a: SettingsActions) = when (page) {
    SettingsPage.Model -> ModelSettingsScreen(vm, a)
    SettingsPage.Board -> BoardSettingsScreen(vm, a)
    SettingsPage.Keyboard -> KeyboardSettingsScreen(vm)
    SettingsPage.Diagnostics -> DiagnosticsScreen(vm)
    SettingsPage.Developer -> DeveloperScreen(vm)
    SettingsPage.Privacy -> PrivacyScreen(vm, a)
    SettingsPage.About -> AboutScreen(vm, a)
    SettingsPage.Acknowledgements -> AcknowledgementsScreen(vm)
    SettingsPage.Disclaimer -> DisclaimerScreen(vm)
    SettingsPage.Logs -> LogsScreen(vm)
    SettingsPage.Tools -> ToolsScreen(vm, a)
    SettingsPage.Jev -> JevScreen(vm, a)
}
