package com.example.djcontrollerbridge

import android.content.Context
import org.xmlpull.v1.XmlPullParser

/**
 * Parses Cross DJ / MixVibes mapping format:
 * <control alias="fam(Player)[0x1].PlayPause"> ... <midi type="Note" channel="0x1" parameter="0xb" ... />
 *
 * We extract the FIRST <midi> inside each <mapping> and the FIRST <control alias="...">.
 * Order does not matter (events first or controls first).
 */
object MixvibesMappingParser {

    fun parseAliasToBind(ctx: Context, assetPath: String): Map<String, MidiBind> {
        val map = HashMap<String, MidiBind>()

        ctx.assets.open(assetPath).use { input ->
            val p = android.util.Xml.newPullParser()
            p.setInput(input, "UTF-8")

            var event = p.eventType

            var currentAlias: String? = null
            var midiType: String? = null
            var midiParam: String? = null
            var midiChannel: String? = null

            while (event != XmlPullParser.END_DOCUMENT) {
                when (event) {
                    XmlPullParser.START_TAG -> {
                        when (p.name) {
                            "mapping" -> {
                                // reset per mapping block
                                currentAlias = null
                                midiType = null
                                midiParam = null
                                midiChannel = null
                            }
                            "midi" -> {
                                // keep first midi inside mapping
                                if (midiType == null) {
                                    midiType = p.getAttributeValue(null, "type")   // "Note" or "CC"
                                    midiParam = p.getAttributeValue(null, "parameter")
                                    midiChannel = p.getAttributeValue(null, "channel")
                                }
                            }
                            "control" -> {
                                if (currentAlias == null) {
                                    currentAlias = p.getAttributeValue(null, "alias")
                                }
                            }
                        }
                    }

                    XmlPullParser.END_TAG -> {
                        if (p.name == "mapping") {
                            val alias = currentAlias
                            val type = midiType
                            val param = midiParam
                            val ch = midiChannel

                            if (alias != null && type != null && param != null && ch != null) {
                                val pInt = parseHexInt(param) and 0x7F

                                // MixVibes channels are 1-based: 0x1 means MIDI channel 1
                                val ch1 = parseHexInt(ch)
                                val ch0 = (ch1 - 1) and 0x0F

                                if (type == "Note" || type == "CC") {
                                    map[alias] = MidiBind(type, ch0, pInt)
                                }
                            }
                        }
                    }
                }

                event = p.next()
            }
        }

        return map
    }

    private fun parseHexInt(s: String): Int {
        val t = s.trim().lowercase()
        return if (t.startsWith("0x")) t.substring(2).toInt(16) else t.toInt()
    }
}

/**
 * Build translator: HW Mixxx (DJ2GO2 etc) -> Target Mixvibes mapping (DDJ-WeGO2 truth file)
 * Controls: Play/Cue/Sync (decks 1 & 2)
 *
 * This is your fast Int->Int map path (great for buttons).
 */
object TranslatorBuilder {

    fun buildDj2go2ToWego2(
        ctx: Context,
        hwMixxxAsset: String,
        wego2MixvibesAsset: String
    ): MidiTranslator {

        val hwDoc = MxMixxxDoc.parse(ctx, hwMixxxAsset)

        // HW uses these Mixxx keys:
        val wantedHwKeys = setOf("play", "cue_default", "beatsync")

        val hwButtons = hwDoc.findButtonBindings(wantedHwKeys)

        // Target uses these aliases:
        val aliasToBind = MixvibesMappingParser.parseAliasToBind(ctx, wego2MixvibesAsset)

        log("HW buttons parsed = ${hwButtons.size}")
        log("DDJ binds parsed = ${aliasToBind.size}")
        log("DDJ has deck1 PlayPause? " + aliasToBind.containsKey("fam(Player)[0x1].PlayPause"))
        log("DDJ has deck1 SyncWithMaster? " + aliasToBind.containsKey("fam(Player)[0x1].SyncWithMaster"))

        fun alias(deck: Int, name: String) = "fam(Player)[0x${deck.toString(16).uppercase()}].$name"

        val hwToApp = HashMap<Int, Int>(256)
        val appToHw = HashMap<Int, Int>(0) // LEDs later

        val actionToAliasName = mapOf(
            "play" to "PlayPause",
            "cue_default" to "Cue",
            "beatsync" to "SyncWithMaster"
        )

        for (deck in 1..2) {
            for (hwKey in wantedHwKeys) {
                val hw = hwButtons[MxKeyDeck(hwKey, deck)] ?: continue

                val tgtAlias = alias(deck, actionToAliasName[hwKey]!!)
                val tgt = aliasToBind[tgtAlias] ?: continue

                // For these actions, we expect NOTE bindings in the target truth file.
                if (tgt.type != "Note") continue

                val tgtStatus = 0x90 or (tgt.ch0 and 0x0F)
                val pressOut = MidiTranslator.pack(tgtStatus, tgt.param, 0x7F)
                val releaseOut = MidiTranslator.pack(tgtStatus, tgt.param, 0x00)

                // Map common HW press/release shapes
                hwToApp[MidiTranslator.pack(hw.statusOn, hw.note, 0x7F)] = pressOut
                hwToApp[MidiTranslator.pack(hw.statusOn, hw.note, 0x01)] = pressOut

                // Releases
                hwToApp[MidiTranslator.pack(hw.statusOn, hw.note, 0x00)] = releaseOut // note-on vel 0
                hw.statusOff?.let { off ->
                    hwToApp[MidiTranslator.pack(off, hw.note, 0x00)] = releaseOut
                }
            }
        }

        log("Translator: ${hwToApp.size} -> ${appToHw.size}")
        return MidiTranslator(hwToApp, appToHw)
    }

    /**
     * Optional: Mixxx->Mixxx mapping (not used for Cross DJ truth, but kept here if you want).
     */
    fun buildMixxxToMixxx(
        ctx: Context,
        hwMixxxAsset: String,
        targetMixxxAsset: String
    ): MidiTranslator {

        val wanted = setOf("play", "cue_default", "sync_enabled")

        val hwDoc = MxMixxxDoc.parse(ctx, hwMixxxAsset)
        val tgtDoc = MxMixxxDoc.parse(ctx, targetMixxxAsset)

        val hwButtons = hwDoc.findButtonBindings(wanted)
        val tgtButtons = tgtDoc.findButtonBindings(wanted)

        // LEDs: use outputs "play" from HW side (DJ2GO2)
        val hwPlayLed = hwDoc.findLedBindings("play") // deck -> LedBinding

        val hwToApp = HashMap<Int, Int>(256)
        val appToHw = HashMap<Int, Int>(256)

        // -------- HW -> APP (buttons) --------
        for (deck in 1..2) {
            for (k in wanted) {
                val hw = hwButtons[MxKeyDeck(k, deck)] ?: continue
                val tgt = tgtButtons[MxKeyDeck(k, deck)] ?: continue

                val tgtStatus = 0x90 or (tgt.channel and 0x0F)
                val pressOut = MidiTranslator.pack(tgtStatus, tgt.note, 0x7F)
                val releaseOut = MidiTranslator.pack(tgtStatus, tgt.note, 0x00)

                hwToApp[MidiTranslator.pack(hw.statusOn, hw.note, 0x7F)] = pressOut
                hwToApp[MidiTranslator.pack(hw.statusOn, hw.note, 0x01)] = pressOut
                hwToApp[MidiTranslator.pack(hw.statusOn, hw.note, 0x00)] = releaseOut
                hw.statusOff?.let { off ->
                    hwToApp[MidiTranslator.pack(off, hw.note, 0x00)] = releaseOut
                }
            }
        }

        // -------- APP -> HW (Play LED only for now) --------
        for (deck in 1..2) {
            val tgtPlay = tgtButtons[MxKeyDeck("play", deck)] ?: continue
            val hwLed = hwPlayLed?.get(deck) ?: continue

            val tgtCh = tgtPlay.channel and 0x0F
            val tgtNote = tgtPlay.note and 0x7F

            val tgtOn = MidiTranslator.pack(0x90 or tgtCh, tgtNote, 0x7F)
            val tgtOff = MidiTranslator.pack(0x90 or tgtCh, tgtNote, 0x00)
            val tgtOff2 = MidiTranslator.pack(0x80 or tgtCh, tgtNote, 0x00)

            val hwOn = MidiTranslator.pack(hwLed.status, hwLed.note, hwLed.on)
            val hwOff = MidiTranslator.pack(hwLed.status, hwLed.note, hwLed.off)

            appToHw[tgtOn] = hwOn
            appToHw[tgtOff] = hwOff
            appToHw[tgtOff2] = hwOff
        }

        log("Translator: ${hwToApp.size} -> ${appToHw.size}")
        return MidiTranslator(hwToApp, appToHw)
    }
}
