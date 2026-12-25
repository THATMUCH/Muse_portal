// Routines: "good morning", "good night" and "I'm leaving", each a few things done at once.
package com.portalmuse.core

import org.json.JSONObject

enum class Routine(val id: String) {
    MORNING("morning"), NIGHT("night"), LEAVING("leaving");

    val label: String
        get() = when (this) {
            MORNING -> tr("Good morning", "Bonjour")
            NIGHT -> tr("Good night", "Bonne nuit")
            LEAVING -> tr("I'm leaving", "Je pars")
        }

    companion object {
        fun byId(id: String?) = entries.firstOrNull { it.id == id }
    }
}

enum class LightsChoice { ON, OFF, KEEP }

enum class RadioChoice { PLAY, STOP, KEEP }

enum class ScreenChoice { DAY, NIGHT, KEEP }

/**
 * [brief]: the Muse is asked to show what matters at that moment.
 * [homeScene]: a Home Assistant scene id, or none. [toString] is the saved form and can contain that id, so it
 * must not be written to the log.
 */
data class RoutinePlan(
    val lights: LightsChoice,
    val radio: RadioChoice,
    val screen: ScreenChoice,
    val brief: Boolean,
    val homeScene: String? = null,
) {
    override fun toString(): String {
        val base = "$lights,$radio,$screen,$brief"
        val scene = homeScene?.takeIf(HomeIds::isScene) ?: return base
        return "$base,$scene"
    }

    companion object {
        fun default(routine: Routine) = when (routine) {
            Routine.MORNING -> RoutinePlan(LightsChoice.ON, RadioChoice.PLAY, ScreenChoice.DAY, true)
            Routine.NIGHT -> RoutinePlan(LightsChoice.OFF, RadioChoice.STOP, ScreenChoice.NIGHT, false)
            Routine.LEAVING -> RoutinePlan(LightsChoice.OFF, RadioChoice.STOP, ScreenChoice.KEEP, true)
        }

        /** What [toString] wrote; the routine's default if unreadable. A scene id is kept only when it is a scene. */
        fun read(text: String?, routine: Routine): RoutinePlan {
            val parts = text?.split(',').orEmpty()
            val default = default(routine)
            if (parts.size != 4 && parts.size != 5) return default
            return RoutinePlan(
                LightsChoice.entries.firstOrNull { it.name == parts[0] } ?: default.lights,
                RadioChoice.entries.firstOrNull { it.name == parts[1] } ?: default.radio,
                ScreenChoice.entries.firstOrNull { it.name == parts[2] } ?: default.screen,
                parts[3].toBooleanStrictOrNull() ?: default.brief,
                parts.getOrNull(4)?.takeIf(HomeIds::isScene),
            )
        }
    }
}

/** The message asking the Muse for a routine's tiles. */
fun routineBrief(routine: Routine): String {
    val wanted = when (routine) {
        Routine.MORNING -> tr(
            "today's weather, my appointments today and unusual traffic on my way",
            "la météo du jour, mes rendez-vous d'aujourd'hui et le trafic inhabituel sur mon trajet",
        )
        Routine.NIGHT -> tr(
            "tomorrow's weather and my first appointments tomorrow",
            "la météo de demain et mes premiers rendez-vous de demain",
        )
        Routine.LEAVING -> tr(
            "the weather outside now, traffic and public transport near home, and my next appointment",
            "le temps dehors maintenant, le trafic et les transports près de chez moi, et mon prochain rendez-vous",
        )
    }
    return tr(
        "Routine on my Portal (“${routine.label}”): show now with display.tiles $wanted, in 2 to 6 short tiles. " +
            "Answer just “done”.",
        "Routine sur mon Portal (« ${routine.label} ») : affiche maintenant avec display.tiles $wanted, en 2 à 6 " +
            "tuiles courtes. Réponds juste « fait ».",
    )
}

interface RoutineHost {
    fun runRoutine(routine: Routine)
}

class RoutineCommands(private val host: RoutineHost) : CommandSet {
    override fun specs(): Map<String, JSONObject> = linkedMapOf(
        RUN to Specs.of(
            "Run one of the home routines set on the device: lights, radio, screen and a few tiles at once. Use it " +
                "when the person says good morning to the home, goes to bed or leaves.",
            JSONObject().put("name", Specs.field("string", "One of: " + Routine.entries.joinToString { it.id } + ".")),
            JSONObject(),
        ),
    )

    override fun run(command: String, params: JSONObject): JSONObject? {
        if (command != RUN) return null
        val routine = Routine.byId(params.opt("name") as? String)
            ?: return Specs.error("unknown routine; use one of " + Routine.entries.joinToString { it.id })
        host.runRoutine(routine)
        return Specs.ok(JSONObject().put("done", routine.id))
    }

    private companion object {
        const val RUN = "routine.run"
    }
}
