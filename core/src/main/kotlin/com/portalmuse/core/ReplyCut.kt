package com.portalmuse.core

/**
 * A tap must silence a reply inside [REPLY_CUT_BUDGET_MS]. Playback checks the stop flag every
 * [REPLY_CUT_NOTICE_MS], which leaves room for the player to release.
 */
const val REPLY_CUT_BUDGET_MS = 300L
const val REPLY_CUT_NOTICE_MS = 50L

/**
 * Self-triggers per hour at or above this keep the wake word off while a reply plays.
 * The Portal has no echo cancellation, so the speaker can retrigger the microphone.
 */
const val WAKE_DURING_REPLY_MAX_PER_HOUR = 1.0

/** Voice-note level meter, 0 to 1 (root mean square / 4000). About the speech floor at 0.1. */
const val VOICE_NOTE_HEARING = 0.1f

/** Where the reply the person wants to cut is playing. */
enum class SpokenPlace {
    /** A live call. A one-shot wake call is not turned into a conversation that stays open. */
    CALL,
    /** A reply read aloud in the written conversation. The screen stays. */
    CONVERSATION,
}

/** What follows the silence, besides the sound stopping. */
enum class AfterTap {
    /** The call stays, and the microphone opens again. */
    LISTEN,
    /** A one-shot wake call ends. It is not kept open for another turn. */
    HANG_UP,
    /** The oral conversation stays on screen, ready for another turn. */
    CONTINUE,
}

/**
 * A tap cuts the reply that is playing.
 * A call opened from the screen goes back to listening. A wake call is one-shot: it ends, rather than
 * becoming a conversation that continues. An oral conversation always stays.
 */
fun afterTap(place: SpokenPlace, oneShot: Boolean): AfterTap = when (place) {
    SpokenPlace.CONVERSATION -> AfterTap.CONTINUE
    SpokenPlace.CALL -> if (oneShot) AfterTap.HANG_UP else AfterTap.LISTEN
}

/** The same steps the call drawing already shows. */
enum class TurnCue { IDLE, LISTENING, HEARING, THINKING, SPEAKING, LOST }

/**
 * True while microphone frames are handed to Muse.
 * Half duplex: the microphone is gated for the whole time Muse is speaking, because this device does not
 * cancel echo. Listening, hearing, thinking and "not understood" still send. Idle sends nothing.
 */
fun microphoneIsSending(cue: TurnCue): Boolean = when (cue) {
    TurnCue.LISTENING, TurnCue.HEARING, TurnCue.THINKING, TurnCue.LOST -> true
    TurnCue.IDLE, TurnCue.SPEAKING -> false
}

/**
 * The wake word during a reply stays off until a device counts self-triggers.
 * No measurement, or a rate at or above [WAKE_DURING_REPLY_MAX_PER_HOUR], keeps it off.
 */
fun wakeDuringReply(selfTriggersPerHour: Double?): Boolean {
    val rate = selfTriggersPerHour ?: return false
    if (rate.isNaN() || rate < 0.0) return false
    return rate < WAKE_DURING_REPLY_MAX_PER_HOUR
}

/** A voice note is still on the device. A high meter means a voice is heard, not that audio has left. */
fun voiceNoteHearing(level: Float): Boolean = level >= VOICE_NOTE_HEARING
