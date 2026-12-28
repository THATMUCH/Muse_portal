package com.portalmuse.core

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class QuickActionsTest {
    private val registry = QuickRegistry()

    @Test fun customPhrasesAreTriedFirst() {
        registry.put(
            QuickPhrase(
                "bonne nuit",
                listOf(QuickStep.Volume(false, false), QuickStep.Night(true), QuickStep.ScreenOff),
            ),
        )
        val match = registry.match("Dis Nova, bonne nuit", "Nova", "Dis Nova") as QuickMatch.Custom
        assertEquals("bonne nuit", match.phrase.phrase)
        assertEquals(3, match.phrase.steps.size)
        assertEquals(QuickMatch.BuiltIn(QuickAction.Volume(false, false)), registry.match("baisse le son", "Nova", "Dis Nova"))
    }

    @Test fun disabledRegistryMatchesNothing() {
        registry.enabled = false
        assertNull(registry.match("baisse le son"))
    }

    @Test fun questionsAreNotCustomEither() {
        registry.put(QuickPhrase("la météo", listOf(QuickStep.Show("weather"))))
        assertNull(registry.match("pourquoi la météo"))
        assertNull(registry.match("tell me the weather"))
    }

    @Test fun registerReplaceListAndRemove() {
        assertNull(registry.put(QuickPhrase("calme", listOf(QuickStep.VolumeSet(20)))))
        assertNull(registry.put(QuickPhrase("Calme", listOf(QuickStep.BrightnessSet(10)))))
        assertEquals(1, registry.phrases().size)
        assertEquals(QuickStep.BrightnessSet(10), registry.phrases().single().steps.single())
        assertTrue(registry.remove("calme"))
        assertFalse(registry.remove("calme"))
        assertTrue(registry.phrases().isEmpty())
    }

    @Test fun rejectsTooManyStepsAndUnknownCommands() {
        val tooMany = List(6) { QuickStep.ScreenOff }
        assertTrue(registry.put(QuickPhrase("trop", tooMany)) != null)
        assertNull(QuickRegistry.parseSteps(JSONArray("""[{"command":"chat.create"}]""")))
        assertNull(QuickRegistry.parseStep("audio.volume", JSONObject().put("percent", 140)))
        val steps = QuickRegistry.parseSteps(
            JSONArray(
                """[{"command":"audio.volume_down","params":{"small":true}},{"command":"widget.show","params":{"name":"weather"}}]""",
            ),
        )
        assertEquals(listOf(QuickStep.Volume(false, true), QuickStep.Show("weather")), steps)
    }

    @Test fun jsonRoundTrip() {
        registry.put(QuickPhrase("soir", listOf(QuickStep.Night(true), QuickStep.Hide("feed"))))
        val restored = QuickRegistry.fromJson(registry.toJson())
        assertEquals(registry.phrases(), restored)
    }

    @Test fun atMostFiveSteps() {
        val five = List(5) { QuickStep.Volume(true, true) }
        assertNull(registry.put(QuickPhrase("encore", five)))
        assertEquals(5, registry.phrases().single().steps.size)
    }
}
