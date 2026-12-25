package com.portalmuse.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Second stage after Vosk: a trained model must agree, or the call does not open. */
class WakeVerificationTest {
    @Test fun aScoreAtTheThresholdConfirmsAndAnythingOutsideZeroToOneDoesNot() {
        assertTrue(WakeVerification.confirmed(0.50f, 0.50f))
        assertFalse(WakeVerification.confirmed(0.49f, 0.50f))
        assertFalse(WakeVerification.confirmed(Float.NaN, 0.50f))
        assertFalse(WakeVerification.confirmed(Float.POSITIVE_INFINITY, 0.50f))
        // A value outside 0..1 is not a probability, so it cannot open a call.
        assertFalse(WakeVerification.confirmed(1.20f, 0.50f))
        assertFalse(WakeVerification.confirmed(-0.10f, 0.10f))
        assertEquals(0.95f, WakeVerification.threshold(2f))
        assertEquals(0.05f, WakeVerification.threshold(-1f))
        assertEquals(WakeVerification.DEFAULT_THRESHOLD, WakeVerification.threshold(Float.NaN))
    }

    @Test fun theLogCarriesTheScoreAndNoAudio() {
        val confirmed = WakeVerification.scoreLine("dis phobos", 0.91f, 0.50f)
        assertEquals("wake verify: “dis phobos” confirmed score 0.91 threshold 0.50", confirmed)
        assertEquals(confirmed, DiagFormat.sanitize(confirmed))
        assertEquals(DiagLevel.INFO, DiagFormat.levelOf(confirmed))
        val rejected = WakeVerification.scoreLine("dis phobos", 0.12f, WakeVerification.THRESHOLD_STRICT)
        assertEquals("wake verify: “dis phobos” rejected score 0.12 threshold 0.70", rejected)
        assertFalse(rejected, "12345" in rejected)
        val missing = WakeVerification.rejectedLine("dis phobos", WakeVerification.MODEL_MISSING)
        assertEquals("wake verify: “dis phobos” rejected model-missing", missing)
        assertFalse(missing, "score" in missing)
        assertEquals(DiagLevel.INFO, DiagFormat.levelOf(missing))
        val failed = WakeVerification.rejectedLine("dis phobos", WakeVerification.MODEL_FAILED)
        assertEquals(DiagLevel.ERROR, DiagFormat.levelOf(failed))
        assertEquals("wake verify: model ready threshold 0.50", WakeVerification.listeningLine(true, 0.5f))
        assertEquals("wake verify: model missing threshold 0.30", WakeVerification.listeningLine(false, 0.30f))
    }

    @Test fun theClipIsThePhrasePlusAShortMargin() {
        val bounds = WakeVerification.bounds(0.50, 1.20)!!
        assertEquals(4_800, bounds.first)
        assertEquals(22_400, bounds.last + 1)
        assertEquals(0, WakeVerification.bounds(0.05, 0.40)!!.first)
        assertNull(WakeVerification.bounds(Double.NaN, 1.0))
        assertNull(WakeVerification.bounds(1.0, 0.2))
        assertNull(WakeVerification.bounds(0.0, 30.0))
        val window = SampleWindow(4)
        window.add(shortArrayOf(1, 2, 3), 3)
        window.add(shortArrayOf(4, 5), 2)
        assertEquals(listOf<Short>(2, 3, 4, 5), window.copy(1, 5)!!.toList())
        assertNull(window.copy(0, 2))
        window.clear()
        assertNull(window.copy(0, 1))
    }

    @Test fun pcmIsCenteredInTheModelWindow() {
        val padded = WakeVerification.pcmFloats(shortArrayOf(0, 16384), 4)!!
        assertEquals(listOf(0f, 0f, 0.5f, 0f), padded.toList())
        val cropped = WakeVerification.pcmFloats(shortArrayOf(0, 0, Short.MIN_VALUE, 0, 0), 1)!!
        assertEquals(-1f, cropped.single())
        assertNull(WakeVerification.pcmFloats(shortArrayOf(1), 0))
        assertNull(WakeVerification.pcmFloats(shortArrayOf(), WakeVerification.MIN_MODEL_SAMPLES))
        assertTrue(WakeVerification.modelLength(WakeVerification.MIN_MODEL_SAMPLES))
        assertFalse(WakeVerification.modelLength(WakeVerification.MIN_MODEL_SAMPLES - 1))
        assertTrue(WakeVerification.acceptableSize(1))
        assertFalse(WakeVerification.acceptableSize(0))
        assertFalse(WakeVerification.acceptableSize(WakeVerification.MAX_MODEL_BYTES + 1))
        val header = byteArrayOf(0, 0, 0, 0, 'T'.code.toByte(), 'F'.code.toByte(), 'L'.code.toByte(), '3'.code.toByte())
        assertTrue(WakeVerification.tfliteHeader(header))
        header[7] = '2'.code.toByte()
        assertFalse(WakeVerification.tfliteHeader(header))
    }

    @Test fun thePublishedBenchIsTheVoskOnlyBaseline() {
        val line = WakeBench.summary(WakeBench.published())
        assertEquals(
            "46 of 51 phrases heard, 0 false wakes in 4 minutes of ordinary speech, " +
                "11 in 3 minutes of similar phrases",
            line,
        )
        val examples = listOf(
            WakeExample(shouldWake = true, voskAccepted = true, score = 0.90f),
            WakeExample(shouldWake = true, voskAccepted = true, score = 0.20f),
            WakeExample(shouldWake = true, voskAccepted = false, score = 0.90f),
            WakeExample(shouldWake = false, voskAccepted = true, score = 0.95f),
            WakeExample(shouldWake = false, voskAccepted = true, score = 0.10f),
            WakeExample(shouldWake = false, voskAccepted = false, score = null),
        )
        assertEquals(WakeBenchTally(3, 2, 2), WakeBench.tally(examples, verify = false, threshold = 0.50f))
        assertEquals(WakeBenchTally(3, 1, 1), WakeBench.tally(examples, verify = true, threshold = 0.50f))
        // No score means the model could not confirm: the call stays closed.
        val unscored = listOf(WakeExample(true, true, null))
        assertEquals(WakeBenchTally(1, 0, 0), WakeBench.tally(unscored, verify = true, threshold = 0.50f))
        assertEquals(WakeBenchTally(1, 1, 0), WakeBench.tally(unscored, verify = false, threshold = 0.50f))
    }

    private fun words(vararg timed: Quad) = """{"result":[${
        timed.joinToString(",") { """{"word":"${it.word}","conf":${it.conf},"start":${it.start},"end":${it.end}}""" }
    }]}"""

    @Test fun verificationOffLeavesTheVoskWakeAlone() {
        val sure = words(Quad("dis", 1.0, 0.4, 0.8), Quad("phobos", 1.0, 0.8, 1.2))
        var scored = 0
        val spotter = PhraseSpotter(
            "dis phobos",
            verifier = WakeVerifier {
                scored++
                0f
            },
            verify = false,
        ) { Script(guessAt = 16_000, settledAnswer = sure) }
        assertEquals(listOf(75 to 4_800), feed(spotter, 80))
        assertEquals(0, scored)
        spotter.close()
    }

    @Test fun aLowScoreBlocksTheCallAndIsLoggedWithoutTheSamples() {
        val sure = words(Quad("dis", 1.0, 0.5, 0.9), Quad("phobos", 1.0, 0.9, 1.2))
        val logs = mutableListOf<String>()
        val seen = mutableListOf<ShortArray>()
        val rejecting = PhraseSpotter(
            "dis phobos",
            verifier = WakeVerifier { pcm ->
                seen += pcm
                0.12f
            },
            verifyThreshold = 0.50f,
            onVerify = logs::add,
        ) { Script(guessAt = 16_000, settledAnswer = sure, partialText = "dis phobos") }
        assertTrue(feed(rejecting, 80, 12_345).isEmpty())
        assertEquals("wake verify: “dis phobos” rejected score 0.12 threshold 0.50", logs.single())
        assertFalse(logs.single(), "12345" in logs.single())
        assertEquals(logs.single(), DiagFormat.sanitize(logs.single()))
        val bounds = WakeVerification.bounds(0.5, 1.2)!!
        assertEquals(bounds.last - bounds.first + 1, seen.single().size)
        assertTrue(seen.single().all { it.toInt() == 12_345 })
        rejecting.close()

        val confirming = PhraseSpotter(
            "dis phobos",
            verifier = WakeVerifier { 0.50f },
            onVerify = logs::add,
        ) { Script(guessAt = 16_000, settledAnswer = sure, partialText = "dis phobos") }
        assertEquals(listOf(75 to 4_800), feed(confirming, 80))
        assertTrue(logs.last().startsWith("wake verify: “dis phobos” confirmed"))
        confirming.close()
    }

    @Test fun aMissingModelOrABrokenOneDoesNotOpenACall() {
        val sure = words(Quad("dis", 1.0, 0.5, 0.9), Quad("phobos", 1.0, 0.9, 1.2))
        val logs = mutableListOf<String>()
        val missing = PhraseSpotter(
            "dis phobos",
            verify = true,
            verifyUnavailable = WakeVerification.MODEL_MISSING,
            onVerify = logs::add,
        ) { Script(guessAt = 16_000, settledAnswer = sure, partialText = "dis phobos") }
        assertTrue(feed(missing, 80).isEmpty())
        assertEquals("wake verify: “dis phobos” rejected model-missing", logs.single())
        missing.close()

        logs.clear()
        val broken = PhraseSpotter(
            "dis phobos",
            verifier = WakeVerifier { throw IllegalStateException("pcm dumped") },
            onVerify = logs::add,
        ) { Script(guessAt = 16_000, settledAnswer = sure, partialText = "dis phobos") }
        assertTrue(feed(broken, 80).isEmpty())
        assertEquals("wake verify: “dis phobos” rejected model-failed", logs.single())
        assertFalse(logs.single(), "pcm" in logs.single() || "dumped" in logs.single())
        broken.close()
    }

    @Test fun listeningContinuesAfterARejectedScore() {
        val sure = words(Quad("dis", 1.0, 0.5, 0.9), Quad("phobos", 1.0, 0.9, 1.2))
        var calls = 0
        val logs = mutableListOf<String>()
        val spotter = PhraseSpotter(
            "dis phobos",
            verifier = WakeVerifier {
                calls++
                if (calls == 1) 0.10f else 0.90f
            },
            onVerify = logs::add,
        ) { Script(guessAt = 16_000, settledAnswer = sure, partialText = "dis phobos") }
        assertEquals(listOf(150 to 4_800), feed(spotter, 160))
        assertEquals(2, logs.size)
        assertTrue(logs[0], "rejected" in logs[0])
        assertTrue(logs[1], "confirmed" in logs[1])
        spotter.close()
    }

    @Test fun aNearMatchNeverReachesTheModel() {
        val phone = words(
            Quad("oui", 1.0, 0.1, 0.3), Quad("dis", 0.99, 0.4, 0.7),
            Quad("phobos", 0.98, 0.7, 1.1), Quad("la", 1.0, 1.1, 1.4),
        )
        var scored = 0
        val spotter = PhraseSpotter(
            "dis phobos",
            verifier = WakeVerifier {
                scored++
                1f
            },
        ) { Script(guessAt = 16_000, settledAnswer = phone, partialText = "dis phobos") }
        assertTrue(feed(spotter, 80).isEmpty())
        assertEquals(0, scored)
        spotter.close()
    }

    @Test fun audioOlderThanTheWindowCannotBeScored() {
        val sure = words(Quad("dis", 1.0, 0.10, 0.40), Quad("phobos", 1.0, 0.40, 0.70))
        val logs = mutableListOf<String>()
        val spotter = PhraseSpotter(
            "dis phobos",
            verifier = WakeVerifier { 1f },
            onVerify = logs::add,
        ) { Script(guessAt = 130_000, settledAnswer = sure, partialText = "dis phobos") }
        assertTrue(feed(spotter, 500).isEmpty())
        assertEquals("wake verify: “dis phobos” rejected clip-missing", logs.single())
        spotter.close()
    }

    private class Quad(val word: String, val conf: Double, val start: Double, val end: Double)

    /** Says what it is told once enough samples have arrived. */
    private class Script(
        val guessAt: Int,
        val settledAnswer: String,
        val partialText: String = "dis phobos",
    ) : SpeechRecognizer {
        var heard = 0
        var closed = false
        override fun accept(samples: ShortArray, count: Int): Boolean {
            heard += count
            return false
        }
        override fun result() = settledAnswer
        override fun partial() = if (heard >= guessAt) """{"partial":"$partialText"}""" else """{"partial":""}"""
        override fun finalResult() = settledAnswer
        override fun close() {
            closed = true
        }
    }

    private fun feed(spotter: PhraseSpotter, chunks: Int, sample: Int = 0): List<Pair<Int, Int>> {
        val chunk = ShortArray(320) { sample.toShort() }
        return (1..chunks).mapNotNull { index -> spotter.feed(chunk, chunk.size)?.let { index to it } }
    }
}
