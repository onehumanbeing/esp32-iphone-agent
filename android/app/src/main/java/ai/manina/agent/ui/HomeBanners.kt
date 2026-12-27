// Above the face on Home (iOS FirmwareBanner in UI/FirmwareViews.swift, AppUpdateBanner in App/AppUpdate.swift):
// an orange capsule while the board runs old firmware (Update opens Settings › Board, where the update runs), or
// when the newest firmware needs a newer app (Update opens the store). The board isn't connected on Home, so this
// uses the version and channel last read from it. Above them, a newer app (update/AppUpdates.kt): Google Play's flexible
// update on the play build, a download link on the website APK; none of it while a task runs.
package ai.manina.agent.ui

import ai.manina.agent.App
import ai.manina.agent.BuildConfig
import ai.manina.agent.R
import ai.manina.agent.api.Links
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Icon
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import ai.manina.agent.update.UpdatePolicy
import ai.manina.agent.update.UpdateState

@Composable
fun UpdateBanners(vm: AppViewModel, busy: Boolean) {
    val app = LocalContext.current.applicationContext as App
    val context = LocalContext.current
    val s by app.firmware.state.collectAsState()
    val target = app.settings.boardTarget.takeIf { vm.boardAddress != null }
    val current = app.settings.boardFirmware
    AppUpdateBanner(app, busy)
    LaunchedEffect(target) { target?.let { app.firmware.check(it, auto = true) } }
    val outdated = s.phase == ai.manina.agent.board.FirmwareUpdater.Phase.Idle && app.firmware.available(target, current)
    if (outdated && !busy) Banner(Icons.Filled.Warning, stringResource(R.string.fw_banner_outdated, current.orEmpty())) {
        vm.push(Route.Settings(SettingsPage.Board))
    }
    if (app.firmware.needsNewerApp(target, current)) Banner(Icons.Filled.Download, stringResource(R.string.fw_banner_needs_app)) {
        openStore(context)
    }
}

/** Checked when Home shows and each time the app comes back; Play's dialog once per launch, between runs only. */
@Composable
private fun AppUpdateBanner(app: App, busy: Boolean) {
    val context = LocalContext.current
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) {} // cancelled: the banner stays
    val u by app.updates.state.collectAsState()
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { app.updates.check() }
    LaunchedEffect(u, busy) {
        if (UpdatePolicy.prompt(u, busy, app.updates.asked)) { app.updates.asked = true; app.updates.prompt(launcher) }
    }
    when (UpdatePolicy.banner(u, busy)) {
        UpdateState.Phase.Available -> Banner(Icons.Filled.Download,
            u.version?.let { stringResource(R.string.app_update_available_version, it) } ?: stringResource(R.string.app_update_available)) {
            app.updates.open(context, launcher)
        }
        UpdateState.Phase.Downloading -> Banner(Icons.Filled.Download, stringResource(R.string.app_update_downloading), action = null, onClick = null)
        UpdateState.Phase.Ready -> Banner(Icons.Filled.Download, stringResource(R.string.app_update_ready), stringResource(R.string.app_update_restart)) {
            app.updates.open(context, launcher)
        }
        else -> Unit
    }
}

@Composable
private fun Banner(icon: ImageVector, text: String, action: String? = stringResource(R.string.update), onClick: (() -> Unit)?) = Row(
    Modifier.padding(horizontal = Space.l).clip(CircleShape).background(p.warning.copy(alpha = 0.15f))
        .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
        .padding(horizontal = Space.m, vertical = Space.s),
    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.s),
) {
    Icon(icon, null, tint = p.warning, modifier = Modifier.size(15.dp))
    Text(text, style = Type.footnote.copy(fontWeight = FontWeight.Medium), color = p.warning, modifier = Modifier.weight(1f, fill = false))
    if (action != null) Text(action, style = Type.footnote.copy(fontWeight = FontWeight.Bold), color = p.warning)
}

/** The Play listing for the Play build; the GitHub releases page for the sideloaded one. */
fun openStore(context: Context) {
    val urls = if (BuildConfig.FLAVOR == "play") listOf("market://details?id=${context.packageName}",
        "https://play.google.com/store/apps/details?id=${context.packageName}") else listOf("${Links.PROJECT}/releases")
    for (url in urls) {
        val ok = runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.isSuccess
        if (ok) return
    }
}
