package com.portalmuse.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class QuickIntentTest {
    private fun parse(phrase: String) = QuickIntent.parse(phrase, "Nova", "Dis Nova")

    @Test fun volumeInFrenchAndEnglish() {
        assertEquals(QuickAction.Volume(true, false), parse("monte le son"))
        assertEquals(QuickAction.Volume(true, false), parse("plus fort"))
        assertEquals(QuickAction.Volume(true, false), parse("volume up"))
        assertEquals(QuickAction.Volume(false, false), parse("baisse le son"))
        assertEquals(QuickAction.Volume(false, false), parse("moins fort"))
        assertEquals(QuickAction.Volume(false, false), parse("volume down"))
        assertEquals(QuickAction.Volume(false, false), parse("Dis Nova, baisse le son"))
        assertEquals(QuickAction.Volume(true, false), parse("Hey Muse, volume up"))
    }

    @Test fun aLittleMakesASmallerStep() {
        assertEquals(QuickAction.Volume(false, true), parse("baisse un peu le son"))
        assertEquals(QuickAction.Volume(true, true), parse("monte le son un peu"))
        assertEquals(QuickAction.Volume(false, true), parse("volume down a little"))
        assertEquals(QuickAction.Brightness(true, true), parse("écran un peu plus lumineux"))
        assertEquals(QuickAction.Brightness(false, true), parse("screen a little darker"))
        assertFalse(parse("baisse le son").let { (it as QuickAction.Volume).small })
    }

    @Test fun brightnessInFrenchAndEnglish() {
        assertEquals(QuickAction.Brightness(true, false), parse("écran plus lumineux"))
        assertEquals(QuickAction.Brightness(false, false), parse("baisse la luminosité"))
        assertEquals(QuickAction.Brightness(true, false), parse("screen brighter"))
        assertEquals(QuickAction.Brightness(false, false), parse("screen darker"))
        assertEquals(QuickAction.Brightness(true, false), parse("brightness up"))
        assertEquals(QuickAction.Brightness(false, false), parse("dim the screen"))
    }

    @Test fun screenAndNightMode() {
        assertEquals(QuickAction.ScreenOff, parse("éteins l'écran"))
        assertEquals(QuickAction.ScreenOff, parse("mets en veille"))
        assertEquals(QuickAction.ScreenOff, parse("screen off"))
        assertEquals(QuickAction.ScreenOff, parse("go to sleep"))
        assertEquals(QuickAction.Night(null), parse("mode nuit"))
        assertEquals(QuickAction.Night(null), parse("toggle night mode"))
        assertEquals(QuickAction.Night(true), parse("passe en mode nuit"))
        assertEquals(QuickAction.Night(false), parse("désactive le mode nuit"))
        assertEquals(QuickAction.Night(false), parse("night mode off"))
        assertEquals(QuickAction.ScreenOn, parse("rallume l'écran"))
    }

    @Test fun widgetsAndPanelsByName() {
        assertEquals(QuickAction.Show("weather"), parse("montre la météo"))
        assertEquals(QuickAction.Hide("weather"), parse("ferme la météo"))
        assertEquals(QuickAction.Show("weather"), parse("show weather"))
        assertEquals(QuickAction.Hide("weather"), parse("close weather"))
        assertEquals(QuickAction.Show("lights"), parse("montre les lumières"))
        assertEquals(QuickAction.Show("feed"), parse("ouvre le fil"))
        assertEquals(QuickAction.Hide("recipe"), parse("ferme la recette"))
        assertEquals(QuickAction.Show("forecast"), parse("affiche les prévisions"))
    }

    @Test fun questionsFallThroughToConversation() {
        for (phrase in listOf(
            "pourquoi baisser le son", "raconte une histoire", "dis-moi la météo", "comment ça marche",
            "what is the weather", "tell me a story", "why is the screen dark", "What's the weather?",
            "où est la météo",
        )) {
            assertNull(phrase, parse(phrase))
            assertTrue(phrase, QuickIntent.conversational(phrase))
        }
    }

    @Test fun ordinaryTalkTriggersNothing() {
        for (phrase in listOf(
            "Quel temps fait-il ?", "il crie de plus en plus fort", "ne baisse pas le son",
            "la météo est belle", "", "bonjour",
        )) {
            assertNull(phrase, parse(phrase))
        }
    }
}
