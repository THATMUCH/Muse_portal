package com.portalmuse.gadget

import android.app.Activity
import android.graphics.Typeface
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView

/** Incoming call from Muse: avatar, topic, Answer and Dismiss. */
class IncomingCallPanel(
    private val activity: Activity,
    root: FrameLayout,
    private val onAnswer: () -> Unit,
    private val onDismiss: () -> Unit,
    private val onVisibility: () -> Unit,
) {
    private val avatar = AvatarView(activity)
    private val from = Ui.label(activity, 22f, Ui.MUTED)
    private val topic = Ui.label(activity, 36f).apply {
        typeface = Typeface.create("sans-serif-light", Typeface.NORMAL)
        gravity = Gravity.CENTER
    }
    private val status = Ui.label(activity, 20f, Ui.MUTED).apply { gravity = Gravity.CENTER }
    private val dismiss: TextView = Ui.pill(activity, "", Ui.SURFACE).apply {
        setOnClickListener { onDismiss() }
    }
    private val answer: TextView = Ui.pill(activity, "", Ui.CALL).apply {
        setOnClickListener { onAnswer() }
    }

    private val panel = FrameLayout(activity).apply {
        setBackgroundColor(Ui.PANEL)
        isClickable = true
        visibility = View.GONE
        val column = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(64), dp(48), dp(64), dp(40))
            addView(from)
            addView(avatar, LinearLayout.LayoutParams(dp(220), dp(220)).apply { topMargin = dp(16) })
            addView(topic, Ui.spaced(activity, top = 20))
            addView(status, Ui.spaced(activity, top = 12))
            val row = LinearLayout(activity).apply {
                gravity = Gravity.CENTER
                val wide = if (Ui.narrow(activity)) 280 else 400
                addView(dismiss, LinearLayout.LayoutParams(dp(wide), dp(96)))
                addView(answer, LinearLayout.LayoutParams(dp(wide), dp(96)).apply { marginStart = dp(24) })
            }
            addView(row, Ui.spaced(activity, top = 28, height = WRAP_CONTENT))
        }
        addView(column, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
    }

    init {
        root.addView(panel, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
    }

    val isOpen get() = panel.visibility == View.VISIBLE

    fun show(topicText: String) {
        val name = Settings(activity).museName ?: "Muse"
        from.text = activity.getString(R.string.proactive_calling, name)
        topic.text = topicText
        status.text = activity.getString(R.string.proactive_greeting)
        dismiss.text = activity.getString(R.string.proactive_dismiss)
        answer.text = activity.getString(R.string.proactive_answer)
        avatar.reload()
        avatar.active = true
        avatar.state = AvatarView.State.SPEAKING
        panel.visibility = View.VISIBLE
        onVisibility()
    }

    fun listening() {
        status.text = activity.getString(R.string.proactive_listening)
        avatar.state = AvatarView.State.IDLE
    }

    fun close() {
        if (panel.visibility != View.VISIBLE) return
        panel.visibility = View.GONE
        avatar.active = false
        onVisibility()
    }

    private fun dp(value: Int) = Ui.dp(activity, value)
}
