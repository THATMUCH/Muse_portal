package com.portalmuse.gadget

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Handler
import android.os.Looper
import com.portalmuse.core.AmbientLevel
import com.portalmuse.core.tr
import kotlin.concurrent.thread

private const val LEVEL_RATE = 16_000
private const val LEVEL_CHUNK = 320

/**
 * Reads the room's loudness and drops every sample. Nothing is recorded or sent. Do not open this while
 * the wake listener, a call or a voice note already holds the microphone.
 */
class LevelMeter(
    private val onLevel: (Int) -> Unit,
    private val onFailure: (String) -> Unit,
) {
    private val main = Handler(Looper.getMainLooper())
    private var worker: Thread? = null
    @Volatile private var stopped = false

    /** Only call once the microphone permission is granted. */
    fun start() {
        worker = thread(name = "presence-level") {
            val problem = try {
                listen()
            } catch (e: RuntimeException) {
                Trace.error("presence: sound level failed (${e.javaClass.simpleName})")
                tr("the microphone is unavailable", "le micro est indisponible")
            }
            if (problem != null) main.post { if (!stopped) onFailure(problem) }
        }
    }

    fun stop() {
        stopped = true
        worker?.join(1_000)
        worker = null
    }

    @SuppressLint("MissingPermission")
    private fun listen(): String? {
        val minimum = AudioRecord.getMinBufferSize(
            LEVEL_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT,
        )
        if (minimum <= 0) return tr("the microphone is unavailable", "le micro est indisponible")
        val recorder = AudioRecord(
            MediaRecorder.AudioSource.MIC, LEVEL_RATE, AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT, maxOf(minimum, LEVEL_CHUNK * 2 * 25),
        )
        try {
            if (recorder.state != AudioRecord.STATE_INITIALIZED) {
                return tr("the microphone is unavailable", "le micro est indisponible")
            }
            recorder.startRecording()
            val samples = ShortArray(LEVEL_CHUNK)
            while (!stopped) {
                val read = recorder.read(samples, 0, samples.size)
                if (read <= 0) return tr("the microphone is unavailable", "le micro est indisponible")
                onLevel(AmbientLevel.rms(samples, read))
            }
            return null
        } finally {
            recorder.release()
        }
    }
}
