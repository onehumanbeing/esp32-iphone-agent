// The Play build's updates: Google Play in-app updates, flexible only. Play's dialog comes up once per launch on Home
// (UpdatePolicy.prompt), the download runs in the background, and the app restarts into it only when the banner is
// tapped between runs. No server sets a minimum version, so there is no immediate (blocking) update. The oss build's
// twin is src/oss/.../StoreUpdates.kt (GitHub releases).
package ai.manina.agent.update

import android.content.Context
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.IntentSenderRequest
import androidx.core.content.ContextCompat
import com.google.android.play.core.appupdate.AppUpdateInfo
import com.google.android.play.core.appupdate.AppUpdateManager
import com.google.android.play.core.appupdate.AppUpdateManagerFactory
import com.google.android.play.core.appupdate.AppUpdateOptions
import com.google.android.play.core.install.InstallStateUpdatedListener
import com.google.android.play.core.install.model.AppUpdateType
import com.google.android.play.core.install.model.InstallStatus
import com.google.android.play.core.install.model.UpdateAvailability
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.Executor

object StoreUpdates {
    @Suppress("UNUSED_PARAMETER")
    fun create(context: Context, scope: CoroutineScope): AppUpdates =
        PlayUpdates(AppUpdateManagerFactory.create(context.applicationContext), ContextCompat.getMainExecutor(context))
}

/** [main] runs Play's answers (the main thread; tests run them in place). */
class PlayUpdates(private val manager: AppUpdateManager, private val main: Executor) : AppUpdates {
    private val _state = MutableStateFlow(UpdateState())
    override val state: StateFlow<UpdateState> = _state.asStateFlow()
    override var asked = false

    init {
        manager.registerListener(InstallStateUpdatedListener { s ->
            _state.value = when (s.installStatus()) {
                InstallStatus.DOWNLOADED -> UpdateState(UpdateState.Phase.Ready)
                InstallStatus.PENDING, InstallStatus.DOWNLOADING -> UpdateState(UpdateState.Phase.Downloading)
                InstallStatus.CANCELED, InstallStatus.FAILED -> UpdateState(UpdateState.Phase.Available, promptable = true)
                else -> _state.value
            }
        })
    }

    /** Play's answer; a phone without Play, or an app not installed from it, fails here and stays without a banner. */
    override fun check() {
        manager.appUpdateInfo.addOnSuccessListener(main) { _state.value = stateOf(it) }
    }

    /** A fresh AppUpdateInfo each time: Play starts a flow only once per info. */
    override fun prompt(launcher: ActivityResultLauncher<IntentSenderRequest>) {
        manager.appUpdateInfo.addOnSuccessListener(main) { info ->
            _state.value = stateOf(info)
            if (state.value.promptable) manager.startUpdateFlowForResult(info, launcher, AppUpdateOptions.newBuilder(AppUpdateType.FLEXIBLE).build())
        }
    }

    override fun open(context: Context, launcher: ActivityResultLauncher<IntentSenderRequest>) {
        when (state.value.phase) {
            UpdateState.Phase.Available -> prompt(launcher)
            UpdateState.Phase.Ready -> manager.completeUpdate() // Play installs it and starts the app again
            else -> Unit
        }
    }

    companion object {
        fun stateOf(info: AppUpdateInfo): UpdateState = when {
            info.installStatus() == InstallStatus.DOWNLOADED -> UpdateState(UpdateState.Phase.Ready)
            info.installStatus() == InstallStatus.DOWNLOADING || info.installStatus() == InstallStatus.PENDING ->
                UpdateState(UpdateState.Phase.Downloading)
            info.updateAvailability() == UpdateAvailability.UPDATE_AVAILABLE && info.isUpdateTypeAllowed(AppUpdateType.FLEXIBLE) ->
                UpdateState(UpdateState.Phase.Available, promptable = true)
            else -> UpdateState()
        }
    }
}
