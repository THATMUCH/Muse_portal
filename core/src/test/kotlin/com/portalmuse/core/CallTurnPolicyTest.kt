package com.portalmuse.core

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CallTurnPolicyTest {
    @Test fun noiseDoesNotMoveTheIdleClockAndThreeIgnoredTurnsHangUp() {
        val turns = CallTurnPolicy()
        turns.start(1_000)
        turns.speechStarted(5_000)
        assertEquals(1_000, turns.activityAt())
        assertTrue(turns.holding(5_000))
        // A second burst in the same stretch does not push the hold out.
        turns.speechStarted(20_000)
        assertFalse(turns.holding(5_000 + CallTurnPolicy.SPEECH_HOLD_MS))

        val first = turns.suppressed()
        assertFalse(first.announce)
        assertFalse(first.hangUp)
        assertEquals(1_000, first.activityAt)
        assertEquals(1, first.consecutive)
        assertFalse(turns.holding(5_100))

        turns.speechStarted(6_000)
        turns.loud(200)
        val second = turns.suppressed()
        assertFalse("a short noise is not announced", second.announce)
        assertEquals(2, second.consecutive)
        assertEquals(1_000, turns.activityAt())

        turns.speechStarted(7_000)
        turns.loud(CallTurnPolicy.SUSTAINED_VOICE_MS)
        val third = turns.suppressed()
        assertTrue(third.announce)
        assertTrue(third.hangUp)
        assertTrue(turns.shouldHangUp())
        assertEquals(1_000, turns.activityAt())
        // A late reply must not cancel the hang-up or move the clock.
        assertEquals(1_000, turns.commit(9_000))
        assertTrue(turns.shouldHangUp())
    }

    @Test fun aRealExchangeClearsTheIgnoredRun() {
        val turns = CallTurnPolicy()
        turns.start(0)
        turns.speechStarted(100)
        turns.suppressed()
        turns.speechStarted(200)
        turns.suppressed()
        assertEquals(500, turns.commit(500))
        turns.speechStarted(600)
        turns.loud(500)
        val again = turns.suppressed()
        assertEquals(1, again.consecutive)
        assertFalse(again.hangUp)
        assertEquals(500, again.activityAt)
        assertTrue(again.announce)
    }

    @Test fun suppressedFieldsKeepReasonCodesAndDropFreeText() {
        val event = JSONObject()
            .put("type", "hatch.voice.input_suppressed")
            .put("item_id", "i1")
            .put("reason", "side_speech")
            .put("note", "texte privé")
            .put("score", 0.2)
            .put("payload", JSONObject().put("code", "not_addressed").put("transcript", "bonjour"))
        val line = CallTurnPolicy.describeSuppressed(event)
        assertTrue(line, "reason=side_speech" in line)
        assertTrue(line, "note:string" in line)
        assertTrue(line, "score:number" in line)
        assertTrue(line, "payload:object" in line && "payload.code=not_addressed" in line)
        assertTrue(line, "payload.transcript:string" in line)
        assertFalse(line, "privé" in line || "bonjour" in line || "i1" in line)
        assertEquals("no fields", CallTurnPolicy.describeSuppressed(JSONObject().put("type", "hatch.voice.input_suppressed")))
    }

    @Test fun aWakeCallStaysOneShotAndHasAShorterCap() {
        assertEquals(120_000L, CallTurnPolicy.capMillis(oneShot = true))
        assertEquals(300_000L, CallTurnPolicy.capMillis(oneShot = false))
        assertFalse(CallTurnPolicy.continueByVoice(oneShot = true))
        assertTrue(CallTurnPolicy.continueByVoice(oneShot = false))
        val refused = CallTurnPolicy.videoFallbackLog(oneShot = true, status = 409)
        assertTrue(refused, "HTTP 409" in refused && "one-shot" in refused && "does not become a voice conversation" in refused)
        val screen = CallTurnPolicy.videoFallbackLog(oneShot = false, status = null)
        assertTrue(screen, "opened from the screen" in screen)
        assertFalse(screen, "HTTP" in screen)
        val opened = CallTurnPolicy.openedLog(oneShot = true, video = true)
        assertTrue(opened, "one-shot wake call" in opened && "video" in opened && "cap 120s" in opened)
    }
}
