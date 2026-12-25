package com.portalmuse.core

import kotlin.math.abs
import kotlin.math.sqrt

/**
 * One face already measured on the device. [yawDegrees] is how far it is turned from the screen.
 * The picture it came from is not kept.
 */
data class FaceSight(val confidence: Float, val yawDegrees: Float)

/**
 * Loudness of one microphone buffer. 0 is silence and 32767 is full scale. The samples are not copied
 * and not kept: the next call only sees the buffer it is given.
 */
object AmbientLevel {
    fun rms(samples: ShortArray, count: Int): Int {
        if (count <= 0 || samples.isEmpty()) return 0
        val used = minOf(count, samples.size)
        var sum = 0.0
        for (index in 0 until used) {
            val value = samples[index].toDouble()
            sum += value * value
        }
        return sqrt(sum / used).toInt()
    }
}

/** Whether a measured face is someone there, and whether they are looking at the screen. */
object FaceLook {
    const val MIN_CONFIDENCE = 0.4f

    /** At this yaw the face is still towards the screen. Past it, they are looking away. */
    const val MAX_YAW_DEGREES = 20f

    fun anyone(faces: List<FaceSight>): Boolean = faces.any { it.confidence >= MIN_CONFIDENCE }

    fun facing(faces: List<FaceSight>): Boolean = faces.any { face ->
        face.confidence >= MIN_CONFIDENCE && abs(face.yawDegrees) <= MAX_YAW_DEGREES
    }
}

enum class ScreenWish { UNCHANGED, SLEEP, HOME }

enum class WakeAnswer { ALLOW, REFUSE_NO_FACE }

enum class CameraUser { NONE, PRESENCE, VIDEO_CALL, CAPTURE }

data class PresenceStep(val wish: ScreenWish, val present: Boolean)

/**
 * The owner's choices. Sound, camera and face-to-wake start off. Only these flags are worth storing;
 * present or absent itself stays in memory.
 */
data class PresenceConfig(
    val sound: Boolean = false,
    val camera: Boolean = false,
    val faceToWake: Boolean = false,
    val emptyAfterMillis: Long = DEFAULT_EMPTY_MILLIS,
    /** RMS at or above this counts as someone there. Above a quiet room, below ordinary speech. */
    val soundThreshold: Int = DEFAULT_SOUND_THRESHOLD,
    val faceFreshMillis: Long = DEFAULT_FACE_FRESH_MILLIS,
) {
    init {
        require(emptyAfterMillis > 0)
        require(soundThreshold >= 0)
        require(faceFreshMillis > 0)
    }

    val watchesRoom: Boolean get() = sound || camera

    companion object {
        const val DEFAULT_EMPTY_MINUTES = 10
        const val DEFAULT_EMPTY_MILLIS = DEFAULT_EMPTY_MINUTES * 60_000L
        const val DEFAULT_SOUND_THRESHOLD = 800
        const val DEFAULT_FACE_FRESH_MILLIS = 2_000L
        val EMPTY_MINUTES = listOf(2, 5, 10, 30)
    }
}

/**
 * Who holds the camera. A video call or `camera.capture` takes it from presence, which must close
 * the device before either of those opens it.
 */
class CameraTurn {
    var holder: CameraUser = CameraUser.NONE
        private set

    val presenceMayOpen: Boolean
        get() = holder == CameraUser.NONE || holder == CameraUser.PRESENCE

    /** True when presence was holding the camera and has to release it now. */
    fun claim(user: CameraUser): Boolean {
        require(user != CameraUser.NONE)
        val releasePresence = holder == CameraUser.PRESENCE && user != CameraUser.PRESENCE
        if (user == CameraUser.PRESENCE) {
            if (holder == CameraUser.NONE) holder = CameraUser.PRESENCE
            return false
        }
        holder = user
        return releasePresence
    }

    fun release(user: CameraUser) {
        if (holder == user) holder = CameraUser.NONE
    }
}

/**
 * Present or absent from sound levels and face measurements, plus whether the screen should sleep
 * or come home. A video call or a photo pauses the empty-room clock. Nothing but times and booleans
 * is retained: no samples and no pictures.
 */
class PresenceWatch(config: PresenceConfig) {
    var config: PresenceConfig = config

    private val lock = Any()
    private var armed = false
    private var paused = false
    private var asleep = false
    private var present = false
    private var lastPresentAt = 0L
    private var lastFacingAt = Long.MIN_VALUE

    fun noteLevel(rms: Int, atMillis: Long): PresenceStep = synchronized(lock) {
        if (paused || !config.sound) return snapshot()
        if (rms >= config.soundThreshold) markPresent(atMillis) else observeAbsence(atMillis)
    }

    fun noteFaces(faces: List<FaceSight>, atMillis: Long): PresenceStep = synchronized(lock) {
        if (paused) return snapshot()
        if (config.faceToWake && FaceLook.facing(faces)) lastFacingAt = atMillis
        if (!config.camera) return snapshot()
        if (FaceLook.anyone(faces)) markPresent(atMillis) else observeAbsence(atMillis)
    }

    /** A touch: someone is at the screen, same as a sensor seeing them. */
    fun noteActivity(atMillis: Long): PresenceStep = synchronized(lock) {
        if (paused || !config.watchesRoom) return snapshot()
        markPresent(atMillis)
    }

    fun tick(atMillis: Long): PresenceStep = synchronized(lock) { consider(atMillis) }

    /**
     * While paused the empty-room clock does not move, and late samples are ignored. Leaving the pause
     * starts the wait again. Coming back from sleep goes home: a call or a photo means someone was here.
     */
    fun setPaused(value: Boolean, atMillis: Long): PresenceStep = synchronized(lock) {
        if (!config.watchesRoom) return consider(atMillis)
        if (value == paused) return snapshot()
        paused = value
        if (value || !armed) return snapshot()
        lastPresentAt = atMillis
        if (asleep) {
            asleep = false
            present = true
            return PresenceStep(ScreenWish.HOME, true)
        }
        return snapshot()
    }

    fun wake(atMillis: Long): WakeAnswer = synchronized(lock) {
        if (!config.faceToWake) return WakeAnswer.ALLOW
        val fresh = lastFacingAt != Long.MIN_VALUE && atMillis - lastFacingAt <= config.faceFreshMillis
        if (fresh) WakeAnswer.ALLOW else WakeAnswer.REFUSE_NO_FACE
    }

    private fun markPresent(atMillis: Long): PresenceStep {
        armed = true
        present = true
        lastPresentAt = atMillis
        val wish = if (asleep) ScreenWish.HOME else ScreenWish.UNCHANGED
        asleep = false
        return PresenceStep(wish, true)
    }

    private fun observeAbsence(atMillis: Long): PresenceStep {
        if (!armed) {
            armed = true
            lastPresentAt = atMillis
            present = false
        }
        return consider(atMillis)
    }

    private fun consider(atMillis: Long): PresenceStep {
        if (!config.watchesRoom) {
            val wasAsleep = asleep
            asleep = false
            present = false
            armed = false
            paused = false
            return if (wasAsleep) PresenceStep(ScreenWish.HOME, false) else snapshot()
        }
        if (!armed || paused) return snapshot()
        if (!asleep && atMillis - lastPresentAt >= config.emptyAfterMillis) {
            asleep = true
            present = false
            return PresenceStep(ScreenWish.SLEEP, false)
        }
        return snapshot()
    }

    private fun snapshot() = PresenceStep(ScreenWish.UNCHANGED, present && !asleep)
}
