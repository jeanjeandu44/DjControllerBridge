package com.example.djcontrollerbridge

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.media.midi.MidiDeviceService
import android.media.midi.MidiInputPort
import android.media.midi.MidiManager
import android.media.midi.MidiReceiver
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log

private const val NOTIFICATION_ID = 1337

/**
 * Handles the "Business Logic" of finding and connecting to the MIDI Controller.
 * Decoupled from the Android Service lifecycle.
 */
class VirtualController(): MidiDeviceService() {

    //    ---------- VARIABLES -----------
    private var midiManager: MidiManager? = null
    var djController: DJController? = null
    var physContInputPort : MidiInputPort? = null
    lateinit var hardwareManager: HardwareManager
    private val handler = Handler(Looper.getMainLooper())
    private val framer = MidiFramer()
    var onLog: ((String) -> Unit)? = null // Callback to send logs back to the Activity

    //    onLog = { msg -> broadcastLog(msg) }

    // -------------- EVENTS --------------------
    override fun onCreate() {
        onLog = { msg -> broadcastLog(msg) }
        log("Starting virtualController")

        super.onCreate()
        setForegroundService()
        midiManager = getSystemService(MIDI_SERVICE) as MidiManager

        // Load the HW manager
        hardwareManager = HardwareManager(this).apply{
            midiManager = this@VirtualController.midiManager
            onLog = { msg -> broadcastLog(msg) }
        }
        hardwareManager.registerReceivers()

        // Set up Receivers to communicate with the frontend
        val filter = IntentFilter().apply {
            addAction(ACTION_SCAN)
            addAction(ACTION_CONNECT)
        }
        registerReceiver(commandReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
    }


    // Pipe the VirtualController's input ports to the DJController's input port
    override fun onGetInputPortReceivers(): Array<MidiReceiver> {

        // We're only FORWARDING in this app, so all midi receivers are the same & send the same thing
        return arrayOf(object : MidiReceiver() {

            override fun onSend(data: ByteArray, offset: Int, count: Int, timestamp: Long) {
                framer.push(data, offset, count) { msg ->
                    djController?.send(msg, 0, msg.size, timestamp)
                }
            }
        })
    }

    override fun onDeviceStatusChanged(status: android.media.midi.MidiDeviceStatus) {
        super.onDeviceStatusChanged(status)
        outputPortReceivers.forEach {
            Log.d("BridgeService", "VC status: outputsOpen=${status.getOutputPortOpenCount(0)}")

        }

    }


    override fun onDestroy() {

        Log.d("BridgeService", "SERVICE: onDestroy")

        djController?.stop()
        unregisterReceiver(commandReceiver)

        super.onDestroy()
    }



    // -------------- METHODS --------------------

    private fun bridgeController() {
        log("Bridging controller")
        val info = hardwareManager.djControllerInfo
        if ( info != null) {
            djController = DJController(this@VirtualController,info)
            djController?.getOutputPorts = { outputPortReceivers ?: emptyArray() }
            djController?.connect()
            Log.d("BridgeService", "clients on VC output port = ${outputPortReceivers?.size ?: 0}")

        }
    }

    private fun broadcastLog(message: String) {

        val intent = Intent("com.example.djcontrollerbridge.LOG_UPDATE")
        intent.setPackage(packageName)
        intent.putExtra("log_message", message)
        log( "Message sent: $message")

        sendBroadcast(intent.setPackage(packageName))
    }

    private fun setForegroundService() {

        val channelId = "midi_bridge_channel"

        val channel = android.app.NotificationChannel(
            channelId,
            "MIDI Bridge Service",
            android.app.NotificationManager.IMPORTANCE_LOW
        )

        val manager =
            getSystemService(android.app.NotificationManager::class.java)

        manager.createNotificationChannel(channel)


        val notification = android.app.Notification.Builder(this, channelId)
            .setContentTitle("MIDI Bridge Active")
            .setContentText("Listening for DJ2GO2 Touch...")
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .build()


        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
            )

        } else {
            startForeground(
                NOTIFICATION_ID,
                notification
            )
        }

        Log.d("BridgeService", "Foreground service started")
    }

    private fun ByteArray.toHex(offset: Int, len: Int): String {

        val sb = StringBuilder()

        for (i in 0 until len) {
            sb.append(String.format("%02X ", this[offset + i]))
        }

        return sb.toString().trim()
    }

    private val commandReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            log("ACTION: ${intent.action}")
            when (intent.action) {
                ACTION_SCAN -> hardwareManager.scanForDevice()
                ACTION_CONNECT -> bridgeController()
            }
        }
    }



    fun checkSystemRegistration() {
        log("\n\n--- REGISTERED MIDI DEVICES ---")
        val devices = midiManager!!.devices
        log("Total Registered Devices: ${devices.size}")

        var foundMyself = false
        val myPackage = packageName

        // Log every device to see what the system sees
        for (info in devices) {
            val bundle = info.properties
            val name = bundle.getString(android.media.midi.MidiDeviceInfo.PROPERTY_NAME)
            val manufacturer = bundle.getString(android.media.midi.MidiDeviceInfo.PROPERTY_MANUFACTURER)
            val product = bundle.getString(android.media.midi.MidiDeviceInfo.PROPERTY_PRODUCT)
            val id = info.id
            log("____")
            log("Name='$name' (Manuf=$manufacturer) ID=$id Prod=$product")
        }
    }

//    private fun closeNonActiveProbePorts(activeIdx: Int) {
//        val it = openedProbePorts.iterator()
//        var i = 0
//        while (it.hasNext()) {
//            val port = it.next()
//            if (i != activeIdx) runCatching { port.close() }
//            i++
//        }
//        // Keep list but it’s fine; or rebuild if you want.
//    }
}



/* =========================================================
   MIDI Framer
   Rebuilds proper messages from stream chunks
   ========================================================= */
//
//class MidiFramer {
//
//    private val buffer = ArrayList<Byte>()
//
//    private var runningStatus: Int? = null
//    private var inSysex = false
//
//
//    fun push(
//        data: ByteArray,
//        offset: Int,
//        count: Int,
//        emit: (ByteArray) -> Unit
//    ) {
//
//        var i = 0
//
//        while (i < count) {
//
//            val b = data[offset + i].toInt() and 0xFF
//
//
//            /* -------- Realtime -------- */
//            if (b in 0xF8..0xFF && b != 0xF9 && b != 0xFD) {
//
//                emit(byteArrayOf(b.toByte()))
//                i++
//                continue
//            }
//
//
//            /* -------- SysEx -------- */
//            if (inSysex) {
//
//                buffer.add(b.toByte())
//
//                if (b == 0xF7) {
//
//                    emit(buffer.toByteArray())
//                    buffer.clear()
//                    inSysex = false
//                }
//
//                i++
//                continue
//            }
//
//
//            if (b == 0xF0) {
//
//                buffer.clear()
//                buffer.add(0xF0.toByte())
//
//                inSysex = true
//
//                i++
//                continue
//            }
//
//
//            /* -------- Status -------- */
//            if (b >= 0x80) {
//
//                runningStatus = b
//
//                buffer.clear()
//                buffer.add(b.toByte())
//
//                i++
//
//                val needed = dataBytes(b)
//
//                if (needed == 0) {
//
//                    emit(buffer.toByteArray())
//                    buffer.clear()
//                }
//
//                continue
//            }
//
//
//            /* -------- Data -------- */
//            val status = runningStatus
//
//            if (status == null) {
//                i++
//                continue
//            }
//
//            if (buffer.isEmpty()) {
//                buffer.add(status.toByte())
//            }
//
//            buffer.add(b.toByte())
//
//            i++
//
//            val needed = dataBytes(status)
//
//            if (needed > 0 && buffer.size == 1 + needed) {
//                emit(buffer.toByteArray())
//                buffer.clear()
//                runningStatus?.let { // Keep running status alive
//                    buffer.add(it.toByte())
//                }
//            }
//
//        }
//    }
//
//
//    private fun dataBytes(status: Int): Int {
//
//        return when {
//
//            status in 0x80..0xBF -> 2
//            status in 0xC0..0xDF -> 1
//            status in 0xE0..0xEF -> 2
//
//            status == 0xF1 -> 1
//            status == 0xF2 -> 2
//            status == 0xF3 -> 1
//            status == 0xF6 -> 0
//
//            else -> 0
//        }
//    }
//}




