package com.portalmuse.gadget

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.widget.Toast
import com.portalmuse.core.HomeEntity
import com.portalmuse.core.HomeIds
import com.portalmuse.core.HomeKind
import com.portalmuse.core.HomeRefused
import com.portalmuse.core.HomeTarget
import com.portalmuse.core.HomeToken
import com.portalmuse.core.HouseApi
import com.portalmuse.core.HouseCatalog
import com.portalmuse.core.HouseGate
import com.portalmuse.core.HouseHost
import com.portalmuse.core.HouseHttp
import com.portalmuse.core.Routine
import com.portalmuse.core.SdkToken
import com.portalmuse.core.tr
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.Executors

private const val TAG = "PortalMuse"

/** What a read of Home Assistant came back as. Names stay in [HouseLookup.Found]; they are not logged. */
sealed class HouseLookup {
    data class Found(val catalog: HouseCatalog) : HouseLookup()
    data object Refused : HouseLookup()
    data object Unreachable : HouseLookup()
}

/**
 * The optional Home Assistant link. The address and the token are stored encrypted together. The token is never
 * logged, and a call is only made for an id on the allow list.
 */
object HouseCenter {
    private val main = Handler(Looper.getMainLooper())
    private val orders = Executors.newSingleThreadExecutor()
    @Volatile private var http: HouseHttp? = null
    @Volatile private var httpFor: String? = null
    /** Id to the name last read, so a routine can show it. Not written to the log. */
    @Volatile private var names = emptyMap<String, String>()

    fun ready(context: Context) = saved(context) != null

    fun target(context: Context): HomeTarget? = try {
        raw(context)?.let { json ->
            if (!json.has("host")) return null
            HomeTarget(json.getString("host"), json.getInt("port"), json.getBoolean("https"))
        }
    } catch (e: RuntimeException) {
        null
    }

    fun hasToken(context: Context) = raw(context)?.optString("token")?.let(HomeToken::isValid) == true

    /** What may be shown of the token: never any of its characters. */
    fun fingerprint(context: Context) = SdkToken.fingerprint(raw(context)?.optString("token")?.takeIf { it.isNotEmpty() })

    /** The name last seen for [id], if a read has happened since the process started. */
    fun label(id: String?) = id?.let { names[it] }

    fun saveTarget(context: Context, target: HomeTarget): Boolean = synchronized(this) {
        val json = raw(context) ?: JSONObject()
        json.put("host", target.host).put("port", target.port).put("https", target.https)
        write(context, json).also { if (it) Log.i(TAG, "home: address saved") }
    }

    /** False when the token is unusable, there is no address yet, or encryption failed. */
    fun saveToken(context: Context, token: String): Boolean = synchronized(this) {
        if (!HomeToken.isValid(token) || target(context) == null) return false
        val json = raw(context) ?: return false
        json.put("token", token)
        write(context, json).also { if (it) Log.i(TAG, "home: token saved") }
    }

    fun clearToken(context: Context) {
        synchronized(this) {
            val json = raw(context) ?: return
            json.remove("token")
            write(context, json)
            Log.i(TAG, "home: token cleared")
        }
    }

    /** Erases the address, the token, the allow list and the scenes chosen for routines. */
    fun forget(context: Context) {
        synchronized(this) {
            SecretStore(context).homeAssistant = null
            http = null
            httpFor = null
            names = emptyMap()
            val settings = Settings(context)
            settings.homeForMuse = false
            settings.homeAllowed = emptySet()
            for (routine in Routine.entries) {
                val plan = Routines.plan(context, routine)
                if (plan.homeScene != null) Routines.save(context, routine, plan.copy(homeScene = null))
            }
            Log.i(TAG, "home: forgotten")
        }
    }

    fun lookup(context: Context): HouseLookup {
        val saved = saved(context) ?: return HouseLookup.Unreachable
        return try {
            val catalog = HouseApi.states(client(saved.first), saved.second)
            names = catalog.entities.associate { it.id to it.name }
            HouseLookup.Found(catalog)
        } catch (e: HomeRefused) {
            Log.i(TAG, "home: refused (${e.status})")
            HouseLookup.Refused
        } catch (e: IOException) {
            Log.i(TAG, "home: unreachable (${e.javaClass.simpleName})")
            HouseLookup.Unreachable
        }
    }

    /** Scenes the person put on the home page, in name order. */
    @Throws(IOException::class)
    fun buttons(context: Context): List<HomeEntity> {
        val wanted = Settings(context).homeButtons
        if (wanted.isEmpty()) return emptyList()
        return when (val found = lookup(context)) {
            is HouseLookup.Found -> found.catalog.entities.filter { it.kind == HomeKind.SCENE && it.id in wanted }
            is HouseLookup.Refused -> throw HomeRefused(401)
            HouseLookup.Unreachable -> throw IOException("home assistant does not answer")
        }
    }

    /** Runs one allow-listed scene. A failure is told on screen, without the scene's name. */
    fun launch(context: Context, id: String) {
        val app = context.applicationContext
        if (!HomeIds.isScene(id)) {
            Log.i(TAG, "home: scene refused")
            main.post { Toast.makeText(app, failed(), Toast.LENGTH_LONG).show() }
            return
        }
        orders.execute {
            val ok = try {
                val saved = saved(app) ?: throw IOException("not set up")
                HouseGate.activate(client(saved.first), saved.second, Settings(app).homeAllowed, id, null)
                Log.i(TAG, "home: scene sent")
                true
            } catch (e: IOException) {
                Log.i(TAG, "home: scene failed (${e.javaClass.simpleName})")
                false
            }
            if (!ok) main.post { Toast.makeText(app, failed(), Toast.LENGTH_LONG).show() }
        }
    }

    fun host(context: Context): HouseHost {
        val app = context.applicationContext
        return object : HouseHost {
            override fun list(): List<HomeEntity> = when (val found = lookup(app)) {
                is HouseLookup.Found -> HouseGate.visible(found.catalog, Settings(app).homeAllowed)
                is HouseLookup.Refused -> throw HomeRefused(401)
                HouseLookup.Unreachable -> throw IOException("home assistant does not answer")
            }

            override fun run(entity: HomeEntity, on: Boolean?) {
                val saved = saved(app) ?: throw IOException("not set up")
                HouseGate.activate(client(saved.first), saved.second, Settings(app).homeAllowed, entity.id, on)
                Log.i(TAG, "home: order sent (${entity.kind.name.lowercase()})")
            }
        }
    }

    fun unreachable() = tr("Home Assistant does not answer.", "Home Assistant ne répond pas.")

    fun refused() = tr("Home Assistant refused the token.", "Home Assistant a refusé le jeton.")

    fun failed() = tr("The home scene was not run.", "La scène de la maison n'a pas été lancée.")

    @Synchronized
    private fun client(target: HomeTarget): HouseHttp {
        http?.takeIf { httpFor == target.toString() }?.let { return it }
        return HouseHttp(target).also {
            http = it
            httpFor = target.toString()
        }
    }

    /** Address and token, or null until both are stored and still acceptable. */
    private fun saved(context: Context): Pair<HomeTarget, String>? {
        val json = raw(context) ?: return null
        val token = json.optString("token")
        if (!HomeToken.isValid(token)) return null
        val target = target(context) ?: return null
        return target to token
    }

    private fun raw(context: Context): JSONObject? = try {
        SecretStore(context).homeAssistant?.let(::JSONObject)
    } catch (e: JSONException) {
        null
    }

    private fun write(context: Context, json: JSONObject): Boolean {
        val store = SecretStore(context)
        val text = json.toString()
        store.homeAssistant = text
        http = null
        httpFor = null
        return store.homeAssistant == text
    }
}
