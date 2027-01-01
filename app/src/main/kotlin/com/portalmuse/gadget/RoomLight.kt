package com.portalmuse.gadget

import android.app.Activity
import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.SystemClock
import com.portalmuse.core.AmbientTracker
import com.portalmuse.core.Theme

/**
 * Follows the room when the Portal has a light sensor. The curve lives in [AmbientTracker]; this only
 * listens and hands the result to the night dimmer, which still wins while the screen is off for the night.
 * No permission: `Sensor.TYPE_LIGHT` is not a dangerous sensor.
 */
class RoomLight(
    private val activity: Activity,
    private val settings: Settings,
    private val dimmer: NightDimmer,
    private val onTheme: () -> Unit,
) : SensorEventListener {
    private val sensors = activity.getSystemService(SensorManager::class.java)
    private val sensor = sensors?.getDefaultSensor(Sensor.TYPE_LIGHT)
    private val tracker = AmbientTracker()
    private var listening = false
    private var lastLux: Float? = null
    private var dark = false
    private var shown: Theme? = null

    fun start() = applySettings()

    fun stop() {
        if (!listening) return
        sensors?.unregisterListener(this)
        listening = false
    }

    /** The menu changed automatic mode, the shift or the dark theme. */
    fun applySettings() {
        if (sensor == null) return
        tracker.settings = settings.roomLight
        if (!settings.roomLight.automatic) {
            stop()
            lastLux = null
        } else if (!listening) {
            listening = sensors?.registerListener(this, sensor, SensorManager.SENSOR_DELAY_NORMAL) == true
        }
        push()
    }

    /** Night mode covered or uncovered the screen: the colours follow, the backlight is the dimmer's choice. */
    fun onDimmed() = publishTheme()

    fun displayedTheme(): Theme = if (dark && !dimmer.dimmed) Theme.BLACK else settings.theme

    override fun onSensorChanged(event: SensorEvent) {
        if (event.sensor.type != Sensor.TYPE_LIGHT) return
        val lux = event.values.firstOrNull() ?: return
        lastLux = lux
        push()
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

    private fun push() {
        tracker.settings = settings.roomLight
        val step = tracker.step(lastLux, SystemClock.elapsedRealtime())
        dark = step.darkTheme
        dimmer.ambient = step.brightness
        publishTheme()
    }

    private fun publishTheme() {
        val theme = displayedTheme()
        if (theme == shown) return
        shown = theme
        onTheme()
    }

    companion object {
        fun present(context: Context): Boolean {
            val manager = context.getSystemService(SensorManager::class.java) ?: return false
            return manager.getDefaultSensor(Sensor.TYPE_LIGHT) != null
        }
    }
}
