package com.portalmuse.gadget

import android.media.MediaCodec
import android.media.MediaFormat
import android.util.Log
import com.portalmuse.core.MicrophoneFrames
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

private const val TAG = "PortalMuse"
private const val RATE = 48_000
private const val FRAME_BYTES = 960 * 2 // 20 ms
private const val BITRATE = 32_000
private const val FRAME_US = 20_000L
private const val PRE_SKIP = 312
/** Warm-up frames: the encoder often emits nothing until a few silent frames have gone in. */
private const val PRIME_FRAMES = 12

/**
 * Android's Opus encoder and decoder. The encoder serves one thread, the decoder another.
 *
 * Digital silence is not fed to the speech encoder. After the wake phrase, the hush sends zeros; on some
 * devices that leaves the encoder emitting comfort noise, so later speech is packetized but never detected.
 * A silence packet is captured on a throwaway encoder. If that yields nothing, zeros send no packet (the
 * RTP clock still advances) and are never given to the encoder used for speech.
 */
class OpusCodec : AutoCloseable {
    private val encoder: MediaCodec
    private val decoder: MediaCodec
    private val frames: MicrophoneFrames
    private var sentUs = 0L
    private var receivedUs = 0L

    init {
        val silence = primeSilence()
        encoder = startEncoder()
        frames = MicrophoneFrames(
            speech = { pcm ->
                sentUs += FRAME_US
                pass(encoder, pcm, sentUs)
            },
            silence,
        )
        // Android's decoder expects the Opus header and two durations in nanoseconds.
        val head = ByteBuffer.allocate(19).order(ByteOrder.LITTLE_ENDIAN).put("OpusHead".toByteArray())
            .put(1).put(1).putShort(PRE_SKIP.toShort()).putInt(RATE).putShort(0).put(0)
        fun nanoseconds(value: Long) = ByteBuffer.allocate(8).order(ByteOrder.nativeOrder()).putLong(value)
        val decoding = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_OPUS, RATE, 1).apply {
            setByteBuffer("csd-0", head.apply { flip() })
            setByteBuffer("csd-1", nanoseconds(PRE_SKIP * 1_000_000_000L / RATE).apply { flip() })
            setByteBuffer("csd-2", nanoseconds(80_000_000L).apply { flip() })
        }
        decoder = MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_AUDIO_OPUS)
        decoder.configure(decoding, null, null, 0)
        decoder.start()
    }

    /** 20 ms of 48 kHz mono PCM. Zeros reuse the primed silence packet, or nothing if it was not captured. */
    fun encode(pcm: ByteArray): List<ByteArray> = frames.packetsFor(pcm)

    private fun startEncoder(): MediaCodec {
        val encoding = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_OPUS, RATE, 1).apply {
            setInteger(MediaFormat.KEY_BIT_RATE, BITRATE)
            setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, FRAME_BYTES)
        }
        return MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_OPUS).also {
            it.configure(encoding, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            it.start()
        }
    }

    /** Several silent frames on an encoder that is then thrown away. `null` if no packet came out. */
    private fun primeSilence(): ByteArray? {
        val primer = startEncoder()
        try {
            var time = 0L
            repeat(PRIME_FRAMES) {
                time += FRAME_US
                val packet = pass(primer, ByteArray(FRAME_BYTES), time).firstOrNull { it.isNotEmpty() }
                if (packet != null) return packet
            }
        } finally {
            runCatching { primer.stop() }
            primer.release()
        }
        Log.w(TAG, "opus: silence packet not primed")
        return null
    }

    fun decode(opus: ByteArray): ByteArray {
        receivedUs += FRAME_US
        val out = ByteArrayOutputStream()
        pass(decoder, opus, receivedUs).forEach(out::write)
        return out.toByteArray()
    }

    /** Feeds the codec and collects what is ready, without waiting more than a few ms. */
    private fun pass(codec: MediaCodec, input: ByteArray, timeUs: Long): List<ByteArray> {
        val index = codec.dequeueInputBuffer(10_000)
        if (index >= 0) {
            codec.getInputBuffer(index)!!.apply {
                clear()
                put(input)
            }
            codec.queueInputBuffer(index, 0, input.size, timeUs, 0)
        }
        val results = ArrayList<ByteArray>()
        val info = MediaCodec.BufferInfo()
        var wait = 5_000L
        while (true) {
            val ready = codec.dequeueOutputBuffer(info, wait)
            if (ready == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) continue
            if (ready < 0) break
            if (info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
                val buffer = codec.getOutputBuffer(ready)!!
                val bytes = ByteArray(info.size)
                buffer.position(info.offset)
                buffer.get(bytes)
                results.add(bytes)
            }
            codec.releaseOutputBuffer(ready, false)
            wait = 0
        }
        return results
    }

    override fun close() {
        for (codec in listOf(encoder, decoder)) {
            runCatching { codec.stop() }
            codec.release()
        }
    }
}
