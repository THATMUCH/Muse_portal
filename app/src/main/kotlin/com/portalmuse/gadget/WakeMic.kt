package com.portalmuse.gadget

import android.media.AudioRecord
import android.util.Log
import com.portalmuse.core.PreRoll
import com.portalmuse.core.SilenceCompactor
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
    @Volatile private var turnAtMillis = 0L
    private var alignedMode: WakePreRollMode? = null
    private var releasedMillis = 0L
    private val preRoll = PreRoll(::capture, KEPT_FRAMES)

    /** The wake beep is about to play. Chunks from this moment for [WakeVideoPreRoll.BEEP_MILLIS] are not sent. */
    fun noteBeep() {
        beepAtMillis = System.currentTimeMillis()
    }

    /**
     * The "your turn" cue is about to play. Only a video call marks this. Chunks from this moment for
     * [WakeVideoPreRoll.TURN_CUE_MILLIS] are not sent, and the backlog already captured is left as it is.
     */
    fun noteTurnCue() {
        val at = System.currentTimeMillis()
        turnAtMillis = at
        preRoll.skip(at, at + WakeVideoPreRoll.TURN_CUE_MILLIS)
    }

    /**
     * When the media path connects. [WakePreRollMode.COMPACT] keeps the backlog from just before the first speech
     * and shortens its silences as it goes; with nothing said it keeps only the tail, as [WakePreRollMode.LIVE].
     * [WakePreRollMode.GRADUAL] keeps the backlog, apart from the wake beep and the turn cue.
     * [WakePreRollMode.CATCH_UP] leaves the queue as it is. A voice call never calls this.
     */
    fun align(mode: WakePreRollMode) {
        var total = 0
        val connectedAt = System.currentTimeMillis()
        var kept = preRoll.retain { capturedAt ->
            total++
            WakeVideoPreRoll.keeps(
                capturedAt, connectedAt, beepAtMillis, mode, turnAtMillis = turnAtMillis,
            )
        }
        val speech = WakeVideoPreRoll.speechMillis(kept)
        var applied = mode
        if (mode == WakePreRollMode.COMPACT) {
            val skip = WakeVideoPreRoll.leadingSilence(kept)
            if (skip == null) {
                applied = WakePreRollMode.LIVE
                kept = preRoll.retain { WakeVideoPreRoll.keeps(it, connectedAt, beepAtMillis, applied) }
            } else {
                var index = 0
                preRoll.retain { index++ >= skip }
                kept = kept.drop(skip)
                preRoll.filter = SilenceCompactor()::keeps
            }
        }
        alignedMode = applied
        // Counts only. The sound itself is not logged.
        Log.i("PortalMuse", "wake pre-roll: ${applied.name}, kept ${kept.size} of $total, speech $speech ms")
        val queued = preRoll.pending() * WakeVideoPreRoll.FRAME_MILLIS
        val gap = if (applied == WakePreRollMode.GRADUAL) {
            WakeVideoPreRoll.gapMillis(queued, releasedMillis)
        } else {
            WakeVideoPreRoll.paceMillis(applied)
        }
        pace(gap)
    }

    /**
     * Before each chunk a video call sends. [WakePreRollMode.GRADUAL] eases the gap as the backlog drains.
     * [WakePreRollMode.COMPACT] keeps real time while behind. A voice call never calls this, so its gap stays
     * the one it started with.
     */
    fun follow() {
        val queued = preRoll.pending() * WakeVideoPreRoll.FRAME_MILLIS
        when (alignedMode) {
            WakePreRollMode.GRADUAL -> pace(WakeVideoPreRoll.gapMillis(queued, releasedMillis))
            WakePreRollMode.COMPACT -> pace(if (queued > WakeVideoPreRoll.FRAME_MILLIS) WakeVideoPreRoll.FRAME_MILLIS else 0L)
            else -> Unit
        }
    }

    /** A video call has handed one chunk to the sender. */
    fun noteReleased() {
        releasedMillis += WakeVideoPreRoll.FRAME_MILLIS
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

    fun read(): ByteArray? = preRoll.read()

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
