package com.portalmuse.core

import org.json.JSONArray
import org.json.JSONObject

/**
 * Phrases registered with Muse, and matching of what was said after the wake phrase.
 * Custom phrases are tried first, then the built-in requests.
 */
class QuickRegistry {
    var enabled: Boolean = true
    private val phrases = mutableListOf<QuickPhrase>()

    fun phrases(): List<QuickPhrase> = phrases.toList()

    fun clear() = phrases.clear()

    fun replace(list: List<QuickPhrase>) {
        phrases.clear()
        phrases.addAll(list.take(QuickIntent.MAX_PHRASES))
    }

    fun put(phrase: QuickPhrase): String? {
        val key = QuickIntent.key(phrase.phrase)
        if (key.isEmpty() || phrase.phrase.length > QuickIntent.MAX_PHRASE_CHARS) {
            return "phrase must be 1 to ${QuickIntent.MAX_PHRASE_CHARS} characters"
        }
        if (phrase.steps.isEmpty() || phrase.steps.size > QuickIntent.MAX_STEPS) {
            return "give 1 to ${QuickIntent.MAX_STEPS} steps"
        }
        val rest = phrases.filterNot { QuickIntent.key(it.phrase) == key }
        if (rest.size >= QuickIntent.MAX_PHRASES) return "up to ${QuickIntent.MAX_PHRASES} phrases; remove one first"
        phrases.clear()
        phrases.addAll(rest)
        phrases.add(phrase)
        return null
    }

    fun remove(phrase: String): Boolean {
        val key = QuickIntent.key(phrase)
        val before = phrases.size
        phrases.removeAll { QuickIntent.key(it.phrase) == key }
        return phrases.size < before
    }

    fun match(
        said: String,
        museName: String? = null,
        wakeName: String? = null,
        targets: List<QuickTarget> = QuickIntent.defaultTargets(),
    ): QuickMatch? {
        if (!enabled) return null
        if (QuickIntent.conversational(said)) return null
        val text = SpokenRequest.normalize(said, museName) ?: return null
        val spoken = QuickIntent.stripWake(text, wakeName)
        val key = QuickIntent.key(spoken)
        phrases.firstOrNull { QuickIntent.key(it.phrase) == key }?.let { return QuickMatch.Custom(it) }
        phrases.firstOrNull { key.endsWith(" " + QuickIntent.key(it.phrase)) }?.let { return QuickMatch.Custom(it) }
        return QuickIntent.parse(said, museName, wakeName, targets)?.let(QuickMatch::BuiltIn)
    }

    fun toJson(): JSONArray = JSONArray().also { array ->
        for (phrase in phrases) {
            array.put(
                JSONObject().put("phrase", phrase.phrase).put(
                    "steps",
                    JSONArray().also { steps -> phrase.steps.forEach { steps.put(stepJson(it)) } },
                ),
            )
        }
    }

    companion object {
        val ALLOWED = setOf(
            "audio.volume_up", "audio.volume_down", "audio.volume",
            "display.brightness_up", "display.brightness_down", "display.brightness",
            "display.screen_off", "display.night_mode",
            "widget.show", "widget.hide", "panel.show", "panel.hide",
        )

        fun fromJson(array: JSONArray): List<QuickPhrase> = (0 until array.length()).mapNotNull { index ->
            val item = array.optJSONObject(index) ?: return@mapNotNull null
            val phrase = item.optString("phrase").trim().takeIf { it.isNotEmpty() } ?: return@mapNotNull null
            val steps = item.optJSONArray("steps")?.let(::parseSteps) ?: return@mapNotNull null
            if (steps.isEmpty()) null else QuickPhrase(phrase, steps)
        }

        fun parseSteps(array: JSONArray): List<QuickStep>? {
            if (array.length() !in 1..QuickIntent.MAX_STEPS) return null
            return (0 until array.length()).map { index ->
                val item = array.optJSONObject(index) ?: return null
                parseStep(item.optString("command").trim(), item.optJSONObject("params") ?: JSONObject()) ?: return null
            }
        }

        fun parseStep(command: String, params: JSONObject): QuickStep? {
            val small = params.opt("small") == true
            return when (command) {
                "audio.volume_up" -> QuickStep.Volume(true, small)
                "audio.volume_down" -> QuickStep.Volume(false, small)
                "audio.volume" -> (params.opt("percent") as? Number)?.toInt()?.takeIf { it in 0..100 }?.let(QuickStep::VolumeSet)
                "display.brightness_up" -> QuickStep.Brightness(true, small)
                "display.brightness_down" -> QuickStep.Brightness(false, small)
                "display.brightness" ->
                    (params.opt("percent") as? Number)?.toInt()?.takeIf { it in 0..100 }?.let(QuickStep::BrightnessSet)
                "display.screen_off" -> QuickStep.ScreenOff
                "display.night_mode" -> QuickStep.Night(params.opt("enabled") as? Boolean)
                "widget.show", "panel.show" -> Specs.text(params, "name", 40)?.let(QuickStep::Show)
                "widget.hide", "panel.hide" -> Specs.text(params, "name", 40)?.let(QuickStep::Hide)
                else -> null
            }
        }

        fun stepJson(step: QuickStep): JSONObject = when (step) {
            is QuickStep.Volume -> JSONObject()
                .put("command", if (step.up) "audio.volume_up" else "audio.volume_down")
                .put("params", JSONObject().put("small", step.small))
            is QuickStep.VolumeSet -> JSONObject().put("command", "audio.volume")
                .put("params", JSONObject().put("percent", step.percent))
            is QuickStep.Brightness -> JSONObject()
                .put("command", if (step.up) "display.brightness_up" else "display.brightness_down")
                .put("params", JSONObject().put("small", step.small))
            is QuickStep.BrightnessSet -> JSONObject().put("command", "display.brightness")
                .put("params", JSONObject().put("percent", step.percent))
            QuickStep.ScreenOff -> JSONObject().put("command", "display.screen_off").put("params", JSONObject())
            is QuickStep.Night -> JSONObject().put("command", "display.night_mode").put(
                "params",
                JSONObject().apply { step.on?.let { put("enabled", it) } },
            )
            is QuickStep.Show -> JSONObject().put("command", "widget.show")
                .put("params", JSONObject().put("name", step.target))
            is QuickStep.Hide -> JSONObject().put("command", "widget.hide")
                .put("params", JSONObject().put("name", step.target))
        }

        fun stepsOf(action: QuickAction): List<QuickStep> = listOf(
            when (action) {
                is QuickAction.Volume -> QuickStep.Volume(action.up, action.small)
                is QuickAction.Brightness -> QuickStep.Brightness(action.up, action.small)
                QuickAction.ScreenOff -> QuickStep.ScreenOff
                QuickAction.ScreenOn -> QuickStep.Night(false)
                is QuickAction.Night -> QuickStep.Night(action.on)
                is QuickAction.Show -> QuickStep.Show(action.target)
                is QuickAction.Hide -> QuickStep.Hide(action.target)
            },
        )
    }
}

/** Persistence of the registry, as the gadget commands see it. */
interface QuickHost {
    fun enabled(): Boolean
    fun phrases(): List<QuickPhrase>
    fun put(phrase: QuickPhrase): String?
    fun remove(phrase: String): Boolean
}

class QuickCommands(private val host: QuickHost) : CommandSet {
    override fun specs(): Map<String, JSONObject> = linkedMapOf(
        ADD to Specs.of(
            "Register a quick action: after the wake phrase, if the person says only this phrase, the device " +
                "runs the steps and stays on standby, without opening a conversation or waiting for a spoken reply. " +
                "The same phrase replaces the old one. Built-in requests (volume, brightness, screen, night mode, " +
                "showing a widget or panel by name) work without registering. Steps run in order. Allowed commands: " +
                QuickRegistry.ALLOWED.joinToString() + ".",
            JSONObject()
                .put("phrase", Specs.field("string", "What is said after the wake phrase, up to ${QuickIntent.MAX_PHRASE_CHARS} characters."))
                .put(
                    "steps",
                    Specs.field(
                        "array",
                        "Up to ${QuickIntent.MAX_STEPS} objects {command, params}. volume_up/down and " +
                            "brightness_up/down take small: true for a smaller step. widget.show and widget.hide " +
                            "take name. audio.volume and display.brightness take percent 0 to 100. " +
                            "display.night_mode takes enabled, or omit it to toggle.",
                    ),
                ),
            JSONObject(),
        ),
        LIST to Specs.of(
            "List the registered quick actions and whether quick actions are on. The owner can turn them off " +
                "in the maintenance menu.",
            JSONObject(),
            JSONObject(),
        ),
        REMOVE to Specs.of(
            "Remove a registered quick action by its phrase.",
            JSONObject().put("phrase", Specs.field("string", "The phrase as registered.")),
            JSONObject(),
        ),
    )

    override fun run(command: String, params: JSONObject): JSONObject? = when (command) {
        ADD -> add(params)
        LIST -> Specs.ok(
            JSONObject().put("enabled", host.enabled()).put(
                "actions",
                JSONArray().also { array ->
                    for (phrase in host.phrases()) {
                        array.put(
                            JSONObject().put("phrase", phrase.phrase).put(
                                "steps",
                                JSONArray().also { steps -> phrase.steps.forEach { steps.put(QuickRegistry.stepJson(it)) } },
                            ),
                        )
                    }
                },
            ),
        )
        REMOVE -> {
            val phrase = Specs.text(params, "phrase", QuickIntent.MAX_PHRASE_CHARS)
                ?: return Specs.error("phrase is required")
            if (!host.remove(phrase)) Specs.error("no quick action for that phrase")
            else Specs.ok(JSONObject().put("removed", phrase))
        }
        else -> null
    }

    private fun add(params: JSONObject): JSONObject {
        val phrase = Specs.text(params, "phrase", QuickIntent.MAX_PHRASE_CHARS)
            ?: return Specs.error("phrase must be 1 to ${QuickIntent.MAX_PHRASE_CHARS} characters")
        val raw = params.opt("steps") as? JSONArray ?: return Specs.error("steps must be an array")
        val steps = QuickRegistry.parseSteps(raw) ?: return Specs.error(
            "give 1 to ${QuickIntent.MAX_STEPS} steps with an allowed command",
        )
        host.put(QuickPhrase(phrase, steps))?.let { return Specs.error(it) }
        return Specs.ok(JSONObject().put("saved", phrase).put("steps", steps.size).put("enabled", host.enabled()))
    }

    private companion object {
        const val ADD = "quick.add"
        const val LIST = "quick.list"
        const val REMOVE = "quick.remove"
    }
}
