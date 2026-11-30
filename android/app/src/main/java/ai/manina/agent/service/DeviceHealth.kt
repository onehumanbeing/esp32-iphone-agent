// The phone's health during a run (ios/IPhoneAgent/Agent/DeviceHealth.swift and AgentLoop.holdForPower): battery
// low and unplugged, Battery Saver, heat, and (Android only) storage almost full. Each tip once a run, as a quiet
// notification; unattended, a very low battery holds the run until the phone is plugged in, and heat slows it down.
package ai.manina.agent.service

import ai.manina.agent.R
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Build
import android.os.PowerManager
import android.os.StatFs
import kotlinx.coroutines.delay

/** [battery] 0-1 (-1: unknown), [thermal] PowerManager's thermal status (0 below Android 10), [freeBytes] -1: unknown. */
data class Health(val battery: Float = -1f, val plugged: Boolean = true, val saver: Boolean = false, val thermal: Int = 0, val freeBytes: Long = -1)

object DeviceHealth {
    enum class Tip { Battery, Saver, Hot, Storage }

    const val WARN_BATTERY = 0.30f
    const val PAUSE_BATTERY = 0.10f
    /** PowerManager.THERMAL_STATUS_SEVERE: iOS's "serious", where the phone slows itself down. */
    const val HOT = 3
    const val THERMAL_PAUSE_MS = 2_000L
    /** Below this a run's frames and results may not be written (a run keeps one ~100 KB frame a step). */
    const val LOW_STORAGE = 500L * 1024 * 1024
    /** How long an unattended run waits for power before it stops (iOS: the unattended recovery limit). */
    const val POWER_WAIT_MS = 2 * 60 * 60 * 1000L

    fun shouldPause(h: Health) = !h.plugged && h.battery >= 0 && h.battery < PAUSE_BATTERY
    fun shouldWarn(h: Health) = !h.plugged && h.battery >= 0 && h.battery < WARN_BATTERY
    fun isHot(h: Health) = h.thermal >= HOT

    /** The tips [h] calls for that weren't [shown] yet this run. */
    fun tips(h: Health, shown: Set<Tip>): List<Tip> = buildList {
        if (shouldWarn(h)) add(Tip.Battery)
        if (h.saver) add(Tip.Saver)
        if (isHot(h)) add(Tip.Hot)
        if (h.freeBytes in 0 until LOW_STORAGE) add(Tip.Storage)
    }.filter { it !in shown }

    fun read(context: Context): Health {
        val battery = runCatching { context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED)) }.getOrNull()
        val level = battery?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = battery?.getIntExtra(BatteryManager.EXTRA_SCALE, -1) ?: -1
        val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
        return Health(
            battery = if (level >= 0 && scale > 0) level / scale.toFloat() else -1f,
            plugged = battery == null || battery.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0,
            saver = pm?.isPowerSaveMode == true,
            thermal = if (Build.VERSION.SDK_INT >= 29) pm?.currentThermalStatus ?: 0 else 0,
            freeBytes = runCatching { StatFs(context.filesDir.path).availableBytes }.getOrDefault(-1L),
        )
    }
}

/** Checks the phone at most every [everyMs] from the run's gate; [notify] shows a tip ([urgent]: the run waits). */
class HealthWatch(
    private val context: Context,
    private val unattended: Boolean,
    private val notify: (text: String, urgent: Boolean) -> Unit,
    private val clear: () -> Unit,
    private val everyMs: Long = 15_000L,
) {
    private val shown = mutableSetOf<DeviceHealth.Tip>()
    private var readAt = 0L
    private var last = Health()

    /** True when it held the run (for power): the screen may have changed meanwhile. */
    suspend fun gate(): Boolean {
        val now = System.currentTimeMillis()
        if (now - readAt >= everyMs) {
            readAt = now
            last = DeviceHealth.read(context)
            for (tip in DeviceHealth.tips(last, shown)) { shown += tip; notify(text(tip, last), false) }
        }
        if (!unattended) return false
        if (DeviceHealth.isHot(last)) delay(DeviceHealth.THERMAL_PAUSE_MS) // a short pause lets it cool (iOS)
        if (!DeviceHealth.shouldPause(last)) return false
        notify(context.getString(R.string.health_battery_wait), true)
        val deadline = now + DeviceHealth.POWER_WAIT_MS
        while (DeviceHealth.shouldPause(last)) {
            if (System.currentTimeMillis() >= deadline) throw IllegalStateException(context.getString(R.string.health_battery_stayed))
            delay(5_000)
            last = DeviceHealth.read(context)
        }
        clear()
        return true
    }

    private fun text(tip: DeviceHealth.Tip, h: Health): String = when (tip) {
        DeviceHealth.Tip.Battery -> context.getString(R.string.health_battery_low)
        DeviceHealth.Tip.Saver -> context.getString(R.string.health_saver)
        DeviceHealth.Tip.Hot -> context.getString(R.string.health_hot)
        DeviceHealth.Tip.Storage -> context.getString(R.string.health_storage, android.text.format.Formatter.formatShortFileSize(context, h.freeBytes))
    }
}
