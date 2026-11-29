package com.portalmuse.core

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WakeVideoPreRollTest {
    /** A fake backlog: when the chunk was captured. No sound. */
    private fun capturedAt(count: Int) = List(count) { it * WakeVideoPreRoll.FRAME_MILLIS }

    @Test fun liveKeepsOnlyTheTailAndNeverTheBeep() {
        val connectedAt = 4_000L
        val beepAt = 80L
        val times = capturedAt(100)
        val kept = times.filter { WakeVideoPreRoll.keeps(it, connectedAt, beepAt) }
        val tailFrom = connectedAt - WakeVideoPreRoll.TAIL_MILLIS
        assertTrue(kept.isNotEmpty())
        assertTrue(kept.all { it >= tailFrom })
        assertTrue(kept.none { it >= beepAt && it < beepAt + WakeVideoPreRoll.BEEP_MILLIS })
        assertTrue(kept.first() > 10 * WakeVideoPreRoll.FRAME_MILLIS)
        assertTrue(times.last() in kept)
    }

    @Test fun aBeepThatFallsInsideTheTailIsStillDropped() {
        val times = capturedAt(6)
        val withoutBeep = times.filter { WakeVideoPreRoll.keeps(it, connectedAtMillis = 200, beepAtMillis = 0) }
        val marked = times.filter { WakeVideoPreRoll.keeps(it, connectedAtMillis = 200, beepAtMillis = 40) }
        assertTrue(withoutBeep == times)
        assertTrue(marked.none { it >= 40 && it < 40 + WakeVideoPreRoll.BEEP_MILLIS })
        assertTrue(0L in marked)
        assertTrue(marked.any { it >= 40 + WakeVideoPreRoll.BEEP_MILLIS })
    }

    @Test fun catchUpKeepsTheWholeBacklogIncludingTheBeep() {
        val times = capturedAt(10)
        val kept = times.filter {
            WakeVideoPreRoll.keeps(it, connectedAtMillis = 4_000, beepAtMillis = 0, mode = WakePreRollMode.CATCH_UP)
        }
        assertTrue(kept == times)
        assertFalse(WakeVideoPreRoll.paceMillis(WakePreRollMode.CATCH_UP) == 0L)
        // Live does not add a gap of its own: the microphone read already blocks in real time.
        assertTrue(WakeVideoPreRoll.paceMillis(WakePreRollMode.LIVE) == 0L)
    }
}
