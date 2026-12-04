// Settings › Privacy (iOS PrivacySettingsView + AIConsentSection + JevConsentSection) and Settings › About (iOS AboutView) with its
// Acknowledgements, Disclaimer and Logs pages. Android has no usage stats and no run export, so neither is here.
package ai.manina.agent.ui

import ai.manina.agent.App
import ai.manina.agent.BuildConfig
import ai.manina.agent.R
import ai.manina.agent.api.Links
import ai.manina.agent.service.DebugLog
import android.net.Uri
import android.os.Build
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Notes
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.AlternateEmail
import androidx.compose.material.icons.filled.BugReport
import androidx.compose.material.icons.filled.Archive
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Email
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.GppMaybe
import androidx.compose.material.icons.filled.Language
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.PanTool
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material.icons.filled.IosShare
import androidx.compose.material.icons.filled.FindInPage
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val AUTHOR = "https://x.com/iamhenryyuan"
private const val WEBSITE = "https://manina.ai/?from=app"
private val version = "${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})"

@Composable
fun PrivacyScreen(vm: AppViewModel, a: SettingsActions) {
    val app = LocalContext.current.applicationContext as App
    val settings = app.settings
    val consent = remember { ai.manina.agent.model.AIConsent.of(app.store) }
    var keep by remember { mutableStateOf(settings.keepRunData) }
    var ownHost by remember { mutableStateOf(consent.grantedHost) }
    var jev by remember { mutableStateOf(consent.jevGranted) }
    SubPage(stringResource(R.string.privacy), vm::pop) {
        Section(stringResource(R.string.s_ai_service), footer = stringResource(R.string.s_ai_footer)) {
            if (vm.disclosureAccepted) {
                ValueRow(stringResource(R.string.s_allowed), Uri.parse(vm.env.api).host ?: vm.env.api, first = true)
                ActionRow(stringResource(R.string.s_withdraw), destructive = true, onClick = vm::withdrawDisclosure)
            }
            ownHost?.let { host -> // your own provider (Settings › Model)
                ValueRow(stringResource(R.string.s_allowed), host, first = !vm.disclosureAccepted)
                ActionRow(stringResource(R.string.s_withdraw), destructive = true) { consent.revoke(); ownHost = null }
            }
            if (!vm.disclosureAccepted && ownHost == null) ListRow(first = true) { Text(stringResource(R.string.s_no_ai), style = Type.body, color = p.muted) }
        }
        if (jev) Section(footer = stringResource(R.string.s_jev_footer)) {
            ValueRow(stringResource(R.string.deciders_jev), stringResource(R.string.s_allowed), first = true)
            ActionRow(stringResource(R.string.s_withdraw), destructive = true) {
                consent.revokeJev(ai.manina.agent.model.JevSettings.of(app.store)); jev = false
            }
        }
        Section(stringResource(R.string.s_your_data), footer = stringResource(R.string.s_your_data_footer)) {
            DataEntry(stringResource(R.string.s_kept), stringResource(R.string.s_kept_list), first = true)
            DataEntry(stringResource(R.string.s_never), stringResource(R.string.s_never_list))
        }
        Section { ToggleRow(stringResource(R.string.s_keep_run_data), null, p.accent, keep, { keep = it; settings.keepRunData = it }, first = true) }
        if (keep) ExportRunData(vm) // iOS: Export run data needs the switch on
        Section {
            LinkRow(stringResource(R.string.privacy_policy), Icons.Filled.PanTool, SettingsColors.Indigo, first = true) { a.openUrl(Links.PRIVACY) }
            LinkRow(stringResource(R.string.delete_account), Icons.Filled.Delete, SettingsColors.Red) { a.openUrl(Links.DELETE_ACCOUNT) }
        }
        // Manina AI Free has no account: this id is how a deletion request finds its records
        app.trial.deviceId?.let { id ->
            Section(footer = stringResource(R.string.s_device_id_footer)) {
                androidx.compose.foundation.text.selection.SelectionContainer { ValueRow(stringResource(R.string.s_device_id), id, first = true, mono = true) }
            }
        }
    }
}

@Composable
private fun DataEntry(title: String, items: String, first: Boolean = false) = ListRow(first = first) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(title, style = Type.body, color = p.ink)
        Text(items, style = Type.footnote, color = p.muted)
    }
}

@Composable
fun AboutScreen(vm: AppViewModel, a: SettingsActions) {
    val app = LocalContext.current.applicationContext as App
    val firmware = app.settings.boardFirmware.takeIf { vm.boardAddress != null }
    SubPage(stringResource(R.string.about), vm::pop) {
        Column(Modifier.fillMaxWidth().padding(vertical = Space.l), horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(Space.s)) {
            Image(painterResource(R.drawable.logo), null, Modifier.size(96.dp))
            Text(stringResource(R.string.app_name), style = Type.title2, color = p.ink)
            Text(stringResource(R.string.version, version), style = Type.subheadline, color = p.muted)
            if (firmware != null) Text(stringResource(R.string.s_board_firmware, firmware), style = Type.subheadline, color = p.muted)
        }
        Section(stringResource(R.string.s_community)) {
            CommunityRow(stringResource(R.string.s_github), Icons.Filled.Code, null, first = true) { a.openUrl(Links.PROJECT) }
            CommunityRow(stringResource(R.string.s_author_x), Icons.Filled.AlternateEmail, "@iamhenryyuan") { a.openUrl(AUTHOR) }
        }
        Section(footer = stringResource(R.string.s_about_footer)) {
            LinkRow(stringResource(R.string.s_website), Icons.Filled.Language, SettingsColors.Blue, first = true) { a.openUrl(WEBSITE) }
            LinkRow(stringResource(R.string.get_board), Icons.Filled.Memory, SettingsColors.Orange) { a.openUrl(Links.HARDWARE) }
            LinkRow(stringResource(R.string.privacy_policy), Icons.Filled.PanTool, SettingsColors.Indigo) { a.openUrl(Links.PRIVACY) }
            SettingsRow(stringResource(R.string.s_acknowledgements), Icons.Filled.Favorite, SettingsColors.Pink,
                onClick = { vm.push(Route.Settings(SettingsPage.Acknowledgements)) })
            SettingsRow(stringResource(R.string.s_disclaimer), Icons.Filled.GppMaybe, SettingsColors.Orange,
                onClick = { vm.push(Route.Settings(SettingsPage.Disclaimer)) })
        }
        Section(footer = stringResource(R.string.s_bug_footer)) {
            LinkRow(stringResource(R.string.s_report_bug), Icons.Filled.BugReport, SettingsColors.Red, first = true) { a.openUrl(bugReport(firmware)) }
            LinkRow(stringResource(R.string.contact_support), Icons.Filled.Email, SettingsColors.Green, onClick = a.email)
            SettingsRow(stringResource(R.string.s_logs), Icons.AutoMirrored.Filled.Notes, SettingsColors.Gray,
                onClick = { vm.push(Route.Settings(SettingsPage.Logs)) })
        }
    }
}

/** A new GitHub issue, prefilled with what we always ask for (iOS AboutView.bugReport). */
private fun bugReport(firmware: String?): String {
    val body = "**What happened**\n\n\n**What you expected**\n\n\n**Steps**\n1.\n\n" +
        "Manina AI Android $version · board ${firmware ?: "not connected"} · Android ${Build.VERSION.RELEASE} · ${Build.MANUFACTURER} ${Build.MODEL}\n" +
        "(Attach the zip from Settings › About › Logs › Export all logs.)"
    return "${Links.PROJECT}/issues/new?labels=bug&body=${Uri.encode(body)}"
}

/** A link with a brand-like mark on a neutral tile (iOS CommunityRow). */
@Composable
private fun CommunityRow(title: String, icon: androidx.compose.ui.graphics.vector.ImageVector, detail: String?, first: Boolean = false, onClick: () -> Unit) =
    ListRow(onClick, first) {
        Box(Modifier.size(29.dp).clip(RoundedCornerShape(7.dp)).background(p.fill), contentAlignment = Alignment.Center) {
            Icon(icon, null, tint = p.ink, modifier = Modifier.size(20.dp))
        }
        Text(title, style = Type.body, color = p.ink, modifier = Modifier.weight(1f))
        if (detail != null) Text(detail, style = Type.body, color = p.muted)
        Icon(Icons.AutoMirrored.Filled.OpenInNew, null, tint = p.tertiary, modifier = Modifier.size(16.dp))
    }

@Composable
fun AcknowledgementsScreen(vm: AppViewModel) {
    val items = listOf(
        Triple("Manina AI", "MIT", stringResource(R.string.s_ack_app)),
        Triple("UxPlay", "GPL-3.0", stringResource(R.string.s_ack_uxplay)),
        Triple("Arduino-ESP32 / ESP-IDF", "LGPL-2.1 / Apache-2.0", stringResource(R.string.s_ack_esp)),
        Triple("NimBLE", "Apache-2.0", stringResource(R.string.s_ack_nimble)),
        Triple("TinyUSB", "MIT", stringResource(R.string.s_ack_tinyusb)),
        Triple("AndroidX / Jetpack Compose", "Apache-2.0", stringResource(R.string.s_ack_androidx)),
        Triple("Kotlin / kotlinx.coroutines", "Apache-2.0", stringResource(R.string.s_ack_kotlin)),
    )
    SubPage(stringResource(R.string.s_acknowledgements), vm::pop, back = stringResource(R.string.about)) {
        Section {
            items.forEachIndexed { i, (name, license, note) ->
                ListRow(first = i == 0) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Space.xs)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(name, style = Type.headline, color = p.ink, modifier = Modifier.weight(1f))
                            Text(license, style = Type.caption.copy(fontWeight = FontWeight.SemiBold), color = p.muted)
                        }
                        Text(note, style = Type.subheadline, color = p.muted)
                    }
                }
            }
        }
    }
}

@Composable
fun DisclaimerScreen(vm: AppViewModel) = SubPage(stringResource(R.string.s_disclaimer), vm::pop, back = stringResource(R.string.about)) {
    Column(Modifier.padding(Space.xl), verticalArrangement = Arrangement.spacedBy(Space.l)) {
        AgentFace(Mood.Idle, Modifier.size(width = 64.dp, height = 72.dp))
        Text(stringResource(R.string.s_disclaimer_text), style = Type.body, color = p.ink)
    }
}

/** About › Logs (iOS LogsView): export everything as a zip, and the app's log lines, newest first. */
@Composable
fun LogsScreen(vm: AppViewModel) {
    val context = LocalContext.current
    val app = context.applicationContext as App
    val scope = rememberCoroutineScope()
    var lines by remember { mutableStateOf<List<String>?>(null) }
    var exporting by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(Unit) { lines = withContext(Dispatchers.IO) { DebugLog.lines().asReversed() } }
    Column(Modifier.fillMaxSize().background(p.grouped)) {
        val shareLog: () -> Unit = {
            scope.launch {
                runCatching {
                    val file = withContext(Dispatchers.IO) {
                        java.io.File(context.cacheDir, "share").apply { mkdirs() }.resolve("debug.log")
                            .apply { writeText(DebugLog.lines().joinToString("\n")) }
                    }
                    DebugLog.share(context, file, "text/plain")
                }.onFailure { error = it.message }
            }
        }
        TitleBar(stringResource(R.string.s_logs), stringResource(R.string.about), vm::pop) {
            IconButton(onClick = shareLog) { Icon(Icons.Filled.IosShare, stringResource(R.string.s_share_debug_log), tint = p.accent) }
        }
        LazyColumn(Modifier.weight(1f)) {
            item {
                Section(footer = error ?: stringResource(R.string.s_logs_footer)) {
                    ActionRow(stringResource(R.string.s_export_all), first = true, busy = exporting, icon = Icons.Filled.Archive) {
                        exporting = true
                        error = null
                        scope.launch {
                            runCatching { DebugLog.share(context, exportAllLogs(context, app), "application/zip") }.onFailure { error = it.message }
                            exporting = false
                        }
                    }
                    ActionRow(stringResource(R.string.s_share_debug_log), icon = Icons.Filled.FindInPage, onClick = shareLog)
                }
            }
            val l = lines
            if (l != null && l.isEmpty()) item {
                Text(stringResource(R.string.s_nothing_logged), style = Type.body, color = p.muted, modifier = Modifier.padding(Space.xl))
            }
            items(l.orEmpty()) { line ->
                Text(line, style = TextStyle(fontFamily = FontFamily.Monospace, fontSize = Type.caption.fontSize, lineHeight = Type.caption.lineHeight),
                    color = p.ink, modifier = Modifier.fillMaxWidth().padding(horizontal = Space.l, vertical = 3.dp))
            }
            item { BottomSpace() }
        }
    }
}
