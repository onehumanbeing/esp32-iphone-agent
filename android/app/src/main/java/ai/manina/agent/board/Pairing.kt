// Pairing inside the app: bond with the board the person picked (the system's companion picker or our scan list),
// then check from the board's status JSON that Android's HID host connected its pointer and keyboard (`hid`).
package ai.manina.agent.board

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject

@SuppressLint("MissingPermission") // callers hold BLUETOOTH_CONNECT
object Pairing {
    /** Bonds if needed. True when bonded; false when the person declined or it timed out (60 s). */
    suspend fun bond(context: Context, device: BluetoothDevice): Boolean {
        if (device.bondState == BluetoothDevice.BOND_BONDED) return true
        val done = CompletableDeferred<Boolean>()
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(c: Context, i: Intent) {
                @Suppress("DEPRECATION")
                val d = i.getParcelableExtra<BluetoothDevice>(BluetoothDevice.EXTRA_DEVICE)
                if (d?.address != device.address) return
                when (i.getIntExtra(BluetoothDevice.EXTRA_BOND_STATE, BluetoothDevice.BOND_NONE)) {
                    BluetoothDevice.BOND_BONDED -> done.complete(true)
                    BluetoothDevice.BOND_NONE -> done.complete(false)
                }
            }
        }
        // EXPORTED: below Android 13, ContextCompat's NOT_EXPORTED adds an app-only permission that the Bluetooth process
        // lacks, so the bond result never arrived and in-app pairing hung (Redmi Note 11, Android 11). Only the system
        // sends this protected broadcast.
        ContextCompat.registerReceiver(context, receiver, IntentFilter(BluetoothDevice.ACTION_BOND_STATE_CHANGED), ContextCompat.RECEIVER_EXPORTED)
        return try {
            if (!device.createBond()) return device.bondState == BluetoothDevice.BOND_BONDED
            withTimeoutOrNull(60_000) { done.await() } ?: false
        } finally {
            context.unregisterReceiver(receiver)
        }
    }

    /** The board's `hid` from its status JSON: "ok", "off", or null when the firmware doesn't say. */
    fun hid(status: String?): String? = status?.let { runCatching { JSONObject(it).optString("hid").ifEmpty { null } }.getOrNull() }

    /** Waits up to [ms] for a status line with `hid` (the board sends one per second). */
    suspend fun waitHid(link: BoardLink, ms: Long = 8_000): String? = withTimeoutOrNull(ms) {
        while (true) {
            hid(link.status.value)?.let { if (it == "ok") return@withTimeoutOrNull it }
            delay(500)
        }
        @Suppress("UNREACHABLE_CODE") null
    } ?: hid(link.status.value)
}
