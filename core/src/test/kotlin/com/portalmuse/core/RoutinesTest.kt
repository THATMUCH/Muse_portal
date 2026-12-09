package com.portalmuse.core

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RoutinesTest {
    private fun routine(phrase: String) = (LocalRequest.parse(phrase) as? LocalRequest.RunRoutine)?.routine

    @Test fun routinesAreAskedAloud() {
        for ((phrase, wanted) in listOf(
            "Bonjour la maison !" to Routine.MORNING, "Lance la routine du matin" to Routine.MORNING,
            "Hey Muse, bonne nuit la maison" to Routine.NIGHT, "routine de nuit" to Routine.NIGHT,
            "Je pars." to Routine.LEAVING, "bon, je m'en vais" to Routine.LEAVING,
            "Good night house" to Routine.NIGHT, "I'm leaving" to Routine.LEAVING,
        )) assertEquals(phrase, wanted, routine(phrase))
    }

    @Test fun ordinaryTalkRunsNothing() {
        for (phrase in listOf("Bonjour", "Bonne nuit", "Bonjour, quel temps fait-il ?", "quand je pars",
            "à quelle heure je pars demain", "je pars en vacances")) {
            assertNull(phrase, routine(phrase))
        }
    }

    @Test fun goodNightAloneOpensTheRoutineOnlyAsTheFirstWords() {
        fun first(phrase: String) = (LocalRequest.parse(phrase, "Nova", Surroundings(opening = true))
            as? LocalRequest.RunRoutine)?.routine
        for (phrase in listOf("Bonne nuit.", "Hey Muse, bonne nuit", "Bonne nuit Nova !", "good night")) {
            assertEquals(phrase, Routine.NIGHT, first(phrase))
            assertNull(phrase, routine(phrase))
        }
        for (phrase in listOf("passe une bonne nuit", "au revoir et bonne nuit", "bonjour")) assertNull(phrase, first(phrase))
        assertTrue(SpokenRequest.onlyCalls("Hey Muse.", null))
        assertTrue(SpokenRequest.onlyCalls("Nova", "Nova"))
        assertFalse(SpokenRequest.onlyCalls("quel temps fait-il", null))
    }

    @Test fun plansAreKeptAndDefaultsFillTheGaps() {
        val plan = RoutinePlan(LightsChoice.KEEP, RadioChoice.PLAY, ScreenChoice.NIGHT, false)
        assertEquals(plan, RoutinePlan.read(plan.toString(), Routine.MORNING))
        assertEquals(RoutinePlan.default(Routine.NIGHT), RoutinePlan.read(null, Routine.NIGHT))
        assertEquals(RoutinePlan.default(Routine.LEAVING), RoutinePlan.read("a,b", Routine.LEAVING))
        assertEquals(LightsChoice.OFF, RoutinePlan.read("?,PLAY,KEEP,x", Routine.NIGHT).lights)
        assertNull(plan.homeScene)
        val withScene = plan.copy(homeScene = "scene.bonne_nuit")
        assertEquals(withScene, RoutinePlan.read(withScene.toString(), Routine.MORNING))
        assertEquals("KEEP,PLAY,NIGHT,false,scene.bonne_nuit", withScene.toString())
        val dropped = RoutinePlan.read("ON,PLAY,DAY,true,script.not_a_scene", Routine.MORNING)
        assertEquals(LightsChoice.ON, dropped.lights)
        assertNull(dropped.homeScene)
        assertNull(RoutinePlan.read("ON,STOP,NIGHT,false,scene.Bad", Routine.NIGHT).homeScene)
        for (routine in Routine.entries) assertTrue("display.tiles" in routineBrief(routine))
    }

    /** The page turns off a widget by its identifier. */
    @Test fun thePageKnowsEveryWidget() {
        val page = java.io.File("../app/src/main/assets/welcome.html").readText()
        val known = Regex("const WIDGETS = \\[([^\\]]*)]").find(page)!!.groupValues[1]
        assertEquals(Widget.entries.map { it.id }, Regex("[a-z]+").findAll(known).map { it.value }.toList())
        for (widget in Widget.entries) assertTrue(widget.id, ".no-${widget.id} " in page)
    }

    @Test fun museRunsThem() {
        val ran = mutableListOf<Routine>()
        val commands = RoutineCommands(object : RoutineHost {
            override fun runRoutine(routine: Routine) {
                ran.add(routine)
            }
        })
        assertTrue(commands.run("routine.run", JSONObject("""{"name":"night"}"""))!!.getBoolean("ok"))
        assertFalse(commands.run("routine.run", JSONObject("""{"name":"party"}"""))!!.getBoolean("ok"))
        assertEquals(listOf(Routine.NIGHT), ran)
        assertNull(commands.run("radio.play", JSONObject()))
    }
}
