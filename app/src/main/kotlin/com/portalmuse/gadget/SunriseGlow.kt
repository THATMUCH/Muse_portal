package com.portalmuse.gadget

import android.app.Activity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.widget.FrameLayout
import com.portalmuse.core.SunrisePaint

/**
 * The warm colour of a gentle wake, just above the home page. Panels added later stay in front of it,
 * and a touch on the colour does not reach the page hidden underneath.
 */
class SunriseGlow(activity: Activity, root: FrameLayout) {
    private val veil = View(activity).apply {
        visibility = View.GONE
        isClickable = true
    }

    init {
        root.addView(veil, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
    }

    val showing get() = veil.visibility == View.VISIBLE

    fun show(paint: SunrisePaint?) {
        if (paint == null) {
            veil.visibility = View.GONE
            return
        }
        veil.setBackgroundColor(paint.color)
        if (veil.visibility != View.VISIBLE) veil.visibility = View.VISIBLE
    }
}
