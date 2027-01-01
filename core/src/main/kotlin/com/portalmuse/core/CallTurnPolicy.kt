package com.portalmuse.core

import org.json.JSONArray
import org.json.JSONObject

/**
 * What a speech turn does to a call's idle clock. Background noise must not keep the call open, and a
 * wake-opened call must not become a continuous voice conversation.
 *
 * The clock moves only on [commit]: Muse actually answered, or the screen asked to stay open. A turn Muse
 * sets aside restores the clock from before that turn. Callers keep their own copy of [activityAt] for the
 * hang-up check; this object is the decision.
 */
class CallTurnPolicy(
    private val hangUpAfter: Int = IGNORED_HANG_UP,
    private val sustainedMillis: Long = SUSTAINED_VOICE_MS,
    private val speechHoldMillis: Long = SPEECH_HOLD_MS,
) {
    private var activity = 0L
    private var anchor = 0L
    private var consecutive = 0
    private var loudMillis = 0L
    private var turnOpen = false
    private var holdUntil = 0L
    /** One noise burst may bridge a sentence. The next one does not, until a real exchange. */
    private var heldOnce = false
    private var hangUp = false

    /** The call is up. [now] is the idle anchor. */
    fun start(now: Long) = synchronized(this) {
        activity = now
        anchor = now
    }

    fun activityAt(): Long = synchronized(this) { activity }

    fun shouldHangUp(): Boolean = synchronized(this) { hangUp }

    /**
     * The server noticed sound. This does not move the idle clock. The first open turn of a quiet stretch
     * may hold the hang-up briefly so a real sentence is not cut off; a run of noise does not refresh it.
     */
    fun speechStarted(now: Long) {
        synchronized(this) {
            if (hangUp) return
            // A previous turn that was answered keeps its clock and clears the ignored run.
            if (turnOpen && activity != anchor) {
                consecutive = 0
                heldOnce = false
                holdUntil = 0L
            }
            anchor = activity
            loudMillis = 0L
            turnOpen = true
            if (!heldOnce) {
                holdUntil = now + speechHoldMillis
                heldOnce = true
            }
        }
    }

    /** [millis] of microphone audio at or above the audible level, during the open turn. */
    fun loud(millis: Long) = synchronized(this) {
        if (turnOpen && millis > 0L) loudMillis += millis
    }

    /** True while the single speech hold is still in force. */
    fun holding(now: Long): Boolean = synchronized(this) { !hangUp && now < holdUntil }

    /**
     * Muse answered, or something on screen should keep the call. Clears the ignored run. Does nothing once
     * the call has already decided to hang up.
     */
    fun commit(now: Long): Long {
        return synchronized(this) {
            if (hangUp) return activity
            activity = now
            // While a turn is open the movement is provisional: a following suppress restores [anchor].
            if (!turnOpen) {
                anchor = now
                consecutive = 0
                heldOnce = false
                holdUntil = 0L
            }
            activity
        }
    }

    /**
     * Muse set this turn aside (`hatch.voice.input_suppressed`). The idle clock goes back to where it was
     * before the turn. [IgnoredDecision.announce] is set only after sustained voice.
     */
    fun suppressed(): IgnoredDecision = synchronized(this) {
        turnOpen = false
        holdUntil = 0L
        val announce = loudMillis >= sustainedMillis
        loudMillis = 0L
        activity = anchor
        consecutive += 1
        val count = consecutive
        if (consecutive >= hangUpAfter) hangUp = true
        IgnoredDecision(announce, hangUp, count, activity)
    }

    data class IgnoredDecision(
        val announce: Boolean,
        val hangUp: Boolean,
        val consecutive: Int,
        val activityAt: Long,
    )

    companion object {
        /** Consecutive turns Muse sets aside, then the call hangs up. */
        const val IGNORED_HANG_UP = 3
        /** Loud microphone audio required before saying the request was not understood. Matches the call's 500 ms window. */
        const val SUSTAINED_VOICE_MS = 500L
        /** How long one speech start may postpone the hang-up. Later noise in the same stretch does not add to it. */
        const val SPEECH_HOLD_MS = 4_000L
        /** A wake-opened call is one request, not a conversation that can sit open for five minutes. */
        const val WAKE_CAP_MS = 120_000L
        const val CONVERSATION_CAP_MS = 300_000L

        fun capMillis(oneShot: Boolean): Long = if (oneShot) WAKE_CAP_MS else CONVERSATION_CAP_MS

        /** A failed video setup may continue by voice only when the person opened the call from the screen. */
        fun continueByVoice(oneShot: Boolean): Boolean = !oneShot

        fun openedLog(oneShot: Boolean, video: Boolean): String {
            val kind = if (oneShot) "one-shot wake call" else "continuous call opened from the screen"
            val media = if (video) "video" else "voice"
            return "mode: $kind, $media, cap ${capMillis(oneShot) / 1000}s"
        }

        /** [status] is the HTTP status of the failure, when there is one. No response body. */
        fun videoFallbackLog(oneShot: Boolean, status: Int?): String {
            val http = status?.let { " HTTP $it" }.orEmpty()
            return if (oneShot) {
                "mode: video setup failed$http; wake call stays a one-shot call and does not become a voice conversation"
            } else {
                "mode: video setup failed$http; continuing by voice because the call was opened from the screen"
            }
        }

        private val FIELD = Regex("[A-Za-z0-9_.-]{1,40}")
        private val CODE = Regex("[A-Za-z0-9_.-]{1,40}")
        private val CODE_KEYS = setOf("reason", "code", "classification", "category", "source")

        /**
         * Field names and value kinds of an `input_suppressed` event. Reason-like codes are included.
         * Free text is not.
         */
        fun describeSuppressed(event: JSONObject): String {
            val parts = ArrayList<String>()
            appendFields(event, "", parts, 0)
            return if (parts.isEmpty()) "no fields" else parts.joinToString(", ")
        }

        private fun appendFields(event: JSONObject, prefix: String, parts: MutableList<String>, depth: Int) {
            val keys = event.keys()
            while (keys.hasNext() && parts.size < 24) {
                val key = keys.next()
                if (key == "type" || key == "event_id" || key == "item_id") continue
                if (!FIELD.matches(key)) continue
                val name = prefix + key
                when (val value = event.opt(key)) {
                    null, JSONObject.NULL -> parts.add("$name:null")
                    is String -> {
                        if (key in CODE_KEYS && CODE.matches(value)) parts.add("$name=$value")
                        else parts.add("$name:string")
                    }
                    is Number -> parts.add("$name:number")
                    is Boolean -> parts.add("$name:boolean")
                    is JSONArray -> parts.add("$name:array")
                    is JSONObject -> {
                        parts.add("$name:object")
                        if (depth < 2) appendFields(value, "$name.", parts, depth + 1)
                    }
                    else -> parts.add("$name:other")
                }
            }
        }
    }
}
