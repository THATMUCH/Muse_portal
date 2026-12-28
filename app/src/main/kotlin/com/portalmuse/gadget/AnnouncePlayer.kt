package com.portalmuse.gadget

import android.content.Context
import android.media.AudioAttributes
import android.media.MediaDataSource
import android.media.MediaPlayer
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.Log
import com.portalmuse.core.PROACTIVE_SPEAK_MAX_MS
import java.io.IOException
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

private const val TAG = "PortalMuse"

/**
 * Plays Muse's announcement or call greeting at call volume. Methods that wait are called off the main thread.
 */
class AnnouncePlayer(context: Context) {
    private val app = context.applicationContext
    private val main = Handler(Looper.getMainLooper())
    private val stopped = AtomicBoolean()
    @Volatile private var player: MediaPlayer? = null
    @Volatile private var tts: TextToSpeech? = null

    fun stop() {
        stopped.set(true)
        player?.let {
            runCatching { it.stop() }
            runCatching { it.release() }
        }
        player = null
        tts?.stop()
    }

    /** Blocks until the MP3 ends, [stop] is called, or the time limit. */
    fun playMp3(bytes: ByteArray): Boolean {
        stopped.set(false)
        val media = MediaPlayer()
        player = media
        val ended = CountDownLatch(1)
        val completed = AtomicBoolean()
        return try {
            media.setAudioAttributes(
                AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build(),
            )
            media.setOnCompletionListener {
                completed.set(true)
                ended.countDown()
            }
            media.setOnErrorListener { _, what, extra ->
                Log.w(TAG, "announce: player failed ($what, $extra)")
                ended.countDown()
                true
            }
            media.setDataSource(Clip(bytes))
            media.prepare()
            if (stopped.get()) return false
            media.start()
            val deadline = System.currentTimeMillis() + PROACTIVE_SPEAK_MAX_MS
            while (!stopped.get() && System.currentTimeMillis() < deadline) {
                if (ended.await(100, TimeUnit.MILLISECONDS)) break
            }
            completed.get() && !stopped.get()
        } catch (e: IOException) {
            false
        } catch (e: IllegalStateException) {
            false
        } finally {
            runCatching { media.release() }
            if (player === media) player = null
        }
    }

    /** Blocks until the text has been read, or TTS is missing. */
    fun speak(text: String): Boolean {
        stopped.set(false)
        val ready = CountDownLatch(1)
        val spoken = CountDownLatch(1)
        val ok = AtomicBoolean()
        var engine: TextToSpeech? = null
        main.post {
            engine = TextToSpeech(app) { status ->
                if (status == TextToSpeech.SUCCESS) {
                    engine?.setLanguage(Locale.getDefault())
                    ready.countDown()
                } else {
                    ready.countDown()
                    spoken.countDown()
                }
            }
            tts = engine
        }
        val readyEngine = engine
        if (!ready.await(5, TimeUnit.SECONDS) || readyEngine?.voice == null) {
            shutdownTts()
            return false
        }
        readyEngine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) = Unit
            override fun onDone(utteranceId: String?) {
                ok.set(true)
                spoken.countDown()
            }
            @Deprecated("Deprecated in Java")
            override fun onError(utteranceId: String?) {
                spoken.countDown()
            }
        })
        val started = readyEngine.speak(text, TextToSpeech.QUEUE_FLUSH, null, "muse-announce")
        if (started != TextToSpeech.SUCCESS) {
            shutdownTts()
            return false
        }
        val deadline = System.currentTimeMillis() + PROACTIVE_SPEAK_MAX_MS
        while (!stopped.get() && System.currentTimeMillis() < deadline) {
            if (spoken.await(100, TimeUnit.MILLISECONDS)) break
        }
        shutdownTts()
        return ok.get() && !stopped.get()
    }

    private fun shutdownTts() {
        val engine = tts
        tts = null
        main.post { engine?.shutdown() }
    }

    private class Clip(private val bytes: ByteArray) : MediaDataSource() {
        override fun getSize() = bytes.size.toLong()
        override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int {
            if (position !in 0 until bytes.size) return -1
            val start = position.toInt()
            val length = minOf(size, bytes.size - start)
            bytes.copyInto(buffer, offset, start, start + length)
            return length
        }
        override fun close() = Unit
    }
}
