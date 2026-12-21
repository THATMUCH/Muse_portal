package com.portalmuse.core

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

class PreRollTest {
    /** A source fed by hand; an empty chunk ends it. */
    private class Source {
        val queue = LinkedBlockingQueue<ByteArray>()
        fun next(): ByteArray? = queue.take().takeIf { it.isNotEmpty() }
        fun say(vararg values: Int) = values.forEach { queue.put(byteArrayOf(it.toByte(), 0)) }
        fun end() = queue.put(ByteArray(0))
        fun awaitDrained() {
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2)
            while (queue.isNotEmpty() && System.nanoTime() < deadline) Thread.sleep(5)
            Thread.sleep(30)
        }
    }

    private fun PreRoll.values(count: Int) = List(count) { read()!![0].toInt() }

    @Test fun whatWasSaidBeforeTheFirstReadComesOutInOrder() {
        val source = Source()
        val roll = PreRoll(source::next, capacity = 10)
        source.say(1, 2, 3)
        source.awaitDrained()
        assertEquals(listOf(1, 2, 3), roll.values(3))
        source.say(4)
        assertEquals(listOf(4), roll.values(1))
        source.end()
        assertNull(roll.read())
    }

    @Test fun onlyTheMostRecentSoundIsKept() {
        val source = Source()
        val roll = PreRoll(source::next, capacity = 3)
        source.say(1, 2, 3, 4, 5)
        source.end()
        source.awaitDrained()
        assertEquals(listOf(3, 4, 5), roll.values(3))
        assertNull(roll.read())
    }

    @Test fun theBacklogIsPacedAndStopForgetsIt() {
        val source = Source()
        val roll = PreRoll(source::next, capacity = 20, minGapMillis = 20)
        source.say(1, 2, 3, 4, 5, 6)
        source.awaitDrained()
        val start = System.nanoTime()
        roll.values(5)
        assertTrue(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start) >= 60)
        roll.stop()
        assertNull(roll.read())
        source.end()
        roll.join(1_000)
    }

    @Test fun retainDropsRejectedChunksAndTheRestIsReadyAtOnce() {
        var tick = 0L
        val source = Source()
        val roll = PreRoll(source::next, capacity = 30, minGapMillis = 40, clock = { tick += 40; tick })
        for (value in 1..20) source.say(value)
        source.awaitDrained()
        // Stamps are 40, 80, … 800. The live tail starts at 500; the beep window covers the first stamps.
        roll.retain { at ->
            WakeVideoPreRoll.keeps(at, connectedAtMillis = 800, beepAtMillis = 40, mode = WakePreRollMode.LIVE)
        }
        roll.minGapMillis = WakeVideoPreRoll.paceMillis(WakePreRollMode.LIVE)
        val start = System.nanoTime()
        assertEquals(listOf(13, 14, 15, 16, 17, 18, 19, 20), roll.values(8))
        val elapsed = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start)
        assertTrue("kept chunks waited ${elapsed}ms", elapsed < 80)
        source.end()
        assertNull(roll.read())
        roll.stop()
        roll.join(1_000)
    }

    @Test fun aMarkedWindowIsSkippedAndTheRestStaysInOrder() {
        var tick = 0L
        val source = Source()
        val roll = PreRoll(source::next, capacity = 20, minGapMillis = 0, clock = { tick += 40; tick })
        for (value in 1..8) source.say(value)
        source.awaitDrained()
        // Stamps are 40, 80, … Values 2, 3 and 4 fall in [80, 200).
        roll.skip(80, 200)
        assertEquals(listOf(1, 5, 6, 7, 8), roll.values(5))
        source.end()
        assertNull(roll.read())
        roll.stop()
        roll.join(1_000)
    }

    @Test fun gradualKeepsTheEarlyBacklogAndThenWaitsOutTheChunk() {
        var tick = 0L
        val source = Source()
        val roll = PreRoll(source::next, capacity = 30, minGapMillis = 0, clock = { tick += 40; tick })
        for (value in 1..10) source.say(value)
        source.awaitDrained()
        val kept = roll.retain { at ->
            WakeVideoPreRoll.keeps(at, connectedAtMillis = 400, beepAtMillis = 40, mode = WakePreRollMode.GRADUAL)
        }
        assertEquals(6, kept.size)
        roll.minGapMillis = WakeVideoPreRoll.gapMillis(kept.size * WakeVideoPreRoll.FRAME_MILLIS, 0)
        assertEquals(WakeVideoPreRoll.FRAME_MILLIS, roll.minGapMillis)
        val start = System.nanoTime()
        assertEquals(listOf(5, 6), roll.values(2))
        val elapsed = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start)
        assertTrue("two chunks at real time took ${elapsed}ms", elapsed >= WakeVideoPreRoll.FRAME_MILLIS)
        source.end()
        roll.stop()
        roll.join(1_000)
    }

    @Test fun doublingTheRateInterpolatesAcrossFrames() {
        fun pcm(vararg samples: Int) = ByteArray(samples.size * 2) { (samples[it / 2] shr (8 * (it % 2))).toByte() }
        assertArrayEquals(pcm(50, 100, 200, 300), Upsampler.to48k(pcm(100, 300), 0))
        assertEquals(-400, Upsampler.last(pcm(100, -400)))
        assertEquals(1920, Upsampler.to48k(ByteArray(960), 0).size)
    }

    @Test fun upsamplingKeepsTheSignalAndItsDuration() {
        fun pcm(vararg samples: Int) = ByteArray(samples.size * 2) { (samples[it / 2] shr (8 * (it % 2))).toByte() }
        assertArrayEquals(pcm(0, 200, 400, 600, 800, 900), Upsampler.to24k(pcm(0, 300, 600, 900)))
        assertArrayEquals(pcm(-3000, -3000, -3000), Upsampler.to24k(pcm(-3000, -3000)))
        // 20 ms of listening become 20 ms of call.
        assertEquals(960, Upsampler.to24k(ByteArray(640)).size)
        assertEquals(1920, Upsampler.to24k(ByteArray(1280)).size)
    }

    @Test fun aRefusedChunkIsDroppedWithoutWaitingForTheNext() {
        val source = Source()
        val roll = PreRoll(source::next, capacity = 20, minGapMillis = 200)
        source.say(1, 2, 3, 4, 5)
        source.awaitDrained()
        val seen = mutableListOf<Boolean>()
        roll.filter = { pcm, behind -> seen.add(behind); pcm[0].toInt() % 2 == 1 }
        val start = System.nanoTime()
        assertEquals(listOf(1, 3, 5), roll.values(3))
        // Two waits between three chunks handed out, none for the two refused.
        assertTrue(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start) < 600)
        assertEquals(listOf(true, true, true, true, false), seen)
        source.end()
        assertNull(roll.read())
        roll.stop()
        roll.join(1_000)
    }
}
