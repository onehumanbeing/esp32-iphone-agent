// "Share screen with the computer" (Settings › Board): the foreground service that lets the esp32agent CLI see this
// phone, the way it sees an iPhone through AirPlay. Runs only after the person starts it and accepts Android's capture
// dialog (a fresh token every time), with a persistent notification and Stop. It makes a new key, serves frames on a
// LAN port (share/ShareServer.kt) and leaves the offer, address and key, on the board for a paired CLI to read
// (`heard manina-screen/1 …`, docs/cli-protocol.md "Android screen"): only a computer paired with the board gets in.
// The app wins: a task or a recording stops the sharing first, and the CLI is told the app is busy.
package ai.manina.agent.service

import ai.manina.agent.App
import ai.manina.agent.MainActivity
import ai.manina.agent.R
import ai.manina.agent.board.BoardPicker
import ai.manina.agent.board.PointerModes
import ai.manina.agent.capture.ScreenCapture
import ai.manina.agent.share.FrameSource
import ai.manina.agent.share.ScreenProto
import ai.manina.agent.share.ShareServer
import ai.manina.agent.share.lanAddresses
import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.IBinder
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.io.ByteArrayOutputStream

/** What Settings shows: sharing or not, a computer watching, and why the last try failed. */
data class ShareState(val sharing: Boolean = false, val watching: Boolean = false, val note: String? = null)

object ShareBus {
    val state = MutableStateFlow(ShareState())
}

class ShareService : Service() {
    companion object {
        private const val ID = 6 // 1 run, 2 finished, 3 health/recording, 4 draft, 5 Jev
        const val ACTION_STOP = "ai.manina.agent.SHARE_STOP"
        private const val EXTRA_CODE = "result_code"
        private const val EXTRA_DATA = "result_data"
        private const val EXTRA_REASON = "reason"
        /** What the CLI is told when the app takes the phone back (a task, a recording). */
        const val BUSY_TASK = "busy: the Manina app is running a task on the phone"
        /** The board keeps `heard` lines 60 s: the offer is left again before it goes, while no computer is connected. */
        private const val OFFER_EVERY_MS = 40_000L

        fun start(context: Context, code: Int, data: Intent) {
            val i = Intent(context, ShareService::class.java).putExtra(EXTRA_CODE, code).putExtra(EXTRA_DATA, data)
            if (Build.VERSION.SDK_INT >= 26) context.startForegroundService(i) else context.startService(i)
        }

        /** Stops sharing; [reason] is what the CLI is told. Does nothing when it isn't running. */
        fun stop(context: Context, reason: String = "sharing stopped on the phone") {
            if (!ShareBus.state.value.sharing) return
            context.startService(Intent(context, ShareService::class.java).setAction(ACTION_STOP).putExtra(EXTRA_REASON, reason))
        }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var capture: ScreenCapture? = null
    private var server: ShareServer? = null
    private var offers: Job? = null
    @Volatile private var clientLeft = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            finish(intent.getStringExtra(EXTRA_REASON) ?: "sharing stopped on the phone", null)
            return START_NOT_STICKY
        }
        @Suppress("DEPRECATION")
        val data = intent?.getParcelableExtra<Intent>(EXTRA_DATA)
        if (data == null || server != null) return START_NOT_STICKY
        RecordNotice.channel(this)
        val n = notification(getString(R.string.cli_share_waiting))
        if (Build.VERSION.SDK_INT >= 29) startForeground(ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION) else startForeground(ID, n)
        if (taskRunning()) { finish(BUSY_TASK, getString(R.string.cli_share_task)); return START_NOT_STICKY }
        try {
            begin(intent.getIntExtra(EXTRA_CODE, 0), data)
        } catch (e: Exception) {
            Log.w("Manina", "share: couldn't start", e)
            finish("sharing stopped on the phone", e.message ?: e.toString())
        }
        return START_NOT_STICKY
    }

    private fun begin(code: Int, data: Intent) {
        val app = application as App
        val projection = (getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager).getMediaProjection(code, data)
            ?: throw IllegalStateException(getString(R.string.cli_share_denied))
        val cap = ScreenCapture(this, projection).also { capture = it }
        cap.onStop = { finish("sharing stopped on the phone", null) } // the status-bar chip, the lock screen
        cap.start()
        val key = ScreenProto.newKey()
        val pointer = PointerModes.detect(app, app.store.get("board_name"))
        val srv = ShareServer(key, source(cap), status = {
            val frame = cap.rotatedBitmap()
            val b = frame?.first
            JSONObject().put("w", b?.width ?: 0).put("h", b?.height ?: 0).put("rot", frame?.second ?: 0).put("pointer", pointer).toString()
        }, onClient = { on ->
            if (!on) clientLeft = true
            ShareBus.state.value = ShareBus.state.value.copy(watching = on)
            notify(getString(if (on) R.string.cli_share_watching else R.string.cli_share_waiting))
        })
        server = srv
        srv.start()
        ShareBus.state.value = ShareState(sharing = true)
        offers = scope.launch { offerLoop(app, srv, key) }
    }

    private fun source(cap: ScreenCapture) = object : FrameSource {
        override val count get() = cap.frameCount
        override fun jpeg(): Pair<ByteArray, Int>? {
            val (b, rotation) = cap.rotatedBitmap() ?: return null
            val out = ByteArrayOutputStream()
            b.compress(Bitmap.CompressFormat.JPEG, 80, out)
            return out.toByteArray() to rotation
        }
    }

    /** Leaves the offer on the board now, again before it expires, and as soon as a computer left. */
    private suspend fun offerLoop(app: App, srv: ShareServer, key: ByteArray) {
        var last = 0L
        while (true) {
            val due = !srv.connected && (clientLeft || System.currentTimeMillis() - last >= OFFER_EVERY_MS)
            if (due) {
                clientLeft = false
                last = System.currentTimeMillis()
                val note = postOffer(app, ScreenProto.offerLine(lanAddresses(srv.port), key))
                ShareBus.state.value = ShareBus.state.value.copy(note = note)
            }
            delay(1_000)
        }
    }

    /** One `heard` line to the board over the app's link (opened and closed here unless something else holds it). */
    private suspend fun postOffer(app: App, line: String): String? {
        if (!line.contains(':')) return getString(R.string.cli_share_no_wifi)
        val device = app.store.get("board")?.let { BoardPicker.device(this, it) } ?: return getString(R.string.cli_share_no_board)
        val opened = !app.board.connected
        return try {
            if (opened) app.board.connect(device)
            app.board.ok("heard $line")
            null
        } catch (e: Exception) {
            Log.i("Manina", "share: offer not left on the board (${e.message})")
            getString(R.string.cli_share_board_unreachable)
        } finally {
            if (opened && !taskRunning()) app.board.close()
        }
    }

    private fun finish(reason: String, note: String?) {
        offers?.cancel()
        server?.stop(reason)
        server = null
        capture?.stop()
        capture = null
        ShareBus.state.value = ShareState(note = note)
        @Suppress("DEPRECATION") stopForeground(true)
        stopSelf()
    }

    private fun notify(text: String) =
        getSystemService(android.app.NotificationManager::class.java)?.notify(ID, notification(text))

    private fun notification(text: String): Notification {
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), flags)
        val stop = PendingIntent.getService(this, 20, Intent(this, ShareService::class.java).setAction(ACTION_STOP), flags)
        return RecordNotice.builder(this).setContentTitle(getString(R.string.cli_share_notif_title)).setContentText(text)
            .setContentIntent(open).setOngoing(true).setOnlyAlertOnce(true)
            .apply { @Suppress("DEPRECATION") addAction(0, getString(R.string.cli_share_stop), stop) }.build()
    }

    override fun onDestroy() {
        if (server != null) finish("sharing stopped on the phone", null)
        scope.cancel()
        super.onDestroy()
    }
}

/** A task holds the board and the screen: sharing waits. */
private fun taskRunning() = TaskBus.run.value?.status == "running"
