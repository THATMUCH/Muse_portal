package com.portalmuse.core

import org.json.JSONObject
import kotlin.math.roundToInt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.DayOfWeek
import java.time.ZoneId
import java.time.ZonedDateTime

class SunriseTest {
    private val paris = ZoneId.of("Europe/Paris")

    private fun at(month: Int, day: Int, hour: Int, minute: Int, second: Int = 0) =
        ZonedDateTime.of(2026, month, day, hour, minute, second, 0, paris)

    private fun alarm(hour: Int, minute: Int, days: Set<DayOfWeek> = emptySet(), gentle: GentleWake = GentleWake.OFF) =
        Alarm(1, hour, minute, days, null, null, gentle)

    @Test fun `gentle wake is off until a known duration is chosen`() {
        assertFalse(GentleWake.OFF.enabled)
        assertEquals(GentleWake.OFF, GentleWake.of(0))
        assertEquals(GentleWake.OFF, GentleWake.of(10))
        assertEquals(GentleWake.OFF, GentleWake.of(45))
        assertTrue(GentleWake.of(15).enabled)
        assertEquals(15, GentleWake.of(15).minutes)
        // A room is remembered, and only a real group id is kept. "0" is every light, not a room.
        val kept = GentleWake.of(0, " 12 ", 200)
        assertFalse(kept.enabled)
        assertEquals("12", kept.hueRoom)
        assertEquals(100, kept.hueLevel)
        assertNull(GentleWake.of(15, "0").hueRoom)
        assertNull(GentleWake.of(15, "kitchen").hueRoom)
        assertEquals(1, GentleWake.of(5, "3", 0).hueLevel)
    }

    @Test fun `the screen and the room climb in a straight line`() {
        assertNull(Sunrise.fraction(0, 0, 0))
        assertNull(Sunrise.fraction(1_000, 2_000, 999))
        assertEquals(0f, Sunrise.fraction(1_000, 2_000, 1_000))
        assertEquals(0.5f, Sunrise.fraction(0, 1_000, 500)!!, 0.0001f)
        assertEquals(1f, Sunrise.fraction(0, 1_000, 1_000))
        assertEquals(1f, Sunrise.fraction(0, 1_000, 5_000))

        assertEquals(0xFF000000.toInt(), Sunrise.color(0f))
        assertEquals(1f, Sunrise.brightness(1f), 0f)
        assertEquals(0f, Sunrise.brightness(-1f), 0f)
        val full = Sunrise.color(1f)
        assertEquals(Sunrise.WARM_RED, full shr 16 and 0xFF)
        assertEquals(Sunrise.WARM_GREEN, full shr 8 and 0xFF)
        assertEquals(Sunrise.WARM_BLUE, full and 0xFF)
        assertEquals(0xFF, full ushr 24)

        val halfway = Sunrise.color(0.5f)
        assertEquals((Sunrise.WARM_RED * 0.5f).roundToInt(), halfway shr 16 and 0xFF)
        assertEquals((Sunrise.WARM_GREEN * 0.5f).roundToInt(), halfway shr 8 and 0xFF)
        assertEquals((Sunrise.WARM_BLUE * 0.5f).roundToInt(), halfway and 0xFF)

        var previous = -1
        for (step in 0..8) {
            val fraction = step / 8f
            val color = Sunrise.color(fraction)
            val level = (color shr 16 and 0xFF) + (color shr 8 and 0xFF) + (color and 0xFF)
            assertTrue(level >= previous)
            previous = level
            assertTrue(Sunrise.brightness(fraction) in 0f..1f)
        }
    }

    @Test fun `a room starts at one percent and ends at the chosen brightness`() {
        assertEquals(1, Sunrise.huePercent(0f, 60))
        assertEquals(60, Sunrise.huePercent(1f, 60))
        assertEquals(1, Sunrise.huePercent(0f, 100))
        assertEquals(100, Sunrise.huePercent(1f, 100))
        assertEquals(1, Sunrise.huePercent(1f, 1))
        assertEquals(1, Sunrise.huePercent(0f, 0))
        assertEquals(100, Sunrise.huePercent(1f, 250))
        val steps = (0..10).map { Sunrise.huePercent(it / 10f, 80) }
        assertEquals(steps, steps.sorted())
        assertTrue(steps.all { it in 1..80 })
        assertEquals(1, steps.first())
        assertEquals(80, steps.last())
    }

    @Test fun `the ramp starts the chosen minutes before the next ring`() {
        val gentle = GentleWake.of(15)
        val early = alarm(7, 30, gentle = gentle)
        val before = Sunrise.window(early, at(12, 9, 6, 0))!!
        assertEquals(at(12, 9, 7, 15), before.start)
        assertEquals(at(12, 9, 7, 30), before.alarm)

        val during = Sunrise.window(early, at(12, 9, 7, 20))!!
        assertEquals(at(12, 9, 7, 15), during.start)
        assertEquals(at(12, 9, 7, 30), during.alarm)

        // At the ring, this occurrence is over: the next ramp is the following day.
        val after = Sunrise.window(early, at(12, 9, 7, 30))!!
        assertEquals(at(12, 10, 7, 15), after.start)
        assertEquals(at(12, 10, 7, 30), after.alarm)
        assertNull(Sunrise.window(alarm(7, 30), at(12, 9, 6, 0)))
    }

    @Test fun `a reboot during the ramp resumes at the same point`() {
        val wake = alarm(7, 0, gentle = GentleWake.of(15))
        val now = at(12, 9, 6, 52, 30)
        val window = Sunrise.window(wake, now)!!
        val start = window.start.toInstant().toEpochMilli()
        val end = window.alarm.toInstant().toEpochMilli()
        assertEquals(0.5f, Sunrise.fraction(start, end, now.toInstant().toEpochMilli())!!, 0.001f)
        assertEquals(Sunrise.paint(0.5f), Sunrise.paint(Sunrise.fraction(start, end, now.toInstant().toEpochMilli())!!))
    }

    @Test fun `the schedule crosses midnight and skips days that are off`() {
        val overnight = Sunrise.window(alarm(0, 10, gentle = GentleWake.of(30)), at(12, 8, 23, 0))!!
        assertEquals(at(12, 8, 23, 40), overnight.start)
        assertEquals(at(12, 9, 0, 10), overnight.alarm)

        val weekdays = setOf(
            DayOfWeek.MONDAY, DayOfWeek.TUESDAY, DayOfWeek.WEDNESDAY, DayOfWeek.THURSDAY, DayOfWeek.FRIDAY,
        )
        // 12 December 2026 is a Saturday: the next weekday ring is Monday.
        val weekend = Sunrise.window(alarm(7, 0, weekdays, GentleWake.of(15)), at(12, 12, 10, 0))!!
        assertEquals(DayOfWeek.MONDAY, weekend.alarm.dayOfWeek)
        assertEquals(at(12, 14, 6, 45), weekend.start)
        assertEquals(at(12, 14, 7, 0), weekend.alarm)
    }

    @Test fun `a clock change does not stretch the ramp`() {
        // 29 March 2026, 02:00 becomes 03:00 in Paris. Thirty real minutes stay thirty.
        val window = Sunrise.window(alarm(3, 0, gentle = GentleWake.of(30)), at(3, 29, 1, 0))!!
        assertEquals(3, window.alarm.hour)
        assertEquals(1, window.start.hour)
        assertEquals(30, window.start.minute)
        val length = window.alarm.toInstant().toEpochMilli() - window.start.toInstant().toEpochMilli()
        assertEquals(30 * 60_000L, length)
    }

    @Test fun `stored alarms keep the gentle wake and still read the old shape`() {
        val wake = alarm(6, 45, setOf(DayOfWeek.MONDAY), GentleWake.of(5, "4", 30))
            .copy(label = "Travail", station = "fip")
        val restored = alarmFromStored(JSONObject(wake.toStored().toString()))
        assertEquals(wake.time, restored.time)
        assertEquals(setOf(DayOfWeek.MONDAY), restored.days)
        assertEquals("Travail", restored.label)
        assertEquals("fip", restored.station)
        assertEquals(GentleWake.of(5, "4", 30), restored.gentle)

        val old = JSONObject("""{"id":2,"hour":8,"minute":0,"days":[]}""")
        val plain = alarmFromStored(old)
        assertEquals(GentleWake.OFF, plain.gentle)
        assertFalse(plain.toStored().has("gentle"))
        assertFalse(plain.toStored().has("hueRoom"))
    }

    @Test fun `alarm commands accept only the three gentle durations`() {
        val saved = mutableListOf<Alarm>()
        val commands = AlarmCommands(object : AlarmHost {
            override fun addAlarm(alarm: Alarm) = alarm.copy(id = 3).also { saved.add(it) }
            override fun alarms() = saved
            override fun cancelAlarms(id: Int?) = 0
        })
        fun set(json: String) = commands.run("alarm.set", JSONObject(json))!!
        val on = set("""{"time":"07:00","gentle":15}""")
        assertTrue(on.getBoolean("ok"))
        assertEquals(15, on.getJSONObject("payload").getInt("gentle"))
        assertEquals(15, saved.single().gentle.minutes)
        assertNull(saved.single().gentle.hueRoom)
        assertFalse(set("""{"time":"07:00","gentle":10}""").getBoolean("ok"))
        assertFalse(set("""{"time":"07:00","gentle":"15"}""").getBoolean("ok"))
        assertTrue(set("""{"time":"08:00"}""").getBoolean("ok"))
        assertFalse(saved.last().gentle.enabled)
        assertFalse(saved.last().toStored().has("hueRoom"))
    }
}
