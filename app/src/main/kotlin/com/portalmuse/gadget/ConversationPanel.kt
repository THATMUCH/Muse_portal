package com.portalmuse.gadget

import com.portalmuse.core.tr
import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.text.TextUtils
import android.util.Log
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import com.portalmuse.core.ChatFailure
import com.portalmuse.core.ChatProgress
import com.portalmuse.core.ChatResult
import com.portalmuse.core.DiagFormat
import com.portalmuse.core.History
import com.portalmuse.core.MuseChat
import com.portalmuse.core.Wav
import com.portalmuse.core.voiceNoteHearing
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.concurrent.thread

private const val TAG = "PortalMuse"
private const val MICROPHONE_REQUEST = 7
private const val AUTO_CLOSE_MS = 120_000L

/**
 * The written conversation with your Muse: it opens from a home button, shows the reply, and lets you answer by
 * voice or keyboard. The microphone is only used between the tap and the send. It also holds the home screen's
 * call button.
 */
class ConversationPanel(
    private val activity: Activity,
    private val root: FrameLayout,
    private val onCall: () -> Unit,
    /** "More": the rest of the home screen. */
    private val onMore: () -> Unit,
    /** The spoken reply started or stopped, or the voice note took or freed the microphone. */
    private val onAudio: () -> Unit = {},
    private val onVisibility: () -> Unit,
) {
    private val main = Handler(Looper.getMainLooper())
    private val settings = Settings(activity)
    private val autoClose = Runnable { close("auto close") }
    private var recorder: VoiceRecorder? = null
    private val voice = SpeechPlayer(activity.getSystemService(AudioManager::class.java))

    /** A reply is being read aloud. The wake word and the feed must not cut it off. */
    val isReadingAloud get() = voice.isActive()
    /** The user stopped the reading aloud of the current request. */
    private var hushed = false
    /** Set before the recorder exists, so the short listener releases the microphone first. */
    private var claimingMic = false

    /** A reply is being read aloud. */
    var readingAloud = false
        private set

    /** A voice note is being recorded, or is about to be. */
    val holdsMicrophone get() = claimingMic || recorder != null
    private var waiting = false

    /** The call button gets out of the way under the keyboard, which would let it show through. */
    var keyboardShown = false
        set(value) {
            if (field != value) {
                field = value
                refresh()
            }
        }

    /** Changes with each request: late answers to an abandoned request are ignored. */
    @Volatile private var turn = 0

    private val name get() = settings.museName ?: "Muse"

    private val more = Ui.round(activity, R.drawable.ic_more, Ui.SURFACE, tr(
        "More",
        "Plus",
    )).apply { setOnClickListener { onMore() } }

    /** The two home buttons: "More", discreet, then call. */
    private val floating = LinearLayout(activity).apply {
        gravity = Gravity.CENTER_VERTICAL
        addView(more, LinearLayout.LayoutParams(dp(72), dp(72)).apply { marginEnd = dp(16) })
        addView(
            Ui.round(activity, R.drawable.ic_phone, Ui.CALL, tr(
                "Call",
                "Appeler",
            )).apply { setOnClickListener { onCall() } },
            LinearLayout.LayoutParams(dp(88), dp(88)),
        )
        layoutParams = FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.BOTTOM or Gravity.END).apply {
            marginEnd = dp(48)
            bottomMargin = dp(40)
        }
    }

    /** Another panel (the call) covers the screen. */
    var covered = false
        set(value) {
            field = value
            refresh()
        }

    private val avatar = AvatarView(activity)
    private val title = Ui.label(activity, 22f, Ui.MUTED)
    /** What a home button sent: you can see what goes out in your name. */
    private val asked = Ui.label(activity, 22f, Ui.MUTED).apply {
        maxLines = 5
        ellipsize = TextUtils.TruncateAt.END
        visibility = View.GONE
    }
    private val status = Ui.label(activity, 20f, Ui.MUTED)
    private val cue = CueView(activity).apply { visibility = View.GONE }
    private val level = ProgressBar(activity, null, android.R.attr.progressBarStyleHorizontal).apply {
        max = 100
        progressTintList = ColorStateList.valueOf(Color.WHITE)
        progressBackgroundTintList = ColorStateList.valueOf(Ui.SURFACE)
    }
    private val reply = Ui.label(activity, 28f).apply { setLineSpacing(0f, 1.2f) }
    private val scroll = ScrollView(activity).apply {
        isVerticalFadingEdgeEnabled = true
        setFadingEdgeLength(Ui.dp(activity, 32))
        addView(reply)
    }
    private val talk = Ui.round(activity, R.drawable.ic_mic, Ui.SURFACE, tr("Talk", "Parler")).apply {
        setOnClickListener { talkOrSend() }
    }
    private val write = Ui.round(activity, R.drawable.ic_keyboard, Ui.SURFACE, tr("Type", "Écrire")).apply {
        setOnClickListener { writeMessage() }
    }
    /** Spelled out: a crossed-out icon suggested that the sound was muted. */
    private val hush = Ui.pill(activity, tr("Stop reading", "Arrêter la lecture"), Ui.SURFACE).apply {
        visibility = View.GONE
        setOnClickListener { stopReading("stop reading pressed") }
    }
    private val dismiss = Ui.round(activity, R.drawable.ic_close, Ui.SURFACE, tr("Close", "Fermer")).apply {
        setOnClickListener { close("dismiss") }
    }

    private val panel: FrameLayout = FrameLayout(activity).apply {
        setBackgroundColor(Ui.PANEL)
        // The panel catches touches: the page behind receives nothing.
        isClickable = true
        visibility = View.GONE
        val column = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            addView(title)
            addView(asked, Ui.spaced(activity, top = 20))
            addView(LinearLayout(activity).apply {
                gravity = Gravity.CENTER_VERTICAL
                addView(cue, LinearLayout.LayoutParams(dp(56), dp(56)))
                addView(status, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply {
                    marginStart = dp(12)
                })
            }, Ui.spaced(activity, top = 12))
            addView(level, Ui.spaced(activity, top = 16, height = dp(4)))
            addView(scroll, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f).apply { topMargin = dp(16) })
            addView(Ui.actions(activity, hush, write, talk), Ui.spaced(activity, top = 20))
        }
        addView(Ui.stage(activity, avatar, column, dismiss), FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
    }

    private fun dp(value: Int) = Ui.dp(activity, value)

    init {
        voice.onActive = ::speechChanged
        root.addView(floating)
        root.addView(panel, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        // Anywhere on the reply, including the text. Buttons keep their own click.
        val cut = { cutSpokenReply("screen tap") }
        panel.onScreenTap(cut)
        scroll.onScreenTap(cut)
        refresh()
    }

    val isOpen get() = panel.visibility == View.VISIBLE

    /** A wake call heard nothing or could not connect. Same path as a typed message. */
    fun listenFromWake() {
        if (voice.isActive()) {
            Log.i(TAG, "voice note: reply still playing, microphone not opened")
            return
        }
        Log.i(TAG, "voice note: opened after the call")
        if (!isOpen) show()
        startListening()
    }

    /**
     * The words already captured while the call connected. Same upload as a voice note recorded now.
     * The sound is not logged.
     */
    fun sendCaptured(pcm: ByteArray) {
        Log.i(TAG, "voice note: sending what was said while connecting")
        if (!isOpen) show()
        val wav = Wav.encode(pcm, 16_000)
        val duration = pcm.size * 1000L / (16_000 * 2)
        Trace.info(DiagFormat.voiceUpload(wav.size, duration))
        send { chat, progress, cancelled ->
            chat.sendVoice(wav, progress, cancelled, settings.spokenReplies)
        }
    }

    fun reloadAvatar() = avatar.reload()

    /** The call button only appears once the Portal is paired and the panels are closed. */
    fun refresh() {
        // Nothing to offer: no button.
        val anything = settings.screenAllowed || settings.historyShown || settings.cameraAllowed
        more.visibility = if (anything) View.VISIBLE else View.GONE
        val shown = !isOpen && !covered && !keyboardShown && SecretStore(activity).pairing != null
        floating.visibility = if (shown) View.VISIBLE else View.GONE
    }

    /** A home button: sends its message and shows the reply, without opening the microphone. */
    fun sendShortcut(message: String) {
        if (isOpen || covered) return
        show()
        asked.text = tr("“$message”", "« $message »")
        asked.visibility = View.VISIBLE
        send { chat, progress, cancelled -> chat.sendText(message, progress, cancelled, settings.spokenReplies) }
    }

    /** The latest messages, read on demand and never kept on the Portal. */
    fun showHistory() {
        if (isOpen || covered) return
        show()
        val chat = chat() ?: return unreachable()
        main.removeCallbacks(autoClose)
        val mine = ++turn
        say(tr("Reading the latest messages…", "Lecture des derniers messages…"))
        level.visibility = View.INVISIBLE
        talk.visibility = View.GONE
        write.visibility = View.GONE
        thread(name = "muse-history") {
            val result = try {
                chat.history()
            } catch (e: RuntimeException) {
                Log.e(TAG, "history failed: ${e.javaClass.simpleName}")
                History.Unavailable(null)
            }
            main.post { if (mine == turn) showPast(result) }
        }
    }

    private fun showPast(result: History) {
        when (result) {
            is History.Messages -> {
                reply.text = Ui.dialogue(result.messages.map { Ui.Line(it.fromUser, it.text) })
                scroll.post { scroll.fullScroll(View.FOCUS_DOWN) }
                idle(if (result.messages.isEmpty()) tr(
                    "No message to show.",
                    "Aucun message à afficher.",
                ) else "")
            }
            is History.Unavailable -> idle(
                tr(
                    "History unavailable",
                    "Historique indisponible",
                ) + (result.status?.let { " (HTTP $it)." } ?: "."),
            )
        }
    }

    /** Sends the approved photo and shows the reply. */
    fun sendPhoto(jpeg: ByteArray) {
        if (covered) return
        if (!isOpen) show()
        asked.text = tr("Photo sent: “Look at this.”", "Photo envoyée : « Regarde ça. »")
        asked.visibility = View.VISIBLE
        val keep = settings.keepPhotos
        send { chat, progress, cancelled ->
            var message = tr("Look at this.", "Regarde ça.")
            if (keep) {
                val path = "portal-photos/${SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())}.jpg"
                val status = chat.upload(path, jpeg, "image/jpeg")
                Log.i(TAG, "photo: stored with Muse, HTTP $status")
                // The path is only given to Muse if the file really is there.
                if (status != null && status in 200..299) message += tr(
                    " (Photo stored in your files: $path)",
                    " (Photo rangée dans tes fichiers : $path)",
                )
            }
            chat.sendImage(jpeg, message, progress, cancelled, settings.spokenReplies)
        }
    }

    private fun show() {
        panel.visibility = View.VISIBLE
        floating.visibility = View.GONE
        // The microphone must be free before the voice note takes it.
        onVisibility()
        title.text = name
        avatar.active = true
        reply.text = ""
        asked.visibility = View.GONE
    }

    /** Stops the reply being read. The screen button and a short "stop" both come here. */
    fun stopReading(reason: String = "stop requested") {
        // A reply that has not started playing is still hushed, so it is not read when it arrives.
        hushed = true
        Log.i(
            TAG,
            if (reason == "stop reading pressed") "voice: stop requested on screen" else "voice: stop requested ($reason)",
        )
        finishCut(reason)
    }

    private fun speechChanged(active: Boolean) {
        if (readingAloud == active) return
        readingAloud = active
        onAudio()
    }

    /** The voice note stays on the device until it is sent, so the dot is never the "sending" color. */
    private fun showCue(state: CueView.State) {
        cue.sending = false
        cue.state = state
        cue.contentDescription = describeCue(state, sending = false)
        cue.visibility = if (state == CueView.State.IDLE) View.GONE else View.VISIBLE
    }

    private fun stopVoice(reason: String) {
        voice.stop(reason)
        hush.visibility = View.GONE
        // The player's own callback arrives later, on another thread. The microphone has to be free now.
        speechChanged(false)
    }

    /**
     * A tap while a reply is playing. The written conversation stays: this is not a one-shot call.
     * A reply that has not started playing is left as it is.
     */
    private fun cutSpokenReply(reason: String) {
        if (!voice.isActive()) return
        hushed = true
        Log.i(TAG, "voice: stop requested ($reason)")
        finishCut(reason)
    }

    private fun finishCut(reason: String) {
        stopVoice(reason)
        if (waiting) showCue(CueView.State.THINKING) else idle("")
    }

    /** Each message is read as soon as it is complete, without waiting for the end of the request. */
    private fun readAloud(messageIds: List<String>) {
        if (hushed || !settings.spokenReplies || messageIds.isEmpty()) return
        val chat = chat() ?: return
        for (id in messageIds) voice.add(chat, id)
        avatar.state = AvatarView.State.SPEAKING
        showCue(CueView.State.SPEAKING)
        hush.visibility = View.VISIBLE
    }

    /** The written reply stays on screen while the reading finishes; the panel waits. */
    private fun finishReading(written: String) {
        main.removeCallbacks(autoClose)
        avatar.state = AvatarView.State.SPEAKING
        showCue(CueView.State.SPEAKING)
        talk.visibility = View.VISIBLE
        write.visibility = View.VISIBLE
        talkButton(sending = false)
        val silent = activity.getSystemService(AudioManager::class.java)
            .getStreamVolume(AudioManager.STREAM_MUSIC) == 0
        say(if (silent) tr("The Portal's volume is at zero.", "Le volume du Portal est à zéro.") else tr(
            "$name is reading the reply…",
            "$name lit la réponse…",
        ))
        voice.finish { outcome ->
            hush.visibility = View.GONE
            idle(
                when {
                    outcome.played -> written
                    outcome.status != null -> tr(
                        "Reading aloud refused (HTTP ${outcome.status}).",
                        "Lecture à voix haute refusée (HTTP ${outcome.status}).",
                    )
                    else -> tr("Reading aloud failed.", "Lecture à voix haute impossible.")
                },
            )
        }
    }

    fun close(reason: String = "closed") {
        claimingMic = false
        stopVoice(reason)
        waiting = false
        turn++
        main.removeCallbacks(autoClose)
        recorder?.cancel()
        recorder = null
        onAudio()
        val wasOpen = isOpen
        panel.visibility = View.GONE
        avatar.active = false
        showCue(CueView.State.IDLE)
        refresh()
        if (wasOpen) onVisibility()
    }

    private fun idle(message: String, lost: Boolean = false) {
        recorder = null
        avatar.state = AvatarView.State.IDLE
        showCue(if (lost) CueView.State.LOST else CueView.State.IDLE)
        status.text = message
        level.visibility = View.INVISIBLE
        talkButton(sending = false)
        status.visibility = if (message.isEmpty()) View.GONE else View.VISIBLE
        talk.visibility = View.VISIBLE
        write.visibility = View.VISIBLE
        main.removeCallbacks(autoClose)
        main.postDelayed(autoClose, AUTO_CLOSE_MS)
    }

    /** The same button opens the microphone, then sends. */
    private fun talkButton(sending: Boolean) {
        talk.setImageResource(if (sending) R.drawable.ic_send else R.drawable.ic_mic)
        talk.contentDescription = if (sending) tr("Send", "Envoyer") else tr("Talk", "Parler")
        (talk.background as RippleDrawable).let {
            (it.getDrawable(0) as GradientDrawable).setColor(if (sending) Ui.ACCENT else Ui.SURFACE)
        }
    }

    private fun say(message: String) {
        status.text = message
        status.visibility = View.VISIBLE
    }

    private fun talkOrSend() {
        val listening = recorder
        if (listening != null) listening.finish() else startListening()
    }

    private fun startListening() {
        // Take the microphone before the recorder opens it: the short listener has to let go first.
        claimingMic = true
        onAudio()
        stopVoice("microphone opened")
        main.removeCallbacks(autoClose)
        if (activity.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            claimingMic = false
            onAudio()
            Trace.error(DiagFormat.microphone(false))
            idle(tr(
                "Allow the microphone to talk. The keyboard still works.",
                "Autorisation du micro nécessaire pour parler. Le clavier reste possible.",
            ))
            activity.requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), MICROPHONE_REQUEST)
            return
        }
        if (chat() == null) {
            claimingMic = false
            onAudio()
            return unreachable()
        }
        turn++
        avatar.state = AvatarView.State.IDLE
        showCue(CueView.State.LISTENING)
        reply.text = ""
        asked.visibility = View.GONE
        say(tr(
            "I'm listening. Pause or touch the arrow.",
            "Je vous écoute. Faites une pause ou touchez la flèche.",
        ))
        level.progress = 0
        level.visibility = View.VISIBLE
        talkButton(sending = true)
        talk.visibility = View.VISIBLE
        write.visibility = View.GONE
        Trace.info(DiagFormat.microphone(true))
        recorder = VoiceRecorder(
            onLevel = {
                level.progress = (it * 100).toInt()
                // Local only: the note is uploaded when listening ends, so the dot stays green.
                showCue(if (voiceNoteHearing(it)) CueView.State.HEARING else CueView.State.LISTENING)
            },
            onDone = ::heard,
        ).also { it.start() }
    }

    fun onPermissionResult(requestCode: Int, granted: Boolean) {
        if (requestCode == MICROPHONE_REQUEST && granted && isOpen) startListening()
    }

    private fun heard(result: VoiceRecorder.Result) {
        recorder = null
        claimingMic = false
        onAudio()
        when (result) {
            is VoiceRecorder.Result.Audio -> {
                val wav = Wav.encode(result.pcm, result.sampleRate)
                val duration = result.pcm.size * 1000L / (result.sampleRate * 2)
                Trace.info(DiagFormat.voiceUpload(wav.size, duration))
                send { chat, progress, cancelled ->
                    chat.sendVoice(wav, progress, cancelled, settings.spokenReplies)
                }
            }
            VoiceRecorder.Result.Muted -> idle(tr(
                "The microphone picks up nothing. Check the Portal's mute switch.",
                "Le micro ne capte rien. Vérifiez le bouton de coupure du Portal.",
            ))
            VoiceRecorder.Result.NothingHeard -> idle(tr("I heard nothing.", "Je n'ai rien entendu."), lost = true)
            VoiceRecorder.Result.Failed -> idle(tr(
                "The microphone is unavailable. The keyboard still works.",
                "Le micro est indisponible. Le clavier reste possible.",
            ))
        }
    }

    private fun writeMessage() {
        main.removeCallbacks(autoClose)
        val builder = AlertDialog.Builder(activity, android.R.style.Theme_Material_Light_Dialog_Alert)
        val input = EditText(builder.context).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES or
                InputType.TYPE_TEXT_FLAG_MULTI_LINE
            maxLines = 4
        }
        builder.setTitle(tr("Message to $name", "Message à $name")).setView(input)
            .setPositiveButton(tr("Send", "Envoyer")) { _, _ ->
                val message = input.text.toString().trim()
                if (message.isNotEmpty()) send { chat, progress, cancelled ->
                    chat.sendText(message, progress, cancelled, settings.spokenReplies)
                }
            }
            .setNegativeButton(tr("Cancel", "Annuler"), null)
            .show()
    }

    private fun chat(): MuseChat? = MuseSession.chat(settings.chatSession())

    private fun unreachable() = idle(tr(
        "$name is unreachable for now (session: ${MuseStatus.text}).",
        "$name est injoignable pour l'instant (session : ${MuseStatus.text}).",
    ))

    private fun send(request: (MuseChat, (ChatProgress) -> Unit, () -> Boolean) -> ChatResult) {
        val chat = chat() ?: return unreachable().also { asked.visibility = View.GONE }
        stopVoice("new message")
        hushed = false
        waiting = true
        main.removeCallbacks(autoClose)
        val mine = ++turn
        reply.text = ""
        say(tr("$name is thinking…", "$name réfléchit…"))
        avatar.state = AvatarView.State.WORKING
        showCue(CueView.State.THINKING)
        level.visibility = View.INVISIBLE
        talk.visibility = View.GONE
        write.visibility = View.GONE
        thread(name = "muse-chat") {
            val result = try {
                request(chat, { progress -> main.post { if (mine == turn) show(progress) } }, { mine != turn })
            } catch (e: RuntimeException) {
                Log.e(TAG, "conversation failed: ${e.javaClass.simpleName}")
                ChatResult.Failed(ChatFailure.UNCERTAIN)
            }
            // Never the exchanged text in the logs.
            val line = "conversation: ${describe(result)}"
            if (result is ChatResult.Failed) Trace.error(line) else Trace.info(line)
            main.post { if (mine == turn) finished(result) }
        }
    }

    private fun describe(result: ChatResult) = when (result) {
        is ChatResult.Answer -> if (result.partial) "partial reply" else "reply received"
        is ChatResult.Failed -> "failed ${result.failure}${result.status?.let { " HTTP $it" } ?: ""}"
    }

    private fun show(progress: ChatProgress) {
        readAloud(progress.finished)
        say(progress.activity ?: if (progress.text.isEmpty()) tr(
            "$name is thinking…",
            "$name réfléchit…",
        ) else tr("$name is replying…", "$name répond…"))
        if (progress.text.isNotEmpty()) {
            if (progress.finished.isNotEmpty() && !hushed && settings.spokenReplies) say(tr(
                "$name is reading the reply…",
                "$name lit la réponse…",
            ))
            avatar.state = AvatarView.State.SPEAKING
            showCue(if (hushed || !settings.spokenReplies) CueView.State.THINKING else CueView.State.SPEAKING)
            reply.text = Ui.formatted(progress.text)
            scroll.post { scroll.fullScroll(View.FOCUS_DOWN) }
        }
    }

    private fun finished(result: ChatResult) {
        waiting = false
        when (result) {
            is ChatResult.Answer -> {
                reply.text = Ui.formatted(result.text)
                scroll.post { scroll.scrollTo(0, 0) }
                val written = when {
                    result.partial -> tr(
                        "The reply may be incomplete. The rest is on your phone.",
                        "Réponse peut-être incomplète. La suite est sur votre téléphone.",
                    )
                    result.text.isEmpty() -> tr(
                        "$name finished without a written reply.",
                        "$name a terminé sans réponse écrite.",
                    )
                    else -> ""
                }
                readAloud(result.messageIds)
                if (settings.spokenReplies && !hushed && result.messageIds.isNotEmpty()) {
                    finishReading(written)
                } else {
                    idle(written)
                }
            }
            is ChatResult.Failed -> idle(
                when (result.failure) {
                    ChatFailure.NOT_SENT -> tr("Message not sent.", "Message non envoyé.")
                    ChatFailure.UNCERTAIN -> tr(
                        "Sending uncertain: check the conversation on your phone.",
                        "Envoi incertain : vérifiez la conversation sur votre téléphone.",
                    )
                    ChatFailure.REFUSED -> tr(
                        "$name refused the message (HTTP ${result.status}).",
                        "$name a refusé le message (HTTP ${result.status}).",
                    )
                    ChatFailure.NO_REPLY -> tr(
                        "Message sent, no reply yet. See your phone.",
                        "Message envoyé, pas encore de réponse. Voyez votre téléphone.",
                    )
                },
            )
        }
    }
}
