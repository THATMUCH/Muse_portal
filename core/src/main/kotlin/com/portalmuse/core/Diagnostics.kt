package com.portalmuse.core

import org.json.JSONException
import org.json.JSONObject
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.ArrayDeque
import java.util.Locale

enum class DiagLevel { INFO, ERROR }

/** One diagnostic line. [message] is metadata: a status, a size, a duration. */
data class DiagEntry(val atMillis: Long, val level: DiagLevel, val message: String)

/**
 * The last [capacity] diagnostic lines, for a panel that has to stay readable. Thread-safe. What is stored
 * has already been passed through [DiagFormat.sanitize]: no conversation text, token or key.
 */
class DiagnosticsLog(
    private val capacity: Int = DEFAULT_CAPACITY,
    private val clock: () -> Long = { System.currentTimeMillis() },
) {
    private val lock = Any()
    private val entries = ArrayDeque<DiagEntry>()
    private val listeners = mutableListOf<(DiagEntry) -> Unit>()

    init {
        require(capacity >= 1)
    }

    fun info(message: String) = add(DiagLevel.INFO, message)

    fun error(message: String) = add(DiagLevel.ERROR, message)

    fun listen(listener: (DiagEntry) -> Unit) {
        synchronized(lock) { listeners.add(listener) }
    }

    fun unlisten(listener: (DiagEntry) -> Unit) {
        synchronized(lock) { listeners.remove(listener) }
    }

    fun snapshot(): List<DiagEntry> = synchronized(lock) { entries.toList() }

    private fun add(level: DiagLevel, message: String): DiagEntry {
        val entry = DiagEntry(clock(), level, DiagFormat.sanitize(message))
        val notify = synchronized(lock) {
            entries.addLast(entry)
            while (entries.size > capacity) entries.removeFirst()
            listeners.toList()
        }
        notify.forEach { it(entry) }
        return entry
    }

    companion object {
        const val DEFAULT_CAPACITY = 200
    }
}

/** Turns facts into one line. The functions take statuses, sizes and durations, never what was said. */
object DiagFormat {
    private const val MAX_MESSAGE = 180
    private val CLOCK = DateTimeFormatter.ofPattern("HH:mm:ss")
    private val HTTP_ERROR = Regex("HTTP [45]\\d\\d")
    private val BEARER = Regex("(?i)bearer\\s+\\S+")
    private val HATCH = Regex("(?i)hatch_(refresh|access|vm):\\S+")
    private val JWT = Regex("eyJ[A-Za-z0-9_-]{8,}\\.[A-Za-z0-9_-]{8,}\\.[A-Za-z0-9_-]{8,}")
    private val LONG_TOKEN = Regex("[A-Za-z0-9+/=_-]{40,}")
    private val EVENT = Regex("[A-Za-z0-9._]{1,80}")
    private val TRANSPORTS = setOf("none", "wifi", "cellular", "ethernet", "vpn", "other")
    private val RECORDER_RESULTS = setOf("Audio", "Muted", "NothingHeard", "Failed")
    private val REFUSAL_FIELDS = listOf("code", "error_code", "type", "reason", "error", "message", "detail")
    private val UUID_TEXT = Regex("[0-9a-fA-F]{8}(-[0-9a-fA-F]{4}){3}-[0-9a-fA-F]{12}")
    private const val MAX_REFUSAL_VALUE = 80
    private const val ECHO_CHARS = 16

    fun format(entry: DiagEntry, zone: ZoneId = ZoneId.systemDefault()): String {
        val time = CLOCK.format(Instant.ofEpochMilli(entry.atMillis).atZone(zone))
        val level = if (entry.level == DiagLevel.ERROR) "ERROR" else "INFO"
        return "$time $level ${entry.message}"
    }

    /** How a free-form log line from the session should be shown. A reset is normal; a refusal is not. */
    fun levelOf(message: String): DiagLevel {
        val lower = message.lowercase()
        if (listOf("failed", "refused", "unavailable", "revoked", "error", "denied").any { it in lower }) {
            return DiagLevel.ERROR
        }
        if (HTTP_ERROR.containsMatchIn(message)) return DiagLevel.ERROR
        if (message.startsWith("session ended:") && "CLOSED" !in message && "STOPPED" !in message) return DiagLevel.ERROR
        if ("NOTHING_ASKED" in message) return DiagLevel.ERROR
        return DiagLevel.INFO
    }

    fun network(connected: Boolean, validated: Boolean, transport: String): String {
        val kind = transport.takeIf { it in TRANSPORTS } ?: "other"
        val link = when {
            !connected -> "down"
            validated -> "connected validated"
            else -> "connected not-validated"
        }
        return "network: $link $kind"
    }

    fun session(state: ConnectionState): String = when (state) {
        ConnectionState.NotPaired -> "session: not paired"
        ConnectionState.Connecting -> "session: connecting"
        ConnectionState.Connected -> "session: connected"
        ConnectionState.Revoked -> "session: revoked"
        is ConnectionState.Waiting -> "session: waiting ${state.delayMillis / 1000} s (${sanitize(state.reason)})"
    }

    fun wake() = "wake: heard"

    /** The kind of quick-phrase event. The words that were heard are not a parameter. */
    fun quickListen(event: QuickListenEvent) = "quick phrase: ${event.name.lowercase(Locale.ROOT)}"

    /** A wake phrase ignored because nobody was looking at the screen. No audio is included. */
    fun wakeRefused() = "wake: refused, no face"

    fun recorder(phase: String): String {
        val name = phase.takeIf { it == "started" || it == "stopped" } ?: "unknown"
        return "recorder: $name"
    }

    /** [bytes] and [durationMillis] are omitted when the result is not one of the four recorder outcomes. */
    fun recorderResult(result: String, bytes: Int?, durationMillis: Long?): String {
        val name = result.takeIf { it in RECORDER_RESULTS } ?: return "recorder: unknown"
        val size = bytes?.let { ", $it bytes" }.orEmpty()
        val duration = durationMillis?.let { ", $it ms" }.orEmpty()
        return "recorder: $name$size$duration"
    }

    fun microphone(granted: Boolean) = "microphone permission: ${if (granted) "granted" else "denied"}"

    fun voiceUpload(bytes: Int, durationMillis: Long) = "voice upload: $bytes bytes, $durationMillis ms"

    fun chatRequest(bytes: Int) = "chat: request sent ($bytes bytes)"

    fun chatFailure(failure: ChatFailure, status: Int?) = "chat: $failure" + (status?.let { " HTTP $it" } ?: "")

    /**
     * Why Muse refused a message: the short error fields of its answer, never the rest of it. Identifiers are
     * removed, and a value that repeats part of the [sent] message is left out.
     */
    fun chatRefusal(response: String, sent: String): String {
        val found = mutableListOf<String>()
        fun keep(name: String, value: String) {
            val clean = UUID_TEXT.replace(value, "[id]").trim()
            if (clean.isEmpty() || (0..clean.length - ECHO_CHARS).any { clean.substring(it, it + ECHO_CHARS) in sent }) return
            found += "$name=${clean.take(MAX_REFUSAL_VALUE)}"
        }
        fun read(from: JSONObject, prefix: String) = REFUSAL_FIELDS.forEach { field ->
            val value = from.opt(field)
            if (value is String || value is Number) keep(prefix + field, value.toString())
        }
        try {
            val whole = JSONObject(response)
            read(whole, "")
            whole.optJSONObject("error")?.let { read(it, "error.") }
        } catch (e: JSONException) {
            // A short line of plain text can be the whole explanation.
            if (response.length <= MAX_REFUSAL_VALUE) keep("body", response)
        }
        val reason = if (found.isEmpty()) "nothing readable in ${response.toByteArray().size} bytes" else found.joinToString()
        return "chat: refusal reason: $reason"
    }

    fun chatReply(partial: Boolean) = if (partial) "chat: partial reply" else "chat: reply received"

    /** Protocol event name only. Anything that is not an identifier is dropped. */
    fun callEvent(name: String) = "call event " + if (EVENT.matches(name)) name else "unknown"

    fun media(transport: String): String {
        val kind = transport.takeIf { it == "udp" || it == "tcp" } ?: "other"
        return "media: connected over $kind"
    }

    fun micProgress(withSound: Int, muted: Int, sent: Int, peak: Int) =
        "mic: $withSound chunks with sound, $muted muted, $sent packets sent, peak $peak"

    fun museAudio(packets: Int, audible: Int, peak: Int) =
        "muse audio: $packets packets, $audible audible, peak $peak"

    /**
     * Why a wake call ended with nothing asked, from counts only. [suppressed] means Muse dropped a turn
     * (`hatch.voice.input_suppressed`); the words themselves are not included.
     */
    fun nothingAsked(
        speechStarted: Boolean, suppressed: Boolean, micWithSound: Int, packetsSent: Int,
        musePackets: Int, museAudible: Int,
    ): String {
        val why = when {
            suppressed && museAudible == 0 -> "Muse heard speech but dropped it and sent no audible reply"
            speechStarted && museAudible == 0 -> "Muse heard speech but sent no audible reply"
            micWithSound > 0 && museAudible == 0 ->
                "the microphone had sound but Muse did not detect speech and sent no audible reply"
            musePackets > 0 && museAudible == 0 -> "Muse sent audio but none of it was audible"
            else -> "no request was heard"
        }
        return "ended NOTHING_ASKED: $why; mic $micWithSound chunks with sound, $packetsSent packets sent; " +
            "Muse $musePackets audio packets, $museAudible audible"
    }

    /** One line, with bearer tokens, refresh tokens and JWTs removed. */
    fun sanitize(message: String): String {
        val flat = message.replace(Regex("[\\u0000-\\u001F\\u007F]+"), " ").trim()
        if (flat.isEmpty()) return "[empty]"
        val redacted = LONG_TOKEN.replace(
            JWT.replace(HATCH.replace(BEARER.replace(flat, "[redacted]"), "[redacted]"), "[redacted]"),
            "[redacted]",
        )
        return redacted.take(MAX_MESSAGE)
    }
}
