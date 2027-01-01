package com.portalmuse.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ReplyCutTest {
    @Test fun aTapDuringASpokenReplyKeepsTheConversation() {
        assertEquals(AfterTap.CONTINUE, afterTap(SpokenPlace.CONVERSATION, oneShot = false))
        // A conversation is not a one-shot call, even if the flag is set by mistake.
        assertEquals(AfterTap.CONTINUE, afterTap(SpokenPlace.CONVERSATION, oneShot = true))
    }

    @Test fun aTapDuringACallListensAgainAndAOneShotCallEnds() {
        assertEquals(AfterTap.LISTEN, afterTap(SpokenPlace.CALL, oneShot = false))
        assertEquals(AfterTap.HANG_UP, afterTap(SpokenPlace.CALL, oneShot = true))
    }

    @Test fun playbackNoticesATapInsideTheBudget() {
        assertTrue(REPLY_CUT_NOTICE_MS > 0)
        assertTrue(REPLY_CUT_NOTICE_MS < REPLY_CUT_BUDGET_MS)
        // Buffer wait, the play loop, and the player releasing still fit under the budget.
        assertTrue(REPLY_CUT_NOTICE_MS * 4 <= REPLY_CUT_BUDGET_MS)
        assertEquals(300L, REPLY_CUT_BUDGET_MS)
    }

    @Test fun theMicrophoneSendsExceptWhileIdleOrWhileMuseSpeaks() {
        assertFalse(microphoneIsSending(TurnCue.IDLE))
        assertFalse(microphoneIsSending(TurnCue.SPEAKING))
        for (cue in listOf(TurnCue.LISTENING, TurnCue.HEARING, TurnCue.THINKING, TurnCue.LOST)) {
            assertTrue(cue.name, microphoneIsSending(cue))
        }
    }

    @Test fun theWakeWordDuringAReplyStaysOffUntilAMeasurementIsGood() {
        assertFalse(wakeDuringReply(null))
        assertFalse(wakeDuringReply(Double.NaN))
        assertFalse(wakeDuringReply(-1.0))
        assertFalse(wakeDuringReply(WAKE_DURING_REPLY_MAX_PER_HOUR))
        assertFalse(wakeDuringReply(6.0))
        assertTrue(wakeDuringReply(0.0))
        assertTrue(wakeDuringReply(0.5))
    }

    @Test fun aVoiceNoteMeterCanShowHearingWithoutSending() {
        assertFalse(voiceNoteHearing(0.09f))
        assertTrue(voiceNoteHearing(VOICE_NOTE_HEARING))
        assertTrue(voiceNoteHearing(1f))
        // Hearing locally is not the same cue as frames leaving for Muse.
        assertTrue(microphoneIsSending(TurnCue.HEARING))
        assertFalse(microphoneIsSending(TurnCue.SPEAKING))
    }
}
