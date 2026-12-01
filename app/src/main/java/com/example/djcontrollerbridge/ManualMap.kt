package com.example.djcontrollerbridge

import com.example.djcontrollerbridge.MidiRouter.activeSource
import com.example.djcontrollerbridge.MidiRouter.outBuf


/**
 * Manual mapping / translation layer for:
 * - Numark DJ2GO2  -> Pioneer DDJ-WeGO (Cross DJ / Mixvibes mapping)
 * - Vestax Spin 2 (Casio XW-J1) -> Pioneer DDJ-WeGO (Cross DJ / Mixvibes mapping)
 *
 * Design:
 * - Discrete buttons => Int(0xSSDDVV) -> Int(0xSSDDVV) lookup tables (fast, simple)
 * - Continuous controls (jog, faders, knobs) => small translators (math, throttling, etc.)
 *
 * NOTE about performance:
 * - Jog wheels can spam events; we avoid allocations on the hot path by reusing a 3-byte output buffer.
 * - If you store the returned ByteArray beyond the immediate send(), copy it first.
 */

var isShiftOn : Boolean = false



object MidiRouter {
    // Set this when you connect a device.
    @Volatile
    var activeSource: SourceController? = null

    // Optional: if you don't want to manually set activeSource, enable auto-detect.
    private const val AUTO_DETECT_SOURCE = true

    // Reused output buffer
    private val outBuf = ByteArray(3)

    fun translate(bytes: ByteArray, offset: Int = 0, count: Int = bytes.size): ByteArray {
        if (count < 3) return bytes.copyOfRange(offset, offset + count)

        val nowNs = System.nanoTime()

        // 1) Continuous controls
        val out24: Int? = when (activeSource) {
            SourceController.DJ2GO2 -> {
                Dj2Go2CrossfaderTranslator.translateTo24(bytes, offset)
                    ?: Dj2Go2VolumeTranslator.translateTo24(bytes, offset)
                    ?: Dj2Go2JogTranslator.translateTo24(bytes, offset, nowNs)
            }
            SourceController.CASIO_XWJ1 -> {
                CasioCrossfaderTranslator.translateTo24(bytes, offset)
                    ?: CasioVolumeTranslator.translateTo24(bytes, offset)
                    ?: CasioEqTranslator.translateTo24(bytes, offset)
                    ?: CasioButtonTranslator.translateTo24(bytes, offset)
                    ?: CasioFXTranslator.translateTo24(bytes, offset)
                    ?: CasioJogTranslator.translateTo24(bytes, offset)
            }
            null -> null
        }

        if (out24 != null) {
            Midi24.unpackTo(out24, outBuf)
            return outBuf
        }

        // 2) Buttons (lookup)
        val key = Midi24.packFrom(bytes, offset)
        val mapped24 = when (activeSource) {
            SourceController.DJ2GO2 -> Dj2Go2ToWegoButtonsHexMap.translate(key)
            SourceController.CASIO_XWJ1 -> null //CasioXwJ1ToWegoButtonsHexMap.translate(key)
            null -> null
        }

        if (mapped24 != null) {
            Midi24.unpackTo(mapped24, outBuf)
            return outBuf
        }

        // 3) Pass-through
        outBuf[0] = bytes[offset]
        outBuf[1] = bytes[offset + 1]
        outBuf[2] = bytes[offset + 2]
        return outBuf
    }
}


enum class SourceController {
    DJ2GO2,
    CASIO_XWJ1
}

object Midi24 {
    fun pack(status: Int, data1: Int, data2: Int): Int =
        ((status and 0xFF) shl 16) or ((data1 and 0xFF) shl 8) or (data2 and 0xFF)

    fun packFrom(bytes: ByteArray, offset: Int): Int =
        pack(
            bytes[offset].toInt() and 0xFF,
            bytes[offset + 1].toInt() and 0xFF,
            bytes[offset + 2].toInt() and 0xFF
        )

    fun unpackTo(x: Int, out: ByteArray) {
        out[0] = ((x shr 16) and 0xFF).toByte()
        out[1] = ((x shr 8) and 0xFF).toByte()
        out[2] = (x and 0xFF).toByte()
    }
}

class RateLimiter(private val minNsBetween: Long) {
    private var lastNs: Long = 0
    fun allow(nowNs: Long): Boolean {
        if (nowNs - lastNs < minNsBetween) return false
        lastNs = nowNs
        return true
    }
}

/** -------------------------
 *  DJ2GO2: Buttons (hex map)
 *  ------------------------- */
object Dj2Go2ToWegoButtonsHexMap {
    // Packed MIDI int format: 0xSSDDVV (Status, Data1, Data2)
    val map: Map<Int, Int> = mapOf(
// -------------------------
        // PLAY / CUE / SYNC (Deck A)
        // DJ2GO2 [Channel1] play (note 0x00) -> WeGO PlayPause (note 0x0B)
        0x800000 to 0x800B00,
        0x80007F to 0x800B7F, // PLAY A (NoteOff)
        0x900000 to 0x900B00,
        0x90007F to 0x900B7F, // PLAY A (NoteOn)

        // DJ2GO2 [Channel1] cue_default (note 0x01) -> WeGO Cue (note 0x0C)
        0x800100 to 0x800C00,
        0x80017F to 0x800C7F, // CUE A (NoteOff)
        0x900100 to 0x900C00,
        0x90017F to 0x900C7F, // CUE A (NoteOn)

        // DJ2GO2 [Channel1] sync_enabled (note 0x02) -> WeGO SyncWithMaster (note 0x58)
        0x900200 to 0x905800,
        0x90027F to 0x90587F, // SYNC A (NoteOn)

        // -------------------------
        // PLAY / CUE / SYNC (Deck B)
        // DJ2GO2 [Channel2] play (note 0x00) -> WeGO PlayPause (note 0x0B)
        0x810000 to 0x810B00,
        0x81007F to 0x810B7F, // PLAY B (NoteOff)
        0x910000 to 0x910B00,
        0x91007F to 0x910B7F, // PLAY B (NoteOn)

        // DJ2GO2 [Channel2] cue_default (note 0x01) -> WeGO Cue (note 0x0C)
        0x810100 to 0x810C00,
        0x81017F to 0x810C7F, // CUE B (NoteOff)
        0x910100 to 0x910C00,
        0x91017F to 0x910C7F, // CUE B (NoteOn)

        // DJ2GO2 [Channel2] sync_enabled (note 0x02) -> WeGO SyncWithMaster (note 0x58)
        0x910200 to 0x915800,
        0x91027F to 0x91587F, // SYNC B (NoteOn)

        // -------------------------
        // LOAD A / LOAD B
        // DJ2GO2 LoadSelectedTrack: NoteOn ch16 note 0x02/0x03
        // WeGO Tracker LoadInPlayerA/B: Note ch7 note 0x46/0x47  (=> status 0x96)
        0x8F0200 to 0x864600,
        0x8F027F to 0x86467F, // LOAD A (NoteOff)
        0x9F0200 to 0x964600,
        0x9F027F to 0x96467F, // LOAD A (NoteOn)

        0x8F0300 to 0x864700,
        0x8F037F to 0x86477F, // LOAD B (NoteOff)
        0x9F0300 to 0x964700,
        0x9F037F to 0x96477F, // LOAD B (NoteOn)

        // -------------------------
        // PFL / HEADPHONE CUE (A/B)
        // DJ2GO2 [Channel1/2] pfl note 0x1B
        // WeGO Mixer CueMonitorA/B: Note ch7 note 0x54/0x55 (=> status 0x96)
        0x801B00 to 0x865400,
        0x801B7F to 0x86547F, // PFL A (NoteOff)
        0x901B00 to 0x965400,
        0x901B7F to 0x96547F, // PFL A (NoteOn)

        0x811B00 to 0x865500,
        0x811B7F to 0x86557F, // PFL B (NoteOff)
        0x911B00 to 0x965500,
        0x911B7F to 0x96557F, // PFL B (NoteOn)

        // -------------------------
        // HOTCUES (Deck A): DJ2GO2 hotcue_1..4_activate  -> WeGO Locator1..4Control
        // DJ2GO2 uses Note ch5 (status 0x94/0x84) notes 0x01..0x04
        // WeGO uses Note ch1 notes 0x2E..0x31
        0x840100 to 0x802E00,
        0x84017F to 0x802E7F, // HOTCUE1 A (NoteOff)
        0x940100 to 0x902E00,
        0x94017F to 0x902E7F, // HOTCUE1 A (NoteOn)

        0x840200 to 0x802F00,
        0x84027F to 0x802F7F, // HOTCUE2 A (NoteOff)
        0x940200 to 0x902F00,
        0x94027F to 0x902F7F, // HOTCUE2 A (NoteOn)

        0x840300 to 0x803000,
        0x84037F to 0x80307F, // HOTCUE3 A (NoteOff)
        0x940300 to 0x903000,
        0x94037F to 0x90307F, // HOTCUE3 A (NoteOn)

        0x840400 to 0x803100,
        0x84047F to 0x80317F, // HOTCUE4 A (NoteOff)
        0x940400 to 0x903100,
        0x94047F to 0x90317F, // HOTCUE4 A (NoteOn)

        // HOTCUE CLEAR (Deck A): DJ2GO2 hotcue_1..4_clear -> WeGO Locator1..4Clear
        // DJ2GO2 notes 0x09..0x0C  -> WeGO notes 0x5F..0x62
        0x840900 to 0x805F00,
        0x84097F to 0x805F7F, // CLEAR HOTCUE1 A (NoteOff)
        0x940900 to 0x905F00,
        0x94097F to 0x905F7F, // CLEAR HOTCUE1 A (NoteOn)

        0x840A00 to 0x806000,
        0x840A7F to 0x80607F, // CLEAR HOTCUE2 A (NoteOff)
        0x940A00 to 0x906000,
        0x940A7F to 0x90607F, // CLEAR HOTCUE2 A (NoteOn)

        0x840B00 to 0x806100,
        0x840B7F to 0x80617F, // CLEAR HOTCUE3 A (NoteOff)
        0x940B00 to 0x906100,
        0x940B7F to 0x90617F, // CLEAR HOTCUE3 A (NoteOn)

        0x840C00 to 0x806200,
        0x840C7F to 0x80627F, // CLEAR HOTCUE4 A (NoteOff)
        0x940C00 to 0x906200,
        0x940C7F to 0x90627F, // CLEAR HOTCUE4 A (NoteOn)

        // -------------------------
        // HOTCUES (Deck B): DJ2GO2 hotcue_1..4_activate  -> WeGO Locator1..4Control
        // DJ2GO2 uses Note ch6 (status 0x95/0x85) notes 0x01..0x04
        // WeGO uses Note ch2 notes 0x2E..0x31
        0x850100 to 0x812E00,
        0x85017F to 0x812E7F, // HOTCUE1 B (NoteOff)
        0x950100 to 0x912E00,
        0x95017F to 0x912E7F, // HOTCUE1 B (NoteOn)

        0x850200 to 0x812F00,
        0x85027F to 0x812F7F, // HOTCUE2 B (NoteOff)
        0x950200 to 0x912F00,
        0x95027F to 0x912F7F, // HOTCUE2 B (NoteOn)

        0x850300 to 0x813000,
        0x85037F to 0x81307F, // HOTCUE3 B (NoteOff)
        0x950300 to 0x913000,
        0x95037F to 0x91307F, // HOTCUE3 B (NoteOn)

        0x850400 to 0x813100,
        0x85047F to 0x81317F, // HOTCUE4 B (NoteOff)
        0x950400 to 0x913100,
        0x95047F to 0x91317F, // HOTCUE4 B (NoteOn)

        // HOTCUE CLEAR (Deck B): DJ2GO2 hotcue_1..4_clear -> WeGO Locator1..4Clear
        0x850900 to 0x815F00,
        0x85097F to 0x815F7F, // CLEAR HOTCUE1 B (NoteOff)
        0x950900 to 0x915F00,
        0x95097F to 0x915F7F, // CLEAR HOTCUE1 B (NoteOn)

        0x850A00 to 0x816000,
        0x850A7F to 0x81607F, // CLEAR HOTCUE2 B (NoteOff)
        0x950A00 to 0x916000,
        0x950A7F to 0x91607F, // CLEAR HOTCUE2 B (NoteOn)

        0x850B00 to 0x816100,
        0x850B7F to 0x81617F, // CLEAR HOTCUE3 B (NoteOff)
        0x950B00 to 0x916100,
        0x950B7F to 0x91617F, // CLEAR HOTCUE3 B (NoteOn)

        0x850C00 to 0x816200,
        0x850C7F to 0x81627F, // CLEAR HOTCUE4 B (NoteOff)
        0x950C00 to 0x916200,
        0x950C7F to 0x91627F,  // CLEAR HOTCUE4 B (NoteOn)


        // -------------------------
        // SAMPLERS (DJ2GO2 -> WeGO Sampler Pads)
        // Packed format: 0xSSDDVV

        // SAMPLER1 (DJ2GO2 Sampler1 -> WeGO Sampler[1] Pad1)
        0x94317F to 0x903C7F, // press (NoteOn)
        0x943100 to 0x903C00, // release (NoteOn vel=0)
        0x84317F to 0x803C7F, // press (NoteOff)
        0x843100 to 0x803C00, // release (NoteOff)

        // SAMPLER2 (DJ2GO2 Sampler2 -> WeGO Sampler[1] Pad2)
        0x94327F to 0x903E7F, // press (NoteOn)
        0x943200 to 0x903E00, // release (NoteOn vel=0)
        0x84327F to 0x803E7F, // press (NoteOff)
        0x843200 to 0x803E00, // release (NoteOff)

        // SAMPLER3 (DJ2GO2 Sampler3 -> WeGO Sampler[1] Pad3)
        0x94337F to 0x90407F, // press (NoteOn)
        0x943300 to 0x904000, // release (NoteOn vel=0)
        0x84337F to 0x80407F, // press (NoteOff)
        0x843300 to 0x804000, // release (NoteOff)

        // SAMPLER4 (DJ2GO2 Sampler4 -> WeGO Sampler[1] Pad4)
        0x94347F to 0x90427F, // press (NoteOn)
        0x943400 to 0x904200, // release (NoteOn vel=0)
        0x84347F to 0x80427F, // press (NoteOff)
        0x843400 to 0x804200, // release (NoteOff)

        // SAMPLER5 (DJ2GO2 Sampler5 -> WeGO Sampler[2] Pad1)
        0x95317F to 0x913C7F, // press (NoteOn)
        0x953100 to 0x913C00, // release (NoteOn vel=0)
        0x85317F to 0x813C7F, // press (NoteOff)
        0x853100 to 0x813C00, // release (NoteOff)

        // SAMPLER6 (DJ2GO2 Sampler6 -> WeGO Sampler[2] Pad2)
        0x95327F to 0x913E7F, // press (NoteOn)
        0x953200 to 0x913E00, // release (NoteOn vel=0)
        0x85327F to 0x813E7F, // press (NoteOff)
        0x853200 to 0x813E00, // release (NoteOff)

        // SAMPLER7 (DJ2GO2 Sampler7 -> WeGO Sampler[2] Pad3)
        0x95337F to 0x91407F, // press (NoteOn)
        0x953300 to 0x914000, // release (NoteOn vel=0)
        0x85337F to 0x81407F, // press (NoteOff)
        0x853300 to 0x814000, // release (NoteOff)

        // SAMPLER8 (DJ2GO2 Sampler8 -> WeGO Sampler[2] Pad4)
        0x95347F to 0x91427F, // press (NoteOn)
        0x953400 to 0x914200, // release (NoteOn vel=0)
        0x85347F to 0x81427F, // press (NoteOff)
        0x853400 to 0x814200, // release (NoteOff)

    )



    fun translate(srcHex: Int): Int? = map[srcHex]

    // Skipped (not representable as pure hex->hex without logic / scaling / relative math):
    // - Jog wheel turn (relative deltas / scratching logic)
    // - Pitch fader / EQ / gains / crossfader (scaling + continuous values)
    // - beatloop_1/2/4/8_toggle (WeGO uses autoloop select+trigger, not 1:1 note)
    // - loop_in / loop_out / reloop_toggle (not present as simple note actions in this WeGO mapping)
    // - Library navigation (GoToItem / MoveVertical) (typically encoder/CC with direction)
    // - Preview deck controls (LoadSelectedTrackAndPlay / start_stop) (not mapped to WeGO deck actions)
    // - cue_gotoandplay on samplers (doesn’t match WeGO’s deck cue model

}

/** -------------------------
 *  Casio XW-J1 (Vestax Spin 2): Buttons (hex map)
 *  -------------------------
 *  Generated from Mixxx preset (Casio XW-J1_MIDI_In.midi.xml) and mapped to the same WeGO targets as DJ2GO2.
 *
 *  Skipped (not in this hex map): loops, rate buttons etc. (Cross DJ mapping differs; add later if you want).
 */
object CasioXwJ1ToWegoButtonsHexMap {
    val map: Map<Int, Int> = mapOf(
        0x902E7F to 0x900B7F, // PLAY A
        0x802E7F to 0x800B7F, // PLAY A
        0x902E00 to 0x900B00, // PLAY A
        0x802E00 to 0x800B00, // PLAY A
        0x902F7F to 0x900C7F, // CUE A
        0x802F7F to 0x800C7F, // CUE A
        0x902F00 to 0x900C00, // CUE A
        0x802F00 to 0x800C00, // CUE A
        0x90317F to 0x90587F, // SYNC A
        0x80317F to 0x80587F, // SYNC A
        0x903100 to 0x905800, // SYNC A
        0x803100 to 0x805800, // SYNC A
        0x902B7F to 0x902F7F, // HOTCUE2 A
        0x802B7F to 0x802F7F, // HOTCUE2 A
        0x902B00 to 0x902F00, // HOTCUE2 A
        0x802B00 to 0x802F00, // HOTCUE2 A
        0x902C7F to 0x90307F, // HOTCUE3 A
        0x802C7F to 0x80307F, // HOTCUE3 A
        0x902C00 to 0x903000, // HOTCUE3 A
        0x802C00 to 0x803000, // HOTCUE3 A
        0x90327F to 0x96547F, // PFL A
        0x80327F to 0x86547F, // PFL A
        0x903200 to 0x965400, // PFL A
        0x803200 to 0x865400, // PFL A
        0x92237F to 0x96467F, // LOAD A
        0x82237F to 0x86467F, // LOAD A
        0x922300 to 0x964600, // LOAD A
        0x822300 to 0x864600, // LOAD A
        0x912E7F to 0x910B7F, // PLAY B
        0x812E7F to 0x810B7F, // PLAY B
        0x912E00 to 0x910B00, // PLAY B
        0x812E00 to 0x810B00, // PLAY B
        0x912F7F to 0x910C7F, // CUE B
        0x812F7F to 0x810C7F, // CUE B
        0x912F00 to 0x910C00, // CUE B
        0x812F00 to 0x810C00, // CUE B
        0x91317F to 0x91587F, // SYNC B
        0x81317F to 0x81587F, // SYNC B
        0x913100 to 0x915800, // SYNC B
        0x813100 to 0x815800, // SYNC B
        0x912B7F to 0x912F7F, // HOTCUE2 B
        0x812B7F to 0x812F7F, // HOTCUE2 B
        0x912B00 to 0x912F00, // HOTCUE2 B
        0x812B00 to 0x812F00, // HOTCUE2 B
        0x912C7F to 0x91307F, // HOTCUE3 B
        0x812C7F to 0x81307F, // HOTCUE3 B
        0x912C00 to 0x913000, // HOTCUE3 B
        0x812C00 to 0x813000, // HOTCUE3 B
        0x91327F to 0x96557F, // PFL B
        0x81327F to 0x86557F, // PFL B
        0x913200 to 0x965500, // PFL B
        0x813200 to 0x865500, // PFL B
        0x92247F to 0x96477F, // LOAD B
        0x82247F to 0x86477F, // LOAD B
        0x922400 to 0x964700, // LOAD B
        0x822400 to 0x864700, // LOAD B
    )

    fun translate(srcHex24: Int): Int? = map[srcHex24]
}

/** -------------------------
 *  Crossfader translators
 *  ------------------------- */
object Dj2Go2CrossfaderTranslator {
    // DJ2GO2 crossfader: BF 08 VV
    private const val SRC_STATUS = 0xBF
    private const val SRC_CC = 0x08

    // WeGO crossfader (Cross DJ): B6 1F VV  (Mixvibes uses 1-based channel indexing in XML)
    private const val DST_STATUS = 0xB6
    private const val DST_CC = 0x1F

    fun translateTo24(bytes: ByteArray, offset: Int): Int? {
        val status = bytes[offset].toInt() and 0xFF
        val cc = bytes[offset + 1].toInt() and 0xFF
        val value = bytes[offset + 2].toInt() and 0xFF
        if (status != SRC_STATUS || cc != SRC_CC) return null
        return Midi24.pack(DST_STATUS, DST_CC, value)
    }
}

object CasioCrossfaderTranslator {
    // Casio XW-J1 crossfader: B4 10 VV  (from Mixxx preset)
    private const val SRC_STATUS = 0xB4
    private const val SRC_CC = 0x10

    private const val DST_STATUS = 0xB6
    private const val DST_CC = 0x1F

    fun translateTo24(bytes: ByteArray, offset: Int): Int? {
        val status = bytes[offset].toInt() and 0xFF
        val cc = bytes[offset + 1].toInt() and 0xFF
        val value = bytes[offset + 2].toInt() and 0xFF
        if (status != SRC_STATUS || cc != SRC_CC) return null
        return Midi24.pack(DST_STATUS, DST_CC, value)
    }
}

/** -------------------------
 *  Volume translators
 *  ------------------------- */
object Dj2Go2VolumeTranslator {
    // Observed logs:
    // Deck A: B0 16 VV
    // Deck B: B1 16 VV
    private const val SRC_CC = 0x16
    private const val SRC_A_STATUS = 0xB0
    private const val SRC_B_STATUS = 0xB1

    // WeGO volumes (Cross DJ mapping): B6 13 VV (A), B6 15 VV (B)
    private const val DST_STATUS = 0xB6
    private const val DST_A_CC = 0x13
    private const val DST_B_CC = 0x15

    fun translateTo24(bytes: ByteArray, offset: Int): Int? {
        val status = bytes[offset].toInt() and 0xFF
        val cc = bytes[offset + 1].toInt() and 0xFF
        val value = bytes[offset + 2].toInt() and 0xFF
        if (cc != SRC_CC) return null

        val outCc = when (status) {
            SRC_A_STATUS -> DST_A_CC
            SRC_B_STATUS -> DST_B_CC
            else -> return null
        }
        return Midi24.pack(DST_STATUS, outCc, value)
    }
}

object CasioVolumeTranslator {
    // From Mixxx preset:
    // Deck A volume: B0 1C VV
    // Deck B volume: B1 16 VV
    private const val SRC_A_STATUS = 0xB0
    private const val SRC_A_CC = 0x1C
    private const val SRC_B_STATUS = 0xB1
    private const val SRC_B_CC = 0x16

    private const val DST_STATUS = 0xB6
    private const val DST_A_CC = 0x13
    private const val DST_B_CC = 0x15

    fun translateTo24(bytes: ByteArray, offset: Int): Int? {
        val status = bytes[offset].toInt() and 0xFF
        val cc = bytes[offset + 1].toInt() and 0xFF // = Note
        var value = bytes[offset + 2].toInt() and 0xFF // = Velocity

        // Play is toggle, so treat release as press
        if (MidiRouter.activeSource == SourceController.CASIO_XWJ1) {
            if ((status == 0x90 || status == 0x91) && cc == 0x2E && value == 0x00) {
                value=0x7F
                bytes[offset + 2] = 0x7F.toByte()
            }
        }



        val outCc = when {
            status == SRC_A_STATUS && cc == SRC_A_CC -> DST_A_CC
            status == SRC_B_STATUS && cc == SRC_B_CC -> DST_B_CC
            else -> return null
        }
        return Midi24.pack(DST_STATUS, outCc, value)
    }
}

/** -------------------------
 *  EQ translators (Casio only, DJ2GO2 doesn't have EQ knobs)
 *  -------------------------
 *  Casio preset provides 3 params per deck; we map them to WeGO's Low/Mid/High CCs.
 *  If any knob direction feels reversed, swap to (127 - value).
 */
object CasioEqTranslator {
    // Casio:
    // Deck A EQ: B0 14 / 13 / 12   (param1/2/3)
    // Deck B EQ: B1 15 / 12 / 13
    private const val A_STATUS = 0xB0
    private const val B_STATUS = 0xB1

    private const val A_PARAM1 = 0x14
    private const val A_PARAM2 = 0x13
    private const val A_PARAM3 = 0x12

    private const val B_PARAM1 = 0x15
    private const val B_PARAM2 = 0x12
    private const val B_PARAM3 = 0x13

    // WeGO expected EQ CCs (target): status B6, CC varies (as used previously in your project)
    private const val DST_STATUS   = 0xB6
    private const val DST_EQ_HI_A  = 0x0F
    private const val DST_EQ_MID_A = 0x0B
    private const val DST_EQ_LOW_A = 0x07
    private const val DST_EQ_HI_B  = 0x10
    private const val DST_EQ_MID_B = 0x0C
    private const val DST_EQ_LOW_B = 0x08

    fun translateTo24(bytes: ByteArray, offset: Int): Int? {
        val status = bytes[offset].toInt() and 0xFF
        val cc = bytes[offset + 1].toInt() and 0xFF
        val value = bytes[offset + 2].toInt() and 0xFF

        val outCc = when {
            status == A_STATUS && cc == A_PARAM1 -> DST_EQ_HI_A
            status == A_STATUS && cc == A_PARAM2 -> DST_EQ_MID_A
            status == A_STATUS && cc == A_PARAM3 -> DST_EQ_LOW_A

            status == B_STATUS && cc == B_PARAM1 -> DST_EQ_HI_B
            status == B_STATUS && cc == B_PARAM2 -> DST_EQ_MID_B
            status == B_STATUS && cc == B_PARAM3 -> DST_EQ_LOW_B
            else -> return null
        }

        return Midi24.pack(DST_STATUS, outCc, value)
    }
}

//object CasioFXTranslator {
//    fun translateTo24(bytes: ByteArray, offset: Int): Int? {
//        val status = bytes[offset].toInt() and 0xFF
//        val cc = bytes[offset + 1].toInt() and 0xFF
//        val value = bytes[offset + 2].toInt() and 0xFF
//
//        if ((status == 0x90 || status == 0x91) && cc == 0x22) return Midi24.pack(status, cc, value)
//    }
//    }
//}

/** -------------------------
 *  Jog translators
 *  ------------------------- */
object Dj2Go2JogTranslator {
    // From your logs:
    // touch:         90 06 7F
    // touch release: 80 06 00
    // turn left:     B0 06 7F
    // turn right:    B0 06 01
    // right deck:    B1 06 7F / B1 06 01
    private const val SRC_TOUCH_ON_STATUS  = 0x90
    private const val SRC_TOUCH_OFF_STATUS = 0x80
    private const val SRC_TOUCH_NOTE = 0x06

    private const val SRC_JOG_CC = 0x06
    private const val SRC_JOG_A_STATUS = 0xB0
    private const val SRC_JOG_B_STATUS = 0xB1

    private fun dj2go2Step(v: Int): Int = when (v) {
        0x01 -> +1
        0x7F -> -1
        else -> 0
    }

    // WeGO (from XML ComboJog in your previous work):
    private const val DST_TOUCH_NOTE = 0x36
    private const val DST_JOG_CC     = 0x22
    private const val DST_NOTE_ON_A  = 0x90
    private const val DST_NOTE_OFF_A = 0x80
    private const val DST_CC_A       = 0xB0
    private const val DST_NOTE_ON_B  = 0x91
    private const val DST_NOTE_OFF_B = 0x81
    private const val DST_CC_B       = 0xB1

    private fun wegoRel(step: Int): Int = if (step >= 1) 0x41 else 0x3F

    // If you want faster jog, increase SPEED_MULT (2..6 usually)
    private const val SPEED_MULT = 4

    // If you want scratch/seek even without touching top, enable FORCE_TOUCH_ON_TURN
    private const val FORCE_TOUCH_ON_TURN = true

    private var lastDeck: Int = 0 // 0=A, 1=B
    private var pendingRepeats: Int = 0
    private var pendingTouch: Int = 0 // 0=none, 1=touchOn, 2=touchOff
    private var lastOut24: Int = 0

    // throttle jog spam: 4ms => ~250 messages/sec (before repeats)
    private val limiter = RateLimiter(minNsBetween = 4_000_000)

    fun translateTo24(bytes: ByteArray, offset: Int, nowNs: Long): Int? {
        // Emit buffered touch or repeats first
        if (pendingTouch != 0) {
            val isOn = (pendingTouch == 1)
            pendingTouch = 0
            val outStatus = if (lastDeck == 0) {
                if (isOn) DST_NOTE_ON_A else DST_NOTE_OFF_A
            } else {
                if (isOn) DST_NOTE_ON_B else DST_NOTE_OFF_B
            }
            val vel = if (isOn) 0x7F else 0x00
            return Midi24.pack(outStatus, DST_TOUCH_NOTE, vel)
        }

        if (pendingRepeats > 0) {
            pendingRepeats--
            return lastOut24
        }

        val status = bytes[offset].toInt() and 0xFF
        val d1     = bytes[offset + 1].toInt() and 0xFF
        val d2     = bytes[offset + 2].toInt() and 0xFF

        // Touch in
        if (d1 == SRC_TOUCH_NOTE && (status == SRC_TOUCH_ON_STATUS || status == SRC_TOUCH_OFF_STATUS)) {
            // Touch is ambiguous on DJ2GO2; apply to "last moved" deck
            val isOn = (status == SRC_TOUCH_ON_STATUS && d2 != 0)
            val outStatus = if (lastDeck == 0) {
                if (isOn) DST_NOTE_ON_A else DST_NOTE_OFF_A
            } else {
                if (isOn) DST_NOTE_ON_B else DST_NOTE_OFF_B
            }
            val vel = if (isOn) 0x7F else 0x00
            return Midi24.pack(outStatus, DST_TOUCH_NOTE, vel)
        }

        // Turn
        if (d1 != SRC_JOG_CC) return null
        val step = dj2go2Step(d2)
        if (step == 0) return null
        if (!limiter.allow(nowNs)) return null

        val outStatus = when (status) {
            SRC_JOG_A_STATUS -> { lastDeck = 0; DST_CC_A }
            SRC_JOG_B_STATUS -> { lastDeck = 1; DST_CC_B }
            else -> return null
        }

        // Optional: force scratch (touch on) when turning
        if (FORCE_TOUCH_ON_TURN) {
            pendingTouch = 1 // emit touch-on next call
        }

        val outVal = wegoRel(step)
        val packed = Midi24.pack(outStatus, DST_JOG_CC, outVal)
        lastOut24 = packed
        pendingRepeats = (SPEED_MULT - 1).coerceAtLeast(0)
        return packed
    }
}

object CasioJogTranslator {

    val jogMap = mapOf(
//      <midi type="Note" parameter="0x36" channel="0x1"/>
//      <midi type="CC" parameter="0x22" channel="0x1"/>
        0x903B7F to 0x90367F, // Touch Deck A
        0x903B00 to 0x803600, // Release Deck A
//        0xB2103F to 0xB022, // Turn Deck A left | Speeds: from 5 (fastest) to F (slowest)
//        0xB21041 to null, // Turn Deck A right | Speeds: from 9 to 1

//      <midi type="Note" parameter="0x36" channel="0x2"/>
//      <midi type="CC" parameter="0x22" channel="0x2"/>
        0x913B7F to 0x91367F, // Touch Deck B
        0x913B00 to 0x813600, // Release Deck B
//        0xB2113F to 0xB122, // Turn Deck B left | Speeds: from x3F(63) (slowest) to x35(53) (fastest)
//        0xB21141 to null, // Turn Deck B right | Speeds: from x41(65) to x49(73)
    )

    fun translateTo24(bytes: ByteArray, offset: Int): Int? {
        val status = bytes[offset].toInt() and 0xFF
        val d1     = bytes[offset + 1].toInt() and 0xFF
        val d2     = bytes[offset + 2].toInt() and 0xFF


        if (status == 0xB2 && (d1 == 0x10 || d1 == 0x11)) { // is a jog turn
            val ticks = 0x40+(d2-0x40)*3  // map [3F 35] [41 49] -> [-1 -63] [1 63 ]
            when (d1) {
                0x10 -> return Midi24.pack(0xB0, 0x22, ticks) // Deck A
                0x11 -> return Midi24.pack(0xB1, 0x22, ticks) // Deck B
            }
        }

        val key = Midi24.packFrom(bytes, offset)
        return jogMap[key]
//        return Midi24.pack(status, d1, d2)
    }


}

//
//object CasioJogTranslator {
//    // From Mixxx preset:
//    // Touch A: 90 3B 7F / 80 3B 00
//    // Touch B: 91 3B 7F / 81 3B 00
//    // Turn A:  B2 10 vv
//    // Turn B:  B2 11 vv
//    private const val SRC_TOUCH_NOTE = 0x3B
//    private const val SRC_TOUCH_ON_A = 0x90
//    private const val SRC_TOUCH_OFF_A = 0x80
//    private const val SRC_TOUCH_ON_B = 0x91
//    private const val SRC_TOUCH_OFF_B = 0x81
//
//    private const val SRC_TURN_STATUS = 0xB2
//    private const val SRC_TURN_A_CC = 0x10
//    private const val SRC_TURN_B_CC = 0x11
//
//    // Interpret common relative encoders:
//    // 0x01 => +1, 0x7F => -1 (and also allow 0x41..0x7F negative, 0x01..0x3F positive)
//    private fun relStep(v: Int): Int {
//        if (v == 0x01) return +1
//        if (v == 0x7F) return -1
//        // If it uses 2's complement:
//        return if (v >= 0x40) v - 0x80 else v
//    }
//
//    // WeGO targets
//    private const val DST_TOUCH_NOTE = 0x36
//    private const val DST_JOG_CC     = 0x22
//    private const val DST_NOTE_ON_A  = 0x90
//    private const val DST_NOTE_OFF_A = 0x80
//    private const val DST_CC_A       = 0xB0
//    private const val DST_NOTE_ON_B  = 0x91
//    private const val DST_NOTE_OFF_B = 0x81
//    private const val DST_CC_B       = 0xB1
//
//    private fun wegoRel(step: Int): Int = if (step >= 1) 0x41 else 0x3F
//
//    private const val SPEED_MULT = 4
//    private const val FORCE_TOUCH_ON_TURN = true
//
//    private var lastDeck: Int = 0
//    private var pendingRepeats: Int = 0
//    private var pendingTouch: Int = 0
//    private var lastOut24: Int = 0
//
//    private val limiter = RateLimiter(minNsBetween = 4_000_000)
//
//    fun translateTo24(bytes: ByteArray, offset: Int, nowNs: Long): Int? {
//        // Touch: 90 3B 7F
//        // Release: 90 3B 00
//        if (pendingTouch != 0) {
//            val isOn = (pendingTouch == 1)
//            pendingTouch = 0
//            val outStatus = if (lastDeck == 0) {
//                if (isOn) DST_NOTE_ON_A else DST_NOTE_OFF_A
//            } else {
//                if (isOn) DST_NOTE_ON_B else DST_NOTE_OFF_B
//            }
//            val vel = if (isOn) 0x7F else 0x00
//            return Midi24.pack(outStatus, DST_TOUCH_NOTE, vel)
//        }
//
//        if (pendingRepeats > 0) {
//            pendingRepeats--
//            return lastOut24
//        }
//
//        val status = bytes[offset].toInt() and 0xFF
//        val d1     = bytes[offset + 1].toInt() and 0xFF
//        val d2     = bytes[offset + 2].toInt() and 0xFF
//
//        // Touch (per deck on Casio)
//        if (d1 == SRC_TOUCH_NOTE) {
//            when (status) {
//                SRC_TOUCH_ON_A, SRC_TOUCH_OFF_A -> {
//                    lastDeck = 0
//                    val isOn = (status == SRC_TOUCH_ON_A && d2 != 0)
//                    val outStatus = if (isOn) DST_NOTE_ON_A else DST_NOTE_OFF_A
//                    val vel = if (isOn) 0x7F else 0x00
//                    return Midi24.pack(outStatus, DST_TOUCH_NOTE, vel)
//                }
//                SRC_TOUCH_ON_B, SRC_TOUCH_OFF_B -> {
//                    lastDeck = 1
//                    val isOn = (status == SRC_TOUCH_ON_B && d2 != 0)
//                    val outStatus = if (isOn) DST_NOTE_ON_B else DST_NOTE_OFF_B
//                    val vel = if (isOn) 0x7F else 0x00
//                    return Midi24.pack(outStatus, DST_TOUCH_NOTE, vel)
//                }
//            }
//        }
//
//        // Turn
//        if (status != SRC_TURN_STATUS) return null
//        val step = relStep(d2)
//        if (step == 0) return null
//        if (!limiter.allow(nowNs)) return null
//
//        val outStatus = when (d1) {
//            SRC_TURN_A_CC -> { lastDeck = 0; DST_CC_A }
//            SRC_TURN_B_CC -> { lastDeck = 1; DST_CC_B }
//            else -> return null
//        }
//
//        if (FORCE_TOUCH_ON_TURN) {
//            pendingTouch = 1
//        }
//
//        val outVal = wegoRel(step)
//        val packed = Midi24.pack(outStatus, DST_JOG_CC, outVal)
//        lastOut24 = packed
//        pendingRepeats = (SPEED_MULT - 1).coerceAtLeast(0)
//        return packed
//    }
//}

object CasioButtonTranslator {
    val shiftOnMap = mapOf(
        0x90267F to 0x94437F, // FX1 type="Note" parameter="0x43" channel="0x5" = 0x95437F
        0x90277F to 0x94447F, // FX2
        0x90287F to 0x94457F, // FX3
        0x902A7F to 0x905F7F, // Remove Cue 1
        0x902B7F to 0x90607F, // Remove Cue 2
        0x902C7F to 0x90617F, // Remove Cue 3
    )

    val readOnlyMap = mapOf(
        0x20 to null , // -        (Vestax pitch bend - button; WeGO uses jog/pitch bend, no dedicated +/- button)
        0x21 to null , // +        (same)
        0x22 to null , // FX ON    (no clear direct FX ON button in this mapping)
        0x23 to null , // half     (WeGO uses AutoLoopSelect knob, not half button)
        0x24 to 0x14 , // auto loop       (WeGO2: Note 0x14 = AutoLoopTrigger)
        0x25 to null , // double   (same)
        0x26 to null , // FX1 or 1/8      (no dedicated loop-size preset button)
        0x27 to null , // FX2 or 1/4      (same)
        0x28 to null , // FX3 or 1/2      (same)
        0x29 to null , //
        0x2A to 0x2E , // Clear 1 or Cue 1             (WeGO2: Note 0x2E = Locator1Control)
        0x2B to 0x2F , // Clear 2 or Cue 2             (WeGO2: Note 0x2F = Locator2Control)
        0x2C to 0x30 , // Clear 3 or Cue 3             (WeGO2: Note 0x30 = Locator3Control)

        0x2D to null , // scratch on/off (no clear scratch toggle button; jog touch exists, but not a toggle command)
        0x2E to null , // play/pause Done somewhere else
        0x2F to null , // SET      (Vestax hotcue mode concept; WeGO uses direct locator buttons instead)
        0x30 to null , // Jump to   (same reason)
        0x31 to null , // Sync              (WeGO2: Note 0x58)
//            0x32 to 0x , //

        // SAMPLERS
        0x62 to 0x3C , // 1
        0x63 to 0x3E , // 2
        0x64 to 0x40 , // 3
        0x65 to 0x42 , // 4
        0x66 to null , // 5
        0x67 to null , // 6
    )
    fun translateTo24(bytes: ByteArray, offset: Int): Int? {

        val key = Midi24.packFrom(bytes, offset)

        // Button releases - forward jog release first
        if (key==0x903B00) return 0x803600
        if (key==0x913B00) return 0x813600
        if ((key and 0xFF) == 0x00) return 0x000000

        // Shift behavior  ----------------
        if (isShiftOn) {
            val new = shiftOnMap[key]
            if (new!=null) return new
        }
        // Read Shift input
        if (key==0x92207F) {isShiftOn=true; log("Shift is ON"); return 0x000000}
        if (key==0x922000) {isShiftOn=false; log("Shift is OFF"); return 0x000000}

        // Parsing
        val status = bytes[offset].toInt() and 0xFF
        val cc = bytes[offset + 1].toInt() and 0xFF
        val value = bytes[offset + 2].toInt() and 0xFF

        val isAButton = (status == 0x90 || status == 0x91)
        if (!isAButton) return null

        val newCC = readOnlyMap[cc] ?: return null

        return Midi24.pack(status, newCC, value)
    }
}

object CasioFXTranslator {
    fun translateTo24(bytes: ByteArray, offset: Int): Int? {
        var status = bytes[offset].toInt() and 0xFF
        var cc = bytes[offset + 1].toInt() and 0xFF
        val value = bytes[offset + 2].toInt() and 0xFF

        // FILTER
        val isKnob = (status == 0xB0 || status == 0xB1)
        if (!isKnob) return null

        // Setters
        val setGain : (Int) -> Unit = { newCC ->
            status = 0xB6 // all gains use Channel 7
            cc = newCC
        }
        val setFX : (Int) -> Unit = { newCC ->
            status = when (status)  {
                0xB0 -> 0xB4
                0xB1 -> 0xB5
                else -> 0x00
            }
            cc = newCC
        }

        //
        when (cc) {
            0x10 -> setFX(0x02)   // FX Param for slot 1
            0x11 -> setGain(0x03) // Gain A
            0x1C -> setGain(0x04) // Gain B
            0x1A -> setFX(0x07)   // Filter button -> Cross DJ Bi-Filter FX
        }

        return Midi24.pack(status, cc, value)
    }

}

/** -------------------------
 *  LED
 *  ------------------------- */
// Set LEDs to turn on after a given command
// -> PB: there's no feedback
var LEDMap = mapOf<String, String> (
    "test" -> "test",
)
