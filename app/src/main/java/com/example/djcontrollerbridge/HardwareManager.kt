package com.example.djcontrollerbridge

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.media.midi.MidiDeviceInfo
import android.media.midi.MidiManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import kotlinx.coroutines.delay

/**
 * Manages USB Hardware interactions and Service lifecycle.
 * Decoupled from the Activity UI.
 */
class HardwareManager(private val context: Context) {

    //    -------------------- VARIABLES ---------------------
    private val usbManager = context.getSystemService(Context.USB_SERVICE) as UsbManager
    var midiManager : MidiManager? = null
    var djControllerInfo : MidiDeviceInfo? = null

    private val handler = Handler(Looper.getMainLooper())
    var onLog: ((String) -> Unit)? = null // Callback to send logs back to the Activity
    private val permissionReceiver = object : android.content.BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == "com.example.djcontrollerbridge.USB_PERMISSION") {
                synchronized(this) {
                    val granted = intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false)
                    if (granted) {
                        onLog?.invoke("PERMISSION: GRANTED. Starting Service now...")
//                        restartBridgeService() // <--- THIS is the moment we were missing!
                    } else {
                        onLog?.invoke("PERMISSION: DENIED.")
                    }
                }
            }
        }
    }

    // -------------- EVENTS --------------------

    // -------------- METHODS --------------------

    fun scanForDevice() {
        log("\n---【MIDI Device Server register】 --- ")
        val devicesInfo = midiManager!!.devices
        if (devicesInfo.isEmpty()) {
            log("SCAN: No DJ Controller found")
            broadcastDeviceNotFound()
            return
        }

        var targetController = devicesInfo[0] // dirty trick for initializing
        var found = false
        for (info in devicesInfo) {
            val getProp : (String) -> String? = info.properties::getString
            val name    = getProp(MidiDeviceInfo.PROPERTY_NAME)
            val manuf   = getProp(MidiDeviceInfo.PROPERTY_MANUFACTURER)
            val product = getProp(MidiDeviceInfo.PROPERTY_PRODUCT)

            log("'$name': $manuf | $product")

            // The "Business Rule": Which device do we want?
            val isSupported: (String) -> Boolean = {supported -> name?.contains(supported, ignoreCase = true) == true }
            if (isSupported("DJ2GO2") || isSupported("Vestax Spin 2")) {
                found=true
                targetController = info
            }
        }

        if (found) {
            log("【MATCH】 Found our USB controller. Asking confirmation to connect")
            broadcastDeviceFound(targetController.properties.getString(MidiDeviceInfo.PROPERTY_NAME) ?: "controller")
//            return targetController
            djControllerInfo = targetController
        } else {
            log("SCAN: Could not find DJ Controller")
            broadcastDeviceNotFound()
            return
        }
    }

    fun detectControllerKey(info: MidiDeviceInfo): String {
        val p = info.properties
        val manu = p.getString(MidiDeviceInfo.PROPERTY_MANUFACTURER) ?: ""
        val prod = p.getString(MidiDeviceInfo.PROPERTY_PRODUCT) ?: ""
        val name = p.getString(MidiDeviceInfo.PROPERTY_NAME) ?: ""
        val s = "$manu|$prod|$name".lowercase()

        return when {
            "numark" in s && "dj2go2" in s -> "dj2go2"
            "vestax" in s && ("spin" in s || "casio" in s) -> "casio_spin2"
            else -> "unknown"
        }
    }

    private fun requestPermission(device: UsbDevice) {
        val intent = Intent("com.example.djcontrollerbridge.USB_PERMISSION")
        intent.setPackage(context.packageName)

        val flags =     if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        } else {
            PendingIntent.FLAG_UPDATE_CURRENT
        }

        val pi = PendingIntent.getBroadcast(context, 0, intent, flags)
        usbManager.requestPermission(device, pi)
    }

    // 2. Register it (Call this from MainActivity)
    fun registerReceivers() {
        val filter = android.content.IntentFilter("com.example.djcontrollerbridge.USB_PERMISSION")
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            context.registerReceiver(permissionReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            context.registerReceiver(permissionReceiver, filter)
        }
    }

    // 3. Unregister it
    fun unregisterReceivers() {
        try { context.unregisterReceiver(permissionReceiver) } catch (e: Exception) {}
    }

    private fun broadcastDeviceFound(name: String) {
        context.sendBroadcast(
            Intent(ACTION_DEVICE_FOUND)
                .setPackage(context.packageName)
                .putExtra(EXTRA_DEVICE_NAME, name)
        )
    }

    private fun broadcastDeviceNotFound() {
        context.sendBroadcast(
            Intent(ACTION_DEVICE_NOT_FOUND)
                .setPackage(context.packageName)
        )
    }
}