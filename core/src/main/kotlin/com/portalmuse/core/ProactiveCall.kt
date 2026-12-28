package com.portalmuse.core

import org.json.JSONObject
import java.text.Normalizer
import java.util.Base64
import java.util.Locale

/** How long the microphone listens for a yes or no after Muse's greeting. */
const val PROACTIVE_LISTEN_MS = 15_000L

/** Longest MP3 Muse may send for an announcement or a call greeting. */
const val PROACTIVE_AUDIO_MAX_BYTES = 512 * 1024

/** Longest spoken announcement or greeting, in milliseconds. */
const val PROACTIVE_SPEAK_MAX_MS = 30_000

/**
 * A yes or a no to Muse's call, in French or English. Anything else is [OTHER]: the call ends, as after a no.
 * Parsing does not follow the device language: both languages are always accepted.
 */
enum class CallReply { YES, NO, OTHER }

object CallReplyParser {
    /**
     * Affirmative words. A match starts the conversation only when no [DEFER] or [NEGATIVE] phrase is also
     * present: "oui plus tard" is not a yes.
     */
    private val YES = listOf(
        "oui", "vas y", "ok", "okay", "d accord", "daccord", "je t ecoute", "je vous ecoute",
        "yes", "sure", "go ahead", "yeah", "yep",
    )

    /** Negative words, including putting the call off. */
    private val NO = listOf(
        "non", "pas maintenant", "plus tard", "no", "not now", "later", "nope",
    )

    /** Words that turn a yes into a refusal: wait, later, busy. */
    private val DEFER = listOf(
        "plus tard", "attends", "attend", "attendre", "later", "busy", "wait", "pas maintenant", "not now",
        "hold on",
    )

    fun parse(said: String?): CallReply {
        val text = normalize(said) ?: return CallReply.OTHER
        if (containsAny(text, DEFER) || containsAny(text, NO)) return CallReply.NO
        if (containsAny(text, YES)) return CallReply.YES
        return CallReply.OTHER
    }

    /** Lower case, without accents or punctuation; `null` if nothing is left. */
    internal fun normalize(said: String?): String? {
        if (said.isNullOrBlank()) return null
        val folded = Normalizer.normalize(said.lowercase(Locale.ROOT), Normalizer.Form.NFD)
            .replace(Regex("\\p{M}+"), "")
            .replace('\'', ' ')
            .replace('-', ' ')
            .replace(Regex("[^a-z0-9]+"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
        return folded.takeIf { it.isNotEmpty() }
    }

    private fun containsAny(text: String, phrases: List<String>): Boolean {
        val padded = " $text "
        return phrases.any { " $it " in padded }
    }
}

/** What the incoming-call overlay is doing. */
enum class ProactivePhase { IDLE, ANNOUNCING, RINGING, LISTENING, TALKING }

/**
 * Muse speaking outside a call, or calling the owner. The microphone opens only after the greeting, and only
 * for [PROACTIVE_LISTEN_MS]. A yes or the Answer button starts the conversation; a no, anything else, silence
 * or Dismiss ends it.
 */
class ProactiveCallMachine {
    var phase = ProactivePhase.IDLE
        private set

    /** An announcement: Muse speaks, then the device goes back to rest. The microphone stays closed. */
    fun startAnnounce(): Boolean {
        if (phase != ProactivePhase.IDLE) return false
        phase = ProactivePhase.ANNOUNCING
        return true
    }

    fun announceEnded() {
        if (phase == ProactivePhase.ANNOUNCING) phase = ProactivePhase.IDLE
    }

    /** Muse is calling: the overlay is up and the greeting plays. The microphone is still closed. */
    fun startCall(): Boolean {
        if (phase != ProactivePhase.IDLE) return false
        phase = ProactivePhase.RINGING
        return true
    }

    /** The greeting has finished: listen for a spoken answer. */
    fun greetingEnded(): Boolean {
        if (phase != ProactivePhase.RINGING) return false
        phase = ProactivePhase.LISTENING
        return true
    }

    /**
     * The Answer button: start the conversation at once, even if the greeting is still playing.
     * False if there is no call to answer.
     */
    fun answer(): Boolean {
        if (phase != ProactivePhase.RINGING && phase != ProactivePhase.LISTENING) return false
        phase = ProactivePhase.TALKING
        return true
    }

    /** Dismiss, a no, anything else, or silence. */
    fun dismiss(): Boolean {
        if (phase != ProactivePhase.RINGING && phase != ProactivePhase.LISTENING) return false
        phase = ProactivePhase.IDLE
        return true
    }

    /**
     * Words heard while listening. [CallReply.YES] starts the conversation; anything else ends the call.
     * Ignored when the microphone is not open.
     */
    fun heard(said: String?): CallReply? {
        if (phase != ProactivePhase.LISTENING) return null
        val reply = CallReplyParser.parse(said)
        phase = if (reply == CallReply.YES) ProactivePhase.TALKING else ProactivePhase.IDLE
        return reply
    }

    /** The 15 seconds ran out with no usable yes. */
    fun timeout(): Boolean {
        if (phase != ProactivePhase.LISTENING) return false
        phase = ProactivePhase.IDLE
        return true
    }

    /** The conversation that followed a yes has ended. */
    fun talkEnded() {
        if (phase == ProactivePhase.TALKING) phase = ProactivePhase.IDLE
    }

    fun reset() {
        phase = ProactivePhase.IDLE
    }
}

/** Why a proactive announcement or call cannot run. */
enum class ProactiveBlock { OFF, NIGHT, DND, BUSY, UNAVAILABLE }

/** The outcome of [ProactiveHost.call]. */
enum class ProactiveAnswer { ACCEPTED, DECLINED, NO_ANSWER }

/** Paths and payloads Muse may send for speech. */
object ProactiveAudio {
    private val PATH = Regex("[A-Za-z0-9._-]+(/[A-Za-z0-9._-]+)*")

    fun path(raw: String?): String? {
        val path = raw?.trim()?.trimStart('/') ?: return null
        if (path.isEmpty() || path.length > 240 || ".." in path.split('/') || !PATH.matches(path)) return null
        return path
    }

    fun decode(raw: String?): ByteArray? {
        val text = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val bytes = try {
            Base64.getDecoder().decode(text)
        } catch (e: IllegalArgumentException) {
            return null
        }
        return bytes.takeIf { it.isNotEmpty() && it.size <= PROACTIVE_AUDIO_MAX_BYTES }
    }
}

/** What the device does when Muse speaks or calls. */
interface ProactiveHost {
    fun isAvailable(): Boolean

    /** `null` if announcements and calls may run now. */
    fun block(): ProactiveBlock?

    /** MP3 bytes from Muse's files; `null` if they could not be read. */
    fun loadMp3(path: String): ByteArray?

    /** MP3 of a spoken reply already on Muse; `null` if it could not be read. */
    fun loadSpeech(messageId: String): ByteArray?

    /**
     * Plays [mp3] or speaks [text] at call volume, without opening a conversation or the microphone.
     * Blocks until playback ends. False if it could not play.
     */
    fun announce(mp3: ByteArray?, text: String?): Boolean

    /**
     * Rings, plays the greeting, then listens for a yes. Blocks until the owner answers, dismisses, or
     * the wait ends.
     */
    fun call(topic: String, mp3: ByteArray?, text: String?): ProactiveAnswer
}

/** `sound.speak` and `muse.call`, as seen by Muse. */
class ProactiveCommands(private val host: ProactiveHost) : CommandSet {
    override fun specs(): Map<String, JSONObject> = linkedMapOf(
        SPEAK to Specs.of(
            "Tell the owner something on this device, with no conversation after: play your TTS voice, an MP3 " +
                "from your files, or text read aloud. The standby screen shows that you are speaking. Do not " +
                "open a conversation and do not expect an answer. To talk with them, use muse.call.",
            JSONObject(),
            JSONObject()
                .put("path", Specs.field("string", "MP3 path on this VM, e.g. workspace/ready.mp3. Up to 512 KiB."))
                .put("text", Specs.field("string", "What to say, up to 500 characters, in the person's language."))
                .put("message_id", Specs.field("string", "A spoken reply already on Muse, to play its MP3."))
                .put("audio_base64", Specs.field("string", "An MP3 payload, base64, up to 512 KiB.")),
        ).put("timeout_ms", SPEAK_TIMEOUT_MS),
        CALL to Specs.of(
            "Call the owner on this device when you want to talk with them now. To only tell them something, " +
                "use sound.speak. First make a short greeting as a yes-or-no question. The screen rings with " +
                "your name, the topic, Answer and Dismiss, and plays the greeting. Then it listens about 15 " +
                "seconds: only a clear yes (oui, vas-y, ok, d'accord, je t'écoute, yes, sure, go ahead, okay) " +
                "or the Answer button starts the conversation. A no, later, anything else or silence ends the " +
                "call. Answer starts at once, without waiting for the greeting to finish. Returns accepted, " +
                "declined or no_answer. Fails when a conversation is already on, at night, in Do Not Disturb, " +
                "or when the owner has turned proactive calls off.",
            JSONObject().put("topic", Specs.field("string", "What it is about, a few words for the ring card.")),
            JSONObject()
                .put("path", Specs.field("string", "MP3 of the greeting, path on this VM."))
                .put("text", Specs.field("string", "Greeting text if no MP3, up to 500 characters."))
                .put("message_id", Specs.field("string", "A spoken reply already on Muse, used as the greeting."))
                .put("audio_base64", Specs.field("string", "Greeting MP3, base64.")),
        ).put("timeout_ms", CALL_TIMEOUT_MS),
    )

    override fun run(command: String, params: JSONObject): JSONObject? = when (command) {
        SPEAK -> speak(params)
        CALL -> call(params)
        else -> null
    }

    private fun speak(params: JSONObject): JSONObject {
        blocked()?.let { return it }
        val audio = audio(params) ?: return Specs.error(
            "give path, text, message_id or audio_base64",
        )
        if (audio.error != null) return Specs.error(audio.error)
        return if (host.announce(audio.mp3, audio.text)) {
            Specs.ok(JSONObject().put("played", true))
        } else {
            Specs.error("the announcement could not be played")
        }
    }

    private fun call(params: JSONObject): JSONObject {
        blocked()?.let { return it }
        val topic = Specs.text(params, "topic", 80) ?: return Specs.error("topic is required")
        val audio = audio(params) ?: return Specs.error("give path, text, message_id or audio_base64 for the greeting")
        if (audio.error != null) return Specs.error(audio.error)
        val answer = host.call(topic, audio.mp3, audio.text)
        val note = when (answer) {
            ProactiveAnswer.ACCEPTED ->
                "They accepted: go on to your point. They have heard your call, so do not ask again."
            ProactiveAnswer.DECLINED -> "The owner cannot talk now."
            ProactiveAnswer.NO_ANSWER -> "No answer. Try later, or leave a banner with display.notify."
        }
        return Specs.ok(JSONObject().put("answer", answer.name.lowercase()).put("note", note))
    }

    private fun blocked(): JSONObject? {
        if (!host.isAvailable()) return Specs.unavailable()
        return when (host.block()) {
            null -> null
            ProactiveBlock.OFF -> Specs.error("proactive calls and announcements are turned off on this device")
            ProactiveBlock.NIGHT -> Specs.error("night mode is on: do not call or speak now")
            ProactiveBlock.DND -> Specs.error("do not disturb is on: do not call or speak now")
            ProactiveBlock.BUSY -> Specs.error("a conversation or another announcement is already on")
            ProactiveBlock.UNAVAILABLE -> Specs.unavailable()
        }
    }

    private class Audio(val mp3: ByteArray?, val text: String?, val error: String?)

    private fun audio(params: JSONObject): Audio? {
        val path = (params.opt("path") as? String)?.let { ProactiveAudio.path(it) ?: return Audio(null, null, "path is not a file on this VM") }
        val text = Specs.text(params, "text", 500)
        val messageId = Specs.text(params, "message_id", 120)
        val encoded = params.opt("audio_base64") as? String
        val inline = if (encoded != null) ProactiveAudio.decode(encoded) ?: return Audio(null, null, "audio_base64 is not an MP3 of at most 512 KiB") else null
        if (path == null && text == null && messageId == null && inline == null) return null
        val mp3 = when {
            inline != null -> inline
            path != null -> host.loadMp3(path) ?: return Audio(null, null, "the MP3 could not be read")
            messageId != null -> host.loadSpeech(messageId) ?: return Audio(null, null, "the spoken reply could not be read")
            else -> null
        }
        return Audio(mp3, text, null)
    }

    private companion object {
        const val SPEAK = "sound.speak"
        const val CALL = "muse.call"
        const val SPEAK_TIMEOUT_MS = 60_000
        const val CALL_TIMEOUT_MS = 120_000
    }
}
