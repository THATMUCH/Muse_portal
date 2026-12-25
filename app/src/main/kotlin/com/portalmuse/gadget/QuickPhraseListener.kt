package com.portalmuse.gadget

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Handler
import android.os.Looper
import com.portalmuse.core.DiagFormat
import com.portalmuse.core.QuickAction
import com.portalmuse.core.QuickListenEvent
import com.portalmuse.core.QuickPhrase
import com.portalmuse.core.SpeechRecognizer
import kotlin.concurrent.thread

private const val RATE = 16_000
private const val CHUNK = 320 // 20 ms, like the wake listener

/**
 * Listens for [QuickPhrase] while a sound is playing. Samples go to the on-device recognizer and are then
 * dropped: nothing is stored and nothing is sent. [stop] releases the microphone before it returns.
 */
class QuickPhraseListener(
    private val context: Context,
    private val grammar: String,
    private val onAction: (QuickAction) -> Unit,
    private val onFailure: () -> Unit,
) {
    private val main = Handler(Looper.getMainLooper())
    private var worker: Thread? = null

    @Volatile private var stopped = false

    /** Only call once the microphone permission is granted. */
    fun start() {
        worker = thread(name = "quick-phrase") {
            val failed = try {
                listen()
            } catch (e: RuntimeException) {
                Trace.error("quick phrase: ${e.javaClass.simpleName}")
                true
            }
            if (failed && !stopped) main.post { if (!stopped) onFailure() }
        }
    }

    /** Releases the microphone before returning, so a call or a voice note can take it. */
    fun stop() {
        stopped = true
        worker?.join(1_000)
        worker = null
    }

    /** True when the recognizer or the microphone could not start. */
    @SuppressLint("MissingPermission")
    private fun listen(): Boolean {
        val recognizer = PhraseWake.recognizer(context, grammar) ?: return true
        recognizer.use {
            if (stopped) return false
            val minimum = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
            if (minimum <= 0) return true
            val recorder = AudioRecord(
                MediaRecorder.AudioSource.VOICE_RECOGNITION, RATE, AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT, maxOf(minimum, CHUNK * 2 * 25),
            )
            try {
                if (recorder.state != AudioRecord.STATE_INITIALIZED) return true
                recorder.startRecording()
                val samples = ShortArray(CHUNK)
                while (!stopped) {
                    val read = recorder.read(samples, 0, samples.size)
                    if (read <= 0) return true
                    if (recognizer.accept(samples, read)) heard(recognizer)
                }
                return false
            } finally {
                recorder.release()
            }
        }
    }

    /** The answer stays here. Only the kind of command is logged, and only when it is one. */
    private fun heard(recognizer: SpeechRecognizer) {
        val action = QuickPhrase.interpret(recognizer.result()) ?: return
        val event = if (action == QuickAction.STOP) QuickListenEvent.STOP else QuickListenEvent.SNOOZE
        Trace.info(DiagFormat.quickListen(event))
        main.post { if (!stopped) onAction(action) }
    }
}
