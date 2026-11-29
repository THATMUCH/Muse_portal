package com.portalmuse.core

/**
 * After a wake-phrase call, open a voice note when the live call heard nothing or never connected.
 * A hang-up, or a request the device carried out itself, keeps the previous behaviour.
 */
fun openVoiceNoteAfterWake(
    wakeCall: Boolean,
    enabled: Boolean,
    unreachable: Boolean,
    end: CallEnd? = null,
    failure: CallFailure? = null,
): Boolean {
    if (!wakeCall || !enabled) return false
    if (unreachable) return true
    if (end == CallEnd.NOTHING_ASKED) return true
    return failure == CallFailure.CONNECTION || failure == CallFailure.NOT_READY
}

/**
 * The live call kept the words said while connecting, and Muse still set that turn aside.
 * Send those words as a voice note instead of asking the person to say them again.
 * A voice call has no captured backlog, so [hadSpeechWhileConnecting] stays false.
 */
fun sendCapturedUtterance(
    wakeCall: Boolean,
    enabled: Boolean,
    hadSpeechWhileConnecting: Boolean,
    suppressed: Boolean,
    end: CallEnd?,
): Boolean {
    if (!wakeCall || !enabled || !hadSpeechWhileConnecting || !suppressed) return false
    return end == CallEnd.NOTHING_ASKED
}
