package com.portalmuse.core

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneId
import java.time.ZonedDateTime

class QuietHoursTest {
    private val zone = ZoneId.of("Europe/Paris")

    private fun at(day: Int, hour: Int, minute: Int = 0) =
        ZonedDateTime.of(2026, 12, day, hour, minute, 0, 0, zone)

    /** 23:00–07:00, the example range, which passes midnight. */
    private val night = QuietHours(scheduled = true, startMinute = 23 * 60, endMinute = 7 * 60)

    @Test fun `a range that crosses midnight is quiet from the start until the end`() {
        val cases = listOf(
            22 * 60 + 59 to false,
            23 * 60 to true,
            0 to true,
            6 * 60 + 59 to true,
            7 * 60 to false,
            12 * 60 to false,
        )
        for ((minute, expected) in cases) {
            assertEquals("$minute", expected, night.active(minute, 0))
        }
        val at = 5_000_000L
        assertEquals(at + (7 * 60 + 30) * 60_000L, night.quietUntil(23 * 60 + 30, at))
        assertEquals("07:00", night.untilText(23 * 60 + 30, at))
        assertEquals(at + 30 * 60_000L, night.quietUntil(6 * 60 + 30, at))
        assertEquals("07:00", night.untilText(6 * 60 + 30, at))
    }

    @Test fun `the same start and end never counts as a range`() {
        val quiet = night.copy(startMinute = 23 * 60, endMinute = 23 * 60)
        assertFalse(quiet.active(23 * 60, 0))
        assertFalse(quiet.active(0, 0))
        assertFalse(QuietHours().active(0, 0))
    }

    @Test fun `a pause ends on its own and is an absolute timestamp`() {
        val started = 1_700_000_000_000L
        val saved = QuietHours().pause(QuietHours.ONE_HOUR, started)
        // Read back from the stored deadline, as after the app restarts.
        val restored = QuietHours(pausedUntil = saved.pausedUntil)
        assertTrue(restored.active(15 * 60, started + 1_000))
        assertEquals(started + QuietHours.ONE_HOUR, restored.quietUntil(15 * 60, started + 1_000))
        assertEquals("16:00", restored.untilText(15 * 60, started + 1_000))
        assertFalse(restored.active(15 * 60, started + QuietHours.ONE_HOUR))
        assertNull(restored.quietUntil(15 * 60, started + QuietHours.ONE_HOUR))
        assertEquals(listOf(QuietHours.THIRTY_MINUTES, QuietHours.ONE_HOUR, QuietHours.TWO_HOURS), QuietHours.PAUSES)
    }

    @Test fun `a pause and the daily range last until the later of the two`() {
        val at = 10_000L
        val paused = night.pause(QuietHours.TWO_HOURS, at)
        // 06:00, the range ends at 07:00, the pause at 08:00.
        assertEquals(at + QuietHours.TWO_HOURS, paused.quietUntil(6 * 60, at))
        assertEquals("08:00", paused.untilText(6 * 60, at))
        val shorter = night.pause(QuietHours.THIRTY_MINUTES, at)
        assertEquals(at + 60 * 60_000L, shorter.quietUntil(6 * 60, at))
        assertEquals("07:00", shorter.untilText(6 * 60, at))
    }

    @Test fun `listening again clears a pause and holds the range off until it ends`() {
        val at = 8_000L
        val paused = night.pause(QuietHours.ONE_HOUR, at)
        val resumed = paused.resume(23 * 60 + 30, at + 1_000)
        assertFalse(resumed.active(23 * 60 + 30, at + 1_000))
        assertTrue(resumed.active(23 * 60 + 30, resumed.forcedUntil))
        assertNull(resumed.quietUntil(23 * 60 + 30, at + 1_000))
        val outside = QuietHours().pause(QuietHours.THIRTY_MINUTES, at).resume(12 * 60, at)
        assertFalse(outside.active(12 * 60, at + 1))
        assertEquals(0L, outside.pausedUntil)
    }

    @Test fun `turning quiet on before the range lasts through the range`() {
        val at = 3_000L
        val on = night.force(true, 10 * 60, at)
        assertTrue(on.active(10 * 60, at))
        assertEquals("07:00", on.untilText(10 * 60, at))
        val off = night.force(false, 23 * 60 + 30, at)
        assertFalse(off.active(1 * 60, at + 1))
        assertTrue(off.active(1 * 60, off.forcedUntil))
    }

    @Test fun `without a schedule a force stays until it is changed`() {
        val on = QuietHours().force(true, 12 * 60, 0)
        assertEquals(Long.MAX_VALUE, on.forcedUntil)
        assertEquals(Long.MAX_VALUE, on.quietUntil(12 * 60, 1))
        assertNull(on.untilText(12 * 60, 1))
        assertFalse(on.force(false, 12 * 60, 1).active(12 * 60, 2))
    }

    @Test fun `proactive slots do not run while they fall inside quiet hours`() {
        val covering = QuietHours(scheduled = true, startMinute = 6 * 60, endMinute = 21 * 60)
        for (hour in ProactiveSchedule.HOURS) {
            val time = at(9, hour)
            val minute = hour * 60
            val millis = time.toInstant().toEpochMilli()
            assertTrue("$hour", covering.active(minute, millis))
            assertTrue(ProactiveSchedule.isDue(0, time))
            assertFalse(ProactiveSchedule.isDue(0, time, quiet = true))
        }
        // A night that ends at 07:00 leaves the morning update free to run.
        val morning = at(10, 7)
        assertFalse(night.active(7 * 60, morning.toInstant().toEpochMilli()))
        assertTrue(ProactiveSchedule.isDue(0, morning, quiet = false))
        val early = QuietHours(scheduled = true, startMinute = 22 * 60, endMinute = 8 * 60)
        assertTrue(early.active(7 * 60, morning.toInstant().toEpochMilli()))
        assertFalse(ProactiveSchedule.isDue(0, morning, quiet = true))
    }

    @Test fun `an alarm still has its next ring during quiet hours`() {
        val now = at(9, 23, 30)
        assertTrue(night.active(23 * 60 + 30, now.toInstant().toEpochMilli()))
        val alarm = Alarm(1, 6, 30, emptySet(), null, null)
        val next = alarm.next(now)
        assertEquals(10, next.dayOfMonth)
        assertEquals(6, next.hour)
        assertEquals(30, next.minute)
        assertTrue(next.isAfter(now))
        assertTrue(night.active(next.hour * 60 + next.minute, next.toInstant().toEpochMilli()))
    }

    @Test fun `muse can read turn and schedule quiet hours`() {
        val host = Host()
        val commands = QuietCommands(host) { host.minute to host.now }
        assertEquals(setOf("listening.quiet_hours"), commands.specs().keys)
        val description = commands.specs().getValue("listening.quiet_hours").getString("description")
        assertTrue(description, "alarm" in description)
        assertNull(commands.run("display.night_mode", JSONObject()))

        host.minute = 12 * 60
        val on = payload(commands, JSONObject().put("enabled", true))
        assertTrue(on.getBoolean("quiet"))
        assertTrue(on.isNull("until"))
        val off = payload(commands, JSONObject().put("enabled", false))
        assertFalse(off.getBoolean("quiet"))

        host.minute = 23 * 60 + 30
        val times = payload(commands, JSONObject().put("start", "23:00").put("end", "07:00").put("scheduled", true))
        assertEquals("23:00", times.getString("start"))
        assertEquals("07:00", times.getString("end"))
        assertTrue(times.getBoolean("quiet"))
        assertEquals("07:00", times.getString("until"))
        assertNull(host.hours.forced)
        for (bad in listOf("25:00", "7h", "12:60", "")) {
            assertFalse(commands.run("listening.quiet_hours", JSONObject().put("start", bad))!!.getBoolean("ok"))
        }
        assertTrue(payload(commands).has("quiet"))
    }

    private class Host : QuietHost {
        var hours = QuietHours()
        var minute = 12 * 60
        var now = 1_000L
        override fun quiet(change: (QuietHours) -> QuietHours): Pair<QuietHours, Boolean> {
            hours = change(hours)
            return hours to hours.active(minute, now)
        }
    }

    private fun payload(commands: QuietCommands, params: JSONObject = JSONObject()): JSONObject {
        val result = commands.run("listening.quiet_hours", params)!!
        assertTrue(result.toString(), result.getBoolean("ok"))
        return result.getJSONObject("payload")
    }
}
