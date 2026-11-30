// The Android side of the entry points: the intents that open MainActivity, the finished notification's tap target,
// and the launcher's long-press shortcuts (iOS App Shortcuts: New Task, then the top saved intents).
package ai.manina.agent.entry

import ai.manina.agent.App
import ai.manina.agent.MainActivity
import ai.manina.agent.R
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat
import java.util.concurrent.Executors

object Entries {
    /** One background thread for shortcut and widget refreshes, so they land in order and off the main thread. */
    internal val worker = Executors.newSingleThreadExecutor()

    private fun main(context: Context, action: String) =
        Intent(context, MainActivity::class.java).setAction(action).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    fun quick(context: Context) = main(context, Entry.ACTION_QUICK)

    /** [intentId] null: the intent that ran last. */
    fun run(context: Context, intentId: String?) =
        main(context, Entry.ACTION_RUN).apply { intentId?.let { putExtra(Entry.EXTRA_INTENT_ID, it) } }

    /** Opens the run's review (manina://run/<id>): the finished notification's tap target. */
    fun reviewIntent(context: Context, runId: String): PendingIntent {
        val i = Intent(Intent.ACTION_VIEW, Uri.parse(Entry.reviewLink(runId)), context, MainActivity::class.java)
        return PendingIntent.getActivity(context, runId.hashCode(), i, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    }

    /** New task, then the three most run saved intents. Called when the app goes to the background. */
    fun retryIntent(context: Context, runId: String) = runAction(context, Entry.ACTION_RETRY, runId, 1)

    fun continueIntent(context: Context, runId: String) = runAction(context, Entry.ACTION_CONTINUE, runId, 2)

    private fun runAction(context: Context, action: String, runId: String, code: Int): PendingIntent =
        PendingIntent.getActivity(context, runId.hashCode() * 4 + code, main(context, action).putExtra(Entry.EXTRA_RUN_ID, runId),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)

    fun refreshShortcuts(context: Context) {
        val app = context.applicationContext as App
        worker.execute {
            val picks = Entry.ranked(app.intents.list(), app.realRuns.list().map { it.goal }).take(3)
            val icon = IconCompat.createWithResource(app, R.mipmap.ic_launcher)
            val label = app.getString(R.string.entry_new_task)
            val shortcuts = listOf(
                ShortcutInfoCompat.Builder(app, "new_task").setShortLabel(label).setLongLabel(label).setIcon(icon)
                    .setIntent(quick(app)).setRank(0).build(),
            ) + picks.mapIndexed { n, i ->
                ShortcutInfoCompat.Builder(app, "intent_${i.id}").setShortLabel(i.name.ifBlank { i.prompt }).setLongLabel(i.prompt.ifBlank { i.name })
                    .setIcon(icon).setIntent(run(app, i.id)).setRank(n + 1).build()
            }
            // The launcher rate-limits updates from apps in the background; the next refresh catches up.
            runCatching { ShortcutManagerCompat.setDynamicShortcuts(app, shortcuts) }
        }
    }
}
