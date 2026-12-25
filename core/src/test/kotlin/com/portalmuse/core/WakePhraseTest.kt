package com.portalmuse.core

import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream

class WakePhraseTest {
    @Test fun phrasesAreTwoToFourWords() {
        assertEquals("dis jarvis", WakePhrase.clean("  Dis, Jarvis ! "))
        assertEquals("salut l'ami", WakePhrase.clean("Salut l’ami"))
        assertEquals("ok mon petit renard", WakePhrase.clean("OK mon petit renard"))
        for (bad in listOf("", "jarvis", "un deux trois quatre cinq", "dis 42", "dis [unk]", "dis \\ x",
            "a".repeat(30) + " " + "b".repeat(30))) {
            assertNull(bad, WakePhrase.clean(bad))
        }
    }

    @Test fun theGrammarOffersOtherWordsInTheLanguageOfTheModel() {
        assertEquals("fr", WakePhrase.language("vosk-model-small-fr-0.22"))
        assertEquals("en", WakePhrase.language("vosk-model-small-en-us-0.15"))
        assertEquals("de", WakePhrase.language("vosk-model-de-0.21"))
        fun words(language: String) = JSONArray(WakePhrase.grammar("dis jarvis", language))
            .let { list -> (0 until list.length()).map { list.getString(it) } }
        val french = words("fr")
        assertTrue(french.containsAll(listOf("dis jarvis", "dis", "jarvis", "bonjour", "[unk]")))
        assertEquals(french.size, french.distinct().size)
        assertTrue("hello" in words("en"))
        assertEquals(listOf("dis jarvis", "dis", "jarvis", "[unk]"), words("de"))
    }

    private fun answer(vararg words: Triple<String, Double, Double>) = """{"result":[${
        words.joinToString(",") { """{"word":"${it.first}","conf":${it.second},"end":${it.third}}""" }
    }],"text":"${words.joinToString(" ") { it.first }}"}"""

    @Test fun aSettledAnswerNeedsEveryWordWithConfidence() {
        val sure = answer(Triple("dis", 0.91, 0.5), Triple("phobos", 0.88, 1.2))
        assertEquals(1.2, WakePhrase.settled(sure, "dis phobos")!!, 0.001)
        val accepted = WakePhrase.decide(sure, "dis phobos") as WakeDecision.Accepted
        val line = WakePhrase.logLine(accepted)
        assertEquals("wake: “dis phobos” accepted conf dis=0.91 phobos=0.88 threshold 0.80", line)
        assertEquals(line, DiagFormat.sanitize(line))
        for (other in listOf(answer(Triple("dis", 1.0, 1.0), Triple("phobos", 0.4, 1.6)),
            answer(Triple("phobos", 1.0, 1.0), Triple("dis", 1.0, 1.6)), answer(Triple("dis", 1.0, 1.0)),
            """{"text":"dis phobos"}""", """{"partial":"dis phobos"}""", "x", "{}")) {
            assertNull(other, WakePhrase.settled(other, "dis phobos"))
        }
        assertTrue(WakePhrase.guessed("""{"partial":"bon dis phobos"}""", "dis phobos"))
        for (other in listOf("""{"partial":""}""", """{"partial":"dis phobosse"}""", "x")) {
            assertFalse(other, WakePhrase.guessed(other, "dis phobos"))
        }
    }

    @Test fun aWakeRecordsWhereThePhraseStarts() {
        val withStart = """{"result":[
            {"word":"dis","conf":1.0,"start":0.25,"end":0.6},
            {"word":"phobos","conf":1.0,"start":0.6,"end":1.1}
        ]}"""
        val accepted = WakePhrase.decide(withStart, "dis phobos") as WakeDecision.Accepted
        assertEquals(0.25, accepted.startSeconds, 0.001)
        assertEquals(1.1, accepted.endSeconds, 0.001)
        val estimated = WakePhrase.decide(
            answer(Triple("dis", 1.0, 1.1), Triple("phobos", 1.0, 1.5)),
            "dis phobos",
        ) as WakeDecision.Accepted
        assertEquals(0.70, estimated.startSeconds, 0.001)
    }

    @Test fun onlyAnExactConfidentPhraseWakes() {
        val phrase = "dis phobos"
        val exact = answer(Triple("dis", 0.80, 0.4), Triple("phobos", 0.80, 0.9))
        assertTrue(WakePhrase.decide(exact, phrase) is WakeDecision.Accepted)
        val soft = answer(Triple("dis", 0.80, 0.4), Triple("phobos", 0.79, 0.9))
        val low = WakePhrase.decide(soft, phrase) as WakeDecision.Rejected
        assertEquals(WakePhrase.LOW_CONFIDENCE, low.reason)
        assertNull(WakePhrase.settled(soft, phrase))
        assertEquals(
            "wake: “dis phobos” rejected low-confidence conf dis=0.80 phobos=0.79 threshold 0.80",
            WakePhrase.logLine(low),
        )
        // The same words clear a lower bar. The threshold is the parameter, not a hard-coded 0.55.
        assertTrue(WakePhrase.decide(soft, phrase, minConfidence = 0.70) is WakeDecision.Accepted)
        assertNull(WakePhrase.settled(exact, phrase, minConfidence = 0.95))
    }

    @Test fun aPhraseInsideOrdinarySpeechDoesNotWake() {
        val phone = answer(
            Triple("oui", 1.0, 0.3), Triple("dis", 0.97, 0.8), Triple("phobos", 0.96, 1.3), Triple("de", 0.99, 1.6),
        )
        val buried = WakePhrase.decide(phone, "dis phobos") as WakeDecision.Rejected
        assertEquals(WakePhrase.NOT_EXACT, buried.reason)
        assertNull(WakePhrase.settled(phone, "dis phobos"))
        val line = WakePhrase.logLine(buried)
        assertEquals(
            "wake: “dis phobos” rejected not-exact conf dis=0.97 phobos=0.96 threshold 0.80",
            line,
        )
        assertFalse(line, "oui" in line || "de=" in line)
        assertEquals(line, DiagFormat.sanitize(line))
        val swapped = answer(Triple("phobos", 0.99, 0.4), Triple("dis", 0.99, 0.9))
        val apart = WakePhrase.decide(swapped, "dis phobos") as WakeDecision.Rejected
        assertEquals(WakePhrase.NOT_CONSECUTIVE, apart.reason)
        val apartLine = WakePhrase.logLine(apart)
        assertFalse(apartLine, "transcript" in apartLine)
        val continued = answer(Triple("dis", 0.99, 0.4), Triple("phobos", 0.99, 0.8), Triple("heure", 0.99, 1.2))
        val trailing = WakePhrase.decide(continued, "dis phobos") as WakeDecision.Rejected
        assertEquals(WakePhrase.NOT_EXACT, trailing.reason)
        assertFalse(WakePhrase.logLine(trailing), "heure" in WakePhrase.logLine(trailing))
        // "dis" alone is ordinary French. It is not a near-match, so nothing is logged.
        assertNull(WakePhrase.decide(answer(Triple("dis", 0.99, 0.4), Triple("bonjour", 0.99, 0.8)), "dis phobos"))
        val missing = """{"result":[{"word":"dis","conf":0.95,"end":0.4},""" +
            """{"word":"phobos","end":0.9}],"text":"dis phobos"}"""
        val noScore = WakePhrase.decide(missing, "dis phobos") as WakeDecision.Rejected
        assertEquals(WakePhrase.LOW_CONFIDENCE, noScore.reason)
        assertTrue(WakePhrase.logLine(noScore), "phobos=missing" in WakePhrase.logLine(noScore))
        val noTime = """{"result":[{"word":"dis","conf":0.95,"end":0.4},""" +
            """{"word":"phobos","conf":0.95}],"text":"dis phobos"}"""
        assertEquals(WakePhrase.NO_TIMING, (WakePhrase.decide(noTime, "dis phobos") as WakeDecision.Rejected).reason)
        // A partial, even one that names the phrase, has no word confidences and cannot wake.
        assertNull(WakePhrase.decide("""{"partial":"dis phobos"}""", "dis phobos"))
    }

    /** Says what it is told to say once a number of samples has reached it. */
    private class Script(
        val guessAt: Int, val settledAnswer: String, val endAt: Int = Int.MAX_VALUE,
        val partialText: String = "dis jarvis",
    ) : SpeechRecognizer {
        var heard = 0
        var closed = false
        override fun accept(samples: ShortArray, count: Int): Boolean {
            heard += count
            return heard >= endAt
        }
        override fun result() = settledAnswer
        override fun partial() = if (heard >= guessAt) """{"partial":"$partialText"}""" else """{"partial":""}"""
        override fun finalResult() = settledAnswer
        override fun close() {
            closed = true
        }
    }

    private val chunk = ShortArray(320)

    private fun feed(spotter: PhraseSpotter, chunks: Int) =
        (1..chunks).mapNotNull { index -> spotter.feed(chunk, chunk.size)?.let { index to it } }

    @Test fun aGuessIsSettledHalfASecondLater() {
        val sure = answer(Triple("dis", 1.0, 0.5), Triple("jarvis", 1.0, 1.0))
        val seen = mutableListOf<WakeDecision>()
        val spotter = PhraseSpotter("dis jarvis", onDecision = seen::add) {
            Script(guessAt = 16_000, settledAnswer = sure)
        }
        // Guessed at the 50th chunk, settled 25 chunks later: half a second after the end of the phrase.
        assertEquals(listOf(75 to 8_000), feed(spotter, 80))
        val accepted = seen.single() as WakeDecision.Accepted
        assertEquals(
            "wake: “dis jarvis” accepted conf dis=1.00 jarvis=1.00 threshold 0.80",
            WakePhrase.logLine(accepted),
        )
        spotter.close()
    }

    @Test fun aNearMatchIsLoggedAndDoesNotWake() {
        val phone = answer(
            Triple("oui", 1.0, 0.2), Triple("dis", 0.99, 0.6), Triple("phobos", 0.98, 1.1), Triple("la", 1.0, 1.5),
        )
        val seen = mutableListOf<WakeDecision>()
        val spotter = PhraseSpotter("dis phobos", onDecision = seen::add) {
            Script(guessAt = 16_000, settledAnswer = phone, partialText = "dis phobos")
        }
        assertTrue(feed(spotter, 80).isEmpty())
        val rejected = seen.single() as WakeDecision.Rejected
        assertEquals(WakePhrase.NOT_EXACT, rejected.reason)
        val line = WakePhrase.logLine(rejected)
        assertFalse(line, "oui" in line || "la=" in line)
        spotter.close()
    }

    @Test fun aRefusedGuessStartsAfresh() {
        val unsure = answer(Triple("dis", 0.2, 0.5), Triple("jarvis", 0.2, 1.0))
        val made = mutableListOf<Script>()
        val spotter = PhraseSpotter("dis jarvis") { Script(16_000, unsure).also(made::add) }
        assertTrue(feed(spotter, 160).isEmpty())
        assertEquals(3, made.size)
        assertTrue(made[0].closed && made[1].closed && !made[2].closed)
        spotter.close()
        assertTrue(made[2].closed)
    }

    @Test fun anUtteranceThatEndsFirstIsEnough() {
        val sure = answer(Triple("dis", 1.0, 0.1), Triple("jarvis", 1.0, 0.2))
        val spotter = PhraseSpotter("dis jarvis") { Script(Int.MAX_VALUE, sure, endAt = 6_400) }
        assertEquals(20 to 3_200, feed(spotter, 20).single())
    }

    @Test fun unknownWordsAreNamed() {
        val symbols = ByteArrayOutputStream().apply {
            write(byteArrayOf(7, 7))
            for (word in listOf("dis", "été")) {
                val letters = word.toByteArray()
                write(byteArrayOf(letters.size.toByte(), 0, 0, 0))
                write(letters)
                write(ByteArray(8))
            }
        }.toByteArray()
        assertEquals(emptyList<String>(), WakePhrase.unknownWords(symbols, "dis été"))
        assertEquals(listOf("di", "zorg"), WakePhrase.unknownWords(symbols, "di zorg"))
    }

    @Test fun theLatestSoundIsKept() {
        val recent = RecentSound(4)
        assertEquals(0, recent.last(3).size)
        recent.add(shortArrayOf(1, 2, 3), 3)
        recent.add(shortArrayOf(4, 5, 300), 3)
        assertEquals(listOf<Byte>(5, 0, 44, 1), recent.last(2).toList())
        assertEquals(listOf<Byte>(3, 0, 4, 0, 5, 0, 44, 1), recent.last(9).toList())
        assertEquals(0, recent.last(0).size)
    }
}
