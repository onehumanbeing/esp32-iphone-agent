// The notifications after and beside a run (ios/IPhoneAgent/Services/Notifier.swift): the finished one with Review,
// Retry or Continue and, on a done run, Wrong (iOS's Live Activity verdict); the phone health tips. Phones that fold
// the buttons (MIUI, old Android) still open the run's review on a tap of the body.
package ai.manina.agent.service

import ai.manina.agent.App
import ai.manina.agent.MainActivity
import ai.manina.agent.R
import ai.manina.agent.entry.Entries
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build

object RunNotices {
    const val CHANNEL = "task"
    const val CHANNEL_GUIDE = "guide"
    const val ID_FINISHED = 2
    const val ID_HEALTH = 3
    private const val FLAGS = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE

    fun builder(context: Context, channel: String): Notification.Builder =
        if (Build.VERSION.SDK_INT >= 26) Notification.Builder(context, channel) else @Suppress("DEPRECATION") Notification.Builder(context)

    /**
     * A finished run: [title] and [detail] (what happened and what to do next). Done: Continue, Review, Wrong
     * (left out once [markedWrong]); not done: Retry, Continue, Review.
     */
    fun finished(context: Context, runId: String, done: Boolean, title: String, detail: String, markedWrong: Boolean = false): Notification {
        val review = Entries.reviewIntent(context, runId)
        val b = builder(context, CHANNEL).setSmallIcon(R.drawable.ic_notification).setContentTitle(title).setContentText(detail)
            .setStyle(Notification.BigTextStyle().bigText(detail)).setContentIntent(review).setAutoCancel(true)
        @Suppress("DEPRECATION")
        fun add(label: Int, intent: PendingIntent) { b.addAction(0, context.getString(label), intent) }
        if (!done) add(R.string.notif_retry, Entries.retryIntent(context, runId))
        add(R.string.help_continue, Entries.continueIntent(context, runId))
        add(R.string.notif_review, review)
        if (done && !markedWrong) {
            val wrong = Intent(context, RunActionReceiver::class.java).setAction(RunActionReceiver.ACTION_WRONG).putExtra(RunActionReceiver.EXTRA_RUN, runId)
            add(R.string.ri_wrong, PendingIntent.getBroadcast(context, runId.hashCode(), wrong, FLAGS))
        }
        return b.build()
    }

    /** A phone health tip; [urgent]: the run waits for the person (heads-up, as iOS's time-sensitive power notice). */
    fun health(context: Context, text: String, urgent: Boolean): Notification {
        val open = PendingIntent.getActivity(context, 0, Intent(context, MainActivity::class.java), FLAGS)
        val b = builder(context, if (urgent) CHANNEL_GUIDE else CHANNEL).setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(context.getString(R.string.health_title)).setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text)).setContentIntent(open).setAutoCancel(true)
        @Suppress("DEPRECATION")
        if (urgent && Build.VERSION.SDK_INT < 26) b.setPriority(Notification.PRIORITY_HIGH)
        return b.build()
    }

    fun cancel(context: Context, id: Int) { context.getSystemService(NotificationManager::class.java)?.cancel(id) }
}

/** Wrong on the finished notification (iOS RunVerdictIntent): what was learned from the run is undone, nothing opens. */
class RunActionReceiver : BroadcastReceiver() {
    companion object {
        const val ACTION_WRONG = "ai.manina.agent.RUN_WRONG"
        const val EXTRA_RUN = "run"
    }

    override fun onReceive(context: Context, intent: Intent) {
        val runId = intent.getStringExtra(EXTRA_RUN) ?: return
        if (intent.action != ACTION_WRONG) return
        val app = context.applicationContext as App
        val pending = goAsync()
        Entries.worker.execute {
            try {
                AfterRun.wrong(app, runId)
                val run = app.runs.get(runId) ?: return@execute
                app.getSystemService(NotificationManager::class.java)?.notify(RunNotices.ID_FINISHED, RunNotices.finished(app, runId, true,
                    app.getString(R.string.notif_done), app.getString(R.string.notif_marked_wrong) + "\n" + run.goal, markedWrong = true))
            } finally {
                pending.finish()
            }
        }
    }
}
