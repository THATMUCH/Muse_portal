package com.portalmuse.core

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln

/**
 * How the kiosk backlight follows the room. Off by the caller's choice of [automatic]: manual leaves
 * the system brightness alone. [offset] is a few steps darker (negative) or brighter. [darkTheme]
 * asks for the black colours while the room stays dark.
 */
data class AmbientSettings(
    val automatic: Boolean = true,
    val offset: Int = 0,
    val darkTheme: Boolean = false,
)

/** One sample of the curve. [brightness] is null until automatic mode has a usable reading. */
data class AmbientStep(val brightness: Float?, val darkTheme: Boolean)

/** What the window override should be. Only night mode turns the light fully off. */
sealed class Backlight {
    data object Off : Backlight()
    data object System : Backlight()
    data class Level(val brightness: Float) : Backlight()
}

/**
 * The room's light, in lux, turned into a window brightness. The shape is logarithmic, like the eye,
 * then smoothed: a hand over the sensor must not flash the screen, and a lamp must not slam it.
 */
object AmbientBrightness {
    /** Low enough to look dim in the dark, high enough that the screen stays readable. Never zero. */
    const val FLOOR = 0.05f
    const val OFFSET_MIN = -3
    const val OFFSET_MAX = 3
    const val OFFSET_STEP = 0.08f

    /** Seconds of memory for the light reading. */
    const val TAU_MS = 2_000.0

    /** Ignore a move smaller than this so sensor noise does not repaint the window. */
    const val DEADBAND = 0.03f

    /** Fastest the backlight may travel, so a sudden lamp fades in. */
    const val MAX_PER_SECOND = 0.15f

    /** Dark colours begin at or below this, and wait until [DARK_LEAVE_LUX] to go back. */
    const val DARK_ENTER_LUX = 8.0
    const val DARK_LEAVE_LUX = 22.0

    private val anchorsLux = doubleArrayOf(1.0, 6.0, 20.0, 60.0, 150.0, 400.0, 1_000.0, 2_500.0)
    private val anchorsLevel = floatArrayOf(0.07f, 0.12f, 0.20f, 0.32f, 0.46f, 0.64f, 0.84f, 1f)

    /** Window level for [lux] after the owner's [offset]. Always inside [FLOOR, 1]. */
    fun level(lux: Double, offset: Int): Float {
        val safe = when {
            lux.isNaN() || lux.isInfinite() -> 0.0
            else -> lux.coerceAtLeast(0.0)
        }
        val base = if (safe <= anchorsLux[0]) {
            FLOOR + (anchorsLevel[0] - FLOOR) * (safe / anchorsLux[0]).toFloat()
        } else if (safe >= anchorsLux.last()) {
            anchorsLevel.last()
        } else {
            var hi = 1
            while (hi < anchorsLux.lastIndex && safe > anchorsLux[hi]) hi++
            val lo = hi - 1
            val span = ln(anchorsLux[hi]) - ln(anchorsLux[lo])
            val t = ((ln(safe) - ln(anchorsLux[lo])) / span).toFloat()
            anchorsLevel[lo] + (anchorsLevel[hi] - anchorsLevel[lo]) * t
        }
        val shifted = base + offset.coerceIn(OFFSET_MIN, OFFSET_MAX) * OFFSET_STEP
        return shifted.coerceIn(FLOOR, 1f)
    }

    /**
     * Night mode wins, including over a level that was already chosen. A zero from anywhere else is
     * lifted to [FLOOR]: fully off is reserved for the night.
     */
    fun backlight(nightDimmed: Boolean, ambient: Float?): Backlight = when {
        nightDimmed -> Backlight.Off
        ambient == null || ambient.isNaN() -> Backlight.System
        else -> Backlight.Level(ambient.coerceIn(FLOOR, 1f))
    }

    fun stayingDark(currentlyDark: Boolean, lux: Double): Boolean = when {
        lux <= DARK_ENTER_LUX -> true
        lux >= DARK_LEAVE_LUX -> false
        else -> currentlyDark
    }
}

/**
 * Remembers the recent light so [AmbientBrightness.level] is not applied raw. Time is supplied by the
 * caller, which on a device is a monotonic clock.
 */
class AmbientTracker(var settings: AmbientSettings = AmbientSettings()) {
    private var smoothedLog: Double? = null
    private var applied: Float? = null
    private var dark = false
    private var lastAt: Long? = null

    fun step(lux: Float?, nowMillis: Long): AmbientStep {
        if (!settings.automatic) {
            clear()
            return AmbientStep(null, false)
        }
        val dt = advance(nowMillis)
        absorb(lux, dt)
        val luxNow = smoothedLog?.let { exp(it) } ?: return AmbientStep(null, false)
        dark = AmbientBrightness.stayingDark(dark, luxNow)
        val target = AmbientBrightness.level(luxNow, settings.offset)
        applied = follow(applied, target, dt)
        return AmbientStep(applied, settings.darkTheme && dark)
    }

    private fun advance(nowMillis: Long): Long {
        val previous = lastAt
        lastAt = nowMillis
        if (previous == null) return 0L
        return (nowMillis - previous).coerceAtLeast(0L)
    }

    private fun absorb(lux: Float?, dt: Long) {
        if (lux == null || !lux.isFinite()) return
        // A log of true zero is undefined. Below the floor of the curve the level no longer changes.
        val sample = ln(lux.toDouble().coerceAtLeast(0.0).coerceAtLeast(0.05))
        val previous = smoothedLog
        smoothedLog = when {
            previous == null -> sample
            dt <= 0L -> previous
            else -> {
                val alpha = 1.0 - exp(-dt / AmbientBrightness.TAU_MS)
                previous + alpha * (sample - previous)
            }
        }
    }

    private fun follow(current: Float?, target: Float, dt: Long): Float {
        if (current == null || dt <= 0L) return target
        if (abs(target - current) < AmbientBrightness.DEADBAND) return current
        val maxDelta = AmbientBrightness.MAX_PER_SECOND * dt / 1_000f
        return current + (target - current).coerceIn(-maxDelta, maxDelta)
    }

    private fun clear() {
        smoothedLog = null
        applied = null
        dark = false
        lastAt = null
    }
}
