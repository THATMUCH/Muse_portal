package com.portalmuse.gadget

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.graphics.Color
import android.graphics.Typeface
import android.text.SpannableStringBuilder
import android.text.style.ForegroundColorSpan
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.portalmuse.core.DiagEntry
import com.portalmuse.core.DiagFormat
import com.portalmuse.core.DiagLevel

/**
 * Live diagnostics: the last lines of the network, the voice path and Muse's replies. Opens from the
 * maintenance menu, and on its own when a line is an error. Nothing said, and no token, is in the lines.
 */
class DiagnosticsPanel(private val activity: Activity, root: FrameLayout) {
    private var pinned = false
    private val body = TextView(activity).apply {
        textSize = 16f
        typeface = Typeface.MONOSPACE
        setTextColor(Color.WHITE)
    }
    private val scroll = ScrollView(activity).apply {
        isVerticalFadingEdgeEnabled = true
        addView(body)
    }
    private val copyButton = Ui.pill(
        activity,
        activity.getString(R.string.diagnostics_copy),
        Ui.SURFACE
    ).apply { setOnClickListener { copyLines() } }
    private val closeButton = Ui.pill(
        activity,
        activity.getString(R.string.diagnostics_close),
        Ui.SURFACE
    ).apply { setOnClickListener { dismiss() } }
    private val panel = FrameLayout(activity).apply {
        setBackgroundColor(Ui.PANEL)
        isClickable = true
        visibility = View.GONE
        val column = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(24), dp(24), dp(16))
            addView(
                Ui.label(activity, 22f, Ui.MUTED)
                    .apply { text = activity.getString(R.string.diagnostics_title) })
            addView(
                scroll,
                LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f).apply { topMargin = dp(12) })
            addView(Ui.actions(activity, copyButton, closeButton), Ui.spaced(activity, top = 12))
        }
        addView(column, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
    }

    private val listener: (DiagEntry) -> Unit = { entry ->
        render()
        if (entry.level == DiagLevel.ERROR) reveal()
    }

    init {
        root.addView(panel, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT, Gravity.TOP))
        Trace.listen(listener)
    }

    /** From the maintenance menu: the full list, until it is closed. */
    fun open() {
        pinned = true
        resize(full = true)
        show()
    }

    /** An error just happened: show the list without covering the buttons at the bottom. */
    fun reveal() {
        if (panel.visibility == View.VISIBLE && pinned) return
        if (!pinned) resize(full = false)
        show()
    }

    /** Something else takes over from the error: a panel that opened on its own gets out of its way. */
    fun dismissUnlessPinned() {
        if (!pinned) panel.visibility = View.GONE
    }

    fun stop() {
        Trace.unlisten(listener)
    }

    private fun show() {
        render()
        panel.visibility = View.VISIBLE
    }

    private fun dismiss() {
        pinned = false
        panel.visibility = View.GONE
    }

    private fun resize(full: Boolean) {
        val params = panel.layoutParams as FrameLayout.LayoutParams
        params.height = if (full) MATCH_PARENT else dp(460)
        params.topMargin = dp(48)
        panel.layoutParams = params
    }

    private fun render() {
        val entries = Trace.log.snapshot()
        if (entries.isEmpty()) {
            body.text = activity.getString(R.string.diagnostics_empty)
            body.setTextColor(Ui.MUTED)
            return
        }
        val text = SpannableStringBuilder()
        for (entry in entries) {
            val start = text.length
            text.append(DiagFormat.format(entry)).append('\n')
            text.setSpan(
                ForegroundColorSpan(if (entry.level == DiagLevel.ERROR) Ui.DANGER else Color.WHITE),
                start, text.length, SpannableStringBuilder.SPAN_EXCLUSIVE_EXCLUSIVE,
            )
        }
        body.text = text
        scroll.post { scroll.fullScroll(View.FOCUS_DOWN) }
    }

    private fun copyLines() {
        val text = Trace.log.snapshot().joinToString("\n") { DiagFormat.format(it) }
        activity.getSystemService(ClipboardManager::class.java)
            .setPrimaryClip(ClipData.newPlainText("diagnostics", text))
        Toast.makeText(
            activity,
            activity.getString(R.string.diagnostics_copied),
            Toast.LENGTH_SHORT
        ).show()
    }

    private fun dp(value: Int) = Ui.dp(activity, value)
}
