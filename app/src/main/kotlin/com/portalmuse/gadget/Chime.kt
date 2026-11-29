package com.portalmuse.gadget

import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Handler
import android.os.Looper

/** Short beeps: "I heard you" and "look at the screen". */
object Chime {
    /** Short: you can already speak while it plays. */
    fun heard() = play(ToneGenerator.TONE_PROP_BEEP, 100)

    fun alert() = play(ToneGenerator.TONE_PROP_BEEP2, 400)

    /** A call has just connected: the person's turn. */
    fun yourTurn() = play(ToneGenerator.TONE_PROP_ACK, 90, 40)

    private fun play(tone: Int, millis: Int, loudness: Int = 70) {
        val generator = try {
            ToneGenerator(AudioManager.STREAM_MUSIC, loudness)
        } catch (e: RuntimeException) {
            return
        }
        generator.startTone(tone, millis)
        Handler(Looper.getMainLooper()).postDelayed(generator::release, millis + 200L)
    }
}
