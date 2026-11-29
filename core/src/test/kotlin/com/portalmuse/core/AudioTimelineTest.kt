package com.portalmuse.core

import com.portalmuse.core.rtc.AudioTimeline
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AudioTimelineTest {
    @Test fun silenceStillMovesTheClockAndABurstDoesNotRunAhead() {
        val clock = AudioTimeline(sequence = 7, timestamp = 1000)
        assertTrue(clock.frame(emptyList()).isEmpty())
        assertEquals(7, clock.sequence)
        assertEquals(1000L + 960, clock.timestamp)

        val one = clock.frame(listOf(byteArrayOf(1)))
        assertEquals(7, one.single().sequence)
        assertEquals(1000L + 960, one.single().timestamp)
        assertEquals(1000L + 1920, clock.timestamp)

        val two = clock.frame(listOf(byteArrayOf(2), byteArrayOf(3)))
        assertEquals(listOf(8, 9), two.map { it.sequence })
        assertEquals(listOf(1000L + 1920, 1000L + 1920 + 480), two.map { it.timestamp })
        assertEquals(1000L + 1920 + 960, clock.timestamp)

        clock.frame(emptyList())
        assertEquals(1000L + 1920 + 960 + 960, clock.timestamp)
        assertEquals(10, clock.sequence)
    }

    @Test fun theSequenceWraps() {
        val clock = AudioTimeline(sequence = 65535, timestamp = 0xFFFFFFFFL)
        val sent = clock.frame(listOf(byteArrayOf(1)))
        assertEquals(65535, sent.single().sequence)
        assertEquals(0xFFFFFFFFL, sent.single().timestamp)
        assertEquals(0, clock.sequence)
        assertEquals(959L, clock.timestamp)
    }
}
