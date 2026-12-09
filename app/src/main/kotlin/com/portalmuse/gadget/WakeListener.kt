package com.portalmuse.gadget

import com.portalmuse.core.AmbientLevel
import com.portalmuse.core.DiagFormat
import com.portalmuse.core.RecentSound
import com.portalmuse.core.tr
import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Handler
import android.os.Looper
import kotlin.concurrent.thread

private const val RATE = 16_000
private const val CHUNK = 320 // 20 ms, like the firmware
/** The most recent sound kept while listening, for what follows a phrase recognized a moment late. */
private const val RECENT = RATE * 2

/**
 * Listens for the wake word on the device while it runs: sound goes through the detector and is then forgotten.
 * Nothing is recorded or sent before the word. At the first wake, it stops and hands the still open microphone
 * to [onWake], which must close it.
 */
class WakeListener(
    /** Called on the listening thread: it may take a few seconds. */
    private val detector: () -> WakeDetector?,
    /** The words listened for, for the log. */
    private val name: String,
    private val onWake: (WakeMic) -> Unit,
    private val onFailure: (String) -> Unit,
    /** Loudness of the buffer just read. The samples themselves are not handed out. */
    private val onLevel: ((Int) -> Unit)? = null,
    /** False rejects this wake and keeps listening. Used when a face has to be looking at the screen. */
    private val allowWake: () -> Boolean = { true },
) {
    private val main = Handler(Looper.getMainLooper())
    private var worker: Thread? = null
    private var quietUntil = 0L

    @Volatile private var stopped = false

    /** Only call once the microphone permission is granted. */
    fun start() {
        worker = thread(name = "wake-word") {
            val problem = try {
                listen()
            } catch (e: RuntimeException) {
                Trace.error("listening failed: ${e.javaClass.simpleName}")
                tr("the microphone is unavailable", "le micro est indisponible")
            }
            if (problem != null) main.post { if (!stopped) onFailure(problem) }
        }
    }

    /** Releases the microphone before returning: a call or voice note can take it right away. */
    fun stop() {
        stopped = true
        worker?.join(1_000)
        worker = null
    }

    @SuppressLint("MissingPermission")
    private fun listen(): String? {
        val engine = detector() ?: return tr(
            "the detector does not start",
            "le détecteur ne démarre pas",
        )
        engine.use {
            if (stopped) return null
            val minimum = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
            if (minimum <= 0) return tr("the microphone is unavailable", "le micro est indisponible")
            val recorder = AudioRecord(
                MediaRecorder.AudioSource.VOICE_RECOGNITION, RATE, AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT, maxOf(minimum, CHUNK * 2 * 25),
            )
            var handedOver = false
            try {
                if (recorder.state != AudioRecord.STATE_INITIALIZED) return tr(
                    "the microphone is unavailable",
                    "le micro est indisponible",
                )
                recorder.startRecording()
                Trace.info("wake: “$name” listening started")
                val samples = ShortArray(CHUNK)
                val recent = RecentSound(RECENT)
                while (!stopped) {
                    val read = recorder.read(samples, 0, samples.size)
                    if (read <= 0) return tr("the microphone is unavailable", "le micro est indisponible")
                    recent.add(samples, read)
                    onLevel?.invoke(AmbientLevel.rms(samples, read))
                    if (engine.feed(samples, read)) {
                        val now = android.os.SystemClock.elapsedRealtime()
                        if (now < quietUntil) continue
                        if (!allowWake()) {
                            quietUntil = now + 2_000
                            continue
                        }
                        Trace.info(DiagFormat.wake())
                        val mic = WakeMic(recorder, recent.last(engine.tailSamples))
                        handedOver = true
                        main.post { if (!stopped) onWake(mic) else mic.close() }
                        return null
                    }
                    if (!engine.healthy) return tr("the detector stopped", "le détecteur s'est arrêté")
                }
                return null
            } finally {
                if (!handedOver) recorder.release()
            }
        }
    }
}
