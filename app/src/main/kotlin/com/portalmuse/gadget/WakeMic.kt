package com.portalmuse.gadget

import android.media.AudioRecord
import android.util.Log
import com.portalmuse.core.PreRoll
import com.portalmuse.core.Upsampler
import com.portalmuse.core.WakePreRollMode
import com.portalmuse.core.WakeVideoPreRoll
import java.util.concurrent.atomic.AtomicBoolean

/** 40 ms at 16 kHz, that is one call chunk once converted to 24 kHz. */
private const val INPUT_BYTES = 640 * 2
/** At most 15 s kept during connection. */
private const val KEPT_FRAMES = 15_000 / 40

/**
 * The listening microphone, left open after "Hey Muse": the call takes over capture without a gap, including
 * what is said while connecting. The sound stays in memory and only leaves if the call opens; [close] forgets
 * it and releases the microphone.
 */
class WakeMic(
    private val recorder: AudioRecord,
    /** Sound already read that follows the wake word: 16 kHz, 16 bit little-endian. Handed out first. */
    private val head: ByteArray = ByteArray(0),
) : AutoCloseable {
    private val closed = AtomicBoolean()
    private var used = 0
    @Volatile private var beepAtMillis = 0L
    private val preRoll = PreRoll(::capture, KEPT_FRAMES)

    /** The wake beep is about to play. Chunks from this moment for [WakeVideoPreRoll.BEEP_MILLIS] are not sent. */
    fun noteBeep() {
        beepAtMillis = System.currentTimeMillis()
    }

    /**
     * When the media path connects. [WakePreRollMode.LIVE] drops the backlog except the short tail, and never
     * the beep. [WakePreRollMode.CATCH_UP] leaves the queue as it is.
     */
    fun align(mode: WakePreRollMode) {
        var total = 0
        var kept = 0
        val connectedAt = System.currentTimeMillis()
        preRoll.retain { capturedAt ->
            total++
            WakeVideoPreRoll.keeps(capturedAt, connectedAt, beepAtMillis, mode).also { if (it) kept++ }
        }
        Log.i("PortalMuse", "wake pre-roll: ${mode.name}, kept $kept of $total")
    }

    private fun capture(): ByteArray? {
        val frame = ByteArray(INPUT_BYTES)
        var filled = minOf(head.size - used, frame.size)
        head.copyInto(frame, 0, used, used + filled)
        used += filled
        while (filled < frame.size) {
            val read = recorder.read(frame, filled, frame.size - filled)
            if (read <= 0) return null
            filled += read
        }
        return Upsampler.to24k(frame)
    }

    private val aligned = AtomicBoolean()

    fun read(): ByteArray? {
        // The first read is after the media path connects: that is when the backlog is cut.
        if (aligned.compareAndSet(false, true)) align(WakeVideoPreRoll.MODE)
        return preRoll.read()
    }

    /** The minimum gap between two chunks while catching up. */
    fun pace(millis: Long) {
        preRoll.minGapMillis = millis
    }

    fun stop() = preRoll.stop()

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        preRoll.stop()
        // Stopping unblocks the ongoing read; the microphone is only released afterwards.
        runCatching { recorder.stop() }
        preRoll.join(1_000)
        recorder.release()
    }
}
