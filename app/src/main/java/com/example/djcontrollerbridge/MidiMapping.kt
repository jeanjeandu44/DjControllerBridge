package com.example.djcontrollerbridge

import android.content.Context
import android.util.Xml
import org.xmlpull.v1.XmlPullParser

/**
 * Fast translator:
 *  - hw -> app : DJ2GO2 (or other HW) controls -> U-Mix Pro 2 controls
 *  - app -> hw : U-Mix Pro 2 Play LED feedback -> HW Play LED
 *
 * All hot-path work is just HashMap lookups.
 */
class MidiTranslator(
    val hwToApp: HashMap<Int, Int>,
    val appToHw: HashMap<Int, Int>
) {
    companion object {
        // Pack 3 bytes into one Int for fast keying.
        fun pack(status: Int, d1: Int, d2: Int): Int =
            ((status and 0xFF) shl 16) or ((d1 and 0xFF) shl 8) or (d2 and 0xFF)

        fun b0(k: Int): Int = (k ushr 16) and 0xFF
        fun b1(k: Int): Int = (k ushr 8) and 0xFF
        fun b2(k: Int): Int = k and 0xFF

        /**
         * Build translator from two Mixxx-style .midi.xml files (assets paths).
         * Example assets:
         *  - mappings/DJ2GO2_MIDI.midi.xml
         *  - mappings/MixVibes U-Mix Control Pro 2.midi.xml
         */
        fun fromMixxxXml(
            ctx: Context,
            hwXmlAssetPath: String,
            targetXmlAssetPath: String
        ): MidiTranslator {

            val wanted = setOf("play", "cue_default", "beatsync")

            val hwDoc = MxMixxxDoc.parse(ctx, hwXmlAssetPath)
            val tgtDoc = MxMixxxDoc.parse(ctx, targetXmlAssetPath)

            val hwButtons = hwDoc.findButtonBindings(wanted)
            val tgtButtons = tgtDoc.findButtonBindings(wanted)

            val hwLedPlay = hwDoc.findLedBindings("play") // deck -> led binding

            val hwToApp = HashMap<Int, Int>(256)
            val appToHw = HashMap<Int, Int>(256)

            // ---- HW -> APP : Play/Cue/Sync Deck 1/2 ----
            for (key in wanted) {
                for (deck in 1..2) {
                    val hw = hwButtons[MxKeyDeck(key, deck)] ?: continue
                    val tgt = tgtButtons[MxKeyDeck(key, deck)] ?: continue

                    // Target expects NoteOn for press (vel=127) and NoteOn vel=0 for release.
                    val tgtNoteOnStatus = 0x90 or (tgt.channel and 0x0F)
                    val tgtPress = pack(tgtNoteOnStatus, tgt.note, 0x7F)
                    val tgtRelease = pack(tgtNoteOnStatus, tgt.note, 0x00)

                    // HW patterns: map common press/release shapes.
                    // Press: NoteOn vel=127 or vel=1
                    hwToApp[pack(hw.statusOn, hw.note, 0x7F)] = tgtPress
                    hwToApp[pack(hw.statusOn, hw.note, 0x01)] = tgtPress

                    // Release: either NoteOff 00 or NoteOn vel=0
                    hwToApp[pack(hw.statusOn, hw.note, 0x00)] = tgtRelease // noteOn vel 0 release
                    hw.statusOff?.let { off ->
                        hwToApp[pack(off, hw.note, 0x00)] = tgtRelease
                    }
                }
            }

            // ---- APP -> HW : Play LED Deck 1/2 ----
            // We convert U-Mix Pro 2 play note on/off into HW LED on/off.
            if (hwLedPlay != null) {
                for (deck in 1..2) {
                    val tgtPlay = tgtButtons[MxKeyDeck("play", deck)]
                    val hwLed = hwLedPlay[deck]
                    if (tgtPlay != null && hwLed != null) {
                        val tgtStatus = 0x90 or (tgtPlay.channel and 0x0F)
                        val note = tgtPlay.note

                        val appOn = pack(tgtStatus, note, 0x7F)
                        val appOff = pack(tgtStatus, note, 0x00)
                        val appOff2 = pack(0x80 or (tgtPlay.channel and 0x0F), note, 0x00) // defensive

                        val hwOn = pack(hwLed.status, hwLed.note, hwLed.on)
                        val hwOff = pack(hwLed.status, hwLed.note, hwLed.off)

                        appToHw[appOn] = hwOn
                        appToHw[appOff] = hwOff
                        appToHw[appOff2] = hwOff
                    }
                }
            }
            log("Translator : ${hwToApp.size} -> ${appToHw.size}")
            hwToApp.entries.forEach { entry ->
                log("${entry.key} -> ${entry.value}")
            }

            return MidiTranslator(hwToApp, appToHw)
        }

        fun fromHwMixxxToTargetMixvibes(
            ctx: Context,
            hwMixxxAssetPath: String,
            targetMixvibesAssetPath: String
        ): MidiTranslator {

            val hwDoc = MxMixxxDoc.parse(ctx, hwMixxxAssetPath)              // Mixxx parser (DJ2GO2)
            val tgtDoc = MxMixvibesDoc.parse(ctx, targetMixvibesAssetPath)   // NEW MixVibes parser (U-Mix Pro 2)

            // Mixxx keys we expect on the HW side:
            val hwKeys = mapOf(
                "play" to "play",
                "cue_default" to "cue_default",
                "sync_enabled" to "sync_enabled"
            )

            // Map each “action” to the MixVibes alias:
            val tgtAliases = mapOf(
                "play" to "fam(Player)[0x%X].PlayPause",
                "cue_default" to "fam(Player)[0x%X].Cue",
                "sync_enabled" to "fam(Player)[0x%X].Sync"
            )

            val hwButtons = hwDoc.findButtonBindings(setOf("play", "cue_default", "sync_enabled"))
            val tgtButtons = tgtDoc.findByAliasPrefix("fam(Player)") // alias -> (channel,note)

            val hwToApp = HashMap<Int, Int>(256)
            val appToHw = HashMap<Int, Int>(0) // (LED later)

            for (deck in 1..2) {
                val deckHex = deck // MixVibes uses 0x1, 0x2 in the alias
                for ((action, fmt) in tgtAliases) {
                    val alias = fmt.format(deckHex)

                    val hw = hwButtons[MxKeyDeck(hwKeys[action]!!, deck)] ?: continue
                    val tgt = tgtButtons[alias] ?: continue

                    // Target side: CrossDJ mapping expects NoteOn press (127) and NoteOn release (0).
                    val tgtStatus = 0x90 or (tgt.channel and 0x0F)
                    val tgtPress = MidiTranslator.pack(tgtStatus, tgt.note, 0x7F)
                    val tgtRelease = MidiTranslator.pack(tgtStatus, tgt.note, 0x00)

                    // HW side: common press/release patterns
                    hwToApp[MidiTranslator.pack(hw.statusOn, hw.note, 0x7F)] = tgtPress
                    hwToApp[MidiTranslator.pack(hw.statusOn, hw.note, 0x01)] = tgtPress
                    hwToApp[MidiTranslator.pack(hw.statusOn, hw.note, 0x00)] = tgtRelease
                    hw.statusOff?.let { off ->
                        hwToApp[MidiTranslator.pack(off, hw.note, 0x00)] = tgtRelease
                    }
                }
            }

            return MidiTranslator(hwToApp, appToHw)
        }

    }

    fun translateHwToApp(msg: ByteArray): ByteArray? {
        if (msg.size < 3) return null
        val k = pack(msg[0].toInt(), msg[1].toInt(), msg[2].toInt())
        val out = hwToApp[k] ?: return null
        return byteArrayOf(b0(out).toByte(), b1(out).toByte(), b2(out).toByte())
    }

    fun translateAppToHw(msg: ByteArray): ByteArray? {
        if (msg.size < 3) return null
        val k = pack(msg[0].toInt(), msg[1].toInt(), msg[2].toInt())
        val out = appToHw[k] ?: return null
        return byteArrayOf(b0(out).toByte(), b1(out).toByte(), b2(out).toByte())
    }
}

/** Key used to look up bindings per deck. */
data class MxKeyDeck(val key: String, val deck: Int)

/** Input binding (button). */
data class MxButtonBinding(
    val deck: Int,
    val channel: Int,   // 0..15
    val note: Int,      // 0..127
    val statusOn: Int,  // e.g. 0x90 | ch
    val statusOff: Int? // e.g. 0x80 | ch (optional)
)

/** LED binding from <output>. */
data class MxLedBinding(
    val deck: Int,
    val status: Int,
    val note: Int,
    val on: Int,
    val off: Int
)

/**
 * Parser for Mixxx-style .midi.xml
 * We only support the fields we need.
 */
class MxMixxxDoc(
    val controls: List<MxControlRow>,
    val outputs: List<MxOutputRow>
) {
    companion object {
        fun parse(ctx: Context, assetPath: String): MxMixxxDoc {
            ctx.assets.open(assetPath).use { input ->
                val p = Xml.newPullParser()
                p.setInput(input, "UTF-8")

                val controls = mutableListOf<MxControlRow>()
                val outputs = mutableListOf<MxOutputRow>()

                var event = p.eventType

                var group: String? = null
                var key: String? = null
                var status: Int? = null
                var midino: Int? = null
                var on: Int? = null
                var off: Int? = null

                fun reset() {
                    group = null; key = null; status = null; midino = null; on = null; off = null
                }

                while (event != XmlPullParser.END_DOCUMENT) {
                    when (event) {
                        XmlPullParser.START_TAG -> {
                            when (p.name) {
                                "control", "output" -> reset()
                                "group" -> group = p.nextText().trim()
                                "key" -> key = p.nextText().trim()
                                "status" -> status = parseHexInt(p.nextText().trim())
                                "midino" -> midino = parseHexInt(p.nextText().trim())
                                "on" -> on = parseHexInt(p.nextText().trim())
                                "off" -> off = parseHexInt(p.nextText().trim())
                            }
                        }
                        XmlPullParser.END_TAG -> {
                            when (p.name) {
                                "control" -> {
                                    if (group != null && key != null && status != null && midino != null) {
                                        controls += MxControlRow(group!!, key!!, status!!, midino!!)
                                    }
                                }
                                "output" -> {
                                    if (group != null && key != null && status != null && midino != null && on != null && off != null) {
                                        outputs += MxOutputRow(group!!, key!!, status!!, midino!!, on!!, off!!)
                                    }
                                }
                            }
                        }
                    }
                    event = p.next()
                }

                return MxMixxxDoc(controls, outputs)
            }
        }

        private fun parseHexInt(s: String): Int {
            val t = s.trim().lowercase()
            return if (t.startsWith("0x")) t.substring(2).toInt(16) else t.toInt()
        }
    }

    fun findButtonBindings(wantedKeys: Set<String>): Map<MxKeyDeck, MxButtonBinding> {
        val grouped = HashMap<MxKeyDeck, MutableList<MxControlRow>>()
        for (c in controls) {
            val deck = deckFromGroup(c.group) ?: continue
            if (c.key !in wantedKeys) continue
            grouped.getOrPut(MxKeyDeck(c.key, deck)) { mutableListOf() }.add(c)
        }

        val out = HashMap<MxKeyDeck, MxButtonBinding>()
        for ((kd, rows) in grouped) {
            val noteOn = rows.firstOrNull { (it.status and 0xF0) == 0x90 }
            val noteOff = rows.firstOrNull { (it.status and 0xF0) == 0x80 }

            when {
                noteOn != null -> {
                    val ch = noteOn.status and 0x0F
                    val note = noteOn.midino and 0x7F
                    val offStatus = rows.firstOrNull {
                        (it.status and 0xF0) == 0x80 && (it.midino and 0x7F) == note
                    }?.status

                    out[kd] = MxButtonBinding(kd.deck, ch, note, noteOn.status, offStatus)
                }
                noteOff != null -> {
                    val ch = noteOff.status and 0x0F
                    val note = noteOff.midino and 0x7F
                    out[kd] = MxButtonBinding(kd.deck, ch, note, 0x90 or ch, noteOff.status)
                }
            }
        }

        return out
    }

    fun findLedBindings(keyWanted: String): Map<Int, MxLedBinding>? {
        val decked = HashMap<Int, MxLedBinding>()
        for (o in outputs) {
            val deck = deckFromGroup(o.group) ?: continue
            if (o.key != keyWanted) continue
            decked[deck] = MxLedBinding(deck, o.status, o.midino and 0x7F, o.on and 0x7F, o.off and 0x7F)
        }
        return if (decked.isEmpty()) null else decked
    }

    private fun deckFromGroup(group: String): Int? = when (group.trim()) {
        "[Channel1]" -> 1
        "[Channel2]" -> 2
        else -> null
    }
}

data class MxControlRow(val group: String, val key: String, val status: Int, val midino: Int)
data class MxOutputRow(val group: String, val key: String, val status: Int, val midino: Int, val on: Int, val off: Int)

data class MxTgtBinding(val channel: Int, val note: Int)

class MxMixvibesDoc private constructor(
    private val aliasToBinding: Map<String, MxTgtBinding>
) {
    companion object {
        fun parse(ctx: Context, assetPath: String): MxMixvibesDoc {
            val map = HashMap<String, MxTgtBinding>()

            ctx.assets.open(assetPath).use { input ->
                val p = Xml.newPullParser()
                p.setInput(input, "UTF-8")

                var event = p.eventType

                var currentAlias: String? = null
                var currentType: String? = null
                var currentParam: String? = null
                var currentChannel: String? = null

                while (event != XmlPullParser.END_DOCUMENT) {
                    if (event == XmlPullParser.START_TAG) {
                        when (p.name) {
                            "control" -> {
                                val a = p.getAttributeValue(null, "alias")
                                if (a != null) currentAlias = a
                            }
                            "midi" -> {
                                currentType = p.getAttributeValue(null, "type")
                                currentParam = p.getAttributeValue(null, "parameter")
                                currentChannel = p.getAttributeValue(null, "channel")
                            }
                        }
                    }

                    if (event == XmlPullParser.END_TAG && p.name == "mapping") {
                        // commit if it looks like a note mapping + alias
                        val alias = currentAlias
                        val type = currentType
                        val param = currentParam
                        val ch = currentChannel

                        if (alias != null && type == "Note" && param != null && ch != null) {
                            val note = parseHexInt(param) and 0x7F
                            val channel = (parseHexInt(ch) - 1) and 0x0F
                            // NOTE: MixVibes files typically store channel as 0x1..0x10, while MIDI status uses 0..15.
                            map[alias] = MxTgtBinding(channel, note)
                        }

                        currentAlias = null
                        currentType = null
                        currentParam = null
                        currentChannel = null
                    }

                    event = p.next()
                }
            }

            return MxMixvibesDoc(map)
        }

        private fun parseHexInt(s: String): Int {
            val t = s.trim().lowercase()
            return if (t.startsWith("0x")) t.substring(2).toInt(16) else t.toInt()
        }
    }

    fun findByAliasPrefix(prefix: String): Map<String, MxTgtBinding> =
        aliasToBinding.filterKeys { it.startsWith(prefix) }
}
