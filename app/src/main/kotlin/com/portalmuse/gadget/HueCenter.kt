package com.portalmuse.gadget

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.widget.Toast
import com.portalmuse.core.HueApi
import com.portalmuse.core.HueHttps
import com.portalmuse.core.HueRefused
import com.portalmuse.core.LightColor
import com.portalmuse.core.Surroundings
import com.portalmuse.core.LightsHost
import com.portalmuse.core.Room
import com.portalmuse.core.Rooms
import com.portalmuse.core.Scene
import com.portalmuse.core.tr
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

private const val TAG = "PortalMuse"
private const val BUTTON_WAIT_MS = 45_000L
private const val BUTTON_POLL_MS = 2_000L

/** The paired Hue bridge. Its key is stored encrypted and never logged. */
object HueCenter {
    private class Bridge(val host: String, val pin: String, val key: String) {
        fun toJson() = JSONObject().put("host", host).put("pin", pin).put("key", key).toString()
    }

    private val main = Handler(Looper.getMainLooper())
    /** Orders given on the screen or aloud, one after the other. */
    private val orders = Executors.newSingleThreadExecutor()
    private val sunriseLock = Any()
    /** The latest gentle-wake level still to send, per room. */
    private val sunriseDue = LinkedHashMap<String, Int>()
    private val pairing = AtomicBoolean()
    @Volatile private var known = Surroundings()
    @Volatile private var transport: HueHttps? = null
    @Volatile private var transportFor: String? = null

    /** The rooms and scenes last seen: those a spoken request may name. */
    fun names(): Surroundings = known

    fun paired(context: Context) = load(context) != null

    fun warm(context: Context) {
        val app = context.applicationContext
        if (!paired(app)) return
        orders.execute {
            try {
                rooms(app)
                scenes(app)
            } catch (e: IOException) {
                Log.i(TAG, "lights: bridge unreachable (${e.javaClass.simpleName})")
            }
        }
    }

    fun host(context: Context): LightsHost {
        val app = context.applicationContext
        return object : LightsHost {
            override fun rooms() = HueCenter.rooms(app)
            override fun setRoom(roomId: String, on: Boolean?, brightness: Int?, color: LightColor?) =
                set(app, roomId, on, brightness, color)
            override fun scenes() = HueCenter.scenes(app)
            override fun recall(scene: Scene) = HueCenter.recall(app, scene)
        }
    }

    /** Blocking. */
    @Throws(IOException::class)
    fun rooms(context: Context): List<Room> =
        reaching(context) { link, key -> HueApi.rooms(link, key) }
            .also { found -> known = known.copy(rooms = found.map { it.name }) }

    /** Blocking. */
    @Throws(IOException::class)
    fun scenes(context: Context): List<Scene> = reaching(context) { link, key -> HueApi.scenes(link, key) }
        .also { found -> known = known.copy(scenes = found.map { it.name }.distinct()) }

    /** Blocking. */
    @Throws(IOException::class)
    fun recall(context: Context, scene: Scene) = reaching(context) { link, key -> HueApi.recall(link, key, scene) }

    /** Blocking. */
    @Throws(IOException::class)
    fun set(context: Context, roomId: String, on: Boolean?, brightness: Int?, color: LightColor? = null) =
        reaching(context) { link, key -> HueApi.set(link, key, roomId, on, brightness, color) }

    /**
     * Off the calling thread; [room] `null` means every light. [step] moves the brightness from where it is.
     * [done] runs on the main thread.
     */
    fun change(
        context: Context, room: String?, on: Boolean?, brightness: Int?, color: LightColor? = null,
        step: Int? = null, done: (ok: Boolean) -> Unit,
    ) {
        val app = context.applicationContext
        orders.execute {
            val ok = try {
                val found = if (room == null && step == null) emptyList() else rooms(app)
                val id = if (room == null) Rooms.ALL else found.firstOrNull { it.name == room }?.id
                // For every light, the average of those that are on.
                val level = step?.let { points ->
                    val levels = found.filter { it.on && (room == null || it.name == room) }.mapNotNull { it.brightness }
                    ((if (levels.isEmpty()) 50 else levels.average().toInt()) + points).coerceIn(1, 100)
                }
                if (id != null) set(app, id, on, level ?: brightness, color)
                Log.i(TAG, "lights: order sent ${id != null}, whole home ${room == null}, on $on")
                id != null
            } catch (e: IOException) {
                Log.i(TAG, "lights: order failed (${e.javaClass.simpleName})")
                false
            }
            main.post { done(ok) }
        }
    }

    /** What was asked aloud or by a routine: a message only if it could not be done. */
    fun switch(context: Context, room: String?, on: Boolean) {
        val app = context.applicationContext
        change(app, room, on, null) { complain(app, it) }
    }

    fun level(context: Context, room: String?, percent: Int?, step: Int?) {
        val app = context.applicationContext
        // "0 %" switches off.
        change(app, room, if (percent == 0) false else true, percent?.takeIf { it > 0 }, step = step) {
            complain(app, it)
        }
    }

    fun color(context: Context, room: String?, color: LightColor) {
        val app = context.applicationContext
        change(app, room, true, null, color) { complain(app, it) }
    }

    /** The scene of that name in [room], or in the first room that has it. */
    fun scene(context: Context, name: String, room: String?) {
        val app = context.applicationContext
        orders.execute {
            val ok = try {
                val id = room?.let { wanted -> rooms(app).firstOrNull { it.name == wanted }?.id }
                val scene = scenes(app).firstOrNull { it.name == name && (id == null || it.roomId == id) }
                if (scene != null) recall(app, scene)
                Log.i(TAG, "lights: scene sent ${scene != null}")
                scene != null
            } catch (e: IOException) {
                Log.i(TAG, "lights: scene failed (${e.javaClass.simpleName})")
                false
            }
            main.post { complain(app, ok) }
        }
    }

    private fun complain(context: Context, ok: Boolean) {
        if (!ok) Toast.makeText(context, unreachable(), Toast.LENGTH_LONG).show()
    }

    fun unreachable() = tr("The lights do not answer.", "Les lumières ne répondent pas.")

    /**
     * Raises one room as a gentle wake climbs. Later steps replace earlier ones still waiting, so a slow
     * bridge does not queue a ramp of stale levels. The room id is not logged.
     */
    fun brighten(context: Context, roomId: String, percent: Int) {
        if (!Regex("[1-9][0-9]{0,5}").matches(roomId)) return
        val level = percent.coerceIn(1, 100)
        val app = context.applicationContext
        synchronized(sunriseLock) { sunriseDue[roomId] = level }
        orders.execute {
            val due = synchronized(sunriseLock) {
                sunriseDue.toMap().also { sunriseDue.clear() }
            }
            if (due.isEmpty()) return@execute
            for ((room, wanted) in due) {
                try {
                    set(app, room, true, wanted, null)
                    Log.i(TAG, "lights: sunrise step")
                } catch (e: IOException) {
                    Log.i(TAG, "lights: sunrise failed (${e.javaClass.simpleName})")
                }
            }
        }
    }

    /**
     * Looks for the bridge, then waits for its button to be pressed. [done] gets, on the main thread, whether it
     * worked and a sentence saying so.
     */
    fun pair(context: Context, done: (ok: Boolean, message: String) -> Unit) {
        val app = context.applicationContext
        if (!pairing.compareAndSet(false, true)) return
        thread(name = "hue-pairing") {
            val (ok, message) = try {
                pairNow(app)
            } catch (e: RuntimeException) {
                Log.w(TAG, "lights: pairing failed (${e.javaClass.simpleName})")
                false to tr("Pairing failed.", "L'association a échoué.")
            } finally {
                pairing.set(false)
            }
            main.post { done(ok, message) }
        }
    }

    private fun pairNow(context: Context): Pair<Boolean, String> {
        val hosts = HueDiscovery.find(context)
        Log.i(TAG, "lights: ${hosts.size} bridge(s) found")
        if (hosts.isEmpty()) {
            return false to tr("No Hue bridge found on this network.", "Aucun pont Hue trouvé sur ce réseau.")
        }
        // One connection per bridge: the certificate first seen must stay the same until the button is pressed.
        val links = hosts.associateWith { HueHttps(it, null) }
        val deadline = SystemClock.elapsedRealtime() + BUTTON_WAIT_MS
        var failure: String? = null
        while (SystemClock.elapsedRealtime() < deadline) {
            for ((host, link) in links) {
                try {
                    val key = HueApi.pair(link) ?: continue
                    val pin = link.pin ?: continue
                    if (!save(context, Bridge(host, pin, key))) {
                        return false to tr("The key could not be stored.", "La clé n'a pas pu être enregistrée.")
                    }
                    Log.i(TAG, "lights: bridge paired")
                    warm(context)
                    return true to tr("Hue bridge paired.", "Pont Hue associé.")
                } catch (e: IOException) {
                    failure = e.javaClass.simpleName
                }
            }
            Thread.sleep(BUTTON_POLL_MS)
        }
        failure?.let { Log.i(TAG, "lights: pairing gave up, last failure $it") }
        return false to tr(
            "The bridge button was not pressed in time.",
            "Le bouton du pont n'a pas été pressé à temps.",
        )
    }

    fun forget(context: Context) {
        SecretStore(context).hueBridge = null
        transport = null
        transportFor = null
        known = Surroundings()
    }

    private fun <T> reaching(context: Context, run: (HueHttps, String) -> T): T {
        val bridge = load(context) ?: throw IOException("no bridge paired")
        return try {
            run(link(bridge.host, bridge.pin), bridge.key)
        } catch (e: HueRefused) {
            throw e
        } catch (e: IOException) {
            // The router may have given the bridge another address: only its own certificate is accepted there.
            for (host in HueDiscovery.find(context).filter { it != bridge.host }) {
                val result = try {
                    run(link(host, bridge.pin), bridge.key)
                } catch (other: IOException) {
                    continue
                }
                save(context, Bridge(host, bridge.pin, bridge.key))
                Log.i(TAG, "lights: bridge found at a new address")
                return result
            }
            throw e
        }
    }

    @Synchronized
    private fun link(host: String, pin: String): HueHttps {
        transport?.takeIf { transportFor == "$host $pin" }?.let { return it }
        return HueHttps(host, pin).also {
            transport = it
            transportFor = "$host $pin"
        }
    }

    private fun load(context: Context): Bridge? = try {
        SecretStore(context).hueBridge?.let(::JSONObject)?.let {
            Bridge(it.getString("host"), it.getString("pin"), it.getString("key"))
        }?.takeIf { HueHttps.isHomeAddress(it.host) }
    } catch (e: JSONException) {
        null
    }

    private fun save(context: Context, bridge: Bridge): Boolean {
        val store = SecretStore(context)
        store.hueBridge = bridge.toJson()
        return store.hueBridge != null
    }
}
