package com.portalmuse.core

import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.Locale

class CallReplyParserTest {
    private fun parse(said: String) = CallReplyParser.parse(said)

    @Test fun frenchYes() {
        for (said in listOf("oui", "Oui !", "vas-y", "Vas-y.", "ok", "OK", "d'accord", "D’accord", "je t'écoute", "Je t’écoute")) {
            assertEquals(said, CallReply.YES, parse(said))
        }
    }

    @Test fun englishYes() {
        for (said in listOf("yes", "Yes.", "sure", "go ahead", "Go ahead!", "okay", "Okay")) {
            assertEquals(said, CallReply.YES, parse(said))
        }
    }

    @Test fun aYesMayBeFollowedByAQuestion() {
        assertEquals(CallReply.YES, parse("oui, vas-y"))
        assertEquals(CallReply.YES, parse("yes, what is it?"))
        assertEquals(CallReply.YES, parse("ok je t'écoute"))
    }

    @Test fun frenchNo() {
        for (said in listOf("non", "Non.", "pas maintenant", "plus tard", "Plus tard.")) {
            assertEquals(said, CallReply.NO, parse(said))
        }
    }

    @Test fun englishNo() {
        for (said in listOf("no", "No!", "not now", "later", "Later.")) {
            assertEquals(said, CallReply.NO, parse(said))
        }
    }

    @Test fun deferringWordsCancelAYes() {
        for (said in listOf(
            "oui plus tard", "oui, attends", "yes later", "yes, wait", "ok but later", "sure, I'm busy",
            "d'accord plus tard", "go ahead later",
        )) {
            assertEquals(said, CallReply.NO, parse(said))
        }
    }

    @Test fun anythingElseIsNotAYes() {
        for (said in listOf("", "  ", "quelle heure", "what time is it", "peut-être", "maybe", "hmm")) {
            assertEquals(said, CallReply.OTHER, parse(said))
        }
        assertEquals(CallReply.OTHER, CallReplyParser.parse(null))
    }

    @Test fun parsingIgnoresTheDeviceLanguage() {
        val previous = Locale.getDefault()
        try {
            for (language in listOf("fr", "en", "de")) {
                Locale.setDefault(Locale.forLanguageTag(language))
                assertEquals(language, CallReply.YES, parse("oui"))
                assertEquals(language, CallReply.YES, parse("yes"))
                assertEquals(language, CallReply.NO, parse("non"))
                assertEquals(language, CallReply.NO, parse("later"))
                assertEquals(language, CallReply.NO, parse("oui plus tard"))
            }
        } finally {
            Locale.setDefault(previous)
        }
    }
}
