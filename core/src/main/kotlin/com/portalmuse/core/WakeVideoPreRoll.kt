package com.portalmuse.core

/**
 * What a wake-opened video call does with sound captured before the media path connects.
 * [CATCH_UP] is the old burst, about three times real time, kept so it can be compared on a device.
 * [LIVE] keeps only the last [TAIL_MILLIS] and then reads the microphone as it arrives.
 * [GRADUAL] keeps what was said while connecting, sends it at real time, then eases up to at most
 * 1.25× until the call is live again. The wake beep and the "your turn" cue are never sent.
 * [COMPACT] sends what was said while connecting at real time with the long silences taken out: the server hears
 * an ordinary call, and the delay is gone at the first long pause. With nothing said, it does as [LIVE].
 */
enum class WakePreRollMode { CATCH_UP, LIVE, GRADUAL, COMPACT }

object WakeVideoPreRoll {
    /** What a wake-opened video call does. Change it on a device to compare the other two. */
    val MODE = WakePreRollMode.COMPACT

    /** [LIVE] keeps at most this much audio from before the media path is connected. */
    const val TAIL_MILLIS = 300L

    /** The wake beep lasts 100 ms. This window is never sent, even inside the tail. */
    const val BEEP_MILLIS = 150L

    /** The "your turn" cue lasts 90 ms. This window is never sent. */
    const val TURN_CUE_MILLIS = 200L

    /** One chunk from the wake microphone. */
    const val FRAME_MILLIS = 40L

    /** The old gap between 40 ms chunks: about three times faster than real time. */
    const val CATCH_UP_GAP_MILLIS = 13L

    /** The old gap between the two 20 ms halves of a chunk. */
    const val CATCH_UP_HALF_GAP_MILLIS = 6L

    /**
     * How much of the backlog is handed out at 1× before the rate starts to rise.
     * The question is at the start, so that part is not sped up.
     */
    const val REALTIME_MILLIS = 2_000L

    /** After [REALTIME_MILLIS], the rate rises to 1.25× across this much handed-out audio. */
    const val RAMP_MILLIS = 4_000L

    /** A chunk at least this loud counts as speech. Same bar as a video call. */
    const val SPEECH_RMS = 300.0

    /** Less speech than this while connecting is the wake beep or a stray noise, not a question. */
    const val QUESTION_MILLIS = 320L

    /** For [COMPACT]: chunks kept before the first speech, soft first sounds being under [SPEECH_RMS]. */
    const val LEAD_CHUNKS = 8

    /** For [COMPACT]: the longest silence sent while behind. Long enough for Muse to hear that a turn is over. */
    const val PAUSE_CHUNKS = 20

    /** 1.25×, as a fraction: five quarters. */
    private const val MAX_RATE_NUMERATOR = 5L
    private const val MAX_RATE_DENOMINATOR = 4L

    fun paceMillis(mode: WakePreRollMode = MODE): Long = when (mode) {
        WakePreRollMode.CATCH_UP -> CATCH_UP_GAP_MILLIS
        WakePreRollMode.LIVE -> 0L
        // The first gap only. [gapMillis] then eases this toward 1.25× and back to 0 once live.
        WakePreRollMode.GRADUAL -> FRAME_MILLIS
        // Real time while behind; none once live.
        WakePreRollMode.COMPACT -> FRAME_MILLIS
    }

    fun halfGapMillis(mode: WakePreRollMode = MODE): Long =
        if (mode == WakePreRollMode.CATCH_UP) CATCH_UP_HALF_GAP_MILLIS else FRAME_MILLIS / 2

    /**
     * How long to wait before releasing the next chunk, for [GRADUAL].
     * [queuedMillis] is audio still waiting. [releasedMillis] is how much has already been handed out.
     * One chunk or less means the microphone has caught up: the gap is 0, because capture itself blocks.
     * Otherwise the rate starts at 1× and rises to at most 1.25×.
     */
    fun gapMillis(queuedMillis: Long, releasedMillis: Long): Long {
        if (queuedMillis <= FRAME_MILLIS) return 0L
        val intoRamp = (releasedMillis - REALTIME_MILLIS).coerceIn(0L, RAMP_MILLIS)
        val denom = MAX_RATE_DENOMINATOR * RAMP_MILLIS + intoRamp
        return FRAME_MILLIS * MAX_RATE_DENOMINATOR * RAMP_MILLIS / denom
    }

    /**
     * Whether a chunk captured at [capturedAtMillis] is sent. [beepAtMillis] is when the wake beep starts
     * and [turnAtMillis] when the "your turn" cue starts; `0` means that sound was not marked.
     */
    fun keeps(
        capturedAtMillis: Long,
        connectedAtMillis: Long,
        beepAtMillis: Long,
        mode: WakePreRollMode = MODE,
        tailMillis: Long = TAIL_MILLIS,
        beepMillis: Long = BEEP_MILLIS,
        turnAtMillis: Long = 0L,
        turnMillis: Long = TURN_CUE_MILLIS,
    ): Boolean {
        // [COMPACT] chooses by what was said, not by when: see [leadingSilence].
        if (mode == WakePreRollMode.CATCH_UP || mode == WakePreRollMode.COMPACT) return true
        if (during(capturedAtMillis, beepAtMillis, beepMillis)) return false
        if (during(capturedAtMillis, turnAtMillis, turnMillis)) return false
        if (mode == WakePreRollMode.LIVE) return capturedAtMillis >= connectedAtMillis - tailMillis
        return true
    }

    /** How much of [chunks] is speech, in milliseconds. Silence does not count. */
    fun speechMillis(chunks: List<ByteArray>, frameMillis: Long = FRAME_MILLIS): Long =
        chunks.count { rms(it) >= SPEECH_RMS } * frameMillis

    /**
     * How many chunks at the start of the backlog [COMPACT] leaves out: the silence before the first speech, but
     * for [LEAD_CHUNKS]. `null` with less than [QUESTION_MILLIS] of speech: nothing was asked.
     */
    fun leadingSilence(chunks: List<ByteArray>): Int? {
        if (speechMillis(chunks) < QUESTION_MILLIS) return null
        return maxOf(0, chunks.indexOfFirst { rms(it) >= SPEECH_RMS } - LEAD_CHUNKS)
    }

    fun rms(pcm: ByteArray): Double {
        var sum = 0.0
        var count = 0
        var index = 0
        while (index + 1 < pcm.size) {
            val sample = (pcm[index].toInt() and 0xff) or (pcm[index + 1].toInt() shl 8)
            val signed = if (sample >= 32768) sample - 65536 else sample
            sum += signed.toDouble() * signed.toDouble()
            count++
            index += 2
        }
        return if (count == 0) 0.0 else Math.sqrt(sum / count)
    }

    private fun during(at: Long, start: Long, length: Long): Boolean =
        start > 0 && at >= start && at < start + length
}

/**
 * Which chunks [WakePreRollMode.COMPACT] sends. While [keeps] is told it is behind, a silence is cut after
 * [WakeVideoPreRoll.PAUSE_CHUNKS]; once live, everything goes. One call, one instance, one thread.
 */
class SilenceCompactor {
    private var silent = 0

    fun keeps(pcm: ByteArray, behind: Boolean): Boolean {
        silent = if (WakeVideoPreRoll.rms(pcm) >= WakeVideoPreRoll.SPEECH_RMS) 0 else silent + 1
        return !behind || silent <= WakeVideoPreRoll.PAUSE_CHUNKS
    }
}
