// Choosing the board: the system's companion-device picker (Android 8+), the phone's paired devices, or a short
// BLE scan on older phones. The chosen address is kept in Prefs.
package ai.manina.agent.board

import android.annotation.SuppressLint
import android.app.Activity
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.companion.AssociationInfo
import android.companion.AssociationRequest
import android.companion.BluetoothLeDeviceFilter
import android.companion.CompanionDeviceManager
import android.content.Context
import android.content.Intent
import android.content.IntentSender
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.annotation.RequiresApi
import java.util.regex.Pattern

/** Board names: `ESP32 Agent XXXX`, or a custom name like `Manina06`. */
val BOARD_NAME: Regex = Regex("(?i)^(ESP32 Agent|Manina).*")

fun looksLikeBoard(name: String?) = name != null && BOARD_NAME.matches(name)

@SuppressLint("MissingPermission") // callers check the Bluetooth permissions first
object BoardPicker {
    fun adapter(context: Context): BluetoothAdapter? =
        (context.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager?)?.adapter

    fun device(context: Context, address: String): BluetoothDevice? =
        runCatching { adapter(context)?.getRemoteDevice(address) }.getOrNull()

    /** Paired devices, boards first (the hand is paired in the phone's Bluetooth settings). */
    fun bonded(context: Context): List<BluetoothDevice> =
        (adapter(context)?.bondedDevices ?: emptySet()).sortedBy { if (looksLikeBoard(it.name)) 0 else 1 }

    /** Android 8+: the system picker. [launch] starts the returned IntentSender for a result. */
    @RequiresApi(26)
    fun associate(activity: Activity, launch: (IntentSender) -> Unit, failed: (CharSequence?) -> Unit) {
        val cdm = activity.getSystemService(CompanionDeviceManager::class.java) ?: return failed(null)
        val filter = BluetoothLeDeviceFilter.Builder().setNamePattern(Pattern.compile(BOARD_NAME.pattern)).build()
        val request = AssociationRequest.Builder().addDeviceFilter(filter).setSingleDevice(false).build()
        if (Build.VERSION.SDK_INT >= 33) {
            cdm.associate(request, activity.mainExecutor, object : CompanionDeviceManager.Callback() {
                override fun onAssociationPending(intentSender: IntentSender) = launch(intentSender)
                override fun onAssociationCreated(associationInfo: AssociationInfo) {}
                override fun onFailure(error: CharSequence?) = failed(error)
            })
        } else {
            @Suppress("DEPRECATION")
            cdm.associate(request, object : CompanionDeviceManager.Callback() {
                @Deprecated("Android 12 and older")
                override fun onDeviceFound(chooserLauncher: IntentSender) = launch(chooserLauncher)
                override fun onFailure(error: CharSequence?) = failed(error)
            }, null)
        }
    }

    /** The device the system picker returned. */
    fun fromAssociation(data: Intent?): BluetoothDevice? {
        if (data == null || Build.VERSION.SDK_INT < 26) return null
        @Suppress("DEPRECATION")
        return when (val d = data.getParcelableExtra<android.os.Parcelable>(CompanionDeviceManager.EXTRA_DEVICE)) {
            is ScanResult -> d.device
            is BluetoothDevice -> d
            else -> null
        }
    }

    /** Older phones: a short read-only BLE scan for boards; [found] gets each new one, [done] after [ms]. */
    fun scan(context: Context, ms: Long, found: (BluetoothDevice) -> Unit, done: () -> Unit) {
        val scanner = adapter(context)?.bluetoothLeScanner ?: return done()
        val seen = mutableSetOf<String>()
        val cb = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) {
                val name = result.scanRecord?.deviceName ?: result.device.name
                if (looksLikeBoard(name) && seen.add(result.device.address)) found(result.device)
            }
        }
        scanner.startScan(cb)
        Handler(Looper.getMainLooper()).postDelayed({ runCatching { scanner.stopScan(cb) }; done() }, ms)
    }
}
