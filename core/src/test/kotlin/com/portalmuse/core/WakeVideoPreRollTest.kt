package com.portalmuse.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class WakeVideoPreRollTest {
    /** A fake backlog: an id and when it was captured. No sound in the test. */
    private class Chunk(val id: Int, val at: Long)

    private fun backlog(count: Int, startAt: Long = 0L) =
        List(count) { Chunk(it, startAt + it * WakeVideoPreRoll.FRAME_MILLIS) }

    @Test fun liveKeepsOnlyTheTailAndNeverTheBeep() {
        val connectedAt = 4_000L
        val beepAt = 80L
        val kept = WakeVideoPreRoll.keep(backlog(100), { it.at }, connectedAt, beepAt)
        val tailFrom = connectedAt - WakeVideoPreRoll.TAIL_MILLIS
        assertTrue(kept.isNotEmpty())
        assertTrue(kept.all { it.at >= tailFrom })
        assertTrue(kept.none { it.at >= beepAt && it.at < beepAt + WakeVideoPreRoll.BEEP_MILLIS })
        // 4 s of backlog is not sent. The oldest kept chunk is inside the tail.
        assertTrue(kept.first().id > 10)
        assertEquals(99, kept.last().id)
    }

    @Test fun aBeepThatFallsInsideTheTailIsStillDropped() {
        val frames = backlog(6)
        val withoutBeep = WakeVideoPreRoll.keep(frames, { it.at }, connectedAtMillis = 200, beepAtMillis = 0)
        val marked = WakeVideoPreRoll.keep(frames, { it.at }, connectedAtMillis = 200, beepAtMillis = 40)
        assertEquals(frames.map { it.id }, withoutBeep.map { it.id })
        assertTrue(marked.none { it.at >= 40 && it.at < 40 + WakeVideoPreRoll.BEEP_MILLIS })
        assertTrue(marked.any { it.at == 0L })
        assertTrue(marked.any { it.at >= 40 + WakeVideoPreRoll.BEEP_MILLIS })
    }

    @Test fun theFirstFrameAfterConnectIsNotSentBeforeRealTime() {
        val connectedAt = 4_000L
        val kept = WakeVideoPreRoll.keep(backlog(100), { it.at }, connectedAt, beepAtMillis = 50)
        val times = WakeVideoPreRoll.sendAt(kept.map { it.at }, connectedAt)
        assertEquals(kept.size, times.size)
        assertTrue(times.first() >= connectedAt)
        kept.zip(times).forEach { (chunk, sent) ->
            assertTrue("chunk ${chunk.id} sent at $sent, captured at ${chunk.at}", sent >= chunk.at)
        }
        for (index in 1 until times.size) {
            assertTrue(times[index] - times[index - 1] >= WakeVideoPreRoll.FRAME_MILLIS)
        }
    }

    @Test fun catchUpKeepsTheWholeBacklogAndReleasesItFasterThanRealTime() {
        val frames = backlog(10)
        val kept = WakeVideoPreRoll.keep(
            frames, { it.at }, connectedAtMillis = 4_000, beepAtMillis = 0, mode = WakePreRollMode.CATCH_UP,
        )
        assertEquals(frames.map { it.id }, kept.map { it.id })
        val times = WakeVideoPreRoll.sendAt(kept.map { it.at }, 4_000, mode = WakePreRollMode.CATCH_UP)
        assertEquals(WakeVideoPreRoll.CATCH_UP_GAP_MILLIS, times[1] - times[0])
        assertTrue(times[1] - times[0] < WakeVideoPreRoll.FRAME_MILLIS)
    }
}
