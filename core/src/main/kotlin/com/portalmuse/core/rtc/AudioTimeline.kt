package com.portalmuse.core.rtc

private const val FRAME_SAMPLES = 960 // 20 ms at 48 kHz

/**
 * RTP clock for the microphone. An empty list is one 20 ms of silence with nothing to send: the clock
 * still moves, so the next speech is not glued to the previous frame. Each Opus packet keeps its own
 * 20 ms. Android's encoder can emit several whole frames for one input (the one still inside the codec,
 * then the new one); splitting 960 samples across them would make a receiver overlap those frames.
 */
internal class AudioTimeline(sequence: Int, timestamp: Long) {
    var sequence: Int = sequence and 0xFFFF
        private set
    var timestamp: Long = timestamp and 0xFFFFFFFFL
        private set

    class Out(val sequence: Int, val timestamp: Long, val payload: ByteArray)

    fun frame(packets: List<ByteArray>): List<Out> {
        if (packets.isEmpty()) {
            timestamp = (timestamp + FRAME_SAMPLES) and 0xFFFFFFFFL
            return emptyList()
        }
        return packets.map { payload ->
            val stamp = timestamp
            val seq = sequence
            sequence = (sequence + 1) and 0xFFFF
            timestamp = (timestamp + FRAME_SAMPLES) and 0xFFFFFFFFL
            Out(seq, stamp, payload)
        }
    }
}
