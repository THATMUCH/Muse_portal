// A wake phrase chosen by the owner, spotted with offline speech recognition: nothing to train.
package com.portalmuse.core

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale

private const val RATE = 16_000
/** How long after a first guess the recognizer is asked to settle it. */
private const val SETTLE_SAMPLES = RATE / 2
/** Used when Vosk gives no start time: a short word, so the clip still covers the phrase. */
private const val ESTIMATED_WORD_SECONDS = 0.40

object WakePhrase {
    private const val MAX_CHARS = 40
    private val WORD = Regex("\\p{L}+(?:['-]\\p{L}+)*'?")

    /**
     * Lowest Vosk per-word confidence that may wake. A word at this value counts.
     * 0.55, applied to the phrase anywhere inside a longer utterance, woke during ordinary speech.
     * Pass another value to [decide] to retune without changing call sites.
     */
    const val MIN_WORD_CONFIDENCE = 0.80

    const val NOT_EXACT = "not-exact"
    const val LOW_CONFIDENCE = "low-confidence"
    const val NOT_CONSECUTIVE = "not-consecutive"
    const val NO_TIMING = "no-timing"

    /**
     * Frequent words, by language of the model. Offered to the recognizer beside the phrase so that ordinary talk
     * is heard as such: with the phrase alone, almost anything is taken for it.
     */
    private val COMMON = mapOf(
        "fr" to ("de la le et les des en un du une que est pour qui dans a par plus pas au sur ne se ce il sont ou " +
            "avec son lui je tu nous vous ils elle mais comme tout si bien aussi fait être avoir faire dire dit dis " +
            "aller voir savoir pouvoir vouloir venir prendre donner falloir devoir parler mettre moi toi oui non " +
            "merci bonjour salut alors donc très peu beaucoup encore toujours jamais rien quelque chose temps jour " +
            "an homme femme enfant monde vie main fois deux trois quatre cinq six sept huit neuf dix cent mille " +
            "grand petit bon beau nouveau vieux premier dernier autre même quand où comment pourquoi parce ici là " +
            "maintenant demain hier soir matin nuit maison porte table chambre salon cuisine bureau lumière télé " +
            "musique radio heure minute photo mot nom ça c'est j'ai y qu'il"),
        "en" to ("the of and a to in is you that it he was for on are as with his they i at be this have from or " +
            "one had by word but not what all were we when your can said there use an each which she do how their " +
            "if will up other about out many then them these so some her would make like him into time has look " +
            "two more write go see number no way could people my than first water been call who oil its now find " +
            "long down day did get come made may part hello hey yes okay thanks good new old great little house " +
            "room door kitchen light radio music today tomorrow night morning name"),
    )

    /** Two to four words in lower case, without punctuation; `null` otherwise. One word wakes too easily. */
    fun clean(input: String): String? {
        val words = input.lowercase(Locale.ROOT).replace('’', '\'').replace(Regex("[.,;:!?…\"«»]+"), " ")
            .split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (words.size !in 2..4 || !words.all(WORD::matches)) return null
        return words.joinToString(" ").takeIf { it.length <= MAX_CHARS }
    }

    /** The language of a model, from a name such as `vosk-model-small-en-us-0.15`. */
    fun language(model: String): String = model.removePrefix("vosk-model-").removePrefix("small-").substringBefore('-')

    /** What the recognizer may answer: the phrase, its words apart, frequent words, or something unknown. */
    fun grammar(phrase: String, language: String): String {
        val answers = listOf(phrase) + phrase.split(' ') + COMMON[language]?.split(' ').orEmpty() + "[unk]"
        return JSONArray(answers.distinct()).toString()
    }

    /** True if a provisional answer of the recognizer contains the phrase. */
    fun guessed(answer: String, phrase: String): Boolean {
        val text = parse(answer)?.optString("partial") ?: return false
        return " $text ".contains(" $phrase ")
    }

    /**
     * Where the phrase ends, in seconds, when [decide] accepts the final result; `null` when it does not wake.
     */
    fun settled(answer: String, phrase: String, minConfidence: Double = MIN_WORD_CONFIDENCE): Double? =
        (decide(answer, phrase, minConfidence) as? WakeDecision.Accepted)?.endSeconds

    /**
     * Whether a final Vosk result (the `result` array from `setWords(true)`, not a partial) may wake.
     * It wakes only when that result's words are exactly [phrase], in order, and each word's confidence
     * is at least [minConfidence]. A longer utterance that merely contains the words is a near-match:
     * it does not wake, and it is returned so the scores can be logged. `null` when this answer is not
     * about the phrase (a partial, silence, or unrelated words).
     */
    fun decide(answer: String, phrase: String, minConfidence: Double = MIN_WORD_CONFIDENCE): WakeDecision? {
        val wanted = phrase.split(' ').filter { it.isNotEmpty() }
        if (wanted.isEmpty()) return null
        val array = parse(answer)?.optJSONArray("result") ?: return null
        val said = (0 until array.length()).map { array.optJSONObject(it) ?: return null }
        val run = consecutive(said, wanted)
        if (run != null) {
            val hits = wordHits(wanted, run)
            if (said.size != wanted.size) return reject(phrase, hits, minConfidence, NOT_EXACT)
            if (hits.any { it.confidence.isNaN() || it.confidence < minConfidence }) {
                return reject(phrase, hits, minConfidence, LOW_CONFIDENCE)
            }
            val end = run.last().optDouble("end")
            if (end.isNaN()) return reject(phrase, hits, minConfidence, NO_TIMING)
            val startRaw = run.first().let { word ->
                if (word.has("start") && !word.isNull("start")) word.optDouble("start") else Double.NaN
            }
            val start = if (startRaw.isFinite() && startRaw <= end) startRaw
            else (end - wanted.size * ESTIMATED_WORD_SECONDS).coerceAtLeast(0.0)
            return WakeDecision.Accepted(phrase, hits, minConfidence, end, start)
        }
        val scattered = wanted.map { word ->
            said.filter { it.optString("word") == word }.maxByOrNull { heard ->
                val score = confidence(heard)
                if (score.isFinite()) score else Double.NEGATIVE_INFINITY
            }
        }
        if (scattered.all { it != null }) {
            val hits = wanted.zip(scattered).map { (word, obj) -> WakeWordHit(word, confidence(obj!!)) }
            return reject(phrase, hits, minConfidence, NOT_CONSECUTIVE)
        }
        return null
    }

    /** Phrase and per-word confidences only. Other recognized words are left out: a log carries no transcript. */
    fun logLine(decision: WakeDecision): String {
        val scores = decision.hits.joinToString(" ") { hit ->
            val score = if (hit.confidence.isNaN()) "missing" else "%.2f".format(Locale.US, hit.confidence)
            "${hit.word}=$score"
        }
        val bar = "%.2f".format(Locale.US, decision.minConfidence)
        val outcome = when (decision) {
            is WakeDecision.Accepted -> "accepted"
            is WakeDecision.Rejected -> "rejected ${decision.reason}"
        }
        return "wake: “${decision.phrase}” $outcome conf $scores threshold $bar"
    }

    private fun consecutive(said: List<JSONObject>, wanted: List<String>): List<JSONObject>? {
        if (said.size < wanted.size) return null
        for (start in 0..said.size - wanted.size) {
            val run = said.subList(start, start + wanted.size)
            if (wanted.indices.all { run[it].optString("word") == wanted[it] }) return run
        }
        return null
    }

    private fun wordHits(wanted: List<String>, run: List<JSONObject>) =
        wanted.indices.map { WakeWordHit(wanted[it], confidence(run[it])) }

    private fun confidence(word: JSONObject): Double =
        if (word.has("conf") && !word.isNull("conf")) word.optDouble("conf") else Double.NaN

    private fun reject(phrase: String, hits: List<WakeWordHit>, minConfidence: Double, reason: String) =
        WakeDecision.Rejected(phrase, hits, minConfidence, reason)

    /**
     * The words of [phrase] the model does not know. [symbols]: the file of the model holding its words, each
     * written as its length on four bytes followed by its letters.
     */
    fun unknownWords(symbols: ByteArray, phrase: String): List<String> = phrase.split(' ').filter { word ->
        val letters = word.toByteArray()
        val entry = ByteBuffer.allocate(4 + letters.size).order(ByteOrder.LITTLE_ENDIAN)
            .putInt(letters.size).put(letters).array()
        !contains(symbols, entry)
    }

    private fun parse(answer: String) = try {
        JSONObject(answer)
    } catch (e: JSONException) {
        null
    }

    private fun contains(data: ByteArray, wanted: ByteArray): Boolean {
        val first = wanted[0]
        var at = 0
        while (at <= data.size - wanted.size) {
            if (data[at] == first) {
                var i = 1
                while (i < wanted.size && data[at + i] == wanted[i]) i++
                if (i == wanted.size) return true
            }
            at++
        }
        return false
    }
}

/** What [PhraseSpotter] needs from a speech recognizer; answers are Vosk's JSON, with the time of each word. */
interface SpeechRecognizer : AutoCloseable {
    /** 16 bit samples at 16 kHz; true if an utterance has just ended. */
    fun accept(samples: ShortArray, count: Int): Boolean
    fun result(): String
    fun partial(): String
    /** Settles what has been heard so far. The recognizer is not used afterwards. */
    fun finalResult(): String
    override fun close()
}

/** One word of the wake phrase, with the confidence Vosk reported for it. */
data class WakeWordHit(val word: String, val confidence: Double)

/**
 * A final recognition judged against the wake phrase. [hits] are the phrase's own words, never the rest of
 * what was heard.
 */
sealed class WakeDecision {
    abstract val phrase: String
    abstract val hits: List<WakeWordHit>
    abstract val minConfidence: Double

    data class Accepted(
        override val phrase: String,
        override val hits: List<WakeWordHit>,
        override val minConfidence: Double,
        val endSeconds: Double,
        /** Where the first word starts, in seconds. Estimated when Vosk omitted it. */
        val startSeconds: Double,
    ) : WakeDecision()

    data class Rejected(
        override val phrase: String,
        override val hits: List<WakeWordHit>,
        override val minConfidence: Double,
        val reason: String,
    ) : WakeDecision()
}

/**
 * Spots [phrase] in a stream of sound. A partial guess is not enough: half a second later the recognizer is
 * asked to settle it. Only that final result, or a result that already ended an utterance, can wake, and only
 * when it is exactly the phrase at [minConfidence] or better. Near-matches are reported and do not wake.
 * When [verify] is on, that accept still has to be confirmed by [verifier] before a call opens. With the
 * check off, [verifier] is not called.
 */
class PhraseSpotter(
    private val phrase: String,
    private val minConfidence: Double = WakePhrase.MIN_WORD_CONFIDENCE,
    private val onDecision: (WakeDecision) -> Unit = {},
    private val verifier: WakeVerifier? = null,
    private val verify: Boolean = verifier != null,
    private val verifyThreshold: Float = WakeVerification.DEFAULT_THRESHOLD,
    private val onVerify: (String) -> Unit = {},
    /** Logged when [verify] is on and [verifier] is null. */
    private val verifyUnavailable: String = WakeVerification.MODEL_MISSING,
    private val create: () -> SpeechRecognizer,
) : AutoCloseable {
    private var recognizer = create()
    /** Samples given to the current recognizer. */
    private var fed = 0
    private var settleAt: Int? = null
    private val window = SampleWindow(WakeVerification.CLIP_CAPACITY)

    /**
     * `null` while the phrase is not heard; otherwise the number of samples that followed it, up to the last one
     * given.
     */
    fun feed(samples: ShortArray, count: Int): Int? {
        if (verify) window.add(samples, count)
        fed += count
        if (recognizer.accept(samples, count)) {
            settleAt = null
            return after(recognizer.result())
        }
        val due = settleAt
        if (due == null) {
            if (WakePhrase.guessed(recognizer.partial(), phrase)) settleAt = fed + SETTLE_SAMPLES
            return null
        }
        if (fed < due) return null
        val tail = after(recognizer.finalResult())
        recognizer.close()
        recognizer = create()
        fed = 0
        settleAt = null
        window.clear()
        return tail
    }

    private fun after(answer: String): Int? {
        val decision = WakePhrase.decide(answer, phrase, minConfidence) ?: return null
        onDecision(decision)
        val accepted = decision as? WakeDecision.Accepted ?: return null
        if (verify && !confirm(accepted)) return null
        return (fed - (accepted.endSeconds * RATE).toInt()).coerceIn(0, fed)
    }

    /** False closes the call. The log is the score, or a reason, and never the samples. */
    private fun confirm(accepted: WakeDecision.Accepted): Boolean {
        val stage = verifier
        if (stage == null) {
            onVerify(WakeVerification.rejectedLine(phrase, verifyUnavailable))
            return false
        }
        val range = WakeVerification.bounds(accepted.startSeconds, accepted.endSeconds)
        val clip = range?.let { window.copy(it.first, it.last + 1) }
        if (clip == null) {
            onVerify(WakeVerification.rejectedLine(phrase, WakeVerification.CLIP_MISSING))
            return false
        }
        val score = try {
            stage.score(clip)
        } catch (e: RuntimeException) {
            onVerify(WakeVerification.rejectedLine(phrase, WakeVerification.MODEL_FAILED))
            return false
        }
        if (!score.isFinite()) {
            onVerify(WakeVerification.rejectedLine(phrase, WakeVerification.MODEL_FAILED))
            return false
        }
        onVerify(WakeVerification.scoreLine(phrase, score, verifyThreshold))
        return WakeVerification.confirmed(score, verifyThreshold)
    }

    override fun close() {
        recognizer.close()
        verifier?.close()
    }
}
