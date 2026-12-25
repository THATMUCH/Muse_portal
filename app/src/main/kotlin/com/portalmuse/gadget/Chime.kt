package com.portalmuse.gadget

import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Handler
import android.os.Looper

/** Short beeps: "I heard you" and "look at the screen". Alarms and timers do not use this. */
object Chime {
    /** While this is true, these beeps stay silent. Quiet hours set it; a wake-up alarm does not. */
    @Volatile var silenced: () -> Boolean = { false }

    /** Short: you can already speak while it plays. */
    fun heard() = play(ToneGenerator.TONE_PROP_BEEP, 100)

    fun alert() = play(ToneGenerator.TONE_PROP_BEEP2, 400)

    /** In a call: Muse has finished, the turn comes back. */
    fun yourTurn() = play(ToneGenerator.TONE_PROP_ACK, 90, 40)

    /** In a call: what was said was not understood. */
    fun lost() = play(ToneGenerator.TONE_PROP_NACK, 160, 55)

    private fun play(tone: Int, millis: Int, loudness: Int = 70) {
        if (silenced()) return
        val generator = try {
            ToneGenerator(AudioManager.STREAM_MUSIC, loudness)
        } catch (e: RuntimeException) {
            return
        }
        generator.startTone(tone, millis)
        Handler(Looper.getMainLooper()).postDelayed(generator::release, millis + 200L)
    }
}
