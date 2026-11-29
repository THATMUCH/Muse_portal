package com.portalmuse.gadget

import android.media.MediaCodec
import android.media.MediaFormat
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

private const val RATE = 48_000
private const val FRAME_BYTES = 960 * 2 // 20 ms
private const val BITRATE = 32_000
private const val FRAME_US = 20_000L
private const val PRE_SKIP = 312

/**
 * Android's Opus encoder and decoder. The encoder serves one thread, the decoder another.
 *
 * Digital silence is not fed to the encoder. After the wake phrase, the "lost" chime mutes the microphone
 * with zeros; on some devices that wedges the encoder in comfort-noise, so the speech that follows is
 * packetized but the server never hears it. A silence packet is captured once, the encoder is started
 * again clean, and later zeros reuse that packet.
 */
class OpusCodec : AutoCloseable {
    private var encoder: MediaCodec
    private val decoder: MediaCodec
    private var sentUs = 0L
    private var receivedUs = 0L
    private val silence: ByteArray?

    init {
        encoder = startEncoder()
        silence = primeSilence()
        replaceEncoder()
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

    /** 20 ms of 48 kHz mono PCM; zero, one or several packets. Exact zeros reuse the primed silence packet. */
    fun encode(pcm: ByteArray): List<ByteArray> {
        val cached = silence
        if (cached != null && pcm.all { it.toInt() == 0 }) return listOf(cached)
        sentUs += FRAME_US
        return pass(encoder, pcm, sentUs)
    }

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

    /** One silent frame, so a later mute does not have to touch the encoder. `null` if nothing came out. */
    private fun primeSilence(): ByteArray? {
        var found: ByteArray? = null
        repeat(3) {
            sentUs += FRAME_US
            val packets = pass(encoder, ByteArray(FRAME_BYTES), sentUs)
            if (found == null) found = packets.maxByOrNull { it.size }
        }
        return found
    }

    private fun replaceEncoder() {
        runCatching { encoder.stop() }
        encoder.release()
        encoder = startEncoder()
        sentUs = 0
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
        runCatching { encoder.stop() }
        encoder.release()
        runCatching { decoder.stop() }
        decoder.release()
    }
}
