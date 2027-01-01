package com.portalmuse.core

/**
 * After a wake-phrase call, open a fresh voice note when the live call heard nothing or never connected.
 * That is a new recording. Audio already captured while connecting is not uploaded from here.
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
 * What to do with audio captured while a wake call was connecting.
 * [upload] is false: that buffer is not sent. When the call ended [CallEnd.NOTHING_ASKED] and there
 * was speech, [skipReason] says why (the server suppressed the input, or accepted no transcription).
 * The reason is safe to log.
 */
data class CapturedAudioDecision(val upload: Boolean, val skipReason: String?)

/**
 * A voice call has no captured backlog, so [hadSpeechWhileConnecting] stays false and there is nothing to skip.
 */
fun capturedAudioDecision(
    wakeCall: Boolean,
    enabled: Boolean,
    hadSpeechWhileConnecting: Boolean,
    suppressed: Boolean,
    end: CallEnd?,
): CapturedAudioDecision {
    if (wakeCall && enabled && hadSpeechWhileConnecting && end == CallEnd.NOTHING_ASKED) {
        val why = if (suppressed) {
            "server suppressed input, no accepted transcription"
        } else {
            "no accepted transcription"
        }
        return CapturedAudioDecision(
            upload = false,
            skipReason = "voice note: skipped captured audio, call ended NOTHING_ASKED ($why)",
        )
    }
    return CapturedAudioDecision(upload = false, skipReason = null)
}
