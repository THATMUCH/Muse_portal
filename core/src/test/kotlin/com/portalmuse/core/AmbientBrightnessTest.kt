package com.portalmuse.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class AmbientBrightnessTest {
    @Test fun `the dark end stays readable and the bright end is full`() {
        val dark = AmbientBrightness.level(0.0, 0)
        val dim = AmbientBrightness.level(10.0, 0)
        val room = AmbientBrightness.level(150.0, 0)
        val day = AmbientBrightness.level(4_000.0, 0)
        assertTrue(dark >= AmbientBrightness.FLOOR)
        assertTrue(dark < 0.08f)
        assertTrue(dim > dark)
        assertTrue(room > dim)
        assertTrue(day > room)
        assertEquals(1f, day, 0.0001f)
    }

    @Test fun `more light never lowers the backlight and the shift stays inside the ends`() {
        var previous = -1f
        for (lux in 0..4_000 step 10) {
            val level = AmbientBrightness.level(lux.toDouble(), 0)
            assertTrue("$lux went from $previous to $level", level + 0.0001f >= previous)
            assertTrue(level in AmbientBrightness.FLOOR..1f)
            previous = level
        }
        val mid = AmbientBrightness.level(80.0, 0)
        assertTrue(AmbientBrightness.level(80.0, 2) > mid)
        assertTrue(AmbientBrightness.level(80.0, -2) < mid)
        assertEquals(AmbientBrightness.level(80.0, 3), AmbientBrightness.level(80.0, 9), 0.0001f)
        assertEquals(AmbientBrightness.level(80.0, -3), AmbientBrightness.level(80.0, -9), 0.0001f)
        for (offset in -5..5) {
            val level = AmbientBrightness.level(0.0, offset)
            assertTrue(level >= AmbientBrightness.FLOOR)
            assertTrue(AmbientBrightness.level(10_000.0, offset) <= 1f)
        }
    }

    @Test fun `a useless reading does not pretend to be bright`() {
        assertTrue(AmbientBrightness.level(Double.NaN, 0) <= AmbientBrightness.FLOOR + 0.001f)
        assertTrue(AmbientBrightness.level(Double.NEGATIVE_INFINITY, 2) <= AmbientBrightness.level(0.0, 2) + 0.001f)
    }

    @Test fun `night mode is the only way to turn the backlight off`() {
        assertEquals(Backlight.Off, AmbientBrightness.backlight(nightDimmed = true, ambient = 0.8f))
        assertEquals(Backlight.Off, AmbientBrightness.backlight(nightDimmed = true, ambient = null))
        assertEquals(Backlight.System, AmbientBrightness.backlight(nightDimmed = false, ambient = null))
        assertEquals(Backlight.Level(0.4f), AmbientBrightness.backlight(nightDimmed = false, ambient = 0.4f))
        assertEquals(
            Backlight.Level(AmbientBrightness.FLOOR),
            AmbientBrightness.backlight(nightDimmed = false, ambient = 0f),
        )
    }

    @Test fun `manual mode and a missing reading leave the system brightness`() {
        val manual = AmbientTracker(AmbientSettings(automatic = false, darkTheme = true))
        val left = manual.step(2f, 0)
        assertNull(left.brightness)
        assertFalse(left.darkTheme)
        val waiting = AmbientTracker(AmbientSettings(automatic = true, darkTheme = true))
        assertNull(waiting.step(null, 0).brightness)
        assertNull(waiting.step(Float.NaN, 500).brightness)
    }

    @Test fun `a lamp turning on rises smoothly instead of jumping`() {
        val tracker = AmbientTracker(AmbientSettings(automatic = true))
        val dark = tracker.step(5f, 0).brightness!!
        val soon = tracker.step(2_000f, 300).brightness!!
        assertTrue("jumped from $dark to $soon", soon < dark + 0.08f)
        var now = 300L
        var previous = soon
        var bright = soon
        repeat(40) {
            now += 200
            bright = tracker.step(2_000f, now).brightness!!
            assertTrue("went backwards from $previous to $bright", bright + 0.0005f >= previous)
            previous = bright
        }
        val goal = AmbientBrightness.level(2_000.0, 0)
        assertTrue("stopped at $bright, goal $goal", bright > goal - 0.15f)
    }

    @Test fun `noise around a steady room does not flicker`() {
        val tracker = AmbientTracker(AmbientSettings(automatic = true))
        var now = 0L
        tracker.step(100f, now)
        repeat(10) {
            now += 200
            tracker.step(100f, now)
        }
        val settled = tracker.step(100f, now).brightness!!
        val noise = floatArrayOf(70f, 130f, 90f, 140f, 80f, 110f, 95f, 125f)
        var low = settled
        var high = settled
        repeat(25) { index ->
            now += 200
            val next = tracker.step(noise[index % noise.size], now).brightness!!
            if (next < low) low = next
            if (next > high) high = next
        }
        assertTrue("moved from $low to $high around $settled", high - low < 0.04f)
    }

    @Test fun `one bright spike does not flash the screen`() {
        val tracker = AmbientTracker(AmbientSettings(automatic = true))
        var now = 0L
        repeat(10) {
            now += 200
            tracker.step(100f, now)
        }
        val before = tracker.step(100f, now).brightness!!
        tracker.step(8_000f, now + 200)
        val after = tracker.step(100f, now + 400).brightness!!
        assertTrue("$before then $after", abs(after - before) < 0.05f)
    }

    @Test fun `the brighter shift moves without a jump`() {
        val tracker = AmbientTracker(AmbientSettings(automatic = true, offset = 0))
        var now = 0L
        repeat(20) {
            now += 500
            tracker.step(100f, now)
        }
        val before = tracker.step(100f, now).brightness!!
        tracker.settings = tracker.settings.copy(offset = 3)
        val after = tracker.step(100f, now + 200).brightness!!
        assertTrue(after > before)
        assertTrue("jumped from $before to $after", after < before + 0.08f)
    }

    @Test fun `turning automatic off forgets the reading`() {
        val tracker = AmbientTracker(AmbientSettings(automatic = true))
        assertNotNullBrightness(tracker.step(500f, 0))
        tracker.settings = AmbientSettings(automatic = false)
        assertNull(tracker.step(500f, 1_000).brightness)
        tracker.settings = AmbientSettings(automatic = true)
        val fresh = tracker.step(20f, 2_000).brightness!!
        assertEquals(AmbientBrightness.level(20.0, 0), fresh, 0.0001f)
    }

    @Test fun `the dark theme waits out the twilight`() {
        val tracker = AmbientTracker(AmbientSettings(automatic = true, darkTheme = true))
        assertFalse(tracker.step(200f, 0).darkTheme)
        assertFalse(tracker.step(2f, 200).darkTheme)
        var now = 200L
        var dark = false
        repeat(40) {
            now += 500
            dark = tracker.step(2f, now).darkTheme
        }
        assertTrue(dark)
        val twilight = ((AmbientBrightness.DARK_ENTER_LUX + AmbientBrightness.DARK_LEAVE_LUX) / 2).toFloat()
        repeat(40) {
            now += 500
            dark = tracker.step(twilight, now).darkTheme
        }
        assertTrue("left the dark at ${twilight} lux", dark)
        repeat(40) {
            now += 500
            dark = tracker.step(200f, now).darkTheme
        }
        assertFalse(dark)
    }

    @Test fun `the dark theme stays off unless it was asked for`() {
        val tracker = AmbientTracker(AmbientSettings(automatic = true, darkTheme = false))
        var now = 0L
        var dark = false
        repeat(40) {
            now += 500
            dark = tracker.step(1f, now).darkTheme
        }
        assertFalse(dark)
    }

    @Test fun `the dark theme does not flicker when the light chatters`() {
        val tracker = AmbientTracker(AmbientSettings(automatic = true, darkTheme = true))
        var now = 0L
        repeat(40) {
            now += 500
            tracker.step(2f, now)
        }
        var dark = true
        var flips = 0
        repeat(20) { index ->
            now += 200
            val next = tracker.step(if (index % 2 == 0) 30f else 2f, now).darkTheme
            if (next != dark) flips++
            dark = next
        }
        assertEquals(0, flips)
    }

    private fun assertNotNullBrightness(step: AmbientStep) {
        assertTrue(step.brightness != null && step.brightness >= AmbientBrightness.FLOOR)
    }
}
