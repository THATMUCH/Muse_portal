package com.portalmuse.gadget

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import com.portalmuse.core.LightsChoice
import com.portalmuse.core.RadioChoice
import com.portalmuse.core.Routine
import com.portalmuse.core.RoutinePlan
import com.portalmuse.core.ScreenChoice
import com.portalmuse.core.routineBrief

private const val TAG = "PortalMuse"
private const val BRIEF_WAIT_MS = 2 * 60_000L

/** Runs the routines as the person set them. */
object Routines {
    private val main = Handler(Looper.getMainLooper())
    @Volatile private var briefAskedAt = 0L

    /** True once, for the tiles a routine has just asked for: they stay longer. */
    fun takesBrief(): Boolean {
        val expected = briefAskedAt != 0L && SystemClock.elapsedRealtime() - briefAskedAt < BRIEF_WAIT_MS
        briefAskedAt = 0L
        return expected
    }

    fun plan(context: Context, routine: Routine): RoutinePlan =
        RoutinePlan.read(preferences(context).getString(routine.id, null), routine)

    fun save(context: Context, routine: Routine, plan: RoutinePlan) =
        preferences(context).edit().putString(routine.id, plan.toString()).apply()

    private fun preferences(context: Context) = context.getSharedPreferences("routines", Context.MODE_PRIVATE)

    /** [byMuse]: asked by a command, which may not touch lights the person closed to Muse. */
    fun run(context: Context, routine: Routine, byMuse: Boolean = false) {
        val app = context.applicationContext
        main.post {
            val settings = Settings(app)
            val plan = plan(app, routine)
            // The plan's text can name a scene id: log the choices, not that id.
            Log.i(
                TAG,
                "routine: ${routine.id}, lights ${plan.lights}, radio ${plan.radio}, screen ${plan.screen}, " +
                    "brief ${plan.brief}, home ${plan.homeScene != null}, bridge ${HueCenter.paired(app)}",
            )
            if (plan.lights != LightsChoice.KEEP && HueCenter.paired(app) && (!byMuse || settings.lightsForMuse)) {
                HueCenter.switch(app, null, plan.lights == LightsChoice.ON)
            }
            val scene = plan.homeScene
            if (scene != null && HouseCenter.ready(app) && (!byMuse || settings.homeForMuse)) {
                HouseCenter.launch(app, scene)
            }
            when (plan.radio) {
                RadioChoice.PLAY -> RadioCenter.play(app, RadioCenter.last(app))
                RadioChoice.STOP -> RadioCenter.stop()
                RadioChoice.KEEP -> Unit
            }
            if (plan.screen != ScreenChoice.KEEP) {
                val night = plan.screen == ScreenChoice.NIGHT
                settings.changeNight { it.force(night, Clock.minuteOfDay(), System.currentTimeMillis()) }
                ScreenBridge.presenter?.homeChanged(night)
            }
            if (plan.brief && settings.screenAllowed) {
                briefAskedAt = SystemClock.elapsedRealtime()
                TileRequests.ask(app, routineBrief(routine))
            }
        }
    }
}
