package com.portalmuse.core

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MicrophoneFramesTest {
    @Test fun zerosNeverReachTheSpeechEncoder() {
        val seen = mutableListOf<ByteArray>()
        val speech = PcmEncoder { pcm ->
            seen.add(pcm.copyOf())
            listOf(byteArrayOf(9))
        }
        val silence = byteArrayOf(1, 2, 3)
        val frames = MicrophoneFrames(speech, silence)
        assertArrayEquals(silence, frames.packetsFor(ByteArray(1920)).single())
        assertArrayEquals(silence, frames.packetsFor(ByteArray(0)).single())
        assertTrue(seen.isEmpty())

        val missing = MicrophoneFrames(speech, null)
        assertTrue(missing.packetsFor(ByteArray(64)).isEmpty())
        assertTrue(missing.packetsFor(byteArrayOf()).isEmpty())
        assertTrue(seen.isEmpty())

        val loud = byteArrayOf(0, 0, 4)
        assertEquals(9.toByte(), frames.packetsFor(loud).single()[0])
        assertEquals(1, seen.size)
        assertArrayEquals(loud, seen.single())
    }
}
