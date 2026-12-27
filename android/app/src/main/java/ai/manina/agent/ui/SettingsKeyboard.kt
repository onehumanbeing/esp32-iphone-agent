// Settings › Keyboard: what the Manina keyboard does (keyboard/ManinaIme.kt), whether it is on in Android, the way to
// Android's keyboard settings, and a switch to stop using it without turning it off there. iOS: Settings › Keyboard.
package ai.manina.agent.ui

import ai.manina.agent.App
import ai.manina.agent.R
import ai.manina.agent.keyboard.ManinaKeyboard
import android.content.Intent
import android.provider.Settings
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Keyboard
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner

/** Whether the Manina keyboard is on in Android, read again each time the app comes back to the front. */
@Composable
fun rememberKeyboardInstalled(): Boolean {
    val context = LocalContext.current
    var resumed by remember { mutableIntStateOf(0) }
    val owner = LocalLifecycleOwner.current
    DisposableEffect(owner) {
        val observer = LifecycleEventObserver { _, e -> if (e == Lifecycle.Event.ON_RESUME) resumed++ }
        owner.lifecycle.addObserver(observer)
        onDispose { owner.lifecycle.removeObserver(observer) }
    }
    return remember(resumed) { ManinaKeyboard(context).installed() }
}

/** The row on the Settings tab. */
@Composable
fun KeyboardRow(vm: AppViewModel) {
    val installed = rememberKeyboardInstalled()
    val on = installed && (LocalContext.current.applicationContext as App).settings.maninaKeyboard
    SettingsRow(stringResource(R.string.kb_title), Icons.Filled.Keyboard, SettingsColors.Gray,
        stringResource(if (on) R.string.kb_value_on else R.string.kb_value_off),
        onClick = { vm.push(Route.Settings(SettingsPage.Keyboard)) })
}

@Composable
fun KeyboardSettingsScreen(vm: AppViewModel) {
    val context = LocalContext.current
    val settings = (context.applicationContext as App).settings
    val installed = rememberKeyboardInstalled()
    var use by remember { mutableStateOf(settings.maninaKeyboard) }
    val openAndroid = { context.startActivity(Intent(Settings.ACTION_INPUT_METHOD_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
    SubPage(stringResource(R.string.kb_title), vm::pop) {
        Text(stringResource(R.string.kb_about), style = Type.body, color = p.ink,
            modifier = Modifier.padding(horizontal = Space.xl, vertical = Space.l))
        Section(footer = if (installed) null else stringResource(R.string.kb_how)) {
            SettingsRow(stringResource(R.string.kb_name), Icons.Filled.Keyboard, SettingsColors.Gray,
                stringResource(if (installed) R.string.kb_status_on else R.string.kb_status_off), first = true, chevron = false)
            ActionRow(stringResource(if (installed) R.string.kb_manage else R.string.kb_turn_on), onClick = openAndroid)
        }
        if (installed) Section(footer = stringResource(R.string.kb_off_footer)) {
            ToggleRow(stringResource(R.string.kb_use), Icons.Filled.Keyboard, SettingsColors.Green, use,
                { use = it; settings.maninaKeyboard = it }, first = true)
        } else Text(stringResource(R.string.kb_off_footer), style = Type.footnote, color = p.muted,
            modifier = Modifier.padding(horizontal = Space.xl))
        ScreenCheckSection()
        UsageAccessSection()
    }
}

/** Usage access (run/ForegroundApp.kt): optional; lets a task confirm from Android that an app it opened came up. */
@Composable
private fun UsageAccessSection() {
    val context = LocalContext.current
    var resumed by remember { mutableIntStateOf(0) }
    val owner = LocalLifecycleOwner.current
    DisposableEffect(owner) {
        val observer = LifecycleEventObserver { _, e -> if (e == Lifecycle.Event.ON_RESUME) resumed++ }
        owner.lifecycle.addObserver(observer)
        onDispose { owner.lifecycle.removeObserver(observer) }
    }
    val on = remember(resumed) { ai.manina.agent.run.ForegroundApp.granted(context) }
    Section(header = stringResource(R.string.ua_title), footer = stringResource(R.string.ua_about)) {
        SettingsRow(stringResource(R.string.ua_name), Icons.Filled.Keyboard, SettingsColors.Gray,
            stringResource(if (on) R.string.kb_value_on else R.string.kb_value_off), first = true, chevron = false)
        ActionRow(stringResource(if (on) R.string.ua_manage else R.string.ua_turn_on),
            onClick = { ai.manina.agent.run.ForegroundApp.openSettings(context) })
    }
}
