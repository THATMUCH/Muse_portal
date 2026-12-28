package com.portalmuse.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ProactiveCallMachineTest {
    @Test fun anAnnouncementDoesNotOpenTheMicrophone() {
        val machine = ProactiveCallMachine()
        assertTrue(machine.startAnnounce())
        assertEquals(ProactivePhase.ANNOUNCING, machine.phase)
        assertFalse(machine.greetingEnded())
        assertNull(machine.heard("oui"))
        machine.announceEnded()
        assertEquals(ProactivePhase.IDLE, machine.phase)
    }

    @Test fun aCallListensOnlyAfterTheGreeting() {
        val machine = ProactiveCallMachine()
        assertTrue(machine.startCall())
        assertEquals(ProactivePhase.RINGING, machine.phase)
        assertNull(machine.heard("oui"))
        assertTrue(machine.greetingEnded())
        assertEquals(ProactivePhase.LISTENING, machine.phase)
        assertEquals(CallReply.YES, machine.heard("vas-y"))
        assertEquals(ProactivePhase.TALKING, machine.phase)
        machine.talkEnded()
        assertEquals(ProactivePhase.IDLE, machine.phase)
    }

    @Test fun answerStartsTalkingWithoutWaitingForTheGreeting() {
        val machine = ProactiveCallMachine()
        machine.startCall()
        assertTrue(machine.answer())
        assertEquals(ProactivePhase.TALKING, machine.phase)
        assertFalse(machine.greetingEnded())
    }

    @Test fun dismissNoAndSilenceEndTheCall() {
        val dismissed = ProactiveCallMachine()
        dismissed.startCall()
        assertTrue(dismissed.dismiss())
        assertEquals(ProactivePhase.IDLE, dismissed.phase)

        val no = ProactiveCallMachine()
        no.startCall()
        no.greetingEnded()
        assertEquals(CallReply.NO, no.heard("pas maintenant"))
        assertEquals(ProactivePhase.IDLE, no.phase)

        val other = ProactiveCallMachine()
        other.startCall()
        other.greetingEnded()
        assertEquals(CallReply.OTHER, other.heard("quelle heure"))
        assertEquals(ProactivePhase.IDLE, other.phase)

        val silent = ProactiveCallMachine()
        silent.startCall()
        silent.greetingEnded()
        assertTrue(silent.timeout())
        assertEquals(ProactivePhase.IDLE, silent.phase)
    }

    @Test fun aSecondRequestIsRefusedWhileBusy() {
        val machine = ProactiveCallMachine()
        machine.startAnnounce()
        assertFalse(machine.startCall())
        assertFalse(machine.startAnnounce())
        machine.announceEnded()
        machine.startCall()
        assertFalse(machine.startAnnounce())
        machine.answer()
        assertFalse(machine.startCall())
    }

    @Test fun timeoutDoesNothingUntilListening() {
        val machine = ProactiveCallMachine()
        machine.startCall()
        assertFalse(machine.timeout())
        assertEquals(ProactivePhase.RINGING, machine.phase)
    }
}
