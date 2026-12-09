package com.portalmuse.core

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WakeFallbackTest {
    @Test fun aWakeCallThatHearsNothingOrCannotConnectOpensAVoiceNote() {
        assertTrue(openVoiceNoteAfterWake(wakeCall = true, enabled = true, unreachable = false, end = CallEnd.NOTHING_ASKED))
        assertTrue(openVoiceNoteAfterWake(wakeCall = true, enabled = true, unreachable = true))
        assertTrue(openVoiceNoteAfterWake(
            wakeCall = true, enabled = true, unreachable = false, failure = CallFailure.CONNECTION,
        ))
        assertTrue(openVoiceNoteAfterWake(
            wakeCall = true, enabled = true, unreachable = false, failure = CallFailure.NOT_READY,
        ))
    }

    @Test fun turningItOffOrHangingUpKeepsTheOldBehaviour() {
        assertFalse(openVoiceNoteAfterWake(wakeCall = true, enabled = false, unreachable = false, end = CallEnd.NOTHING_ASKED))
        assertFalse(openVoiceNoteAfterWake(wakeCall = true, enabled = false, unreachable = true))
        assertFalse(openVoiceNoteAfterWake(wakeCall = false, enabled = true, unreachable = false, end = CallEnd.NOTHING_ASKED))
        for (end in listOf(CallEnd.HUNG_UP, CallEnd.DONE_HERE, CallEnd.IDLE, CallEnd.GOODBYE, CallEnd.REMOTE_END, CallEnd.NOT_CAUGHT)) {
            assertFalse(openVoiceNoteAfterWake(wakeCall = true, enabled = true, unreachable = false, end = end))
        }
        assertFalse(openVoiceNoteAfterWake(
            wakeCall = true, enabled = true, unreachable = false, failure = CallFailure.REFUSED,
        ))
        assertFalse(openVoiceNoteAfterWake(
            wakeCall = true, enabled = true, unreachable = false, failure = CallFailure.PROTOCOL,
        ))
    }

    @Test fun aSuppressedWakeWithSpeechSendsTheCapturedUtterance() {
        assertTrue(sendCapturedUtterance(
            wakeCall = true, enabled = true, hadSpeechWhileConnecting = true, suppressed = true,
            end = CallEnd.NOTHING_ASKED,
        ))
    }

    @Test fun withoutSuppressionOrSpeechTheFreshVoiceNoteStays() {
        assertFalse(sendCapturedUtterance(
            wakeCall = true, enabled = true, hadSpeechWhileConnecting = true, suppressed = false,
            end = CallEnd.NOTHING_ASKED,
        ))
        assertFalse(sendCapturedUtterance(
            wakeCall = true, enabled = true, hadSpeechWhileConnecting = false, suppressed = true,
            end = CallEnd.NOTHING_ASKED,
        ))
        assertFalse(sendCapturedUtterance(
            wakeCall = false, enabled = true, hadSpeechWhileConnecting = true, suppressed = true,
            end = CallEnd.NOTHING_ASKED,
        ))
        assertFalse(sendCapturedUtterance(
            wakeCall = true, enabled = false, hadSpeechWhileConnecting = true, suppressed = true,
            end = CallEnd.NOTHING_ASKED,
        ))
        assertFalse(sendCapturedUtterance(
            wakeCall = true, enabled = true, hadSpeechWhileConnecting = true, suppressed = true,
            end = CallEnd.HUNG_UP,
        ))
    }
}
