package com.portalmuse.core

import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class QuickPhraseTest {
    @Test fun onlyTheListedDelaysAreKept() {
        assertEquals(9, QuickPhrase.minutes(9))
        assertEquals(5, QuickPhrase.minutes(5))
        assertEquals(15, QuickPhrase.minutes(15))
        assertEquals(QuickPhrase.DEFAULT_MINUTES, QuickPhrase.minutes(0))
        assertEquals(QuickPhrase.DEFAULT_MINUTES, QuickPhrase.minutes(7))
        assertEquals(QuickPhrase.DEFAULT_MINUTES, QuickPhrase.minutes(60))
    }

    @Test fun theGrammarIsThePhrasesAndUnknown() {
        fun words(language: String, minutes: Int) =
            JSONArray(QuickPhrase.grammar(language, minutes)).let { list ->
                (0 until list.length()).map { list.getString(it) }
            }
        val french = words("fr", 9)
        assertTrue(french.containsAll(listOf(
            "stop", "arrête", "tais-toi", "tais toi", "snooze", "encore cinq minutes", "encore neuf minutes", "[unk]",
        )))
        assertEquals(french.size, french.distinct().size)
        assertFalse("bonjour" in french)
        val english = words("en", 5)
        assertTrue(english.containsAll(listOf("stop", "snooze", "five more minutes", "[unk]")))
        assertEquals(1, english.count { it == "five more minutes" })
        assertFalse("arrête" in english)
        val longer = words("en", 10)
        assertTrue("ten more minutes" in longer)
        assertTrue("five more minutes" in longer)
        // A model that is neither English nor French still gets the phrases written on the French screen.
        assertTrue("encore cinq minutes" in words("de", 5))
    }

    private fun heard(text: String, vararg confidence: Double): String {
        val words = text.split(' ')
        val confidences = if (confidence.isEmpty()) DoubleArray(words.size) { 0.95 } else confidence
        val result = words.indices.joinToString(",") { index ->
            """{"word":"${words[index]}","conf":${confidences.getOrElse(index) { 0.95 }}}"""
        }
        return """{"text":"$text","result":[$result]}"""
    }

    @Test fun stopAndSnoozeAreTheOnlyCommands() {
        assertEquals(QuickAction.STOP, QuickPhrase.interpret(heard("stop")))
        assertEquals(QuickAction.STOP, QuickPhrase.interpret(heard("arrête")))
        assertEquals(QuickAction.STOP, QuickPhrase.interpret(heard("Arrête.")))
        assertEquals(QuickAction.STOP, QuickPhrase.interpret(heard("tais-toi")))
        assertEquals(QuickAction.STOP, QuickPhrase.interpret(heard("tais toi")))
        assertEquals(QuickAction.SNOOZE, QuickPhrase.interpret(heard("snooze")))
        assertEquals(QuickAction.SNOOZE, QuickPhrase.interpret(heard("encore cinq minutes")))
        assertEquals(QuickAction.SNOOZE, QuickPhrase.interpret(heard("encore neuf minutes")))
        assertEquals(QuickAction.SNOOZE, QuickPhrase.interpret(heard("ten more minutes")))
        assertEquals(QuickAction.SNOOZE, QuickPhrase.interpret(heard("fifteen more minutes")))
    }

    @Test fun noiseAndAPartialAnswerAreNotACommand() {
        val transcript = "arrête le réveil de maman"
        for (other in listOf(
            heard("bonjour"),
            heard("[unk]"),
            heard(transcript),
            heard("stop maintenant"),
            heard("stop", 0.4),
            heard("encore cinq minutes", 0.95, 0.2, 0.99),
            """{"partial":"stop"}""",
            """{"text":"stop"}""",
            """{"text":"","result":[]}""",
            """{"text":"stop","result":[{"word":"stop"}]}""",
            "not json",
            "",
        )) {
            assertNull(other, QuickPhrase.interpret(other))
        }
        assertFalse(transcript in DiagFormat.quickListen(QuickListenEvent.STOP))
    }

    @Test fun theLogNamesTheEventOnly() {
        assertEquals("quick phrase: opened", DiagFormat.quickListen(QuickListenEvent.OPENED))
        assertEquals("quick phrase: closed", DiagFormat.quickListen(QuickListenEvent.CLOSED))
        assertEquals("quick phrase: stop", DiagFormat.quickListen(QuickListenEvent.STOP))
        assertEquals("quick phrase: snooze", DiagFormat.quickListen(QuickListenEvent.SNOOZE))
        assertEquals("quick phrase: unavailable", DiagFormat.quickListen(QuickListenEvent.UNAVAILABLE))
    }

    @Test fun listeningOpensOnlyWhileASoundPlaysAndClosesWhenItStops() {
        val listen = QuickListen()
        assertFalse(listen.open)
        assertNull(listen.update(enabled = true, alarm = false, timer = false, speech = false, microphoneFree = true))

        assertEquals(true, listen.update(enabled = true, alarm = true, timer = false, speech = false, microphoneFree = true))
        assertTrue(listen.open)
        // Already open: a second alarm report does not restart the microphone.
        assertNull(listen.update(enabled = true, alarm = true, timer = true, speech = false, microphoneFree = true))
        assertTrue(listen.open)
        // One of the two sounds stopped.
        assertNull(listen.update(enabled = true, alarm = false, timer = true, speech = false, microphoneFree = true))
        assertEquals(false, listen.update(enabled = true, alarm = false, timer = false, speech = false, microphoneFree = true))
        assertFalse(listen.open)
        assertNull(listen.update(enabled = true, alarm = false, timer = false, speech = false, microphoneFree = true))
    }

    @Test fun aTimerOrAReplyOpensItAndTheSettingOrABusyMicrophoneClosesIt() {
        val listen = QuickListen()
        assertEquals(true, listen.update(enabled = true, alarm = false, timer = true, speech = false, microphoneFree = true))
        assertEquals(false, listen.update(enabled = false, alarm = false, timer = true, speech = false, microphoneFree = true))
        assertNull(listen.update(enabled = false, alarm = true, timer = true, speech = true, microphoneFree = true))

        assertEquals(true, listen.update(enabled = true, alarm = false, timer = false, speech = true, microphoneFree = true))
        // A call, or a voice note, already holds the microphone.
        assertEquals(false, listen.update(enabled = true, alarm = true, timer = false, speech = true, microphoneFree = false))
        assertNull(listen.update(enabled = true, alarm = true, timer = false, speech = false, microphoneFree = false))
        // The call ended and the alarm is still ringing.
        assertEquals(true, listen.update(enabled = true, alarm = true, timer = false, speech = false, microphoneFree = true))
        assertEquals(false, listen.update(enabled = true, alarm = false, timer = false, speech = false, microphoneFree = true))
    }
}
