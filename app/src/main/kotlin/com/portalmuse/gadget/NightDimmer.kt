package com.portalmuse.gadget

import android.app.Activity
import android.graphics.Color
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.WindowManager
import android.widget.FrameLayout

/**
 * Turns the light off: backlight at zero and black screen. Nothing else changes: the kiosk stays in front and
 * the screen "on" for Android, which therefore does not put the Portal to sleep; the Muse session and "Hey
 * Muse" carry on. No permission needed.
 *
 * A gentle wake passes its own backlight. That wins over the night cover, so the screen can brighten while
 * night mode is on.
 */
class NightDimmer(private val activity: Activity, root: FrameLayout) {
    private val veil = View(activity).apply {
        setBackgroundColor(Color.BLACK)
        visibility = View.GONE
    }
    private var applied = Float.NaN

    init {
        root.addView(veil, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
    }

    /** True while the night cover is showing. A sunrise is not this cover. */
    var dimmed = false
        private set

    /**
     * [night] shows the black cover. [brightness] is a sunrise backlight in 0..1; when it is set, the night
     * cover stays down and the backlight follows the ramp instead of the night.
     */
    fun apply(night: Boolean, brightness: Float?) {
        dimmed = night && brightness == null
        veil.visibility = if (dimmed) View.VISIBLE else View.GONE
        val level = brightness?.coerceIn(0f, 1f)
            ?: if (night) WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_OFF
            else WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
        if (level == applied) return
        applied = level
        activity.window.attributes = activity.window.attributes.apply { screenBrightness = level }
    }
}
