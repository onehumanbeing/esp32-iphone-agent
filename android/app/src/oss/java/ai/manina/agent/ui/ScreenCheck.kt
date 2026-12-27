// Settings › Keyboard › Screen check (GitHub build only; the Play build's twin shows nothing): what the read-only
// accessibility service reads (probe/ScreenCheckService.kt), a disclosure the person agrees to first, then Android's
// accessibility settings where they switch it on.
package ai.manina.agent.ui

import ai.manina.agent.R
import ai.manina.agent.probe.ScreenProbe
import android.content.Intent
import android.provider.Settings
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner

@Composable
fun ScreenCheckSection() {
    val context = LocalContext.current
    var resumed by remember { mutableIntStateOf(0) }
    val owner = LocalLifecycleOwner.current
    DisposableEffect(owner) {
        val observer = LifecycleEventObserver { _, e -> if (e == Lifecycle.Event.ON_RESUME) resumed++ }
        owner.lifecycle.addObserver(observer)
        onDispose { owner.lifecycle.removeObserver(observer) }
    }
    val on = remember(resumed) { ScreenProbe.source != null }
    var asking by remember { mutableStateOf(false) }
    val openAndroid = { context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
    Section(header = stringResource(R.string.sc_title), footer = stringResource(R.string.sc_about)) {
        SettingsRow(stringResource(R.string.sc_service_name), Icons.Filled.Visibility, SettingsColors.Gray,
            stringResource(if (on) R.string.kb_status_on else R.string.kb_status_off), first = true, chevron = false)
        ActionRow(stringResource(if (on) R.string.sc_manage else R.string.sc_turn_on), onClick = { if (on) openAndroid() else asking = true })
    }
    if (asking) AlertDialog(
        onDismissRequest = { asking = false }, containerColor = p.surface, titleContentColor = p.ink, textContentColor = p.muted,
        title = { Text(stringResource(R.string.sc_disclosure_title), style = Type.headline) },
        text = { Text(stringResource(R.string.sc_disclosure), style = Type.subheadline) },
        confirmButton = { TextButton({ asking = false; openAndroid() }) {
            Text(stringResource(R.string.sc_agree), style = Type.body.copy(fontWeight = FontWeight.SemiBold), color = p.accent) } },
        dismissButton = { TextButton({ asking = false }) { Text(stringResource(R.string.cancel), style = Type.body, color = p.accent) } },
    )
}
