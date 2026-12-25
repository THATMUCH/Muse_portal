package com.portalmuse.core

import org.json.JSONObject

private const val MINUTES_PER_DAY = 24 * 60

/**
 * Quiet hours. While they are on, the wake word, incidental beeps and proactive screen updates stay off.
 * Alarms do not consult this type, so a wake-up still rings. A daily range may cross midnight. A pause is an
 * absolute timestamp, so it is still in force after the app restarts. Times are minutes since midnight.
 */
data class QuietHours(
    val scheduled: Boolean = false,
    val startMinute: Int = 23 * 60,
    val endMinute: Int = 7 * 60,
    /** Epoch millis. Listening is paused while this is still ahead; 0 means no pause. */
    val pausedUntil: Long = 0,
    /** `null` follows the schedule. `true` or `false` holds until [forcedUntil]. */
    val forced: Boolean? = null,
    val forcedUntil: Long = 0,
) {
    fun active(minuteOfDay: Int, nowMillis: Long): Boolean {
        if (nowMillis < pausedUntil) return true
        if (forced != null && nowMillis < forcedUntil) return forced
        return inSchedule(minuteOfDay)
    }

    /** When listening returns, or `null` when it is not quiet. [Long.MAX_VALUE] means until someone turns it off. */
    fun quietUntil(minuteOfDay: Int, nowMillis: Long): Long? {
        if (!active(minuteOfDay, nowMillis)) return null
        if (forced == true && forcedUntil == Long.MAX_VALUE) return Long.MAX_VALUE
        var minute = minuteOfDay
        var time = nowMillis
        repeat(6) {
            val next = nextChange(minute, time)
            if (next == Long.MAX_VALUE || next <= time) return Long.MAX_VALUE
            val nextMinute = (minute + ((next - time) / 60_000L).toInt()) % MINUTES_PER_DAY
            if (!active(nextMinute, next)) return next
            minute = nextMinute
            time = next
        }
        return Long.MAX_VALUE
    }

    /** Local HH:MM when listening returns. `null` when it is not quiet, or when it stays off until turned back on. */
    fun untilText(minuteOfDay: Int, nowMillis: Long): String? {
        val until = quietUntil(minuteOfDay, nowMillis) ?: return null
        if (until == Long.MAX_VALUE) return null
        val minutes = ((until - nowMillis) + 59_999L) / 60_000L
        if (minutes < 0) return null
        return NightSettings.formatTime((minuteOfDay + minutes.toInt()) % MINUTES_PER_DAY)
    }

    /** From now, for [forMillis]. A previous "listen again" no longer holds the schedule off. */
    fun pause(forMillis: Long, nowMillis: Long): QuietHours {
        val base = if (forced == false) copy(forced = null, forcedUntil = 0) else this
        return base.copy(pausedUntil = nowMillis + forMillis)
    }

    /** Listening returns now. A daily range stays off until its next change, then applies again. */
    fun resume(minuteOfDay: Int, nowMillis: Long): QuietHours {
        val cleared = copy(pausedUntil = 0)
        val scheduleHolds = cleared.inSchedule(minuteOfDay)
        val forceHolds = forced == true && nowMillis < forcedUntil
        if (!scheduleHolds && !forceHolds) return cleared.copy(forced = null, forcedUntil = 0)
        return cleared.force(false, minuteOfDay, nowMillis)
    }

    /** Without a real schedule, the override stays until further notice. */
    fun force(quiet: Boolean, minuteOfDay: Int, nowMillis: Long): QuietHours {
        if (!scheduled || startMinute == endMinute) {
            return copy(forced = quiet, forcedUntil = Long.MAX_VALUE, pausedUntil = 0)
        }
        fun wait(boundary: Int) = (boundary - minuteOfDay + MINUTES_PER_DAY - 1) % MINUTES_PER_DAY + 1
        val minutes = minOf(wait(startMinute), wait(endMinute))
        return copy(forced = quiet, forcedUntil = nowMillis + minutes * 60_000L, pausedUntil = 0)
    }

    private fun inSchedule(minuteOfDay: Int): Boolean {
        if (!scheduled || startMinute == endMinute) return false
        return if (startMinute < endMinute) minuteOfDay in startMinute until endMinute
        else minuteOfDay >= startMinute || minuteOfDay < endMinute
    }

    /** The next pause, force or schedule boundary strictly after [nowMillis]. */
    private fun nextChange(minuteOfDay: Int, nowMillis: Long): Long {
        val candidates = ArrayList<Long>(4)
        if (pausedUntil > nowMillis) candidates.add(pausedUntil)
        if (forced != null && forcedUntil > nowMillis && forcedUntil != Long.MAX_VALUE) candidates.add(forcedUntil)
        if (scheduled && startMinute != endMinute) {
            candidates.add(nowMillis + minutesUntil(startMinute, minuteOfDay) * 60_000L)
            candidates.add(nowMillis + minutesUntil(endMinute, minuteOfDay) * 60_000L)
        }
        return candidates.minOrNull() ?: Long.MAX_VALUE
    }

    private fun minutesUntil(boundary: Int, minuteOfDay: Int): Int {
        val delta = (boundary - minuteOfDay + MINUTES_PER_DAY) % MINUTES_PER_DAY
        return if (delta == 0) MINUTES_PER_DAY else delta
    }

    companion object {
        const val THIRTY_MINUTES = 30 * 60_000L
        const val ONE_HOUR = 60 * 60_000L
        const val TWO_HOURS = 2 * ONE_HOUR
        val PAUSES = listOf(THIRTY_MINUTES, ONE_HOUR, TWO_HOURS)
    }
}

/** Applies a change and returns the settings with whether quiet hours are on. */
interface QuietHost {
    fun quiet(change: (QuietHours) -> QuietHours): Pair<QuietHours, Boolean>
}

/** Quiet hours as Muse sees them. [now] is (minutes since midnight, time in milliseconds). */
class QuietCommands(private val host: QuietHost, private val now: () -> Pair<Int, Long>) : CommandSet {
    override fun specs(): Map<String, JSONObject> = linkedMapOf(
        QUIET to Specs.of(
            "Read or change quiet hours. While they are on, the wake word, incidental beeps and automatic " +
                "screen updates stay off; alarms still ring. Use enabled to turn them on or off now (until the " +
                "next scheduled change), and start, end, scheduled to change the daily hours, which may cross " +
                "midnight. Without parameters it only reports the state. until is the local HH:MM when listening " +
                "returns, or null when it is not quiet or stays on until turned off.",
            JSONObject(),
            JSONObject()
                .put("enabled", Specs.field("boolean", "Turn quiet hours on or off now."))
                .put("start", Specs.field("string", "Daily start, HH:MM."))
                .put("end", Specs.field("string", "Daily end, HH:MM."))
                .put("scheduled", Specs.field("boolean", "Whether the daily hours apply.")),
        ),
    )

    override fun run(command: String, params: JSONObject): JSONObject? = if (command == QUIET) quiet(params) else null

    private fun quiet(params: JSONObject): JSONObject {
        fun time(key: String): Int? = (params.opt(key) as? String)?.let(NightSettings::parseTime)
        for (key in listOf("start", "end")) {
            if (params.has(key) && time(key) == null) return Specs.error("$key must be HH:MM")
        }
        val (minute, millis) = now()
        val (settings, quiet) = host.quiet { current ->
            var next = current
            val scheduled = params.opt("scheduled") as? Boolean
            if (scheduled != null || params.has("start") || params.has("end")) {
                next = next.copy(
                    scheduled = scheduled ?: next.scheduled,
                    startMinute = time("start") ?: next.startMinute,
                    endMinute = time("end") ?: next.endMinute,
                    forced = null,
                )
            }
            (params.opt("enabled") as? Boolean)?.let { next = next.force(it, minute, millis) }
            next
        }
        return Specs.ok(
            JSONObject()
                .put("quiet", quiet)
                .put("scheduled", settings.scheduled)
                .put("start", NightSettings.formatTime(settings.startMinute))
                .put("end", NightSettings.formatTime(settings.endMinute))
                .put("paused", millis < settings.pausedUntil)
                .put("until", settings.untilText(minute, millis) ?: JSONObject.NULL),
        )
    }

    private companion object {
        const val QUIET = "listening.quiet_hours"
    }
}
