package ai.manina.agent.dealradar

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.content.ContextCompat

/** Foreground keep-alive for the connector's 20 s snapshot loop and BLE button listener. Optional: only runs when enabled. */
class DealRadarService : Service() {
    private lateinit var bridge: DealRadarBridge

    override fun onCreate() {
        super.onCreate()
        bridge = (applicationContext as ai.manina.agent.App).dealRadarBridge
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) { stopSelf(); return START_NOT_STICKY }
        val nm = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= 26) nm?.createNotificationChannel(
            android.app.NotificationChannel(CHANNEL_ID, "DealRadar 连接器", NotificationManager.IMPORTANCE_LOW)
        )
        val open = PendingIntent.getActivity(this, 0,
            Intent().setClassName(this, "ai.manina.agent.MainActivity"), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val b = if (Build.VERSION.SDK_INT >= 26) Notification.Builder(this, CHANNEL_ID) else @Suppress("DEPRECATION") Notification.Builder(this)
        val n = b.setSmallIcon(ai.manina.agent.R.drawable.ic_notification)
            .setContentTitle("DealRadar 货源雷达连接器运行中")
            .setContentText("每 20 秒同步捡漏推送 · 支持系统分享与 ESP32 按键回执")
            .setOngoing(true).setContentIntent(open).build()
        startForeground(1001, n)
        bridge.start()
        return START_STICKY
    }

    override fun onDestroy() { bridge.stop(); super.onDestroy() }
    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        const val CHANNEL_ID = "dealradar_connector_service"
        const val ACTION_STOP = "ai.manina.agent.dealradar.STOP"

        fun start(context: Context) {
            runCatching { ContextCompat.startForegroundService(context, Intent(context, DealRadarService::class.java)) }
        }
        fun stop(context: Context) { context.stopService(Intent(context, DealRadarService::class.java)) }
    }
}
