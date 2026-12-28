package com.portalmuse.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WakeVideoPreRollTest {
    /** A fake backlog: when the chunk was captured. No sound. */
    private fun capturedAt(count: Int) = List(count) { it * WakeVideoPreRoll.FRAME_MILLIS }

    @Test fun gradualKeepsWhatWasSaidWhileConnectingExceptTheBeep() {
        val connectedAt = 4_000L
        val beepAt = 80L
        val times = capturedAt(100)
        val kept = times.filter {
            WakeVideoPreRoll.keeps(it, connectedAt, beepAt, mode = WakePreRollMode.GRADUAL)
        }
        assertEquals(times.filter { it < beepAt || it >= beepAt + WakeVideoPreRoll.BEEP_MILLIS }, kept)
        assertTrue(0L in kept)
        assertTrue(times.last() in kept)
        assertTrue(kept.none { it >= beepAt && it < beepAt + WakeVideoPreRoll.BEEP_MILLIS })
    }

    @Test fun theTurnCueIsDroppedAsWell() {
        val times = capturedAt(20)
        val kept = times.filter {
            WakeVideoPreRoll.keeps(
                it, connectedAtMillis = 800, beepAtMillis = 0, mode = WakePreRollMode.GRADUAL, turnAtMillis = 200,
            )
        }
        assertTrue(kept.none { it >= 200 && it < 200 + WakeVideoPreRoll.TURN_CUE_MILLIS })
        assertTrue(0L in kept)
        assertTrue(kept.any { it >= 200 + WakeVideoPreRoll.TURN_CUE_MILLIS })
    }

    @Test fun liveKeepsOnlyTheTailAndNeverTheBeep() {
        val connectedAt = 4_000L
        val beepAt = 80L
        val times = capturedAt(100)
        val kept = times.filter {
            WakeVideoPreRoll.keeps(it, connectedAt, beepAt, mode = WakePreRollMode.LIVE)
        }
        val tailFrom = connectedAt - WakeVideoPreRoll.TAIL_MILLIS
        assertTrue(kept.isNotEmpty())
        assertTrue(kept.all { it >= tailFrom })
        assertTrue(kept.none { it >= beepAt && it < beepAt + WakeVideoPreRoll.BEEP_MILLIS })
        assertTrue(kept.first() > 10 * WakeVideoPreRoll.FRAME_MILLIS)
        assertTrue(times.last() in kept)
    }

    @Test fun aBeepThatFallsInsideTheTailIsStillDropped() {
        val times = capturedAt(6)
        val withoutBeep = times.filter {
            WakeVideoPreRoll.keeps(it, connectedAtMillis = 200, beepAtMillis = 0, mode = WakePreRollMode.LIVE)
        }
        val marked = times.filter {
            WakeVideoPreRoll.keeps(it, connectedAtMillis = 200, beepAtMillis = 40, mode = WakePreRollMode.LIVE)
        }
        assertTrue(withoutBeep == times)
        assertTrue(marked.none { it >= 40 && it < 40 + WakeVideoPreRoll.BEEP_MILLIS })
        assertTrue(0L in marked)
        assertTrue(marked.any { it >= 40 + WakeVideoPreRoll.BEEP_MILLIS })
    }

    @Test fun catchUpKeepsTheWholeBacklogIncludingTheBeep() {
        val times = capturedAt(10)
        val kept = times.filter {
            WakeVideoPreRoll.keeps(it, connectedAtMillis = 4_000, beepAtMillis = 80, mode = WakePreRollMode.CATCH_UP)
        }
        assertTrue(kept == times)
        assertFalse(WakeVideoPreRoll.paceMillis(WakePreRollMode.CATCH_UP) == 0L)
        assertTrue(WakeVideoPreRoll.paceMillis(WakePreRollMode.LIVE) == 0L)
    }

    @Test fun gradualStartsAtRealTimeAndNeverExceedsOneAndAQuarter() {
        val behind = 5_000L
        val realtime = WakeVideoPreRoll.gapMillis(behind, releasedMillis = 0)
        assertEquals(WakeVideoPreRoll.FRAME_MILLIS, realtime)
        assertEquals(realtime, WakeVideoPreRoll.gapMillis(behind, WakeVideoPreRoll.REALTIME_MILLIS))
        val fastest = WakeVideoPreRoll.gapMillis(behind, WakeVideoPreRoll.REALTIME_MILLIS + WakeVideoPreRoll.RAMP_MILLIS)
        // 40 ms of audio in 32 ms is 1.25×, and the gap does not get shorter than that.
        assertEquals(32L, fastest)
        assertEquals(fastest, WakeVideoPreRoll.gapMillis(behind, 60_000))
        val midway = WakeVideoPreRoll.gapMillis(behind, WakeVideoPreRoll.REALTIME_MILLIS + WakeVideoPreRoll.RAMP_MILLIS / 2)
        assertTrue(midway in (fastest + 1)..(realtime - 1))
        // Caught up: the microphone read already blocks, so no gap is added.
        assertEquals(0L, WakeVideoPreRoll.gapMillis(WakeVideoPreRoll.FRAME_MILLIS, 0))
        assertEquals(0L, WakeVideoPreRoll.gapMillis(0, 10_000))
    }

    private val silence = ByteArray(4)
    private val speech = ByteArray(4).also {
        it[0] = (1_000 and 0xff).toByte()
        it[1] = (1_000 shr 8).toByte()
    }

    @Test fun compactStartsJustBeforeTheQuestion() {
        assertEquals(WakePreRollMode.COMPACT, WakeVideoPreRoll.MODE)
        val question = List(30) { silence } + List(8) { speech } + silence + speech + List(40) { silence }
        assertEquals(30 - WakeVideoPreRoll.LEAD_CHUNKS, WakeVideoPreRoll.leadingSilence(question))
        assertEquals(0, WakeVideoPreRoll.leadingSilence(List(8) { speech }))
        assertEquals(9 * WakeVideoPreRoll.FRAME_MILLIS, WakeVideoPreRoll.speechMillis(question))
    }

    @Test fun aBeepOrSilenceIsNotAQuestion() {
        assertEquals(null, WakeVideoPreRoll.leadingSilence(List(100) { silence }))
        assertEquals(null, WakeVideoPreRoll.leadingSilence(List(7) { speech } + List(90) { silence }))
    }

    @Test fun compactShortensALongSilenceOnlyWhileBehind() {
        val compactor = SilenceCompactor()
        assertTrue(compactor.keeps(speech, behind = true))
        val pause = List(50) { compactor.keeps(silence, behind = true) }
        assertEquals(WakeVideoPreRoll.PAUSE_CHUNKS, pause.count { it })
        assertTrue(pause.take(WakeVideoPreRoll.PAUSE_CHUNKS).all { it })
        // Speech is never cut, and the pause that follows it starts over.
        assertTrue(compactor.keeps(speech, behind = true))
        assertTrue(compactor.keeps(silence, behind = true))
        // Live, even a long silence goes.
        repeat(60) { assertTrue(compactor.keeps(silence, behind = false)) }
    }
}
