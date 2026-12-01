package com.example.djcontrollerbridge

import android.content.Context

/**
 * A generic binding from the CrossDJ "truth" file:
 * type: "Note" or "CC"
 * ch0: 0-based MIDI channel (0..15)
 * param: note number or CC number (0..127)
 */
data class MidiBind(val type: String, val ch0: Int, val param: Int) {
    fun statusBase(): Int = when (type) {
        "CC" -> 0xB0
        "Note" -> 0x90
        else -> 0
    }

    fun status(): Int = statusBase() or (ch0 and 0x0F)
}

public class TargetProfile private constructor(
    val aliasToBind: Map<String, MidiBind>
) {
    companion object {
        fun fromDdjTruthFile(ctx: Context, assetPath: String): TargetProfile {
            val aliasToBind = MixvibesMappingParser.parseAliasToBind(ctx, assetPath)
            return TargetProfile(aliasToBind)
        }
    }

    fun bind(alias: String): MidiBind? = aliasToBind[alias]
}

/**
 * Encode Actions into DDJ-WeGO truth MIDI expected by Cross DJ.
 *
 * This is the Action->Target MIDI direction (for jog/pitch/eq/browse/load, and also buttons if you want).
 */
class DdjWegoTargetEncoder(private val p: TargetProfile) {

    private fun deckToPlayerHex(deck: Int) = when (deck) {
        1 -> 0x1
        2 -> 0x2
        else -> 0x1
    }

    private fun deckToMixerLetter(deck: Int) = if (deck == 1) "A" else "B"

    private fun noteMsg(bind: MidiBind, vel: Int): ByteArray =
        byteArrayOf(
            bind.status().toByte(),
            (bind.param and 0x7F).toByte(),
            (vel and 0x7F).toByte()
        )

    private fun ccMsg(bind: MidiBind, value: Int): ByteArray =
        byteArrayOf(
            bind.status().toByte(),
            (bind.param and 0x7F).toByte(),
            (value and 0x7F).toByte()
        )

    private fun v01To7(v: Float): Int {
        val clamped = when {
            v < 0f -> 0f
            v > 1f -> 1f
            else -> v
        }
        return (clamped * 127f + 0.5f).toInt()
    }

    fun encode(a: Action): ByteArray? {
        return when (a) {

            is Action.Button -> {
                val player = deckToPlayerHex(a.deck)
                val alias = when (a.id) {
                    Btn.PLAY -> "fam(Player)[0x${player.toString(16)}].PlayPause"
                    Btn.CUE  -> "fam(Player)[0x${player.toString(16)}].Cue"
                    Btn.SYNC -> "fam(Player)[0x${player.toString(16)}].SyncWithMaster"
                }

                val b = p.bind(alias) ?: return null
                if (b.type != "Note") return null

                val vel = if (a.pressed) 0x7F else 0x00
                noteMsg(b, vel)
            }

            is Action.Load -> {
                val alias = if (a.deck == 1) "fam(Tracker).LoadInPlayerA" else "fam(Tracker).LoadInPlayerB"
                val b = p.bind(alias) ?: return null
                if (b.type != "Note") return null
                noteMsg(b, 0x7F) // press only
            }

            is Action.BrowseTurn -> {
                val b = p.bind("fam(Tracker).TracksBrowse") ?: return null
                if (b.type != "CC") return null
                // Typical relative convention CrossDJ tends to accept:
                // +1 => 1, -1 => 127
                val v = if (a.ticks > 0) 1 else 127
                ccMsg(b, v)
            }

            is Action.BrowsePress -> {
                // Optional: some mappings use GoToItem as a NOTE in the truth file,
                // but it's not guaranteed in every mapping. You can add it later if needed.
                null
            }

            is Action.JogTurn -> {
                val player = deckToPlayerHex(a.deck)
                val b = p.bind("fam(Player)[0x${player.toString(16)}].ComboJog") ?: return null
                if (b.type != "CC") return null
                val v = if (a.ticks > 0) 1 else 127
                ccMsg(b, v)
            }

            is Action.Pitch -> {
                val player = deckToPlayerHex(a.deck)
                val b = p.bind("fam(Player)[0x${player.toString(16)}].PitchValue") ?: return null
                if (b.type != "CC") return null
                ccMsg(b, v01To7(a.value01))
            }

            is Action.Eq -> {
                val letter = deckToMixerLetter(a.deck)
                val alias = when (a.band) {
                    EqBand.LOW  -> "fam(Mixer).BassGain$letter"
                    EqBand.MID  -> "fam(Mixer).MidGain$letter"
                    EqBand.HIGH -> "fam(Mixer).TrebleGain$letter"
                }

                val b = p.bind(alias) ?: return null
                if (b.type != "CC") return null
                ccMsg(b, v01To7(a.value01))
            }

            is Action.JogTouch -> null // not wired yet (depends on your controller)
        }
    }
}

/* -----------------------------------------------------------------------
   Minimal Action layer types.
   If you already defined these elsewhere, remove this section to avoid duplicates.
   ----------------------------------------------------------------------- */

sealed class Action {
    data class Button(val deck: Int, val id: Btn, val pressed: Boolean) : Action()
    data class Load(val deck: Int) : Action()

    data class BrowseTurn(val ticks: Int) : Action()
    data class BrowsePress(val pressed: Boolean) : Action()

    data class JogTurn(val deck: Int, val ticks: Int, val mode: JogMode) : Action()
    data class JogTouch(val deck: Int, val touched: Boolean) : Action()

    data class Pitch(val deck: Int, val value01: Float) : Action() // 0..1
    data class Eq(val deck: Int, val band: EqBand, val value01: Float) : Action() // 0..1
}

enum class Btn { PLAY, CUE, SYNC }
enum class EqBand { LOW, MID, HIGH }
enum class JogMode { NUDGE, SCRATCH }
