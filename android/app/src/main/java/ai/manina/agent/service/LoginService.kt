package ai.manina.agent.service

import ai.manina.agent.MainActivity
import ai.manina.agent.R
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder

/**
 * A visible notice while a sign-in waits for the browser (api/LoginWait.kt), website build only (declared in
 * src/oss): it keeps the app's process, and with it the 127.0.0.1 server the page posts to, alive while the person
 * is in the browser. Phones that end background apps (Xiaomi and others) otherwise end it, and Allow then reaches
 * nothing. It stops when the sign-in ends (the callback, Cancel, or a day), or when Android 15+ ends a data-sync
 * service's time ([onTimeout]); the server keeps listening while the app lives.
 */
class LoginService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (Build.VERSION.SDK_INT >= 26) getSystemService(NotificationManager::class.java)
            .createNotificationChannel(NotificationChannel(RunNotices.CHANNEL, getString(R.string.notif_channel), NotificationManager.IMPORTANCE_LOW))
        val open = PendingIntent.getActivity(this, 11, Intent(this, MainActivity::class.java), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val n = RunNotices.builder(this, RunNotices.CHANNEL).setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(getString(R.string.signing_in)).setContentText(getString(R.string.signing_in_notice))
            .setContentIntent(open).setOngoing(true).build()
        if (Build.VERSION.SDK_INT >= 29) startForeground(ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC) else startForeground(ID, n)
        return START_NOT_STICKY
    }

    /** Android 15+: a data-sync service has 6 hours a day; past them it must stop, or the system ends the app. */
    override fun onTimeout(startId: Int, fgsType: Int) = stopSelf()

    companion object {
        private const val ID = 31

        /** On while a sign-in waits, off otherwise; a start the system refuses (the app in the background) only loses the notice. */
        fun set(context: Context, on: Boolean) {
            val i = Intent(context, LoginService::class.java)
            runCatching {
                if (!on) context.stopService(i)
                else if (Build.VERSION.SDK_INT >= 26) context.startForegroundService(i) else context.startService(i)
            }
        }
    }
}
