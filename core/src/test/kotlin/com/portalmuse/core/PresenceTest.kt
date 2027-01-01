package com.portalmuse.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** On-device presence: only levels, face measurements and times. No samples and no pictures. */
class PresenceTest {
    @Test fun defaultsAreOff() {
        val config = PresenceConfig()
        assertFalse(config.sound)
        assertFalse(config.camera)
        assertFalse(config.faceToWake)
        assertEquals(10, PresenceConfig.DEFAULT_EMPTY_MINUTES)
        assertEquals(10 * 60_000L, config.emptyAfterMillis)
        assertEquals(800, config.soundThreshold)
        assertTrue(PresenceConfig.DEFAULT_EMPTY_MINUTES in PresenceConfig.EMPTY_MINUTES)
    }

    @Test fun emptyDurationMustBePositive() {
        assertThrows(IllegalArgumentException::class.java) { PresenceConfig(emptyAfterMillis = 0) }
    }

    @Test fun loudnessIsTheLevelOfTheseSamplesOnly() {
        assertEquals(0, AmbientLevel.rms(shortArrayOf(), 0))
        assertEquals(0, AmbientLevel.rms(shortArrayOf(1_000), 0))
        assertEquals(0, AmbientLevel.rms(shortArrayOf(1_000), -1))
        assertEquals(1_000, AmbientLevel.rms(shortArrayOf(1_000, 1_000), 2))
        assertEquals(2_121, AmbientLevel.rms(shortArrayOf(0, 3_000), 2))
        assertEquals(5, AmbientLevel.rms(shortArrayOf(5), 10))
        val buffer = shortArrayOf(400, 400)
        assertEquals(400, AmbientLevel.rms(buffer, 2))
        buffer[0] = 0
        buffer[1] = 0
        assertEquals(0, AmbientLevel.rms(buffer, 2))
    }

    @Test fun aFaceCountsWhenConfidentAndFacesTheScreenWithinTheYawLimit() {
        assertFalse(FaceLook.anyone(listOf(FaceSight(0.39f, 0f))))
        assertTrue(FaceLook.anyone(listOf(FaceSight(0.4f, 40f))))
        assertFalse(FaceLook.facing(listOf(FaceSight(0.4f, 21f))))
        assertFalse(FaceLook.facing(listOf(FaceSight(0.39f, 0f))))
        assertTrue(FaceLook.facing(listOf(FaceSight(0.4f, 20f))))
        assertTrue(FaceLook.facing(listOf(FaceSight(0.4f, -20f))))
        assertTrue(FaceLook.facing(listOf(FaceSight(0.2f, 40f), FaceSight(0.9f, 0f))))
    }

    @Test fun soundOffDoesNotArmOrSleep() {
        val watch = watch()
        assertEquals(quiet(), watch.noteLevel(20_000, 0))
        assertEquals(quiet(), watch.tick(60_000))
        assertEquals(WakeAnswer.ALLOW, watch.wake(0))
    }

    @Test fun aQuietRoomSleepsAfterTheChosenDurationAndALoudRoomWakesIt() {
        val watch = watch(sound = true, empty = 60_000)
        assertEquals(quiet(), watch.noteLevel(799, 0))
        assertEquals(quiet(), watch.tick(59_999))
        assertEquals(asleep(), watch.tick(60_000))
        assertEquals(asleepStay(), watch.tick(90_000))
        assertEquals(home(), watch.noteLevel(800, 120_000))
        assertEquals(here(), watch.noteLevel(800, 121_000))
    }

    @Test fun loudnessKeepsTheRoomPresentUntilTheEmptyWindowEnds() {
        val watch = watch(sound = true, empty = 60_000)
        assertEquals(here(), watch.noteLevel(800, 0))
        assertEquals(here(), watch.noteLevel(0, 1_000))
        assertEquals(here(), watch.tick(59_999))
        assertEquals(asleep(), watch.tick(60_000))
    }

    @Test fun noFaceArmsTheCameraAndAFaceBringsTheScreenHome() {
        val watch = watch(camera = true, empty = 60_000)
        assertEquals(quiet(), watch.noteFaces(emptyList(), 0))
        assertEquals(asleep(), watch.tick(60_000))
        assertEquals(home(), watch.noteFaces(listOf(FaceSight(0.4f, 30f)), 70_000))
    }

    @Test fun aTurnedFaceIsPresentButDoesNotUnlockTheWakePhrase() {
        val watch = watch(camera = true, face = true, fresh = 2_000)
        assertEquals(here(), watch.noteFaces(listOf(FaceSight(0.9f, 40f)), 0))
        assertEquals(WakeAnswer.REFUSE_NO_FACE, watch.wake(0))
        watch.noteFaces(listOf(FaceSight(0.9f, 0f)), 100)
        assertEquals(WakeAnswer.ALLOW, watch.wake(2_100))
        assertEquals(WakeAnswer.REFUSE_NO_FACE, watch.wake(2_101))
    }

    @Test fun facingTheScreenIsOffUnlessAskedAndThenNeedsARecentFace() {
        val open = watch(face = false)
        assertEquals(WakeAnswer.ALLOW, open.wake(5_000))
        val gated = watch(face = true, fresh = 2_000)
        assertEquals(WakeAnswer.REFUSE_NO_FACE, gated.wake(0))
        gated.noteFaces(listOf(FaceSight(0.8f, 0f)), 0)
        assertEquals(WakeAnswer.ALLOW, gated.wake(2_000))
        gated.noteFaces(listOf(FaceSight(0.8f, 40f)), 2_100)
        assertEquals(WakeAnswer.REFUSE_NO_FACE, gated.wake(2_001))
        gated.noteFaces(listOf(FaceSight(0.8f, -5f)), 2_200)
        assertEquals(WakeAnswer.ALLOW, gated.wake(4_200))
        assertEquals(WakeAnswer.REFUSE_NO_FACE, gated.wake(4_201))
    }

    @Test fun theWakeGateDoesNotPutTheScreenToSleep() {
        val watch = watch(face = true, empty = 60_000)
        watch.noteFaces(listOf(FaceSight(0.9f, 0f)), 0)
        assertEquals(quiet(), watch.tick(120_000))
        assertEquals(WakeAnswer.ALLOW, watch.wake(1_000))
    }

    @Test fun oneSourceIsEnoughAndAMissingFaceDoesNotEraseRecentSound() {
        val watch = watch(sound = true, camera = true, empty = 60_000)
        assertEquals(here(), watch.noteLevel(5_000, 0))
        assertEquals(here(), watch.noteFaces(emptyList(), 10))
        assertEquals(here(), watch.tick(59_999))
    }

    @Test fun aFaceDoesNotResetTheSoundTimerWhenTheCameraIsOff() {
        val watch = watch(sound = true, face = true, empty = 60_000, fresh = 5_000)
        assertEquals(quiet(), watch.noteLevel(0, 0))
        watch.noteFaces(listOf(FaceSight(0.9f, 0f)), 1_000)
        assertEquals(WakeAnswer.ALLOW, watch.wake(1_000))
        assertEquals(asleep(), watch.tick(60_000))
    }

    @Test fun pausingFreezesTheEmptyRoomAndResumingAfterSleepComesHome() {
        val watch = watch(sound = true, empty = 60_000)
        watch.noteLevel(0, 0)
        assertEquals(quiet(), watch.setPaused(true, 1_000))
        assertEquals(quiet(), watch.tick(100_000))
        assertEquals(quiet(), watch.setPaused(false, 100_000))
        assertEquals(asleep(), watch.tick(160_000))
        assertEquals(quiet(), watch.setPaused(true, 160_000))
        assertEquals(quiet(), watch.noteLevel(9_000, 161_000))
        assertEquals(quiet(), watch.setPaused(true, 161_000))
        assertEquals(home(), watch.setPaused(false, 170_000))
    }

    @Test fun pausingBeforeSleepRestartsTheWindowOnce() {
        val watch = watch(sound = true, empty = 60_000)
        watch.noteLevel(0, 0)
        watch.setPaused(true, 1_000)
        assertEquals(quiet(), watch.setPaused(false, 50_000))
        assertEquals(quiet(), watch.setPaused(false, 90_000))
        assertEquals(quiet(), watch.tick(109_999))
        assertEquals(asleep(), watch.tick(110_000))
    }

    @Test fun anUnpausedWatchStillSleepsOnTime() {
        val watch = watch(sound = true, empty = 60_000)
        watch.noteLevel(0, 0)
        assertEquals(quiet(), watch.setPaused(false, 50_000))
        assertEquals(asleep(), watch.tick(60_000))
    }

    @Test fun pausingBeforeTheFirstSampleDoesNotArm() {
        val watch = watch(sound = true, empty = 60_000)
        watch.setPaused(true, 0)
        watch.setPaused(false, 0)
        assertEquals(quiet(), watch.tick(999_999))
    }

    @Test fun turningPresenceOffLeavesSleep() {
        val watch = watch(sound = true, empty = 60_000)
        watch.noteLevel(0, 0)
        assertEquals(asleep(), watch.tick(60_000))
        watch.config = PresenceConfig()
        assertEquals(homeStay(), watch.tick(120_000))
        assertEquals(quiet(), watch.tick(999_999))
        assertEquals(quiet(), watch.noteLevel(20_000, 1_000_000))
    }

    @Test fun aShorterEmptyDurationIsUsedImmediately() {
        val watch = watch(sound = true, empty = 60_000)
        watch.noteLevel(0, 0)
        watch.config = watch.config.copy(emptyAfterMillis = 10_000)
        assertEquals(asleep(), watch.tick(10_000))
    }

    @Test fun aTouchCountsAsSomeoneThere() {
        val watch = watch(camera = true, empty = 60_000)
        watch.noteFaces(emptyList(), 0)
        assertEquals(asleep(), watch.tick(60_000))
        assertEquals(home(), watch.noteActivity(70_000))
        val idle = watch()
        assertEquals(quiet(), idle.noteActivity(0))
    }

    @Test fun videoCallAndCaptureTakeTheCameraFromPresence() {
        val turn = CameraTurn()
        assertTrue(turn.presenceMayOpen)
        assertFalse(turn.claim(CameraUser.PRESENCE))
        assertTrue(turn.presenceMayOpen)
        assertTrue(turn.claim(CameraUser.VIDEO_CALL))
        assertFalse(turn.presenceMayOpen)
        assertFalse(turn.claim(CameraUser.PRESENCE))
        assertEquals(CameraUser.VIDEO_CALL, turn.holder)
        turn.release(CameraUser.PRESENCE)
        assertEquals(CameraUser.VIDEO_CALL, turn.holder)
        turn.release(CameraUser.VIDEO_CALL)
        assertTrue(turn.presenceMayOpen)
        assertEquals(CameraUser.NONE, turn.holder)

        assertFalse(turn.claim(CameraUser.CAPTURE))
        assertFalse(turn.presenceMayOpen)
        turn.release(CameraUser.CAPTURE)
        turn.claim(CameraUser.PRESENCE)
        assertTrue(turn.claim(CameraUser.CAPTURE))
        assertFalse(turn.presenceMayOpen)
    }

    @Test fun aRefusedWakeIsLoggedWithoutAudio() {
        assertEquals("wake: refused, no face", DiagFormat.wakeRefused())
        assertFalse(DiagFormat.wakeRefused().any { it.isDigit() })
        assertEquals("wake: refused, no face", DiagFormat.sanitize(DiagFormat.wakeRefused()))
    }

    private fun watch(
        sound: Boolean = false,
        camera: Boolean = false,
        face: Boolean = false,
        empty: Long = 60_000,
        fresh: Long = 2_000,
    ) = PresenceWatch(
        PresenceConfig(
            sound = sound,
            camera = camera,
            faceToWake = face,
            emptyAfterMillis = empty,
            faceFreshMillis = fresh,
        ),
    )

    private fun quiet() = PresenceStep(ScreenWish.UNCHANGED, false)
    private fun here() = PresenceStep(ScreenWish.UNCHANGED, true)
    private fun asleep() = PresenceStep(ScreenWish.SLEEP, false)
    private fun asleepStay() = PresenceStep(ScreenWish.UNCHANGED, false)
    private fun home() = PresenceStep(ScreenWish.HOME, true)
    private fun homeStay() = PresenceStep(ScreenWish.HOME, false)
}
