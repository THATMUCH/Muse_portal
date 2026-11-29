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
