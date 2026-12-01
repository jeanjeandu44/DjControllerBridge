package com.example.djcontrollerbridge
import java.io.ByteArrayOutputStream

/**
 * Turns a MIDI byte stream (chunks from MidiReceiver.onSend) into discrete MIDI messages.
 *
 * Guarantees:
 * - Emits channel voice messages (0x80..0xEF) with correct lengths.
 * - Supports running status (only for 0x80..0xEF).
 * - Buffers SysEx from 0xF0 until 0xF7 (can span multiple chunks).
 * - Emits real-time bytes (0xF8..0xFF) immediately as 1-byte messages, even if inside SysEx.
 *
 * Notes:
 * - If a chunk starts with data bytes but no running status exists, those bytes are dropped.
 * - Timestamps are handled by your caller; this class just frames bytes.
 */
class MidiFramer {

    private var runningStatus: Int? = null          // Only valid for 0x80..0xEF
    private var currentStatus: Int? = null          // Status for the message currently being built
    private var expectedDataBytes: Int = 0          // How many data bytes we still need for current message

    private val msgBuf = ByteArrayOutputStream(8)

    private var inSysex: Boolean = false
    private val sysexBuf = ByteArrayOutputStream(256)

    fun reset() {
        runningStatus = null
        currentStatus = null
        expectedDataBytes = 0
        msgBuf.reset()
        inSysex = false
        sysexBuf.reset()
    }

    fun push(chunk: ByteArray, offset: Int, count: Int, emit: (ByteArray) -> Unit) {
        var i = 0
        while (i < count) {
            val b = chunk[offset + i].toInt() and 0xFF

            // Real-time messages can appear anywhere (even inside SysEx) and are 1 byte long.
            if (isRealtime(b)) {
                emit(byteArrayOf(b.toByte()))
                i++
                continue
            }

            // SysEx handling: buffer everything from F0 ... F7 (can span callbacks)
            if (inSysex) {
                sysexBuf.write(b)
                i++
                if (b == 0xF7) {
                    emit(sysexBuf.toByteArray())
                    sysexBuf.reset()
                    inSysex = false
                    // Running status is not affected by SysEx in practice, but many stacks clear it.
                    runningStatus = null
                }
                continue
            }

            // Status byte?
            if (b >= 0x80) {
                when (b) {
                    0xF0 -> {
                        // Start SysEx
                        inSysex = true
                        sysexBuf.reset()
                        sysexBuf.write(0xF0)
                        // SysEx cancels running status
                        runningStatus = null
                        // Reset any partially built short message
                        currentStatus = null
                        expectedDataBytes = 0
                        msgBuf.reset()
                        i++
                        continue
                    }
                    0xF7 -> {
                        // End of SysEx without being in one: emit as a single byte (harmless)
                        emit(byteArrayOf(0xF7.toByte()))
                        runningStatus = null
                        currentStatus = null
                        expectedDataBytes = 0
                        msgBuf.reset()
                        i++
                        continue
                    }
                    else -> {
                        // Start a normal message (channel or system common)
                        msgBuf.reset()
                        msgBuf.write(b)
                        currentStatus = b

                        // Running status only for channel voice messages 0x80..0xEF
                        if (b in 0x80..0xEF) runningStatus = b else runningStatus = null

                        expectedDataBytes = dataBytesForStatus(b)
                        i++

                        // Messages with 0 data bytes (e.g., F6)
                        if (expectedDataBytes == 0) {
                            emit(msgBuf.toByteArray())
                            msgBuf.reset()
                            currentStatus = null
                        }
                        continue
                    }
                }
            }

            // Data byte (< 0x80)
            // If we aren't currently building a message, try running status for channel voice.
            if (currentStatus == null) {
                val rs = runningStatus
                if (rs == null) {
                    // Stray data byte with no running status: drop it
                    i++
                    continue
                }
                // Start a new message using running status
                msgBuf.reset()
                msgBuf.write(rs)
                currentStatus = rs
                expectedDataBytes = dataBytesForStatus(rs)
            }

            // Append data byte
            msgBuf.write(b)
            expectedDataBytes--
            i++

            // If complete, emit
            if (expectedDataBytes <= 0) {
                emit(msgBuf.toByteArray())
                msgBuf.reset()
                currentStatus = null
                // runningStatus stays as-is (only for 0x80..0xEF)
            }
        }
    }

    private fun isRealtime(b: Int): Boolean = (b in 0xF8..0xFF)

    /**
     * Returns number of *data bytes* (not counting the status byte).
     */
    private fun dataBytesForStatus(status: Int): Int {
        return when {
            // Channel Voice Messages
            status in 0x80..0xEF -> when (status and 0xF0) {
                0xC0, 0xD0 -> 1 // Program Change, Channel Pressure
                else -> 2        // Note On/Off, CC, Pitch Bend, Poly Pressure
            }

            // System Common / SysEx (excluding realtime which is handled elsewhere)
            status == 0xF1 -> 1 // MTC Quarter Frame
            status == 0xF2 -> 2 // Song Position Pointer
            status == 0xF3 -> 1 // Song Select
            status == 0xF6 -> 0 // Tune Request
            // 0xF0 and 0xF7 handled separately
            else -> 0
        }
    }
}
