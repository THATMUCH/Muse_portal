package com.portalmuse.core

/** Encodes one 20 ms microphone frame. Implementations must not be given digital silence. */
fun interface PcmEncoder {
    fun encode(pcm: ByteArray): List<ByteArray>
}

/**
 * Chooses what to send for one microphone frame. Exact zeros never reach [speech]: they reuse [silence],
 * or send nothing when that packet was not captured. The caller still advances the RTP clock by 20 ms.
 */
class MicrophoneFrames(private val speech: PcmEncoder, private val silence: ByteArray?) {
    fun packetsFor(pcm: ByteArray): List<ByteArray> {
        if (pcm.all { it == 0.toByte() }) {
            val cached = silence
            return if (cached != null && cached.isNotEmpty()) listOf(cached) else emptyList()
        }
        return speech.encode(pcm)
    }
}
