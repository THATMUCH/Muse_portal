package com.portalmuse.gadget

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.portalmuse.core.Alarm
import com.portalmuse.core.GentleWake
import com.portalmuse.core.QuickPhrase
import com.portalmuse.core.Stations
import com.portalmuse.core.Sunrise
import com.portalmuse.core.SunrisePaint
import com.portalmuse.core.alarmFromStored
import org.json.JSONArray
import org.json.JSONException
import java.time.DateTimeException
import java.time.ZonedDateTime

private const val TAG = "PortalMuse"
private const val MAX_ALARMS = 10
private const val EXTRA_ID = "alarm"
private const val EXTRA_SUNRISE = "sunrise"
private const val RING_LIMIT_MS = 10 * 60_000L
private const val RADIO_DEADLINE_MS = 12_000L
private const val BEEP_EVERY_MS = 1_500L
private const val SUNRISE_TICK_MS = 1_000L
/** How long the full glow stays if the alarm never starts ringing. */
private const val SUNRISE_HOLD_MS = 60_000L
/** A sunrise bell a little early still arms the ramp; the screen waits for the real start. */
private const val SUNRISE_ARM_MS = 60_000L
/** Kept apart from the alarm identifiers. */
private const val SNOOZE_ID = 100_000
/** Request codes for the ramp that starts before the ring. Apart from [SNOOZE_ID] too. */
private const val SUNRISE_BASE = 200_000

/**
 * The wake-up alarms, handed to Android so that they ring after a reboot too. They play their radio on the
 * alarm volume, and beep if it does not start. A gentle wake is scheduled the same way, so it resumes after
 * a reboot. All ringing happens on the main thread.
 */
object AlarmCenter {
    private val main = Handler(Looper.getMainLooper())
    private lateinit var context: Context
    private val radio = StreamPlayer(AudioAttributes.USAGE_ALARM)
    private var tone: ToneGenerator? = null

    /** The alarm that is ringing, if any. */
    @Volatile var ringing: Alarm? = null
        private set

    /** Called on the main thread at every change. */
    @Volatile var onChange: (() -> Unit)? = null

    /** Called on the main thread while a gentle wake is climbing, about once a second. */
    @Volatile var onSunrise: (() -> Unit)? = null

    private val prefs get() = context.getSharedPreferences("alarms", Context.MODE_PRIVATE)
    private val ramps = HashMap<Int, Ramp>()
    private val hueSent = HashMap<String, Int>()
    private var ticking = false

    private class Ramp(
        val alarmId: Int, val startMillis: Long, val endMillis: Long, val hueRoom: String?, val hueLevel: Int,
    )

    @Synchronized
    fun init(application: Context) {
        context = application.applicationContext
        val now = ZonedDateTime.now()
        val stored = alarms()
        stored.forEach { schedule(it, now) }
        stored.forEach { ensureRamp(it, now) }
    }

    @Synchronized
    fun alarms(): List<Alarm> = try {
        val list = JSONArray(prefs.getString("list", null) ?: "[]")
        (0 until list.length()).map { alarmFromStored(list.getJSONObject(it)) }
            .sortedBy { it.next(ZonedDateTime.now()) }
    } catch (e: JSONException) {
        emptyList()
    } catch (e: DateTimeException) {
        emptyList()
    }

    @Synchronized
    fun add(alarm: Alarm): Alarm? {
        val current = alarms()
        if (current.size >= MAX_ALARMS) return null
        val id = prefs.getInt("next", 1)
        prefs.edit().putInt("next", id + 1).apply()
        val saved = alarm.copy(id = id)
        store(current + saved)
        schedule(saved)
        Log.i(TAG, "alarm $id set")
        changed()
        return saved
    }

    /** [id] null: all of them. */
    @Synchronized
    fun cancel(id: Int?): Int {
        val (gone, kept) = alarms().partition { id == null || it.id == id }
        store(kept)
        val manager = context.getSystemService(AlarmManager::class.java)
        gone.forEach {
            manager.cancel(intent(it.id))
            manager.cancel(intent(SNOOZE_ID + it.id))
            manager.cancel(sunriseIntent(it.id))
            removeRamp(it.id)
        }
        if (id == null || ringing?.id == id) main.post { stopRinging() }
        changed()
        return gone.size
    }

    /** Turns gentle wake on or off for one alarm, and a room only when [wake] names one. */
    @Synchronized
    fun gentle(id: Int, wake: GentleWake): Boolean {
        val now = ZonedDateTime.now()
        val current = alarms()
        val alarm = current.firstOrNull { it.id == id } ?: return false
        val updated = alarm.copy(gentle = GentleWake.of(wake.minutes, wake.hueRoom, wake.hueLevel))
        store(current.map { if (it.id == id) updated else it })
        scheduleSunrise(updated, now)
        ensureRamp(updated, now)
        Log.i(TAG, "alarm $id gentle ${if (updated.gentle.enabled) updated.gentle.minutes else 0}")
        changed()
        return true
    }

    /** The warm screen right now, or null when no ramp is showing. Safe to call from the main thread. */
    @Synchronized
    fun paint(): SunrisePaint? {
        val now = System.currentTimeMillis()
        val best = ramps.values.mapNotNull { Sunrise.fraction(it.startMillis, it.endMillis, now) }
            .maxOrNull() ?: return null
        return Sunrise.paint(best)
    }

    private fun store(alarms: List<Alarm>) {
        prefs.edit().putString("list", JSONArray(alarms.map { it.toStored() }).toString()).apply()
    }

    private fun intent(requestCode: Int, alarm: Alarm? = null): PendingIntent {
        val target = Intent(context, AlarmReceiver::class.java).putExtra(EXTRA_ID, requestCode)
        // A snooze carries what it needs: a one-time alarm is already gone from the list.
        alarm?.let { target.putExtra("hour", it.hour).putExtra("minute", it.minute).putExtra("label", it.label).putExtra("station", it.station) }
        return PendingIntent.getBroadcast(context, requestCode, target, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    }

    private fun sunriseIntent(alarmId: Int): PendingIntent {
        val target = Intent(context, AlarmReceiver::class.java)
            .putExtra(EXTRA_SUNRISE, true)
            .putExtra(EXTRA_ID, alarmId)
        return PendingIntent.getBroadcast(
            context, SUNRISE_BASE + alarmId, target, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    private fun schedule(alarm: Alarm, now: ZonedDateTime = ZonedDateTime.now()) {
        at(alarm.next(now).toInstant().toEpochMilli(), intent(alarm.id))
        scheduleSunrise(alarm, now)
    }

    private fun scheduleSunrise(alarm: Alarm, now: ZonedDateTime) {
        val pending = sunriseIntent(alarm.id)
        context.getSystemService(AlarmManager::class.java).cancel(pending)
        val window = Sunrise.window(alarm, now) ?: return
        val start = window.start.toInstant().toEpochMilli()
        // Already under way: [ensureRamp] paints from the clock. A future start is armed like the ring.
        if (start <= System.currentTimeMillis()) return
        at(start, pending)
    }

    private fun at(millis: Long, action: PendingIntent) {
        val show = PendingIntent.getActivity(context, 0, Intent(context, KioskActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        context.getSystemService(AlarmManager::class.java).setAlarmClock(AlarmManager.AlarmClockInfo(millis, show), action)
    }

    /** Called by Android at the time of an alarm, or when a gentle wake should start. */
    fun fired(received: Intent) {
        if (received.getBooleanExtra(EXTRA_SUNRISE, false)) {
            val id = received.getIntExtra(EXTRA_ID, -1)
            Log.i(TAG, "sunrise $id")
            synchronized(this) {
                alarms().firstOrNull { it.id == id }?.let { ensureRamp(it, ZonedDateTime.now()) }
            }
            KioskReturn.show(context)
            return
        }
        val code = received.getIntExtra(EXTRA_ID, -1)
        val alarm = if (code >= SNOOZE_ID) {
            Alarm(
                code - SNOOZE_ID, received.getIntExtra("hour", 0), received.getIntExtra("minute", 0), emptySet(),
                received.getStringExtra("label"), received.getStringExtra("station"),
            )
        } else {
            synchronized(this) {
                alarms().firstOrNull { it.id == code }?.also {
                    if (it.days.isEmpty()) store(alarms().filterNot { other -> other.id == code }) else schedule(it)
                }
            }
        } ?: return
        Log.i(TAG, "alarm ${alarm.id} ringing")
        main.post { ring(alarm) }
    }

    private val limit = Runnable { stopRinging() }

    private val beep = object : Runnable {
        override fun run() {
            val generator = tone ?: try {
                ToneGenerator(AudioManager.STREAM_ALARM, 100).also { tone = it }
            } catch (e: RuntimeException) {
                return
            }
            generator.startTone(ToneGenerator.TONE_CDMA_ALERT_CALL_GUARD, 900)
            main.postDelayed(this, BEEP_EVERY_MS)
        }
    }

    private val radioDeadline = Runnable { if (ringing != null && !radio.playing) beepInstead() }

    private fun ring(alarm: Alarm) {
        quiet()
        ringing = alarm
        RadioCenter.hold(true)
        val station = Stations.byId(alarm.station)
        if (station == null) {
            beep.run()
        } else {
            radio.start(station) { if (ringing != null) beepInstead() }
            main.postDelayed(radioDeadline, RADIO_DEADLINE_MS)
        }
        main.postDelayed(limit, RING_LIMIT_MS)
        KioskReturn.show(context)
        changed()
    }

    /** The radio did not start: an alarm must be heard anyway. */
    private fun beepInstead() {
        radio.stop()
        main.removeCallbacks(beep)
        beep.run()
    }

    @Synchronized
    fun stopRinging(): Boolean {
        val was = ringing != null
        val id = ringing?.id
        quiet()
        ringing = null
        if (id != null) removeRamp(id)
        if (was) RadioCenter.hold(false)
        changed()
        return was
    }

    /** [minutes] is one of [QuickPhrase.MINUTES]; anything else waits the default. */
    fun snooze(minutes: Int) {
        val alarm = ringing ?: return
        at(System.currentTimeMillis() + QuickPhrase.minutes(minutes) * 60_000L, intent(SNOOZE_ID + alarm.id, alarm))
        stopRinging()
    }

    private fun quiet() {
        main.removeCallbacks(limit)
        main.removeCallbacks(beep)
        main.removeCallbacks(radioDeadline)
        radio.stop()
        tone?.release()
        tone = null
    }

    private fun changed() {
        main.post { onChange?.invoke() }
    }

    private fun notifySunrise() {
        main.post { onSunrise?.invoke() }
    }

    /** Starts or drops the ramp for [alarm] from the wall clock, including a window already open. */
    private fun ensureRamp(alarm: Alarm, now: ZonedDateTime) {
        if (!alarm.gentle.enabled) {
            removeRamp(alarm.id)
            return
        }
        val window = Sunrise.window(alarm, now) ?: return removeRamp(alarm.id)
        val start = window.start.toInstant().toEpochMilli()
        val end = window.alarm.toInstant().toEpochMilli()
        val nowMs = now.toInstant().toEpochMilli()
        if (nowMs + SUNRISE_ARM_MS < start || (nowMs > end && ringing?.id != alarm.id)) {
            if (ringing?.id != alarm.id) removeRamp(alarm.id)
            return
        }
        if (nowMs > end) return
        ramps[alarm.id] = Ramp(alarm.id, start, end, alarm.gentle.hueRoom, alarm.gentle.hueLevel)
        kick()
        notifySunrise()
    }

    private fun removeRamp(id: Int) {
        if (ramps.remove(id) != null) notifySunrise()
    }

    private fun kick() {
        if (ticking) return
        ticking = true
        main.post(sunriseTick)
    }

    private val sunriseTick = object : Runnable {
        override fun run() {
            val keep = synchronized(this@AlarmCenter) { advance() }
            try {
                onSunrise?.invoke()
            } finally {
                synchronized(this@AlarmCenter) {
                    if (keep && ramps.isNotEmpty()) main.postDelayed(this, SUNRISE_TICK_MS) else ticking = false
                }
            }
        }
    }

    /** Drops a ramp that outlived its alarm, and steps a paired room when the owner allowed lights. */
    private fun advance(): Boolean {
        val now = System.currentTimeMillis()
        val drop = ramps.filter { (_, ramp) ->
            now > ramp.endMillis + SUNRISE_HOLD_MS && ringing?.id != ramp.alarmId
        }.keys.toList()
        drop.forEach { ramps.remove(it) }
        if (ramps.isEmpty()) return false
        pushHue(now)
        return true
    }

    private fun pushHue(now: Long) {
        val wanted = HashMap<String, Int>()
        for (ramp in ramps.values) {
            val room = ramp.hueRoom ?: continue
            val fraction = Sunrise.fraction(ramp.startMillis, ramp.endMillis, now) ?: continue
            val percent = Sunrise.huePercent(fraction, ramp.hueLevel)
            if ((wanted[room] ?: 0) < percent) wanted[room] = percent
        }
        val changed = wanted.filter { hueSent[it.key] != it.value }
        if (changed.isEmpty()) return
        // The lights permission is the owner's switch. Without it the screen still brightens.
        if (!Settings(context).lightsForMuse || !HueCenter.paired(context)) return
        for ((room, percent) in changed) {
            hueSent[room] = percent
            HueCenter.brighten(context, room, percent)
        }
    }
}

class AlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) = AlarmCenter.fired(intent)
}
