package com.portalmuse.core

/**
 * What a wake-opened video call does with sound captured before the media path connects.
 * [CATCH_UP] is the previous release, faster than real time, kept so it can be compared on a device.
 * [LIVE] keeps at most the last [TAIL_MILLIS] and never the wake beep, then the microphone is read in real time.
 */
enum class WakePreRollMode { CATCH_UP, LIVE }

object WakeVideoPreRoll {
    /** Flip this on a device to compare the old burst with the live microphone. */
    val MODE = WakePreRollMode.LIVE

    /** At most this much audio from before the media path is connected. */
    const val TAIL_MILLIS = 300L

    /** The wake beep lasts 100 ms. This window is never sent, even inside the tail. */
    const val BEEP_MILLIS = 150L

    /** One chunk from the wake microphone. */
    const val FRAME_MILLIS = 40L

    /** The old gap between 40 ms chunks: about three times faster than real time. */
    const val CATCH_UP_GAP_MILLIS = 13L

    /** The old gap between the two 20 ms halves of a chunk. */
    const val CATCH_UP_HALF_GAP_MILLIS = 6L

    fun paceMillis(mode: WakePreRollMode = MODE): Long =
        if (mode == WakePreRollMode.CATCH_UP) CATCH_UP_GAP_MILLIS else FRAME_MILLIS

    fun halfGapMillis(mode: WakePreRollMode = MODE): Long =
        if (mode == WakePreRollMode.CATCH_UP) CATCH_UP_HALF_GAP_MILLIS else FRAME_MILLIS / 2

    /**
     * Whether a chunk captured at [capturedAtMillis] is sent. [beepAtMillis] is when the wake beep starts;
     * `0` means no beep was marked.
     */
    fun keeps(
        capturedAtMillis: Long,
        connectedAtMillis: Long,
        beepAtMillis: Long,
        mode: WakePreRollMode = MODE,
        tailMillis: Long = TAIL_MILLIS,
        beepMillis: Long = BEEP_MILLIS,
    ): Boolean {
        if (mode == WakePreRollMode.CATCH_UP) return true
        val duringBeep = beepAtMillis > 0 &&
            capturedAtMillis >= beepAtMillis && capturedAtMillis < beepAtMillis + beepMillis
        if (duringBeep) return false
        return capturedAtMillis >= connectedAtMillis - tailMillis
    }

    fun <T> keep(
        backlog: List<T>,
        capturedAt: (T) -> Long,
        connectedAtMillis: Long,
        beepAtMillis: Long,
        mode: WakePreRollMode = MODE,
    ): List<T> = backlog.filter { keeps(capturedAt(it), connectedAtMillis, beepAtMillis, mode) }

    /**
     * When each kept chunk may be sent. Live sending is never earlier than the chunk was captured, and never
     * faster than one chunk per [FRAME_MILLIS]. The first chunk is not sent before [connectedAtMillis].
     */
    fun sendAt(
        capturedAt: List<Long>,
        connectedAtMillis: Long,
        mode: WakePreRollMode = MODE,
        frameMillis: Long = FRAME_MILLIS,
    ): List<Long> {
        val gap = if (mode == WakePreRollMode.CATCH_UP) CATCH_UP_GAP_MILLIS else frameMillis
        var next = connectedAtMillis
        return capturedAt.map { at ->
            val send = if (mode == WakePreRollMode.LIVE) maxOf(next, at, connectedAtMillis) else next
            next = send + gap
            send
        }
    }
}
