package com.example.djcontrollerbridge

import android.content.Intent
import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.util.Log

var onLog: ((String) -> Unit)? = null // Callback to send logs back to the UI/Service

public var translator: MidiTranslator? = null


const val ACTION_DEVICE_FOUND = "com.example.djcontrollerbridge.DEVICE_FOUND"
const val ACTION_DEVICE_NOT_FOUND = "com.example.djcontrollerbridge.DEVICE_NOT_FOUND"
const val ACTION_LOG_UPDATE = "com.example.djcontrollerbridge.LOG_UPDATE"
const val ACTION_SCAN = "com.example.djcontrollerbridge.ACTION_SCAN"
const val ACTION_CONNECT = "com.example.djcontrollerbridge.CONNECT"
const val EXTRA_DEVICE_NAME = "device_name"


fun log(msg: String) {
    Log.d("BridgeService", msg) // Always log to Logcat
    onLog?.invoke(msg)          // Inform the Service/UI
}

fun ByteArray.toHex(offset: Int = 0, len: Int = size - offset): String {
    val sb = StringBuilder()
    for (i in 0 until len) {
        sb.append(String.format("%02X ", this[offset + i].toInt() and 0xFF))
    }
    return sb.toString().trim()
}

object MidiHex24 {

    /** Pack 3 MIDI bytes into 0xSSDDVV (24-bit int). */
    fun pack24(msg: ByteArray, offset: Int = 0): Int {
        require(msg.size - offset >= 3) { "Need at least 3 bytes from offset=$offset" }
        val s = msg[offset].toInt() and 0xFF
        val d1 = msg[offset + 1].toInt() and 0xFF
        val d2 = msg[offset + 2].toInt() and 0xFF
        return (s shl 16) or (d1 shl 8) or d2
    }

    /** Unpack 0xSSDDVV into a 3-byte MIDI message. */
    fun unpack24(x: Int): ByteArray {
        val s = (x shr 16) and 0xFF
        val d1 = (x shr 8) and 0xFF
        val d2 = x and 0xFF
        return byteArrayOf(s.toByte(), d1.toByte(), d2.toByte())
    }
}
