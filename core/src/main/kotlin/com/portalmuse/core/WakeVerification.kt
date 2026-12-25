package com.portalmuse.core

import java.util.Locale
import kotlin.math.ceil
import kotlin.math.floor

/**
 * Second stage after Vosk has already accepted the wake phrase. A small model trained for that phrase
 * scores the clip; the call opens only when the score is a probability at or above the threshold.
 * Nothing here keeps or logs the samples.
 */
object WakeVerification {
    const val RATE = 16_000

    /** A score at this value confirms. The owner can choose another one inside [MIN_THRESHOLD]..[MAX_THRESHOLD]. */
    const val DEFAULT_THRESHOLD = 0.50f
    const val MIN_THRESHOLD = 0.05f
    const val MAX_THRESHOLD = 0.95f
    const val THRESHOLD_STRICT = 0.70f
    const val THRESHOLD_NORMAL = DEFAULT_THRESHOLD
    const val THRESHOLD_SENSITIVE = 0.30f

    /** Audio kept so the phrase can still be scored after Vosk settles it. */
    const val CLIP_CAPACITY = RATE * 8

    /** Silence kept around the words, so the model hears the start and the end. */
    const val PAD_SECONDS = 0.20

    /** A model input shorter than this is not a clip of the phrase. */
    const val MIN_MODEL_SAMPLES = RATE / 2
    const val MAX_MODEL_SAMPLES = RATE * 4

    /** A personal model larger than this is refused. It is never stored in the repository. */
    const val MAX_MODEL_BYTES = 20L * 1024 * 1024

    const val MODEL_MISSING = "model-missing"
    const val MODEL_INCOMPATIBLE = "model-incompatible"
    const val CLIP_MISSING = "clip-missing"
    const val MODEL_FAILED = "model-failed"

    /** A finite threshold inside the allowed range. Anything else becomes [DEFAULT_THRESHOLD] or the nearest bound. */
    fun threshold(raw: Float): Float {
        if (!raw.isFinite()) return DEFAULT_THRESHOLD
        return raw.coerceIn(MIN_THRESHOLD, MAX_THRESHOLD)
    }

    /** True when [score] is a probability and reaches [threshold]. */
    fun confirmed(score: Float, threshold: Float): Boolean =
        score.isFinite() && score in 0f..1f && score >= threshold(threshold)

    /** Score and threshold only. The samples that produced [score] are not included. */
    fun scoreLine(phrase: String, score: Float, threshold: Float): String {
        val bar = threshold(threshold)
        val outcome = if (confirmed(score, bar)) "confirmed" else "rejected"
        return "wake verify: “$phrase” $outcome score ${fmt(score)} threshold ${fmt(bar)}"
    }

    /** A Vosk accept that was not scored. [reason] is one of the constants above, never audio. */
    fun rejectedLine(phrase: String, reason: String) = "wake verify: “$phrase” rejected $reason"

    fun listeningLine(modelReady: Boolean, threshold: Float): String =
        listeningLine(if (modelReady) "model ready" else "model missing", threshold)

    fun listeningLine(state: String, threshold: Float): String =
        "wake verify: $state threshold ${fmt(threshold(threshold))}"

    /**
     * Absolute sample range of the phrase plus [PAD_SECONDS], counted from the first sample given to the
     * recognizer. `null` when the times are unusable or the clip would be longer than [CLIP_CAPACITY].
     */
    fun bounds(startSeconds: Double, endSeconds: Double): IntRange? {
        if (!startSeconds.isFinite() || !endSeconds.isFinite() || endSeconds < startSeconds) return null
        val from = floor((startSeconds - PAD_SECONDS) * RATE).toInt().coerceAtLeast(0)
        val to = ceil((endSeconds + PAD_SECONDS) * RATE).toInt()
        if (to <= from || to - from > CLIP_CAPACITY) return null
        return from until to
    }

    /** [pcm] centered in a float window of [length], in -1..1. `null` when there is nothing to score. */
    fun pcmFloats(pcm: ShortArray, length: Int): FloatArray? {
        if (pcm.isEmpty() || length <= 0) return null
        val out = FloatArray(length)
        if (pcm.size >= length) {
            val start = (pcm.size - length) / 2
            for (i in 0 until length) out[i] = pcm[start + i] / 32768f
        } else {
            val start = (length - pcm.size) / 2
            for (i in pcm.indices) out[start + i] = pcm[i] / 32768f
        }
        return out
    }

    fun modelLength(samples: Int) = samples in MIN_MODEL_SAMPLES..MAX_MODEL_SAMPLES

    fun acceptableSize(bytes: Long) = bytes in 1..MAX_MODEL_BYTES

    /** FlatBuffer identifier used by TensorFlow Lite schema 3. The rest of the file is not inspected here. */
    fun tfliteHeader(header: ByteArray): Boolean =
        header.size >= 8 && header[4] == 'T'.code.toByte() && header[5] == 'F'.code.toByte() &&
            header[6] == 'L'.code.toByte() && header[7] == '3'.code.toByte()

    private fun fmt(value: Float) = "%.2f".format(Locale.US, value)
}

/**
 * The latest samples of one recognizer, addressed from the first sample given since [clear].
 * Older samples fall out of the window and cannot be scored.
 */
class SampleWindow(capacity: Int) {
    private val ring = ShortArray(capacity.coerceAtLeast(1))
    private var next = 0
    private var held = 0
    private var fed = 0

    fun add(samples: ShortArray, count: Int) {
        val n = count.coerceIn(0, samples.size)
        for (i in 0 until n) {
            ring[next] = samples[i]
            next = (next + 1) % ring.size
            fed++
        }
        held = minOf(ring.size, held + n)
    }

    fun clear() {
        next = 0
        held = 0
        fed = 0
    }

    /** Samples in the absolute range [from, to). `null` when any of that range is no longer stored. */
    fun copy(from: Int, to: Int): ShortArray? {
        if (from < 0 || to < from || to > fed || from < fed - held) return null
        val out = ShortArray(to - from)
        var at = Math.floorMod(next - (fed - from), ring.size)
        for (i in out.indices) {
            out[i] = ring[at]
            at = (at + 1) % ring.size
        }
        return out
    }
}

/** Scores one 16 kHz clip of the phrase. Implementations must not log or keep the samples. */
fun interface WakeVerifier {
    fun score(pcm: ShortArray): Float

    fun close() {}
}

/**
 * Counts of a wake-phrase bench: phrases that should wake, and decoys that should not.
 * The published figures are the Vosk-only measurement; a second stage is compared with the same shape.
 */
data class WakeBenchFigures(
    val phraseAttempts: Int,
    val phraseDetections: Int,
    val ordinaryMinutes: Double,
    val ordinaryFalseWakes: Int,
    val similarMinutes: Double,
    val similarFalseWakes: Int,
)

data class WakeExample(val shouldWake: Boolean, val voskAccepted: Boolean, val score: Float?)

data class WakeBenchTally(val attempts: Int, val detections: Int, val falseWakes: Int)

object WakeBench {
    /** The figures in the README, measured with Vosk alone, before a trained check. */
    fun published() = WakeBenchFigures(
        phraseAttempts = 51,
        phraseDetections = 46,
        ordinaryMinutes = 4.0,
        ordinaryFalseWakes = 0,
        similarMinutes = 3.0,
        similarFalseWakes = 11,
    )

    /** Whether this example opens a call. With the check on, a missing score does not. */
    fun woke(example: WakeExample, verify: Boolean, threshold: Float): Boolean {
        if (!example.voskAccepted) return false
        if (!verify) return true
        val score = example.score ?: return false
        return WakeVerification.confirmed(score, threshold)
    }

    fun tally(examples: List<WakeExample>, verify: Boolean, threshold: Float): WakeBenchTally {
        val positives = examples.filter { it.shouldWake }
        val decoys = examples.filter { !it.shouldWake }
        return WakeBenchTally(
            attempts = positives.size,
            detections = positives.count { woke(it, verify, threshold) },
            falseWakes = decoys.count { woke(it, verify, threshold) },
        )
    }

    fun summary(figures: WakeBenchFigures): String {
        fun minutes(value: Double) =
            if (value % 1.0 == 0.0) value.toInt().toString() else "%.1f".format(Locale.US, value)
        val ordinary = "${figures.ordinaryFalseWakes} false wakes in ${minutes(figures.ordinaryMinutes)} minutes of ordinary speech"
        val similar = "${figures.similarFalseWakes} in ${minutes(figures.similarMinutes)} minutes of similar phrases"
        return "${figures.phraseDetections} of ${figures.phraseAttempts} phrases heard, $ordinary, $similar"
    }
}
