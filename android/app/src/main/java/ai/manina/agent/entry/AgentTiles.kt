// Quick Settings tiles (iOS Control Center controls): New task, Run last intent, Stop. Android 7+; the oss build
// (Android 6) leaves them disabled through @bool/tiles.
package ai.manina.agent.entry

import ai.manina.agent.service.TaskBus
import ai.manina.agent.service.TaskService
import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import androidx.annotation.RequiresApi
import androidx.core.service.quicksettings.PendingIntentActivityWrapper
import androidx.core.service.quicksettings.TileServiceCompat

@RequiresApi(24)
private fun TileService.openApp(intent: Intent) {
    val action = PendingIntentActivityWrapper(this, 0, intent, PendingIntent.FLAG_UPDATE_CURRENT, false)
    TileServiceCompat.startActivityAndCollapse(this, action)
}

/** Opens the app with the quick task sheet (iOS QuickTaskControl). */
@RequiresApi(24)
class NewTaskTile : TileService() {
    override fun onClick() = openApp(Entries.quick(this))
}

/** Opens the app and asks to start the intent that ran last (iOS RunLastIntentControl); the capture dialog still asks. */
@RequiresApi(24)
class RunLastTile : TileService() {
    override fun onClick() = openApp(Entries.run(this, null))
}

/** Stops the running task (iOS StopAgentControl); greyed out while nothing runs. */
@RequiresApi(24)
class StopTile : TileService() {
    private val running get() = TaskBus.run.value?.status == "running"

    override fun onStartListening() = show()

    override fun onClick() {
        if (running) TaskService.stop(this)
        show()
    }

    private fun show() {
        val tile = qsTile ?: return
        tile.state = if (running) Tile.STATE_ACTIVE else Tile.STATE_UNAVAILABLE
        tile.updateTile()
    }

    companion object {
        /** Asks the system to redraw the tile (a run started or ended). */
        fun refresh(context: Context) {
            if (Build.VERSION.SDK_INT >= 24) TileService.requestListeningState(context, ComponentName(context, StopTile::class.java))
        }
    }
}
