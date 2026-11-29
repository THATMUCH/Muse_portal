package com.portalmuse.core.rtc

private const val FRAME_SAMPLES = 960 // 20 ms at 48 kHz

/**
 * RTP clock for microphone Opus. One call to [frame] is one 20 ms of microphone, however many packets the
 * encoder returned. An empty list still moves the clock: a silence the encoder did not packetize (the hush
 * after the wake chime, or a frame still inside the codec) must not make the next speech look immediate.
 * Several packets share that same 20 ms, so a burst cannot run the timeline ahead of the person speaking.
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
        val base = FRAME_SAMPLES / packets.size
        val extra = FRAME_SAMPLES % packets.size
        return packets.mapIndexed { index, payload ->
            val stamp = timestamp
            val samples = base + if (index == packets.lastIndex) extra else 0
            val seq = sequence
            sequence = (sequence + 1) and 0xFFFF
            timestamp = (timestamp + samples) and 0xFFFFFFFFL
            Out(seq, stamp, payload)
        }
    }
}
