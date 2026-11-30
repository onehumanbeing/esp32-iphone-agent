// The home-screen widget (iOS AgentStatusWidget): needs setup / ready with the last run / running at step N, with
// New task and, while a run goes, Stop. Plain RemoteViews; redrawn by update(), which also refreshes the Stop tile.
package ai.manina.agent.entry

import ai.manina.agent.App
import ai.manina.agent.MainActivity
import ai.manina.agent.R
import ai.manina.agent.service.TaskBus
import ai.manina.agent.service.TaskService
import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.view.View
import android.widget.RemoteViews

class AgentWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) = update(context, force = true)

    companion object {
        @Volatile private var shown: WidgetState? = null

        /** Cheap to call on every run change: draws only when there is a widget and what it shows changed. */
        fun update(context: Context, force: Boolean = false) {
            val app = context.applicationContext as App
            // StopTile is a TileService (API 24): on Android 6 touching the class at all fails to load it.
            if (android.os.Build.VERSION.SDK_INT >= 24) StopTile.refresh(app)
            val manager = AppWidgetManager.getInstance(app) ?: return
            val ids = manager.getAppWidgetIds(ComponentName(app, AgentWidget::class.java))
            if (ids.isEmpty()) return
            Entries.worker.execute {
                val current = TaskBus.run.value.takeUnless { app.demo } // the demo stays in the app
                val last = if (current == null) app.realRuns.list().firstOrNull() else null
                val state = WidgetState.of(app.auth.credentials() != null, current, last?.status, last?.goal)
                if (!force && state == shown) return@execute
                shown = state
                manager.updateAppWidget(ids, views(app, state))
            }
        }

        private fun views(context: Context, s: WidgetState): RemoteViews {
            val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            val running = s.kind == WidgetState.Kind.Running
            val status = when (s.kind) {
                WidgetState.Kind.Setup -> context.getString(R.string.entry_needs_setup)
                WidgetState.Kind.Running -> context.getString(R.string.entry_running_step, s.step)
                WidgetState.Kind.Ready -> context.getString(R.string.entry_ready)
            }
            val detail = when {
                running -> s.goal
                s.lastOk != null -> context.getString(if (s.lastOk) R.string.entry_last_done else R.string.entry_last_not_finished, s.goal)
                else -> ""
            }
            return RemoteViews(context.packageName, R.layout.agent_widget).apply {
                setTextViewText(R.id.widget_status, status)
                setTextViewText(R.id.widget_detail, detail)
                setViewVisibility(R.id.widget_detail, if (detail.isEmpty()) View.GONE else View.VISIBLE)
                setViewVisibility(R.id.widget_stop, if (running) View.VISIBLE else View.GONE)
                val open = PendingIntent.getActivity(context, 10, Intent(context, MainActivity::class.java), flags)
                setOnClickPendingIntent(R.id.widget_root, open)
                setOnClickPendingIntent(R.id.widget_new, PendingIntent.getActivity(context, 11, Entries.quick(context), flags))
                val stop = Intent(context, TaskService::class.java).setAction(TaskService.ACTION_STOP)
                setOnClickPendingIntent(R.id.widget_stop, PendingIntent.getService(context, 12, stop, flags))
            }
        }
    }
}
