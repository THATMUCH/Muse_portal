// Home Assistant on the local network: scenes, scripts and switches, and only those on an allow list.
package com.portalmuse.core

import okhttp3.HttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import java.net.Proxy
import java.net.URI
import java.net.URISyntaxException
import java.util.concurrent.TimeUnit

private const val MAX_ANSWER_BYTES = 2L * 1024 * 1024
private const val NAME_MAX = 40
private const val MAX_PER_KIND = 40
private const val STATES = "/api/states"

private val SERVICE_PATHS = setOf(
    "/api/services/scene/turn_on",
    "/api/services/script/turn_on",
    "/api/services/switch/turn_on",
    "/api/services/switch/turn_off",
)

/** A scene, a script or a switch. [on] is set for a switch only. */
enum class HomeKind { SCENE, SCRIPT, SWITCH }

data class HomeEntity(val id: String, val name: String, val kind: HomeKind, val on: Boolean?)

/** What the local API returned, capped so one house cannot flood the screen or Muse. */
data class HouseCatalog(val entities: List<HomeEntity>, val truncated: Boolean)

/** Entity ids the device is willing to store or call. Anything else is ignored. */
object HomeIds {
    private val ID = Regex("(scene|script|switch)\\.[a-z0-9_]{1,80}")

    fun isAllowed(id: String) = ID.matches(id)

    fun isScene(id: String) = id.startsWith("scene.") && isAllowed(id)

    fun kind(id: String): HomeKind? {
        if (!isAllowed(id)) return null
        return when (id.substringBefore('.')) {
            "scene" -> HomeKind.SCENE
            "script" -> HomeKind.SCRIPT
            "switch" -> HomeKind.SWITCH
            else -> null
        }
    }
}

/**
 * A long-lived access token. The shape is checked so it cannot break the HTTP header; the value itself is never
 * written to a log, and it is not a valid token until the person types it on the device.
 */
object HomeToken {
    // One segment, or a JWT-shaped token (header.payload.signature). No spaces, so it cannot split the header.
    private val FORMAT = Regex("(?:[A-Za-z0-9_-]{8,300}\\.){0,2}[A-Za-z0-9_-]{16,300}")

    fun isValid(token: String) = token.length in 16..800 && FORMAT.matches(token)
}

/** Where Home Assistant listens. Only a private or link-local IPv4 address, never a name that DNS could move. */
data class HomeTarget(val host: String, val port: Int, val https: Boolean) {
    init {
        require(HueHttps.isHomeAddress(host)) { "not an address of the home network" }
        require(port in 1..65535) { "invalid port" }
    }

    fun url(): HttpUrl = HttpUrl.Builder()
        .scheme(if (https) "https" else "http")
        .host(host)
        .port(port)
        .build()

    /** Safe to show: it has no token. */
    override fun toString() = "${if (https) "https" else "http"}://$host:$port"

    companion object {
        const val DEFAULT_PORT = 8123

        /** `192.168.1.20`, `192.168.1.20:8123` or `https://192.168.1.20:8123`. Nothing with a path, a query or a name. */
        fun parse(text: String): HomeTarget? {
            val trimmed = text.trim()
            if (trimmed.isEmpty() || trimmed.any { it.isISOControl() || it == '@' || it == '\\' }) return null
            val withScheme = if ("://" in trimmed) trimmed else "http://$trimmed"
            val uri = try {
                URI(withScheme)
            } catch (e: URISyntaxException) {
                return null
            }
            val scheme = uri.scheme?.lowercase() ?: return null
            if (scheme != "http" && scheme != "https") return null
            if (uri.userInfo != null || !uri.rawQuery.isNullOrEmpty() || uri.rawFragment != null) return null
            val path = uri.path.orEmpty()
            if (path.isNotEmpty() && path != "/") return null
            val host = uri.host ?: return null
            if (!HueHttps.isHomeAddress(host)) return null
            val port = if (uri.port == -1) DEFAULT_PORT else uri.port
            if (port !in 1..65535) return null
            return try {
                HomeTarget(host, port, scheme == "https")
            } catch (e: IllegalArgumentException) {
                null
            }
        }
    }
}

/** Home Assistant refused the token or the call. The message never includes the token or the answer. */
class HomeRefused(val status: Int) : IOException("home assistant refused the connection")

internal sealed class HouseMatch {
    data object Unknown : HouseMatch()
    data object Ambiguous : HouseMatch()
    data class One(val entity: HomeEntity) : HouseMatch()
}

internal object HouseNames {
    /** [allowed] is the whole allow list. Names of anything else are dropped here, before Muse can see them. */
    fun visible(all: List<HomeEntity>, allowed: Set<String>): List<HomeEntity> {
        val kept = all.filter { it.id in allowed && HomeIds.kind(it.id) == it.kind }
        return HomeKind.entries.flatMap { kind ->
            kept.filter { it.kind == kind }.sortedBy { it.name.lowercase() }.take(MAX_PER_KIND)
        }
    }

    fun resolve(entities: List<HomeEntity>, said: String): HouseMatch {
        val hits = entities.filter { Rooms.match(listOf(it.name), said) == it.name }
        return when (hits.size) {
            0 -> HouseMatch.Unknown
            1 -> HouseMatch.One(hits[0])
            else -> HouseMatch.Ambiguous
        }
    }
}

/**
 * Reads the three domains and calls one service. There is no general request: paths outside [STATES] and the
 * four service calls are refused before any byte is sent.
 */
object HouseApi {
    fun states(http: HouseHttp, token: String): HouseCatalog {
        val answer = http.call("GET", STATES, null, token)
        val list = try {
            JSONArray(answer)
        } catch (e: JSONException) {
            throw IOException("unreadable answer")
        }
        val found = ArrayList<HomeEntity>()
        for (index in 0 until list.length()) readEntity(list.optJSONObject(index))?.let(found::add)
        var truncated = false
        val kept = HomeKind.entries.flatMap { kind ->
            val mine = found.filter { it.kind == kind }.sortedBy { it.name.lowercase() }
            if (mine.size > MAX_PER_KIND) truncated = true
            mine.take(MAX_PER_KIND)
        }
        return HouseCatalog(kept, truncated)
    }

    internal fun activate(http: HouseHttp, token: String, id: String, on: Boolean?) {
        val kind = HomeIds.kind(id) ?: throw IOException("not allowed")
        val path = servicePath(kind, on)
        http.call("POST", path, JSONObject().put("entity_id", id).toString(), token)
    }

    private fun servicePath(kind: HomeKind, on: Boolean?): String = when (kind) {
        HomeKind.SCENE, HomeKind.SCRIPT -> {
            if (on != null) throw IOException("not allowed")
            "/api/services/${domain(kind)}/turn_on"
        }
        HomeKind.SWITCH -> when (on) {
            true -> "/api/services/switch/turn_on"
            false -> "/api/services/switch/turn_off"
            null -> throw IOException("not allowed")
        }
    }

    private fun domain(kind: HomeKind) = when (kind) {
        HomeKind.SCENE -> "scene"
        HomeKind.SCRIPT -> "script"
        HomeKind.SWITCH -> "switch"
    }

    private fun readEntity(item: JSONObject?): HomeEntity? {
        if (item == null) return null
        val id = item.opt("entity_id") as? String ?: return null
        val kind = HomeIds.kind(id) ?: return null
        val raw = item.optJSONObject("attributes")?.opt("friendly_name") as? String ?: return null
        val name = stripControls(raw).replace(Regex("\\s+"), " ").trim().take(NAME_MAX).takeIf { it.isNotEmpty() }
            ?: return null
        val on = if (kind == HomeKind.SWITCH) item.opt("state") == "on" else null
        return HomeEntity(id, name, kind, on)
    }
}

/** The allow list is checked before a service is called, so a bug cannot reach an entity the person did not choose. */
object HouseGate {
    fun visible(catalog: HouseCatalog, allowed: Set<String>) = HouseNames.visible(catalog.entities, allowed)

    fun activate(http: HouseHttp, token: String, allowed: Set<String>, id: String, on: Boolean?) {
        val kind = HomeIds.kind(id) ?: throw IOException("not allowed")
        if (id !in allowed) throw IOException("not allowed")
        when (kind) {
            HomeKind.SCENE, HomeKind.SCRIPT -> if (on != null) throw IOException("not allowed")
            HomeKind.SWITCH -> if (on == null) throw IOException("not allowed")
        }
        HouseApi.activate(http, token, id, on)
    }
}

/**
 * One Home Assistant on the home network. Redirects are not followed: the token must not leave [base].
 * The test constructor talks to a local mock; production always goes through [HomeTarget].
 */
class HouseHttp internal constructor(private val base: HttpUrl, private val checkHome: Boolean) {
    constructor(target: HomeTarget) : this(target.url(), true)

    private val client by lazy {
        OkHttpClient.Builder()
            .followRedirects(false)
            .followSslRedirects(false)
            .proxy(Proxy.NO_PROXY)
            .connectTimeout(4, TimeUnit.SECONDS)
            .readTimeout(8, TimeUnit.SECONDS)
            .callTimeout(10, TimeUnit.SECONDS)
            .build()
    }

    internal fun call(method: String, path: String, body: String?, token: String): String {
        if (!HomeToken.isValid(token)) throw HomeRefused(401)
        if (!permitted(method, path)) throw IOException("unsupported request")
        if (checkHome && !HueHttps.isHomeAddress(base.host)) throw IOException("not a home address")
        val url = base.newBuilder().encodedPath(path).build()
        if (url.scheme != base.scheme || url.host != base.host || url.port != base.port) {
            throw IOException("not a home address")
        }
        val request = Request.Builder().url(url)
            .header("Authorization", "Bearer $token")
            .header("Accept", "application/json")
            .method(method, body?.toRequestBody(JSON))
            .build()
        try {
            client.newCall(request).execute().use { response ->
                if (response.code == 301 || response.code == 302 || response.code == 303 ||
                    response.code == 307 || response.code == 308 || !response.isSuccessful
                ) {
                    if (response.code == 401 || response.code == 403) throw HomeRefused(response.code)
                    throw IOException("home assistant does not answer")
                }
                val source = response.body?.source() ?: throw IOException("empty answer")
                if (source.request(MAX_ANSWER_BYTES + 1)) throw IOException("answer too large")
                return source.buffer.readUtf8()
            }
        } catch (e: HomeRefused) {
            throw e
        } catch (e: IOException) {
            if (e.message in QUIET) throw e
            throw IOException("home assistant does not answer")
        }
    }

    private fun permitted(method: String, path: String) = when (method) {
        "GET" -> path == STATES
        "POST" -> path in SERVICE_PATHS
        else -> false
    }

    companion object {
        private val JSON = "application/json".toMediaType()
        private val QUIET = setOf(
            "unsupported request", "not a home address", "home assistant does not answer",
            "answer too large", "empty answer",
        )

        /** A mock server on the loopback address. Production uses the [HomeTarget] constructor. */
        internal fun forTests(base: HttpUrl) = HouseHttp(base, false)
    }
}

/** The allow list, as the screen last read it. Blocking. */
interface HouseHost {
    @Throws(IOException::class)
    fun list(): List<HomeEntity>

    @Throws(IOException::class)
    fun run(entity: HomeEntity, on: Boolean?)
}

/** `home.list` and `home.run`. Names come from the allow list only; entity ids are not returned. */
class HouseCommands(private val host: HouseHost) : CommandSet {
    override fun specs(): Map<String, JSONObject> = linkedMapOf(
        LIST to Specs.of(
            "List the Home Assistant scenes, scripts and switches the owner put on the allow list. " +
                "Nothing else in the house is visible or can be controlled.",
            JSONObject(),
            JSONObject(),
        ),
        RUN to Specs.of(
            "Run one allowed scene or script, or turn one allowed switch on or off. Use a name from home.list. " +
                "Scenes and scripts take no `on`.",
            JSONObject().put("name", Specs.field("string", "A name from home.list.")),
            JSONObject().put("on", Specs.field("boolean", "For a switch only: turn it on or off.")),
        ),
    )

    override fun run(command: String, params: JSONObject): JSONObject? = when (command) {
        LIST -> list()
        RUN -> runOne(params)
        else -> null
    }

    private fun list(): JSONObject = reaching {
        val scenes = JSONArray()
        val scripts = JSONArray()
        val switches = JSONArray()
        for (entity in host.list()) {
            when (entity.kind) {
                HomeKind.SCENE -> scenes.put(entity.name)
                HomeKind.SCRIPT -> scripts.put(entity.name)
                HomeKind.SWITCH -> switches.put(JSONObject().put("name", entity.name).put("on", entity.on == true))
            }
        }
        Specs.ok(JSONObject().put("scenes", scenes).put("scripts", scripts).put("switches", switches))
    }

    private fun runOne(params: JSONObject): JSONObject {
        val said = Specs.text(params, "name", 80) ?: return Specs.error("name is required")
        val on = params.opt("on") as? Boolean
        if (params.has("on") && on == null) return Specs.error("on must be a boolean")
        return reaching {
            when (val match = HouseNames.resolve(host.list(), said)) {
                HouseMatch.Unknown -> Specs.error("unknown; use home.list")
                HouseMatch.Ambiguous -> Specs.error("that name matches more than one")
                is HouseMatch.One -> act(match.entity, on, params.has("on"))
            }
        }
    }

    private fun act(entity: HomeEntity, on: Boolean?, gaveOn: Boolean): JSONObject {
        when (entity.kind) {
            HomeKind.SCENE, HomeKind.SCRIPT -> {
                if (gaveOn) return Specs.error("on is only for a switch")
                host.run(entity, null)
            }
            HomeKind.SWITCH -> {
                if (on == null) return Specs.error("on is required for a switch")
                host.run(entity, on)
            }
        }
        val payload = JSONObject().put("name", entity.name).put("kind", entity.kind.name.lowercase())
        if (entity.kind == HomeKind.SWITCH) payload.put("on", on)
        return Specs.ok(payload)
    }

    private fun reaching(run: () -> JSONObject): JSONObject = try {
        run()
    } catch (e: HomeRefused) {
        Specs.error("home assistant refused the connection")
    } catch (e: IOException) {
        Specs.error("home assistant does not answer")
    }

    private companion object {
        const val LIST = "home.list"
        const val RUN = "home.run"
    }
}
