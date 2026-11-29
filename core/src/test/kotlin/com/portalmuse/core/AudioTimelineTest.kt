package com.portalmuse.core

import com.portalmuse.core.rtc.AudioTimeline
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AudioTimelineTest {
    @Test fun silenceMovesTheClockAndEachPacketKeepsTwentyMilliseconds() {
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
        assertEquals(listOf(1000L + 1920, 1000L + 1920 + 960), two.map { it.timestamp })
        assertEquals(1000L + 1920 + 1920, clock.timestamp)
    }

    @Test fun theSequenceAndTimestampWrap() {
        val clock = AudioTimeline(sequence = 65535, timestamp = 0xFFFFFFFFL - 100)
        val sent = clock.frame(listOf(byteArrayOf(1), byteArrayOf(2)))
        assertEquals(65535, sent[0].sequence)
        assertEquals(0, sent[1].sequence)
        assertEquals(0xFFFFFFFFL - 100, sent[0].timestamp)
        assertEquals(859L, sent[1].timestamp)
        assertEquals(859L + 960, clock.timestamp)
    }
}
