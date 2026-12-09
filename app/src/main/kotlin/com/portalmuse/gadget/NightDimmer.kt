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
 * [ambient] is the room's level, from the light sensor. It is used only while [dimmed] is false: night mode
 * stays in front of it.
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

    init {
        root.addView(veil, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
    }

    var dimmed = false
        set(value) {
            if (field == value) return
            field = value
            // Cover first when going dark, and repaint the colours before uncovering, so the change is not a flash.
            if (value) {
                veil.visibility = View.VISIBLE
                paint()
                onChanged()
            } else {
                onChanged()
                paint()
                veil.visibility = View.GONE
            }
        }

    /** Null leaves the system brightness. Ignored while [dimmed]. */
    var ambient: Float? = null
        set(value) {
            if (field == value) return
            field = value
            paint()
        }

    private fun paint() {
        val value = when (val choice = AmbientBrightness.backlight(dimmed, ambient)) {
            Backlight.Off -> WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_OFF
            Backlight.System -> WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
            is Backlight.Level -> choice.brightness
        }
        if (painted == value) return
        painted = value
        activity.window.attributes = activity.window.attributes.apply { screenBrightness = value }
    }
}
