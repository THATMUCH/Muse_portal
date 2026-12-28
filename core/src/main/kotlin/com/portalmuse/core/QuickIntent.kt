package com.portalmuse.core

import java.util.Locale

/**
 * A short request said after the wake phrase, carried out on the device without opening a conversation.
 * French and English. A question or a request to talk is left to Muse.
 */
sealed class QuickAction {
    data class Volume(val up: Boolean, val small: Boolean) : QuickAction()
    data class Brightness(val up: Boolean, val small: Boolean) : QuickAction()
    data object ScreenOff : QuickAction()
    data object ScreenOn : QuickAction()
    /** [on] `null`: switch night mode to the other state. */
    data class Night(val on: Boolean?) : QuickAction()
    data class Show(val target: String) : QuickAction()
    data class Hide(val target: String) : QuickAction()

    companion object {
        const val VOLUME_STEP = 15
        const val VOLUME_SMALL = 7
        const val BRIGHTNESS_STEP = 25
        const val BRIGHTNESS_SMALL = 10
    }
}

/** A home widget or a panel, with the names people say. */
data class QuickTarget(val id: String, val names: List<String>)

/** One step of a phrase registered with Muse. */
sealed class QuickStep {
    data class Volume(val up: Boolean, val small: Boolean) : QuickStep()
    data class VolumeSet(val percent: Int) : QuickStep()
    data class Brightness(val up: Boolean, val small: Boolean) : QuickStep()
    data class BrightnessSet(val percent: Int) : QuickStep()
    data object ScreenOff : QuickStep()
    data class Night(val on: Boolean?) : QuickStep()
    data class Show(val target: String) : QuickStep()
    data class Hide(val target: String) : QuickStep()

    fun describe(): String = when (this) {
        is Volume -> (if (up) "audio.volume_up" else "audio.volume_down") + if (small) " (small)" else ""
        is VolumeSet -> "audio.volume $percent"
        is Brightness -> (if (up) "display.brightness_up" else "display.brightness_down") + if (small) " (small)" else ""
        is BrightnessSet -> "display.brightness $percent"
        ScreenOff -> "display.screen_off"
        is Night -> when (on) {
            true -> "display.night_mode on"
            false -> "display.night_mode off"
            null -> "display.night_mode toggle"
        }
        is Show -> "show $target"
        is Hide -> "hide $target"
    }
}

data class QuickPhrase(val phrase: String, val steps: List<QuickStep>)

sealed class QuickMatch {
    data class BuiltIn(val action: QuickAction) : QuickMatch()
    data class Custom(val phrase: QuickPhrase) : QuickMatch()
}

object QuickIntent {
    const val MAX_PHRASE_CHARS = 40
    const val MAX_STEPS = 5
    const val MAX_PHRASES = 50

    private val TALK = Regex(
        "(?<![\\p{L}])(" +
            "pourquoi|comment|raconte|raconter|racontes|explique|expliquer|expliques|" +
            "dis moi|dites moi|dis-moi|dites-moi|" +
            "qu est ce|quest ce|c est quoi|cest quoi|" +
            "quel|quelle|quels|quelles|qui|quand|combien|où|" +
            "what|why|how|who|when|where|which|tell me|explain" +
            ")(?![\\p{L}])",
    )
    private val SMALL = Regex("(?<![\\p{L}])(un petit peu|un peu|a little|a bit|slightly)(?![\\p{L}])")
    private val WHERE = Regex("(?<![\\p{L}])ou(?![\\p{L}])")

    /** True if [phrase] only calls the device, with nothing asked yet. */
    fun onlyWake(phrase: String, museName: String? = null, wakeName: String? = null): Boolean {
        val text = SpokenRequest.normalize(phrase, museName) ?: return false
        return stripWake(text, wakeName).isEmpty()
    }

    fun conversational(phrase: String): Boolean {
        val text = fold(phrase)
        if ('?' in phrase) return true
        if (TALK.containsMatchIn(text)) return true
        // "où" without the accent, kept apart from the conjunction "ou".
        return WHERE.containsMatchIn(text) &&
            Regex("(?<![\\p{L}])(est|sont|se trouve|se trouvent)(?![\\p{L}])").containsMatchIn(text)
    }

    fun smallStep(phrase: String) = SMALL.containsMatchIn(fold(phrase))

    /** Letters only, lower case, accents kept, punctuation dropped. */
    fun fold(phrase: String): String =
        phrase.lowercase(Locale.ROOT).replace('’', '\'').replace('-', ' ')
            .replace(Regex("[.,;:!?…\"«»]+"), " ").replace(Regex("\\s+"), " ").trim()

    fun key(phrase: String): String = fold(phrase).replace("'", " ").replace(Regex("\\s+"), " ").trim()

    /**
     * The built-in action [phrase] asks for, or `null` when it is talk, too long, or unknown.
     * [targets]: widgets and panels that can be shown or hidden by name.
     */
    fun parse(
        phrase: String,
        museName: String? = null,
        wakeName: String? = null,
        targets: List<QuickTarget> = defaultTargets(),
    ): QuickAction? {
        if (conversational(phrase)) return null
        val text = SpokenRequest.normalize(phrase, museName) ?: return null
        val said = stripWake(text, wakeName)
        if (said.isEmpty()) return null
        val small = smallStep(said)
        volume(said, small)?.let { return it }
        brightness(said, small)?.let { return it }
        night(said)?.let { return it }
        screen(said)?.let { return it }
        return widget(said, targets)
    }

    fun defaultTargets(): List<QuickTarget> = listOf(
        QuickTarget("weather", listOf("météo", "meteo", "weather", "temps")),
        QuickTarget("forecast", listOf("prévisions", "previsions", "prévision", "forecast")),
        QuickTarget("cards", listOf("cartes", "cards", "carte")),
        QuickTarget("shortcuts", listOf("boutons rapides", "raccourcis", "shortcuts", "quick actions")),
        QuickTarget("greeting", listOf("salutation", "greeting")),
        QuickTarget("ambiance", listOf("effets météo", "ambiance", "weather effects")),
        QuickTarget("avatar", listOf("avatar", "image de muse", "muse's picture")),
        QuickTarget("countdowns", listOf("comptes à rebours", "comptes a rebours", "countdowns", "anniversaires")),
        QuickTarget("lights", listOf("lumières", "lumieres", "lights", "lampes")),
        QuickTarget("feed", listOf("fil", "feed")),
        QuickTarget("radio", listOf("radio")),
        QuickTarget("recipe", listOf("recette", "recipe")),
        QuickTarget("apps", listOf("applications", "apps", "applis")),
        QuickTarget("photos", listOf("photos", "cadre photo", "photo frame")),
        QuickTarget("messages", listOf("messages", "historique", "history")),
    )

    internal fun stripWake(text: String, wakeName: String?): String {
        var said = text
        val wake = wakeName?.let(::fold)?.takeIf { it.isNotEmpty() }
        if (wake != null) {
            said = said.replace(Regex("(?<![\\p{L}])${Regex.escape(wake)}(?![\\p{L}])"), " ").replace(Regex("\\s+"), " ").trim()
        }
        val fillers = setOf(
            "hey", "hé", "eh", "dis", "ok", "okay", "alors", "bon", "salut", "bonjour", "muse", "please",
        )
        val words = said.split(' ').filter { it.isNotEmpty() }.toMutableList()
        while (words.isNotEmpty() && words.first() in fillers) words.removeAt(0)
        return words.joinToString(" ")
    }

    private fun volume(text: String, small: Boolean): QuickAction.Volume? {
        val up = SpokenRequest.find(text, VOLUME_UP) != null
        val down = SpokenRequest.find(text, VOLUME_DOWN) != null
        if (up == down) return null
        return QuickAction.Volume(up, small)
    }

    private fun brightness(text: String, small: Boolean): QuickAction.Brightness? {
        val up = SpokenRequest.find(text, BRIGHT_UP) != null
        val down = SpokenRequest.find(text, BRIGHT_DOWN) != null
        if (up == down) return null
        return QuickAction.Brightness(up, small)
    }

    private fun night(text: String): QuickAction.Night? {
        if (SpokenRequest.find(text, NIGHT_OFF) != null) return QuickAction.Night(false)
        if (SpokenRequest.find(text, NIGHT_ON) != null) return QuickAction.Night(true)
        if (SpokenRequest.find(text, NIGHT_TOGGLE) != null) return QuickAction.Night(null)
        return null
    }

    private fun screen(text: String): QuickAction? {
        if (SpokenRequest.find(text, SCREEN_OFF) != null) return QuickAction.ScreenOff
        if (SpokenRequest.find(text, SCREEN_ON) != null) return QuickAction.ScreenOn
        return null
    }

    private fun widget(text: String, targets: List<QuickTarget>): QuickAction? {
        val show = SpokenRequest.find(text, SHOW)
        val hide = SpokenRequest.find(text, HIDE)
        val match = show ?: hide ?: return null
        val name = match.groupValues.drop(1).firstOrNull { it.isNotEmpty() }?.trim().orEmpty()
        if (name.isEmpty()) return null
        val target = resolve(name, targets) ?: return null
        return if (show != null) QuickAction.Show(target) else QuickAction.Hide(target)
    }

    fun resolve(said: String, targets: List<QuickTarget>): String? {
        val key = key(said)
        if (key.isEmpty()) return null
        targets.firstOrNull { it.id == key }?.let { return it.id }
        val named = targets.mapNotNull { target ->
            val names = (target.names + target.id).map(::key)
            target.id.takeIf { names.any { name -> name == key || key.endsWith(" $name") || key == name } }
        }.distinct()
        if (named.size == 1) return named.single()
        val contained = targets.filter { target ->
            (target.names + target.id).map(::key).any { name -> name.length >= 3 && (key == name || key.contains(name)) }
        }.map { it.id }.distinct()
        return contained.singleOrNull()
    }

    private const val SOME = "(?:(?:encore )?(?:un (?:petit )?peu |a little |a bit )|encore )?"
    private const val AGAIN = "(?: un (?:petit )?peu| a little| a bit| encore)?"
    private const val SOUND = "(?:le |ton |the |your )?(?:son|volume|sound)"
    private const val LIGHT = "(?:l['’ ]?écran|l ecran|écran|ecran|screen|luminosité|luminosite|brightness)"

    private val VOLUME_UP = SpokenRequest.ending(
        "(?:monte[rz]?|augmente[rz]?|hausse[rz]?) $SOME$SOUND$AGAIN",
        "${SOME}plus fort$AGAIN", "plus fort",
        "(?:turn )?$SOUND up$AGAIN", "turn up $SOUND$AGAIN", "turn it up$AGAIN",
        "${SOME}louder", "volume up$AGAIN",
    )
    private val VOLUME_DOWN = SpokenRequest.ending(
        "(?:baisse[rz]?|diminue[rz]?|réduis|réduire) $SOME$SOUND$AGAIN",
        "${SOME}moins fort$AGAIN", "moins fort",
        "(?:turn )?$SOUND down$AGAIN", "turn down $SOUND$AGAIN", "turn it down$AGAIN",
        "${SOME}(?:quieter|softer)", "volume down$AGAIN",
    )
    private val BRIGHT_UP = SpokenRequest.ending(
        "(?:$LIGHT )?${SOME}(?:plus lumineux|plus claire?|brighter)$AGAIN",
        "(?:monte[rz]?|augmente[rz]?) $SOME(?:la )?(?:luminosité|luminosite|brightness)$AGAIN",
        "(?:make )?(?:the )?$LIGHT $SOME(?:brighter)$AGAIN", "brightness up$AGAIN", "screen $SOME(?:brighter)$AGAIN",
        "écran ${SOME}plus lumineux$AGAIN", "ecran ${SOME}plus lumineux$AGAIN",
    )
    private val BRIGHT_DOWN = SpokenRequest.ending(
        "(?:$LIGHT )?${SOME}(?:plus sombre|moins lumineux|darker|dimmer)$AGAIN",
        "(?:baisse[rz]?|diminue[rz]?) $SOME(?:la )?(?:luminosité|luminosite|brightness)$AGAIN",
        "(?:make )?(?:the )?$LIGHT $SOME(?:darker)$AGAIN", "brightness down$AGAIN", "screen $SOME(?:darker)$AGAIN",
        "dim (?:the )?screen$AGAIN",
        "baisse ${SOME}la luminosité$AGAIN", "baisse ${SOME}la luminosite$AGAIN",
    )
    private val NIGHT_OFF = SpokenRequest.ending(
        "(?:désactive[rz]?|quitte[rz]?|enlève|arrête[rz]?|coupe[rz]?) (?:le )?mode nuit",
        "(?:turn off night mode|night mode off)",
    )
    private val NIGHT_ON = SpokenRequest.ending(
        "(?:active[rz]?|passe[rz]? en|mets|met) (?:le )?mode nuit",
        "(?:turn on )?night mode(?: on)?",
    )
    private val NIGHT_TOGGLE = SpokenRequest.ending("mode nuit", "night mode", "toggle night mode", "bascule(?:r)? (?:le )?mode nuit")
    private val SCREEN_OFF = SpokenRequest.ending(
        "(?:éteins|éteint|éteindre|coupe[rz]?) l['’ ]?écran",
        "(?:mets|passe[rz]?) (?:en |le )?veille", "veille", "sleep", "go to sleep",
        "screen off", "turn off the screen", "éteins l ecran",
    )
    private val SCREEN_ON = SpokenRequest.ending(
        "(?:rallume[rz]?|allume[rz]?) l['’ ]?écran",
        "turn on the screen", "screen on", "wake up the screen",
    )
    private const val NAME = "([\\p{L}\\p{N}'’ ]{2,40}?)"
    private val SHOW = SpokenRequest.ending(
        "(?:montre[rz]?|affiche[rz]?|ouvre[rz]?|fais voir)(?: moi)? (?:le |la |les |l['’ ]?)?$NAME",
        "(?:show|open|display)(?: me)? (?:the )?$NAME",
    )
    private val HIDE = SpokenRequest.ending(
        "(?:ferme[rz]?|cache[rz]?|masque[rz]?|enlève|retire[rz]?) (?:le |la |les |l['’ ]?)?$NAME",
        "(?:close|hide|dismiss) (?:the )?$NAME",
    )
}
