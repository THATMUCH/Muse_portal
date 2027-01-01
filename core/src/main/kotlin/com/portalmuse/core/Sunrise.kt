package com.portalmuse.core

import java.time.ZonedDateTime
import kotlin.math.roundToInt

/**
 * A gradual brightening before one alarm. Off unless [minutes] is 5, 15 or 30.
 * [hueRoom] is a bridge room id chosen on screen; null leaves the lights alone.
 * The room is remembered even while the ramp is off, and is used only when [enabled].
 */
data class GentleWake(
    val minutes: Int = 0,
    val hueRoom: String? = null,
    val hueLevel: Int = DEFAULT_LEVEL,
) {
    val enabled: Boolean get() = minutes in CHOICES

    companion object {
        val CHOICES = listOf(5, 15, 30)
        const val DEFAULT_MINUTES = 15
        /** Brightness the room reaches at the alarm, when the owner has not chosen another. */
        const val DEFAULT_LEVEL = 60
        val OFF = GentleWake()
        private val ROOM = Regex("[1-9][0-9]{0,5}")

        /** [minutes] outside [CHOICES] turns the ramp off. A room id that is not a Hue group is dropped. */
        fun of(minutes: Int, hueRoom: String? = null, hueLevel: Int = DEFAULT_LEVEL): GentleWake {
            val chosen = minutes.takeIf { it in CHOICES } ?: 0
            val room = hueRoom?.trim()?.takeIf { ROOM.matches(it) }
            return GentleWake(chosen, room, hueLevel.coerceIn(1, 100))
        }
    }
}

/** The civil start and the ring of one ramp. Both instants are in [alarm]'s zone. */
data class SunriseWindow(val start: ZonedDateTime, val alarm: ZonedDateTime)

/** What the screen shows for one point on the ramp: an opaque colour and a backlight in 0..1. */
data class SunrisePaint(val color: Int, val brightness: Float)

/**
 * The gentle wake. The screen goes from black to a warm amber in a straight line over the real minutes
 * before the alarm (a clock change does not stretch it). A chosen Hue room goes from 1% to its target
 * on that same line. Nothing here turns the ramp on: an alarm starts with [GentleWake.OFF].
 */
object Sunrise {
    const val WARM_RED = 255
    const val WARM_GREEN = 170
    const val WARM_BLUE = 72

    /**
     * The ramp of the next ring strictly after [now]. Null when gentle wake is off.
     * If [now] is already inside that ramp, [SunriseWindow.start] is in the past: a reboot resumes there.
     * At the ring itself the next ramp is the following one, so clearing the screen does not start it again.
     */
    fun window(alarm: Alarm, now: ZonedDateTime): SunriseWindow? {
        if (!alarm.gentle.enabled) return null
        val ring = alarm.next(now)
        return SunriseWindow(ring.minusMinutes(alarm.gentle.minutes.toLong()), ring)
    }

    /**
     * 0 at [startMillis], 1 at [alarmMillis] and later. Null before the start, or when the window is empty.
     */
    fun fraction(startMillis: Long, alarmMillis: Long, nowMillis: Long): Float? {
        if (alarmMillis <= startMillis || nowMillis < startMillis) return null
        if (nowMillis >= alarmMillis) return 1f
        return ((nowMillis - startMillis).toDouble() / (alarmMillis - startMillis)).toFloat()
    }

    /** Opaque ARGB, black at 0 and the warm amber at 1. Each channel is linear. */
    fun color(fraction: Float): Int {
        val t = fraction.coerceIn(0f, 1f)
        fun channel(value: Int) = (value * t).roundToInt()
        return (0xFF shl 24) or (channel(WARM_RED) shl 16) or (channel(WARM_GREEN) shl 8) or channel(WARM_BLUE)
    }

    /** Backlight override, 0 at the start and 1 at the alarm. */
    fun brightness(fraction: Float): Float = fraction.coerceIn(0f, 1f)

    /**
     * Hue brightness in percent. 1 at the start, [target] at the alarm, linear between them.
     * [target] outside 1..100 is clamped, and the result never leaves that range.
     */
    fun huePercent(fraction: Float, target: Int): Int {
        val top = target.coerceIn(1, 100)
        val t = fraction.coerceIn(0f, 1f)
        return (1 + (top - 1) * t).roundToInt().coerceIn(1, top)
    }

    fun paint(fraction: Float) = SunrisePaint(color(fraction), brightness(fraction))
}
