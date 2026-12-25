package com.portalmuse.gadget

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.view.View
import android.view.animation.LinearInterpolator
import com.portalmuse.core.TurnCue
import com.portalmuse.core.tr
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

/** Bright cyan: frames are leaving for Muse. Green stays for listening that has not left the device. */
private val SENDING = Color.rgb(0, 210, 255)

/** What the call is doing, as a small moving drawing. */
class CueView(context: Context) : View(context) {
    enum class State { IDLE, LISTENING, HEARING, THINKING, SPEAKING, LOST }

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }
    private var phase = 0f
    private val clock = ValueAnimator.ofFloat(0f, 1f).apply {
        duration = 1_200
        repeatCount = ValueAnimator.INFINITE
        interpolator = LinearInterpolator()
        addUpdateListener {
            phase = it.animatedValue as Float
            invalidate()
        }
    }

    var state = State.IDLE
        set(value) {
            field = value
            // Nothing runs while there is nothing to show.
            if (value == State.IDLE) clock.cancel() else if (!clock.isStarted && isAttachedToWindow) clock.start()
            invalidate()
        }

    /**
     * True only while microphone frames are handed to Muse. A voice note records locally and leaves this false,
     * so the dot stays green.
     */
    var sending = false
        set(value) {
            field = value
            invalidate()
        }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (state != State.IDLE) clock.start()
    }

    override fun onDetachedFromWindow() {
        clock.cancel()
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        val size = minOf(width, height).toFloat()
        if (size <= 0f) return
        val x = width / 2f
        val y = height / 2f
        // 0 to 1 and back, once per turn of the clock.
        val swell = abs(sin(phase * PI)).toFloat()
        paint.style = Paint.Style.FILL
        // The shapes stay. A cyan ring marks the steps where the microphone is still open.
        if (sending && (state == State.THINKING || state == State.LOST)) {
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = size * 0.07f
            paint.color = SENDING
            canvas.drawCircle(x, y, size * 0.42f, paint)
            paint.style = Paint.Style.FILL
        }
        when (state) {
            State.IDLE -> Unit
            // Green while the sound is still on the device. Cyan, and larger, while it is sent to Muse.
            State.LISTENING, State.HEARING -> {
                val beat = if (state == State.HEARING) abs(sin(phase * 3 * PI)).toFloat() else swell
                val live = if (sending) SENDING else Color.rgb(52, 199, 89)
                paint.color = Color.argb(
                    (90 * (1 - beat)).toInt() + 30, Color.red(live), Color.green(live), Color.blue(live),
                )
                canvas.drawCircle(x, y, size * (0.30f + 0.20f * beat), paint)
                paint.color = live
                canvas.drawCircle(x, y, size * if (sending) 0.28f else 0.22f, paint)
            }
            // Three dots rising one after the other.
            State.THINKING -> for (i in 0..2) {
                val lift = maxOf(0f, sin((phase * 2 - i * 0.28f) * PI).toFloat())
                paint.color = Color.rgb(100, 160, 255)
                canvas.drawCircle(x + (i - 1) * size * 0.30f, y + size * (0.10f - 0.24f * lift), size * 0.11f, paint)
            }
            // Four bars, as a voice.
            State.SPEAKING -> for (i in 0..3) {
                val tall = size * (0.15f + 0.30f * abs(sin((phase * 2 + i * 0.23f) * PI)).toFloat())
                paint.color = Color.WHITE
                val left = x + (i - 2) * size * 0.22f + size * 0.04f
                canvas.drawRoundRect(left, y - tall, left + size * 0.12f, y + tall, size * 0.06f, size * 0.06f, paint)
            }
            // An orange question mark that shakes.
            State.LOST -> {
                paint.color = Color.rgb(255, 159, 10)
                paint.textSize = size * 0.85f
                paint.typeface = Typeface.DEFAULT_BOLD
                val shake = sin(phase * 8 * PI).toFloat() * size * 0.06f
                canvas.drawText("?", x + shake, y + size * 0.30f, paint)
            }
        }
    }
}

fun CueView.State.toCue(): TurnCue = when (this) {
    CueView.State.IDLE -> TurnCue.IDLE
    CueView.State.LISTENING -> TurnCue.LISTENING
    CueView.State.HEARING -> TurnCue.HEARING
    CueView.State.THINKING -> TurnCue.THINKING
    CueView.State.SPEAKING -> TurnCue.SPEAKING
    CueView.State.LOST -> TurnCue.LOST
}

/** What the drawing means, for someone who cannot see the color. */
fun describeCue(state: CueView.State, sending: Boolean): String = when {
    state == CueView.State.IDLE -> ""
    state == CueView.State.SPEAKING -> tr("Speaking, microphone muted", "Parole, micro coupé")
    sending && (state == CueView.State.LISTENING || state == CueView.State.HEARING) -> tr(
        "Listening. The microphone is sending.",
        "Écoute. Le micro envoie.",
    )
    sending && state == CueView.State.THINKING -> tr(
        "Thinking. The microphone is sending.",
        "Réflexion. Le micro envoie.",
    )
    sending && state == CueView.State.LOST -> tr(
        "Not understood. The microphone is sending.",
        "Pas compris. Le micro envoie.",
    )
    state == CueView.State.LISTENING -> tr("Listening", "Écoute")
    state == CueView.State.HEARING -> tr("Hearing you", "Je vous entends")
    state == CueView.State.THINKING -> tr("Thinking", "Réflexion")
    else -> tr("Not understood", "Pas compris")
}
