package com.portalmuse.gadget

import android.app.Activity
import android.graphics.Color
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.WindowManager
import android.widget.FrameLayout
import com.portalmuse.core.AmbientBrightness
import com.portalmuse.core.Backlight

/**
 * Turns the light off for the night: backlight at zero and a black screen. Nothing else changes: the kiosk
 * stays in front and the screen stays "on" for Android, which therefore does not put the Portal to sleep; the
 * Muse session and "Hey Muse" carry on. No permission needed.
 *
 * A gentle wake passes its own backlight. That wins over the night cover, so the screen can brighten while
 * night mode is on. The room's automatic brightness is used only when neither is active, and night mode wins
 * over that level.
 */
class NightDimmer(
    private val activity: Activity,
    root: FrameLayout,
    private val onChanged: () -> Unit = {},
) {
    private val veil = View(activity).apply {
        setBackgroundColor(Color.BLACK)
        visibility = View.GONE
    }
    private var painted: Float? = null
    private var night = false
    private var sunrise: Float? = null

    init {
        root.addView(veil, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
    }

    /** True while the night cover is showing. A sunrise is not this cover. */
    var dimmed = false
        private set

    /** Null leaves the system brightness. Ignored while [dimmed] or during a sunrise. */
    var ambient: Float? = null
        set(value) {
            if (field == value) return
            field = value
            paint()
        }

    /**
     * [night] asks for the black cover. [brightness] is a sunrise backlight in 0..1; when it is set, the night
     * cover stays down and the backlight follows the ramp instead of the night.
     */
    fun apply(night: Boolean, brightness: Float?) {
        val nextCover = night && brightness == null
        val same = this.night == night && sunrise == brightness && dimmed == nextCover
        this.night = night
        sunrise = brightness
        if (same) {
            paint()
            return
        }
        // Cover first when going dark, and repaint the colours before uncovering, so the change is not a flash.
        if (nextCover && !dimmed) {
            dimmed = true
            veil.visibility = View.VISIBLE
            paint()
            onChanged()
        } else if (dimmed && !nextCover) {
            dimmed = false
            onChanged()
            paint()
            veil.visibility = View.GONE
        } else {
            dimmed = nextCover
            veil.visibility = if (nextCover) View.VISIBLE else View.GONE
            paint()
        }
    }

    private fun paint() {
        val value = when {
            sunrise != null -> sunrise!!.coerceIn(0f, 1f)
            else -> when (val choice = AmbientBrightness.backlight(dimmed, ambient)) {
                Backlight.Off -> WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_OFF
                Backlight.System -> WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
                is Backlight.Level -> choice.brightness
            }
        }
        if (painted == value) return
        painted = value
        activity.window.attributes = activity.window.attributes.apply { screenBrightness = value }
    }
}
