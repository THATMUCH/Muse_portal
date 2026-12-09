package com.portalmuse.gadget

import com.portalmuse.core.tr
import android.Manifest
import android.app.Activity
import android.content.pm.PackageManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import com.portalmuse.core.AfterTap
import com.portalmuse.core.CallEnd
import com.portalmuse.core.CallEvent
import com.portalmuse.core.CallFailure
import com.portalmuse.core.CallResult
import com.portalmuse.core.CallTurnPolicy
import com.portalmuse.core.DiagFormat
import com.portalmuse.core.SpokenPlace
import com.portalmuse.core.afterTap
import com.portalmuse.core.microphoneIsSending
import com.portalmuse.core.TileExchange
import com.portalmuse.core.capturedAudioDecision
import com.portalmuse.core.openVoiceNoteAfterWake

private const val MICROPHONE_REQUEST = 8
/** Time to read why the call ended, before going back to the home screen. */
private const val AFTER_END_MS = 3_000L
private const val AFTER_FAILURE_MS = 12_000L
private const val SHOWN_LINES = 12
private const val CAPTIONS_TOP_DP = 150
private const val LOST_SHOWN_MS = 2_500L
private const val LOST_SOUND_EVERY_MS = 10_000L
private const val SOUND_HUSH_MS = 350L
/** Below this, too little room is left for the captions. */
private const val CAPTIONS_LAST_DP = 560

/** The call screen: state, duration, what Muse says, "Interrupt" and "Hang up". */
class CallPanel(
    private val activity: Activity,
    root: FrameLayout,
    /** The user touched "Hang up". */
    private val onHangUp: () -> Unit,
    /** A wake call heard nothing or could not connect: the voice note takes over. */
    private val onWakeFailed: () -> Unit = {},
    /** Words already captured while connecting. Not used when the call ended with nothing asked. */
    private val onCaptured: (ByteArray) -> Unit = {},
    private val onVisibility: () -> Unit,
) {
    /** Closes the presence camera before a video call. The call itself sends no picture from the Portal. */
    var onNeedCamera: () -> Unit = {}
    var onFreeCamera: () -> Unit = {}

    private val main = Handler(Looper.getMainLooper())
    private val settings = Settings(activity)
    private var call: MuseCall? = null
    /** A hung-up call that has not released the microphone yet. */
    private var releasing: MuseCall? = null
    private var connectedAt = 0L
    private var speaking = false
    private var wakeCall = false
    private var videoCall = false
    /** The conversation on screen, one entry per turn: never saved or logged. */
    private class Line(val fromUser: Boolean, var text: String, var ignored: Boolean = false)
    private val lines = LinkedHashMap<String, Line>()
    private var museTurns = 0
    private var museOpen: String? = null
    private var exchange = TileExchange()
    private val autoClose = Runnable { close() }
    private val tick = object : Runnable {
        override fun run() {
            val seconds = (SystemClock.elapsedRealtime() - connectedAt) / 1000
            duration.text = "%d:%02d".format(seconds / 60, seconds % 60)
            main.postDelayed(this, 1_000)
        }
    }
    private val name get() = settings.museName ?: "Muse"

    private val avatar = AvatarView(activity)
    private val title = Ui.label(activity, 22f, Ui.MUTED)
    private val duration = Ui.label(activity, 22f, Ui.FAINT)
    private val status = Ui.label(activity, 20f, Ui.MUTED)
    private val words = Ui.label(activity, 28f).apply { setLineSpacing(0f, 1.2f) }
    private val scroll = ScrollView(activity).apply {
        isVerticalFadingEdgeEnabled = true
        setFadingEdgeLength(Ui.dp(activity, 48))
        addView(words)
    }
    private val interrupt = Ui.pill(activity, tr(
        "Interrupt",
        "Interrompre",
    ), Ui.SURFACE).apply { setOnClickListener { cutCallReply() } }
    private val hangUp = Ui.round(activity, R.drawable.ic_hang_up, Ui.DANGER, tr("Hang up", "Raccrocher")).apply {
        setOnClickListener { endRequested() }
    }
    private val again = Ui.round(activity, R.drawable.ic_phone, Ui.CALL, tr(
        "Call again",
        "Rappeler",
    )).apply { setOnClickListener { open() } }
    private val dismiss = Ui.round(activity, R.drawable.ic_close, Ui.SURFACE, tr("Close", "Fermer")).apply {
        setOnClickListener { close() }
    }

    /** In video, the latest lines of the conversation, beside Muse's picture. */
    private val captions = Ui.label(activity, 26f).apply { setLineSpacing(0f, 1.2f) }
    private val captionScroll = ScrollView(activity).apply {
        isVerticalFadingEdgeEnabled = true
        setFadingEdgeLength(Ui.dp(activity, 48))
        addView(captions)
    }
    private val videoCue = CueView(activity)
    private val voiceCue = CueView(activity)
    private var lostSoundAt = 0L
    /** The device has carried out what was asked: nothing that follows means it was not understood. */
    private var doneHere = false
    private val backToListening = Runnable { cue(CueView.State.LISTENING) }
    private val screen = VideoScreen(activity)
    private val videoLabel = Ui.label(activity, 22f, Ui.MUTED)
    /** The video call: Muse's picture, large, the state in a corner, one button to hang up. */
    private val videoLayer = FrameLayout(activity).apply {
        setBackgroundColor(android.graphics.Color.BLACK)
        visibility = View.GONE
        addView(screen, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        addView(
            videoCue,
            FrameLayout.LayoutParams(Ui.dp(activity, 56), Ui.dp(activity, 56), Gravity.TOP or Gravity.START)
                .apply { setMargins(Ui.dp(activity, 56), Ui.dp(activity, 56), 0, 0) },
        )
        addView(
            videoLabel,
            FrameLayout.LayoutParams(Ui.dp(activity, 320), WRAP_CONTENT, Gravity.TOP or Gravity.START)
                .apply { setMargins(Ui.dp(activity, 128), Ui.dp(activity, 56), 0, 0) },
        )
        addView(
            captionScroll,
            // Upright, the captions go to the bottom, under Muse's face.
            if (Ui.narrow(activity)) {
                FrameLayout.LayoutParams(MATCH_PARENT, Ui.dp(activity, 300), Gravity.BOTTOM).apply {
                    setMargins(Ui.dp(activity, 64), 0, Ui.dp(activity, 64), Ui.dp(activity, 152))
                }
            } else {
                FrameLayout.LayoutParams(Ui.dp(activity, 560), MATCH_PARENT, Gravity.TOP or Gravity.START).apply {
                    setMargins(Ui.dp(activity, 64), Ui.dp(activity, CAPTIONS_TOP_DP), 0, Ui.dp(activity, 152))
                }
            },
        )
        addView(
            Ui.round(activity, R.drawable.ic_hang_up, Ui.DANGER, tr("Hang up", "Raccrocher")).apply {
                setOnClickListener { endRequested() }
            },
            FrameLayout.LayoutParams(Ui.dp(activity, 88), Ui.dp(activity, 88), Gravity.BOTTOM or Gravity.START)
                .apply { setMargins(Ui.dp(activity, 64), 0, 0, Ui.dp(activity, 40)) },
        )
    }

    private val panel = FrameLayout(activity).apply {
        setBackgroundColor(Ui.PANEL)
        isClickable = true
        visibility = View.GONE
        val column = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            addView(LinearLayout(activity).apply {
                addView(title)
                addView(duration, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT)
                    .apply { marginStart = Ui.dp(activity, 16) })
            })
            addView(LinearLayout(activity).apply {
                gravity = Gravity.CENTER_VERTICAL
                addView(voiceCue, LinearLayout.LayoutParams(Ui.dp(activity, 56), Ui.dp(activity, 56)))
                addView(status, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT)
                    .apply { marginStart = Ui.dp(activity, 12) })
            }, Ui.spaced(activity, top = 8))
            addView(scroll, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f).apply { topMargin = Ui.dp(activity, 20) })
            addView(Ui.actions(activity, interrupt, again, hangUp), Ui.spaced(activity, top = 20))
        }
        addView(Ui.stage(activity, avatar, column, dismiss), FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        addView(videoLayer, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
    }

    init {
        root.addView(panel, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        // A tap on the words, the picture or the empty screen. Buttons keep their own click.
        val cut = { cutCallReply() }
        panel.onScreenTap(cut)
        scroll.onScreenTap(cut)
        captionScroll.onScreenTap(cut)
    }

    val isOpen get() = panel.visibility == View.VISIBLE

    val holdsAudio get() = releasing != null

    fun reloadAvatar() = avatar.reload()

    /** Opens the screen and calls. [wakeMic]: opened by voice, the microphone is already capturing. */
    fun open(wakeMic: WakeMic? = null, video: Boolean = settings.videoCalls) {
        val takeCamera = video && call == null
        if (takeCamera) onNeedCamera()
        wakeCall = wakeMic != null
        main.removeCallbacks(autoClose)
        panel.visibility = View.VISIBLE
        onVisibility()
        avatar.state = AvatarView.State.WORKING
        avatar.active = true
        title.text = name
        words.text = ""
        captions.text = ""
        duration.text = ""
        lines.clear()
        doneHere = false
        speaking = false
        videoCue.sending = false
        voiceCue.sending = false
        videoCue.state = CueView.State.IDLE
        voiceCue.state = CueView.State.IDLE
        museOpen = null
        exchange = TileExchange()
        if (activity.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            wakeMic?.close()
            if (takeCamera) onFreeCamera()
            Trace.error(DiagFormat.microphone(false))
            stopped(tr(
                "Allow the microphone to make calls.",
                "Autorisation du micro nécessaire pour appeler.",
            ), AFTER_FAILURE_MS)
            activity.requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), MICROPHONE_REQUEST)
            return
        }
        if (call != null) {
            wakeMic?.close()
            if (takeCamera) onFreeCamera()
            return
        }
        Trace.info(DiagFormat.microphone(true))
        videoCall = video
        status.text = if (wakeCall) tr("I'm listening, go ahead…", "Je vous écoute, parlez…") else "Connexion…"
        show(interrupt = false, inCall = true)
        showVideo(video)
        lateinit var started: MuseCall
        started = MuseCall(
            activity.applicationContext,
            wakeMic = wakeMic,
            video = screen.takeIf { video },
            onEvent = { event -> main.post { if (call === started) received(event) } },
            onEnd = { outcome ->
                val spoken = started.capturedUtterance
                val suppressed = started.inputSuppressed
                main.post {
                    if (call === started) {
                        call = null
                        ended(outcome, spoken, suppressed)
                    } else if (releasing === started) {
                        releasing = null
                        onVisibility()
                    }
                }
            },
        )
        call = started
        started.start()
    }

    fun onPermissionResult(requestCode: Int, granted: Boolean) {
        if (requestCode == MICROPHONE_REQUEST && granted && isOpen) open()
    }

    /** Hangs up if there is a call, then closes. */
    fun close() {
        val releaseCamera = videoCall
        call?.let {
            releasing = it
            call = null
            it.hangUp()
        }
        main.removeCallbacks(autoClose)
        main.removeCallbacks(tick)
        main.removeCallbacks(backToListening)
        speaking = false
        videoCue.sending = false
        voiceCue.sending = false
        videoCue.state = CueView.State.IDLE
        voiceCue.state = CueView.State.IDLE
        showVideo(false)
        panel.visibility = View.GONE
        avatar.active = false
        if (releaseCamera) onFreeCamera()
        videoCall = false
        onVisibility()
    }

    /** Back to the home screen at once; the end of the call carries on in the background. */
    private fun endRequested() {
        close()
        onHangUp()
    }

    private fun showVideo(shown: Boolean) {
        videoLayer.visibility = if (shown) View.VISIBLE else View.GONE
        videoLabel.text = if (wakeCall) tr(
            "$name\nI'm listening, go ahead…",
            "$name\nJe vous écoute, parlez…",
        ) else "$name\nConnexion…"
        if (shown) screen.start() else screen.stop()
        // The avatar has no reason to play behind the video.
        if (shown) avatar.active = false
    }

    private fun show(interrupt: Boolean, inCall: Boolean) {
        this.interrupt.visibility = if (interrupt) View.VISIBLE else View.GONE
        hangUp.visibility = if (inCall) View.VISIBLE else View.GONE
        again.visibility = if (inCall) View.GONE else View.VISIBLE
        dismiss.visibility = if (inCall) View.GONE else View.VISIBLE
    }

    /** In video, there is no button to interrupt. */
    private fun receivedVideo(event: CallEvent) {
        when (event) {
            CallEvent.Connected -> {
                connectedAt = SystemClock.elapsedRealtime()
                videoLabel.text = if (call?.silentSpeaker == true) tr(
                    "$name\nThe volume is at zero",
                    "$name\nLe volume est à zéro",
                ) else tr("$name\nYour turn", "$name\nÀ vous")
            }
            is CallEvent.Speaking -> videoLabel.text = if (event.speaking) tr(
                "$name\nyour microphone is muted",
                "$name\nvotre micro est coupé",
            ) else tr("$name\nYour turn", "$name\nÀ vous")
            is CallEvent.Words -> museSays(event)
            is CallEvent.Heard -> userSays(event)
            is CallEvent.Ignored -> {
                if (event.announce) videoLabel.text = tr("$name\nI did not catch that", "$name\nJe n'ai pas compris")
                ignored(event)
            }
            is CallEvent.Local -> Unit
        }
    }

    private fun cue(state: CueView.State) {
        main.removeCallbacks(backToListening)
        val view = if (videoCall) videoCue else voiceCue
        val sending = microphoneIsSending(state.toCue())
        view.sending = sending
        view.state = state
        view.contentDescription = describeCue(state, sending)
        if (state == CueView.State.LOST) main.postDelayed(backToListening, LOST_SHOWN_MS)
    }

    /**
     * A tap while Muse is speaking. A screen-opened call listens again. A wake call is one-shot and ends,
     * so the tap does not leave a conversation open.
     */
    private fun cutCallReply() {
        if (!speaking || call == null) return
        when (afterTap(SpokenPlace.CALL, oneShot = wakeCall)) {
            AfterTap.LISTEN -> {
                Trace.note("call: reply cut on screen, listening again")
                call?.interrupt()
            }
            AfterTap.HANG_UP -> {
                Trace.note("call: reply cut on screen, one-shot call ends")
                call?.interrupt()
                endRequested()
            }
            AfterTap.CONTINUE -> Unit
        }
    }

    /** What the drawing and the sounds say about each step of a call. */
    private fun follow(event: CallEvent) {
        when (event) {
            CallEvent.Connected -> {
                cue(CueView.State.LISTENING)
                if (videoCall) announceTurn()
            }
            is CallEvent.Heard -> cue(if (event.final) CueView.State.THINKING else CueView.State.HEARING)
            is CallEvent.Speaking -> {
                cue(if (event.speaking) CueView.State.SPEAKING else CueView.State.LISTENING)
                if (!event.speaking) sound(Chime::yourTurn)
            }
            is CallEvent.Ignored -> if (event.announce) {
                cue(CueView.State.LOST)
                // Not again and again: a noisy room is often not understood.
                val now = SystemClock.elapsedRealtime()
                if (now - lostSoundAt >= LOST_SOUND_EVERY_MS) {
                    lostSoundAt = now
                    sound(Chime::lost)
                }
            }
            else -> Unit
        }
    }

    /**
     * "Your turn" as a sound, not only the words on screen. A wake call must not hush the microphone:
     * hush would replace the backlog, which is the question, with silence. The cue itself is marked and
     * not sent. A call opened by tapping has no backlog, so the microphone is hushed as for the other cues.
     */
    private fun announceTurn() {
        if (!settings.callSounds) return
        if (wakeCall) call?.noteTurnCue() else call?.hush(SOUND_HUSH_MS)
        Chime.yourTurn()
    }

    private fun sound(play: () -> Unit) {
        if (!videoCall || !settings.callSounds) return
        call?.hush(SOUND_HUSH_MS)
        play()
    }

    private fun museSays(event: CallEvent.Words) {
        val key = museOpen ?: "muse-${++museTurns}".also { museOpen = it }
        val line = lines.getOrPut(key) { Line(false, "") }
        if (event.final) {
            line.text = event.text.trim()
            museOpen = null
        } else {
            line.text += event.text
        }
        render()
    }

    private fun userSays(event: CallEvent.Heard) {
        val line = lines.getOrPut("user-${event.item}") { Line(true, "") }
        line.text = if (event.final) event.text.trim() else line.text + event.text
        render()
    }

    private fun ignored(event: CallEvent.Ignored) {
        lines["user-${event.item}"]?.ignored = true
        render()
    }

    /**
     * How far down the tiles reach on the left, 0 without them: the captions move below, or give way when little
     * room is left.
     */
    var tilesBottom = 0
        set(value) {
            if (value > 0 && field != value) call?.keepOpen()
            field = value
            if (Ui.narrow(activity)) return
            val top = maxOf(CAPTIONS_TOP_DP, value + 12)
            val margins = captionScroll.layoutParams as FrameLayout.LayoutParams
            margins.topMargin = Ui.dp(activity, top)
            captionScroll.layoutParams = margins
            captionScroll.visibility = if (top > CAPTIONS_LAST_DP) View.INVISIBLE else View.VISIBLE
        }

    private fun received(event: CallEvent) {
        if (event is CallEvent.Speaking) speaking = event.speaking
        if (event is CallEvent.Local) {
            // The Muse then drops the sentence, as it is not its to answer.
            doneHere = true
            cue(CueView.State.IDLE)
            videoLabel.text = tr("$name\nDone", "$name\nC'est fait")
            status.text = tr("Done", "C'est fait")
            exchange.accept(event)
            return
        }
        if (doneHere) {
            // Only the words go on being written.
            if (event is CallEvent.Heard) userSays(event)
            return
        }
        follow(event)
        val request = exchange.accept(event)
        if (request != null && settings.callTiles && settings.screenAllowed) {
            // The tiles take a few seconds to come.
            call?.keepOpen()
            TileRequests.ask(activity, request)
        }
        if (videoCall) return receivedVideo(event)
        when (event) {
            CallEvent.Connected -> {
                connectedAt = SystemClock.elapsedRealtime()
                main.removeCallbacks(tick)
                tick.run()
                listening()
            }
            is CallEvent.Speaking -> {
                speaking = event.speaking
                avatar.state = if (speaking) AvatarView.State.SPEAKING else AvatarView.State.IDLE
                if (speaking) {
                    status.text = if (call?.silentSpeaker == true) {
                        tr("The Portal's volume is at zero", "Le volume du Portal est à zéro")
                    } else {
                        tr("$name is speaking · your microphone is muted", "$name parle · votre micro est coupé")
                    }
                    show(interrupt = true, inCall = true)
                } else {
                    listening()
                }
            }
            is CallEvent.Words -> museSays(event)
            is CallEvent.Heard -> {
                // The sentence is complete: Muse is preparing its answer.
                if (event.final) avatar.state = AvatarView.State.WORKING
                userSays(event)
            }
            // Already carried out; the call is ending.
            is CallEvent.Local -> Unit
            is CallEvent.Ignored -> {
                if (event.announce) {
                    avatar.state = AvatarView.State.IDLE
                    status.text = tr("Not taken as addressed to $name", "Phrase non prise comme adressée à $name")
                }
                ignored(event)
            }
        }
    }

    private fun render() {
        val text = Ui.dialogue(
            lines.values.toList().takeLast(SHOWN_LINES).map { Ui.Line(it.fromUser, it.text, it.ignored) },
        )
        val (label, view) = if (videoCall) captions to captionScroll else words to scroll
        label.text = text
        view.post { view.fullScroll(View.FOCUS_DOWN) }
    }

    private fun listening() {
        avatar.state = AvatarView.State.IDLE
        status.text = tr("Your turn", "À vous")
        show(interrupt = false, inCall = true)
    }

    private fun ended(outcome: MuseCall.Outcome, utterance: ByteArray? = null, suppressed: Boolean = false) {
        val result = (outcome as? MuseCall.Outcome.Finished)?.result
        val end = (result as? CallResult.Ended)?.end
        val failure = (result as? CallResult.Failed)?.failure
        val captured = utterance?.takeIf { it.isNotEmpty() }
        val audio = capturedAudioDecision(
            wakeCall, settings.voiceNoteFallback, hadSpeechWhileConnecting = captured != null, suppressed, end,
        )
        audio.skipReason?.let { Trace.info(it) }
        // Open the voice note before closing the call. Closing first leaves both panels shut, and the wake
        // word starts in that gap: it can hear the reply and the next call then stops the playback.
        if (captured != null && audio.upload) {
            onCaptured(captured)
            close()
            return
        }
        if (openVoiceNoteAfterWake(
            wakeCall, settings.voiceNoteFallback, outcome is MuseCall.Outcome.Unreachable, end, failure,
        )) {
            onWakeFailed()
            close()
            return
        }
        // Hung up, woken without a request, noise, or something the device did itself: nothing to read.
        if (end == CallEnd.HUNG_UP || end == CallEnd.NOTHING_ASKED || end == CallEnd.NOT_CAUGHT ||
            end == CallEnd.DONE_HERE
        ) return close()
        if (videoCall && end == null) {
            val http = (result as? CallResult.Failed)?.status
                ?: (outcome as? MuseCall.Outcome.Unreachable)?.status
            Trace.note(CallTurnPolicy.videoFallbackLog(wakeCall, http))
            // A wake-opened call stays one request. Only a call opened from the screen continues by voice.
            if (CallTurnPolicy.continueByVoice(wakeCall)) {
                showVideo(false)
                open(video = false)
                status.text = tr(
                    "Video unavailable, voice call…",
                    "Vidéo indisponible, appel vocal…",
                )
                return
            }
        }
        stopped(describe(outcome), if (end != null) AFTER_END_MS else AFTER_FAILURE_MS)
    }

    private fun stopped(message: String, closeAfterMillis: Long) {
        main.removeCallbacks(backToListening)
        speaking = false
        videoCue.sending = false
        voiceCue.sending = false
        videoCue.state = CueView.State.IDLE
        voiceCue.state = CueView.State.IDLE
        if (videoLayer.visibility == View.VISIBLE) {
            showVideo(false)
            avatar.active = true
        }
        avatar.state = AvatarView.State.IDLE
        main.removeCallbacks(tick)
        status.text = message
        show(interrupt = false, inCall = false)
        main.removeCallbacks(autoClose)
        main.postDelayed(autoClose, closeAfterMillis)
    }

    private fun describe(outcome: MuseCall.Outcome): String = when (outcome) {
        MuseCall.Outcome.NoAudio -> tr(
            "The microphone or speaker is unavailable.",
            "Le micro ou le haut-parleur est indisponible.",
        )
        is MuseCall.Outcome.Unreachable ->
            if (outcome.status == null) tr("Voice connection failed.", "Connexion vocale impossible.") else tr(
                "Voice connection refused (HTTP ${outcome.status}).",
                "Connexion vocale refusée (HTTP ${outcome.status}).",
            )
        is MuseCall.Outcome.Finished -> when (val result = outcome.result) {
            is CallResult.Ended -> when (result.end) {
                CallEnd.HUNG_UP -> tr("Call ended.", "Appel terminé.")
                CallEnd.REMOTE_END, CallEnd.REMOTE_STOP -> tr("$name hung up.", "$name a raccroché.")
                CallEnd.IDLE -> tr(
                    "Call ended after 30 seconds of silence.",
                    "Appel terminé après 30 secondes sans échange.",
                )
                CallEnd.TOO_LONG -> if (wakeCall) tr(
                    "Call ended: 2 minutes at most.",
                    "Appel terminé : 2 minutes au maximum.",
                ) else tr("Call ended: 5 minutes at most.", "Appel terminé : 5 minutes au maximum.")
                CallEnd.NOT_CAUGHT -> tr(
                    "Call ended: the room was not understood.",
                    "Appel terminé : la pièce n'a pas été comprise.",
                )
                CallEnd.GOODBYE -> tr("Goodbye.", "Au revoir.")
                CallEnd.DONE_HERE -> tr("Done.", "C'est fait.")
                CallEnd.NOTHING_ASKED -> tr(
                    "No request heard: call ended.",
                    "Aucune demande entendue : appel terminé.",
                )
            }
            is CallResult.Failed -> when (result.failure) {
                CallFailure.REFUSED -> tr(
                    "The server refuses calls from this gadget (HTTP ${result.status}).",
                    "Le serveur refuse l'appel depuis ce gadget (HTTP ${result.status}).",
                )
                CallFailure.NOT_READY -> tr("The call did not start in time.", "L'appel n'a pas démarré à temps.")
                CallFailure.PROTOCOL -> tr("Unexpected answer from the server.", "Réponse inattendue du serveur.")
                CallFailure.CONNECTION -> tr("Connection lost.", "Connexion perdue.")
            }
        }
    }
}
