package com.example.djcontrollerbridge

import android.content.Context
import android.media.midi.MidiDevice
import android.media.midi.MidiDeviceInfo
import android.media.midi.MidiInputPort
import android.media.midi.MidiManager
import android.media.midi.MidiOutputPort
import android.media.midi.MidiReceiver
import android.os.Handler
import android.os.Looper
import android.util.Log
import java.io.IOException

class DJController (private val context: Context, val deviceInfo: MidiDeviceInfo) {

    //    ==============  VARIABLES ==============
    var name = "[no controller connected]"
    var device : MidiDevice? = null
    private val midiManager: MidiManager = context.getSystemService(Context.MIDI_SERVICE) as MidiManager
    private val handler = Handler(Looper.getMainLooper())
    // Ports
    private var inputPort : MidiInputPort? = null
    private var outputPort : MidiOutputPort? = null

    private var framer = MidiFramer()

    private val openedProbePorts = mutableListOf<MidiOutputPort>()
//    @Volatile
//    var onMIDIButtonPressed: (data: ByteArray, count: Int, ts: Long) -> Unit =
//    { _, _, _ -> /* no-op until hardware is connected */ }

    var virtContOutputPortReceivers : Array<MidiReceiver>? = null

    lateinit var getOutputPorts : (()->Array<MidiReceiver>)

    private val dropValue = ByteArray(3) // =0 by default





    // ============== METHODS ==============

    //
    fun connect() {
        log("Connecting to ${deviceInfo.properties.getString("name")}...")

        midiManager.openDevice(deviceInfo, { dev ->
            if (dev == null) {
                log("ERROR: Connection refused by OS.")
                return@openDevice
            }

            device = dev // persist
            name = dev.info.properties.getString(MidiDeviceInfo.PROPERTY_NAME).toString()
            log("OK: Connected to $name")

            MidiRouter.activeSource = when (name) {
                "Vestax  Vestax Spin 2" -> SourceController.CASIO_XWJ1
                "DJ2GO2" -> SourceController.DJ2GO2
                else -> null
            }


            setInputPort()
            pipeOutputToVCClients()

        }, handler)
//        return inputPort
    }

    fun send(data: ByteArray, offset: Int, count: Int, timestamp: Long) {
        val out = translator?.translateAppToHw(data) ?: return
        inputPort?.send(out, 0, out.size, timestamp)
        Log.d("BridgeService", "VC=>HW: ${data.toHex()} -> ${out.toHex()}")
    }

    fun receive() {
    //        Check onMidiDataReceived lambda function
    }
    fun stop() {
        device?.close()
        log("【Physical controller】 Connection closed.")
    }

    // Setup functions
    private fun setInputPort(): MidiInputPort? {

        // Close any existing ports first (safe cleanup)
        try { inputPort?.close() } catch (_: IOException) {}
        inputPort = null

        // 1) INPUT PORT (app --> DJcontroller)
        // Use info.inputPortCount indices: 0..count-1
        val inCount = deviceInfo.inputPortCount
        for (i in 0 until inCount) {
            val inPort = device?.openInputPort(i)
            if (inPort != null) {
                inputPort = inPort
                Log.d("BridgeService", "Selected INPUT port index=$i (of $inCount)")
                break
            } else {
                Log.d("BridgeService", "INPUT port index=$i unavailable (busy/refused)")
            }
        }

        // Optional: hard fail if you require both
        if (inputPort == null) Log.e("BridgeService", "No INPUT port could be opened!")

        return inputPort
    }

    fun pipeOutputToVCClients() {

        if (device == null) {
            log("pipeOutputToVCClients called before device is connected")
            return
        }

        // 2) OUTPUT PORT (DJcontroller --> app)
        try {
            outputPort?.close()
        } catch (_: IOException) {}
        outputPort = null

        // Use info.outputPortCount indices: 0..count-1
        val outCount = deviceInfo.outputPortCount
        for (i in 0 until outCount) {
            val outPort = device?.openOutputPort(i)
            if (outPort == null) {
                Log.d("BridgeService", "OUTPUT port index=$i of $outCount unavailable (busy/refused)")
            } else {
                outputPort = outPort
                Log.d("BridgeService", "Selected OUTPUT port index=$i (of $outCount)")

                outputPort?.connect(object: MidiReceiver() {
                    override fun onSend(data: ByteArray, offset: Int, count: Int, timestamp: Long) {
                        framer.push(data, offset, count) { msg ->
                            // optional debug:

                            val out = MidiRouter.translate(msg, 0, msg.size)

                            // Drop
                            if (out.contentEquals(dropValue)) {
                                log("message '${msg.toHex()}' dropped");
                            } else {
                                Log.d("BridgeService", "${msg.toHex()} -> ${out.toHex()}")
                                getOutputPorts().forEach { port -> port.send(out, 0, out.size, timestamp) }

                            }
                        }
                    }
                })
            }
        }

    }
}