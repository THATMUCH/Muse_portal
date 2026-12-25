package com.portalmuse.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneId
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class DiagnosticsTest {
    @Test fun keepsOnlyTheLastTwoHundred() {
        val log = DiagnosticsLog(capacity = 200, clock = { 0 })
        repeat(205) { log.info("n$it") }
        val lines = log.snapshot()
        assertEquals(200, lines.size)
        assertEquals("n5", lines.first().message)
        assertEquals("n204", lines.last().message)
        assertEquals(DiagLevel.INFO, lines.last().level)
    }

    @Test fun recordsLevelAndTime() {
        var now = 1_700_000_000_000L
        val log = DiagnosticsLog(clock = { now })
        val info = log.info("session: connected")
        now += 1_000
        val error = log.error("session failed: HTTP 400")
        assertEquals(DiagLevel.INFO, info.level)
        assertEquals(1_700_000_000_000L, info.atMillis)
        assertEquals(DiagLevel.ERROR, error.level)
        assertEquals(1_700_000_001_000L, error.atMillis)
    }

    @Test fun aListenerSeesEachLine() {
        val log = DiagnosticsLog(clock = { 0 })
        val seen = mutableListOf<DiagEntry>()
        log.listen(seen::add)
        log.error("recorder: Failed")
        assertEquals(listOf("recorder: Failed"), seen.map { it.message })
    }

    @Test fun formatIsOneLineWithTheLevel() {
        val entry = DiagEntry(0L, DiagLevel.ERROR, DiagFormat.chatFailure(ChatFailure.REFUSED, 400))
        assertEquals("00:00:00 ERROR chat: REFUSED HTTP 400", DiagFormat.format(entry, ZoneId.of("UTC")))
        val partial = DiagEntry(3_600_000L, DiagLevel.INFO, DiagFormat.chatReply(partial = true))
        assertEquals("01:00:00 INFO chat: partial reply", DiagFormat.format(partial, ZoneId.of("UTC")))
    }

    @Test fun eventLinesCarryMetadataOnly() {
        assertEquals("network: connected validated wifi", DiagFormat.network(true, true, "wifi"))
        assertEquals("network: connected not-validated cellular", DiagFormat.network(true, false, "cellular"))
        assertEquals("network: down none", DiagFormat.network(false, false, "none"))
        assertEquals("session: connected", DiagFormat.session(ConnectionState.Connected))
        assertEquals("session: waiting 1 s (connexion coupée)", DiagFormat.session(ConnectionState.Waiting(1_000, "connexion coupée")))
        assertEquals("wake: heard", DiagFormat.wake())
        assertEquals("wake: refused, no face", DiagFormat.wakeRefused())
        assertEquals("recorder: started", DiagFormat.recorder("started"))
        assertEquals("recorder: stopped", DiagFormat.recorder("stopped"))
        assertEquals("recorder: Failed", DiagFormat.recorderResult("Failed", null, null))
        assertEquals("recorder: Audio, 32000 bytes, 1000 ms", DiagFormat.recorderResult("Audio", 32000, 1000))
        assertEquals("recorder: unknown", DiagFormat.recorderResult("the user said hello", 1, 1))
        assertEquals("microphone permission: denied", DiagFormat.microphone(false))
        assertEquals("microphone permission: granted", DiagFormat.microphone(true))
        assertEquals("voice upload: 44100 bytes, 1000 ms", DiagFormat.voiceUpload(44100, 1000))
        assertEquals("chat: request sent (1200 bytes)", DiagFormat.chatRequest(1200))
        assertEquals("chat: NOT_SENT", DiagFormat.chatFailure(ChatFailure.NOT_SENT, null))
        assertEquals("chat: reply received", DiagFormat.chatReply(partial = false))
        assertEquals(
            "call event conversation.item.input_audio_transcription.completed",
            DiagFormat.callEvent("conversation.item.input_audio_transcription.completed"),
        )
        assertEquals("call event error", DiagFormat.callEvent("error"))
        assertEquals("call event unknown", DiagFormat.callEvent("bonjour secret"))
    }

    @Test fun tokensAndLongTextAreNotStored() {
        val log = DiagnosticsLog(clock = { 0 })
        val bearer = log.info("Authorization: Bearer supersecrettokenvalue1234567890")
        assertFalse(bearer.message, "supersecret" in bearer.message)
        assertTrue(bearer.message, "[redacted]" in bearer.message)
        val jwt = log.info(
            "eyJhbGciOiJIUzI1NiIsInR5cCI6IkpXVCJ9.eyJzdWIiOiIxMjM0NTY3ODkwIn0.dozjgNryP4J3jVmNHl0w5N_XgL0n3I9PlFUP0THsR8U",
        )
        assertFalse(jwt.message, "eyJ" in jwt.message)
        val hatch = log.error("hatch_refresh:abcdef0123456789")
        assertFalse(hatch.message, "abcdef" in hatch.message)
        val pasted = log.info("user said hello " + "x".repeat(400))
        assertTrue(pasted.message.length <= 180)
        assertFalse(pasted.message.contains("\n"))
    }

    @Test fun failuresAreErrorsAndAResetIsNot() {
        assertEquals(DiagLevel.ERROR, DiagFormat.levelOf("session failed: connection failed: ProtocolException (HTTP 400)"))
        assertEquals(DiagLevel.ERROR, DiagFormat.levelOf("the VM refused the connection: HTTP 401"))
        assertEquals(DiagLevel.ERROR, DiagFormat.levelOf("recorder: Failed"))
        assertEquals(DiagLevel.ERROR, DiagFormat.levelOf("chat: REFUSED HTTP 500"))
        assertEquals(DiagLevel.ERROR, DiagFormat.levelOf("session ended: FORBIDDEN"))
        assertEquals(DiagLevel.INFO, DiagFormat.levelOf("control stream reset (code 5)"))
        assertEquals(DiagLevel.INFO, DiagFormat.levelOf("session ended: CLOSED"))
        assertEquals(DiagLevel.INFO, DiagFormat.levelOf("session ended: STOPPED"))
        assertEquals(DiagLevel.INFO, DiagFormat.levelOf("Noise session established"))
        assertEquals(DiagLevel.INFO, DiagFormat.levelOf("request HTTP 200"))
        assertEquals(DiagLevel.INFO, DiagFormat.levelOf("call event conversation.item.input_audio_transcription.completed"))
        assertEquals(DiagLevel.ERROR, DiagFormat.levelOf(DiagFormat.nothingAsked(true, true, 259, 1359, 96, 0)))
    }

    @Test fun nothingAskedExplainsADroppedTurnWithoutAnyWords() {
        val line = DiagFormat.nothingAsked(
            speechStarted = true, suppressed = true, micWithSound = 259, packetsSent = 1359,
            musePackets = 96, museAudible = 0,
        )
        assertTrue(line, line.startsWith("ended NOTHING_ASKED: Muse heard speech but dropped it and sent no audible reply"))
        assertTrue(line, "259" in line && "1359" in line && "96" in line && "0 audible" in line)
        assertFalse(line, "bonjour" in line || "transcript" in line)
        assertEquals(
            "ended NOTHING_ASKED: the microphone had sound but Muse did not detect speech and sent no audible reply; " +
                "mic 10 chunks with sound, 10 packets sent; Muse 0 audio packets, 0 audible",
            DiagFormat.nothingAsked(false, false, 10, 10, 0, 0),
        )
        assertEquals("media: connected over udp", DiagFormat.media("udp"))
        assertEquals("media: connected over other", DiagFormat.media("home-ssid"))
        assertEquals("mic: 259 chunks with sound, 4 muted, 1359 packets sent, peak 4000", DiagFormat.micProgress(259, 4, 1359, 4000))
        assertEquals("muse audio: 96 packets, 0 audible, peak 12", DiagFormat.museAudio(96, 0, 12))
    }

    @Test fun concurrentAppendsStayInsideTheCap() {
        val log = DiagnosticsLog(capacity = 200, clock = { 0 })
        val pool = Executors.newFixedThreadPool(8)
        val done = CountDownLatch(8)
        repeat(8) { id ->
            pool.execute {
                repeat(100) { log.info("t$id-$it") }
                done.countDown()
            }
        }
        assertTrue(done.await(5, TimeUnit.SECONDS))
        pool.shutdown()
        val lines = log.snapshot()
        assertEquals(200, lines.size)
        assertEquals(200, lines.map { it.message }.toSet().size)
    }
}
