// The recording's foreground service (Record me doing it, record/DemoRecorder.kt): runs only while the person records,
// with a persistent notification and Stop / Cancel. Holds the screen-capture token granted for this recording (never
// reused, like a run's); the service type is the run's own mediaProjection. Capture stopping (lock screen, the
// status-bar chip) ends the recording and keeps what it has for retry.
package ai.manina.agent.service

import ai.manina.agent.App
import ai.manina.agent.MainActivity
import ai.manina.agent.R
import ai.manina.agent.capture.ScreenCapture
import ai.manina.agent.entry.Entries
import ai.manina.agent.record.DemoRecorder
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.IBinder
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

class RecordService : Service() {
    companion object {
        private const val ID = 3
        const val ACTION_STOP = "ai.manina.agent.REC_STOP"
        const val ACTION_CANCEL = "ai.manina.agent.REC_CANCEL"
        private const val EXTRA_CODE = "result_code"
        private const val EXTRA_DATA = "result_data"

        fun start(context: Context, code: Int, data: Intent) {
            val i = Intent(context, RecordService::class.java).putExtra(EXTRA_CODE, code).putExtra(EXTRA_DATA, data)
            if (Build.VERSION.SDK_INT >= 26) context.startForegroundService(i) else context.startService(i)
        }

        fun stop(context: Context) { context.startService(Intent(context, RecordService::class.java).setAction(ACTION_STOP)) }
        fun cancel(context: Context) { context.startService(Intent(context, RecordService::class.java).setAction(ACTION_CANCEL)) }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var job: Job? = null
    @Volatile private var cancelled = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> { job?.cancel() ?: stopSelf(); return START_NOT_STICKY }
            ACTION_CANCEL -> { cancelled = true; job?.cancel() ?: stopSelf(); return START_NOT_STICKY }
        }
        @Suppress("DEPRECATION")
        val data = intent?.getParcelableExtra<Intent>(EXTRA_DATA)
        if (data == null || job != null) return START_NOT_STICKY
        ShareService.stop(this, ShareService.BUSY_TASK)
        RecordNotice.channel(this)
        val n = notification(getString(R.string.rec_go_home))
        if (Build.VERSION.SDK_INT >= 29) startForeground(ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION) else startForeground(ID, n)
        val code = intent.getIntExtra(EXTRA_CODE, 0)
        job = scope.launch { record(code, data) }
        return START_NOT_STICKY
    }

    private suspend fun record(code: Int, data: Intent) {
        val app = application as App
        val projection = (getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager).getMediaProjection(code, data)
        val capture = projection?.let { ScreenCapture(this, it) }
        val dir = DemoRecorder.begin(app)
        var error: String? = null
        try {
            if (capture == null) throw IllegalStateException("screen capture wasn't allowed")
            capture.onStop = { error = getString(R.string.rec_capture_stopped); job?.cancel() }
            capture.start()
            DemoRecorder.capture(capture, dir) { k -> notify(resources.getQuantityString(R.plurals.rec_screens_n, k, k)) }
        } catch (e: Exception) {
            if (e !is CancellationException) { Log.w("Manina", "recording failed", e); error = e.message ?: e.toString() }
        } finally {
            capture?.stop()
            DemoRecorder.finished(app, dir, cancelled, error)
            job = null
            @Suppress("DEPRECATION") stopForeground(true)
            stopSelf()
        }
    }

    private fun notify(text: String) = getSystemService(NotificationManager::class.java)?.notify(ID, notification(text))

    private fun notification(text: String): Notification {
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), flags)
        fun action(code: Int, a: String) = PendingIntent.getService(this, code, Intent(this, RecordService::class.java).setAction(a), flags)
        return RecordNotice.builder(this).setContentTitle(getString(R.string.rec_notif_title)).setContentText(text)
            .setContentIntent(open).setOngoing(true).setOnlyAlertOnce(true)
            .apply {
                @Suppress("DEPRECATION") addAction(0, getString(R.string.rec_stop), action(10, ACTION_STOP))
                @Suppress("DEPRECATION") addAction(0, getString(R.string.cancel), action(11, ACTION_CANCEL))
            }.build()
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }
}

/** The recording's notifications: in progress (RecordService) and the draft ready to review. */
object RecordNotice {
    private const val CHANNEL = "task"
    private const val ID_READY = 4

    fun channel(context: Context) {
        if (Build.VERSION.SDK_INT < 26) return
        context.getSystemService(NotificationManager::class.java)
            .createNotificationChannel(NotificationChannel(CHANNEL, context.getString(R.string.notif_channel), NotificationManager.IMPORTANCE_LOW))
    }

    fun builder(context: Context): Notification.Builder =
        (if (Build.VERSION.SDK_INT >= 26) Notification.Builder(context, CHANNEL) else @Suppress("DEPRECATION") Notification.Builder(context))
            .setSmallIcon(R.drawable.ic_notification)

    fun draftReady(context: Context, runId: String, steps: Int) {
        channel(context)
        val n = builder(context).setContentTitle(context.getString(R.string.rec_draft_ready))
            .setContentText(context.resources.getQuantityString(R.plurals.rec_draft_body, steps, steps))
            .setContentIntent(Entries.reviewIntent(context, runId)).setAutoCancel(true).build()
        context.getSystemService(NotificationManager::class.java)?.notify(ID_READY, n)
    }
}
