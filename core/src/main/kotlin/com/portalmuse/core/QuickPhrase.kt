// Short phrases heard on the device while a sound is playing. Nothing here leaves the device.
package com.portalmuse.core

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.util.Locale

/** What a short phrase means. The words themselves are not logged. */
enum class QuickAction { STOP, SNOOZE }

/** A change of the short listener, named so a log line cannot carry what was heard. */
enum class QuickListenEvent { OPENED, CLOSED, STOP, SNOOZE, UNAVAILABLE }

/**
 * A very small grammar for the moment an alarm, a timer or a spoken reply is sounding. The recognizer may
 * answer with one of these phrases, or with something unknown: with the phrases alone, almost any noise is
 * taken for one of them.
 */
object QuickPhrase {
    /** The snooze the screen used before this could be changed. */
    const val DEFAULT_MINUTES = 9
    val MINUTES = listOf(5, 9, 10, 15)

    /** Below this, a word was more likely something else. One loose word would stop the alarm by mistake. */
    private const val MIN_CONFIDENCE = 0.7

    private val FRENCH_NUMBERS = mapOf(5 to "cinq", 9 to "neuf", 10 to "dix", 15 to "quinze")
    private val ENGLISH_NUMBERS = mapOf(5 to "five", 9 to "nine", 10 to "ten", 15 to "fifteen")

    /** One of [MINUTES]; anything else is the default, so a stored value cannot pick an arbitrary delay. */
    fun minutes(value: Int) = value.takeIf { it in MINUTES } ?: DEFAULT_MINUTES

    /** What the recognizer may answer, for the language of the speech model (`fr`, `en`, …). */
    fun phrases(language: String, minutes: Int = DEFAULT_MINUTES): List<String> {
        val wait = this.minutes(minutes)
        val said = if (language == "en") {
            listOf("stop", "snooze", "five more minutes", "${ENGLISH_NUMBERS.getValue(wait)} more minutes")
        } else {
            // French is the model this project ships instructions for. Other models get the same phrases:
            // "stop" and "snooze" are the words that still travel, and the French ones match the screen.
            listOf(
                "stop", "arrête", "arrete", "tais-toi", "tais toi", "snooze",
                "encore cinq minutes", "encore ${FRENCH_NUMBERS.getValue(wait)} minutes",
            )
        }
        return said.distinct()
    }

    /** Vosk's grammar: the phrases, plus unknown, so ordinary noise is not forced into a command. */
    fun grammar(language: String, minutes: Int = DEFAULT_MINUTES): String =
        JSONArray(phrases(language, minutes) + "[unk]").toString()

    /**
     * What a settled answer means. A partial answer, an unknown one, extra words or a word below
     * [MIN_CONFIDENCE] are not a command: the microphone also hears the alarm it is trying to stop.
     */
    fun interpret(answer: String): QuickAction? {
        val json = try {
            JSONObject(answer)
        } catch (e: JSONException) {
            return null
        }
        if (!json.has("text")) return null
        val text = normalize(json.optString("text"))
        val action = action(text) ?: return null
        val words = json.optJSONArray("result") ?: return null
        if (words.length() == 0) return null
        val said = ArrayList<String>(words.length())
        for (index in 0 until words.length()) {
            val word = words.optJSONObject(index) ?: return null
            val confidence = word.optDouble("conf", Double.NaN)
            if (confidence.isNaN() || confidence < MIN_CONFIDENCE) return null
            said += word.optString("word")
        }
        if (normalize(said.joinToString(" ")) != text) return null
        return action
    }

    private fun action(text: String): QuickAction? = when (text) {
        "stop", "arrête", "arrete", "tais toi" -> QuickAction.STOP
        "snooze" -> QuickAction.SNOOZE
        else -> if (text in snoozePhrases) QuickAction.SNOOZE else null
    }

    /** Every duration, not only the one in the grammar: the setting can change while a result is in hand. */
    private val snoozePhrases: Set<String> = MINUTES.flatMap { wait ->
        listOf("encore ${FRENCH_NUMBERS.getValue(wait)} minutes", "${ENGLISH_NUMBERS.getValue(wait)} more minutes")
    }.map(::normalize).toSet()

    private fun normalize(text: String) = text.lowercase(Locale.ROOT)
        .replace('’', '\'')
        .replace('-', ' ')
        .replace(Regex("[^\\p{L}\\p{N}' ]+"), " ")
        .trim()
        .replace(Regex("\\s+"), " ")
}

/**
 * Opens the short listener only while a sound the owner can stop is playing, and closes it the moment that
 * is no longer true. A call already holds the microphone, so the listener stays closed then: stopping an
 * alarm during a call is the phrase said to Muse, not this.
 */
class QuickListen {
    var open: Boolean = false
        private set

    /**
     * [alarm], [timer] and [speech] are the sounds playing now. [microphoneFree] is false while a call or a
     * voice note holds the microphone.
     *
     * Returns true when the listener must start, false when it must stop, and null when nothing changes.
     */
    fun update(enabled: Boolean, alarm: Boolean, timer: Boolean, speech: Boolean, microphoneFree: Boolean): Boolean? {
        val wanted = enabled && microphoneFree && (alarm || timer || speech)
        if (wanted == open) return null
        open = wanted
        return wanted
    }
}
