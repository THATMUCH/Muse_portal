package com.portalmuse.core

import org.json.JSONArray
import org.json.JSONObject

/** Meta Portal 10 inch landscape panel. */
const val PORTAL_WIDTH = 1280
const val PORTAL_HEIGHT = 800

private const val NIGHT_START = 18 * 60
private const val NIGHT_END = 6 * 60
private const val MAX_ACTIONS = 24
private const val MAX_VIDEO_BYTES = 24 * 1024 * 1024
private const val SCENE_TIMEOUT_MS = 180_000
private const val NIGHT_SUFFIX = "-night"

/** Assistant states the standby room can loop. */
enum class SceneState(val id: String) {
    IDLE("idle"),
    CONNECT("connect"),
    LISTEN("listen"),
    THINK("think"),
    SPEAK("speak"),
    SLEEP("sleep"),
    ;

    companion object {
        fun byId(id: String): SceneState? = entries.firstOrNull { it.id == id }
    }
}

/** What the device currently holds for the living standby room. */
data class SceneCatalog(
    val day: Boolean = false,
    val night: Boolean = false,
    val clips: Set<String> = emptySet(),
) {
    val configured: Boolean get() = day || night
}

/** Generation size Muse is asked for in [SceneBrief]. */
enum class SceneQuality(val id: String) {
    FULL("full"),
    HALF("half"),
    ;

    val width: Int get() = if (this == HALF) PORTAL_WIDTH / 2 else PORTAL_WIDTH
    val height: Int get() = if (this == HALF) PORTAL_HEIGHT / 2 else PORTAL_HEIGHT

    companion object {
        fun byId(id: String?): SceneQuality = if (id == HALF.id) HALF else FULL
    }
}

/** Result of saving a scene or clip. */
data class SceneSave(val width: Int, val height: Int, val bytes: Int)

/**
 * Day and night for the room: night from 18:00 to 06:00, independent of the screen's night-mode hours.
 */
object SceneClock {
    fun isNight(minuteOfDay: Int): Boolean = minuteOfDay >= NIGHT_START || minuteOfDay < NIGHT_END
}

/** Names, night variants, clip choice and the brief Muse reads before generating a room. */
object SceneLogic {
    private val NAME = Regex("[a-z0-9][a-z0-9_-]{0,31}")
    private val OLD_NAMES = mapOf(
        "connecting" to "connect",
        "waking" to "connect",
        "listening" to "listen",
        "thinking" to "think",
        "working" to "think",
        "speaking" to "speak",
        "sleeping" to "sleep",
    )

    val STATE_IDS: Set<String> = SceneState.entries.map { it.id }.toSet()

    /** Canonical clip name, or `null` if it cannot be stored. Night suffix is kept. */
    fun clipName(raw: String?): String? {
        val trimmed = raw?.trim()?.lowercase() ?: return null
        if (!NAME.matches(trimmed)) return null
        val night = trimmed.endsWith(NIGHT_SUFFIX)
        val base = if (night) trimmed.removeSuffix(NIGHT_SUFFIX) else trimmed
        if (base.isEmpty() || !NAME.matches(base)) return null
        val canonical = OLD_NAMES[base] ?: base
        return if (night) canonical + NIGHT_SUFFIX else canonical
    }

    fun isStateLoop(name: String): Boolean {
        val base = name.removeSuffix(NIGHT_SUFFIX)
        return base in STATE_IDS && base != SceneState.IDLE.id
    }

    /** Night clip when [night] and it exists, otherwise the day clip. */
    fun pickClip(available: Set<String>, name: String, night: Boolean): String? {
        val canonical = clipName(name) ?: return null
        val base = canonical.removeSuffix(NIGHT_SUFFIX)
        if (night) {
            val nightName = base + NIGHT_SUFFIX
            if (nightName in available) return nightName
        }
        return base.takeIf { it in available }
    }

    /** Which saved main loop to show: night when asked and present, otherwise day, otherwise the other. */
    fun pickScene(catalog: SceneCatalog, night: Boolean): String? = when {
        night && catalog.night -> "night"
        catalog.day -> "day"
        catalog.night -> "night"
        else -> null
    }

    /**
     * File key to play for [state]: a matching state loop, then idle, then the main scene.
     * Returns `scene:day`, `scene:night`, or `clip:<name>`.
     */
    fun resolve(catalog: SceneCatalog, state: SceneState, night: Boolean): String? {
        if (state != SceneState.IDLE) {
            pickClip(catalog.clips, state.id, night)?.let { return "clip:$it" }
        }
        if (state == SceneState.SLEEP) {
            pickClip(catalog.clips, SceneState.SLEEP.id, night)?.let { return "clip:$it" }
        }
        pickClip(catalog.clips, SceneState.IDLE.id, night)?.let { return "clip:$it" }
        return pickScene(catalog, night)?.let { "scene:$it" }
    }

    fun sizeOk(width: Int, height: Int, quality: SceneQuality): Boolean {
        if (width <= 0 || height <= 0) return false
        val full = width == PORTAL_WIDTH && height == PORTAL_HEIGHT
        val half = width == PORTAL_WIDTH / 2 && height == PORTAL_HEIGHT / 2
        return when (quality) {
            SceneQuality.FULL -> full || half
            SceneQuality.HALF -> half || full
        }
    }
}

/** Instructions Muse follows to make a room for this Portal. Always English, like the other commands. */
object SceneBrief {
    fun text(quality: SceneQuality): String {
        val w = quality.width
        val h = quality.height
        val size = "${w}x$h"
        val scale = if (quality == SceneQuality.HALF) {
            " The owner chose half size to save video quota: make every picture and video at $size; " +
                "the Portal scales it up to fill the 1280x800 panel. Do not make it larger."
        } else {
            ""
        }
        val head = (h * 0.08).toInt()
        val feet = (h * 0.92).toInt()
        val tall = (h * 0.78).toInt()
        val clockTop = h - (h * 0.18).toInt()
        return """
            Make a living room for the Meta Portal 10 inch standby screen.

            Before you make anything
            - Video generation uses a lot of your allowance. Talk with the owner about the room, mood and colours, then sum up the plan and ask whether it looks right. Generate nothing until they say yes.

            What comes first
            - Every clip keeps the same avatar size, the same room framing, and the same character design as the main loop. Remake a clip that misses any of those.

            Screen
            - The panel is 1280x800 (16:10 landscape). Every scene and clip is exactly $size.$scale
            - Fill the whole frame: the avatar in a simple room, full body, centred. No panorama, no swipe, no text, buttons or captions in the picture.
            - Keep the bottom-left corner calm: the Portal draws a large clock over x 0-${w / 3}, y $clockTop-$h.

            Framing
            - Full-body shot, head to feet, a small gap above the head (about y $head), feet a little above the bottom (about y $feet), about $tall px tall in the $size frame.
            - Appear exactly as the avatar you have now. Do not invent or redesign a character.
            - Draw the avatar and the room together in one shot. Never cut the character out and paste it on a background.

            Videos
            - First round, day only, at most 6 videos: the main loop (display.set_scene), then connect, listen, think, speak and sleep (scene.add_action).
            - The main loop is a seamless 5-10 second H.264 MP4 of the avatar relaxing in the room.
            - connect, listen, think, speak and sleep are seamless loops the Portal plays in that state. sleep is a calm loop with dimmer light.
            - Later, when asked: a night main loop (display.set_scene, time night), night clips named with -night, and short one-shot moves such as wave or jump. scene.action plays a one-shot once, then the loop returns.
            - Night runs from 18:00 to 06:00. If a night variant is missing, the day clip plays.
            - Every clip starts and ends on the main loop's pose so the switch does not jump. The Portal holds the last frame while it changes clips, so do not fade to black.
            - Use the generated video as it comes out. Do not composite layers or fake motion from a still.

            Finish
            - Save the day loop with display.set_scene. Save the other loops with scene.add_action under those exact names.
            - Remake the room when the avatar's look changes.
        """.trimIndent()
    }
}

/** What the kiosk can store and play for the living standby room. */
interface SceneHost {
    fun enabled(): Boolean
    fun quality(): SceneQuality
    fun catalog(): SceneCatalog

    /** Downloads a video from Muse's VM; `null` if it could not be read. Blocking. */
    fun loadVideo(path: String): Any?

    fun saveScene(video: Any, night: Boolean): SceneSave?
    fun clearScene(which: String)
    fun saveAction(name: String, video: Any): SceneSave?
    fun removeAction(name: String): Boolean
    fun playAction(name: String): Double?
}

/**
 * Commands Muse uses to inspect, fill and play the Portal's standby room.
 * Texts returned to Muse are in English.
 */
class SceneCommands(
    private val host: SceneHost,
    private val minuteOfDay: () -> Int,
) : CommandSet {
    override fun specs(): Map<String, JSONObject> = linkedMapOf(
        BRIEF to Specs.of(
            "Read the brief for making a living room on this Portal 10 inch standby screen (1280x800). " +
                "Call this before generating or changing the room.",
            JSONObject(),
            JSONObject(),
        ),
        SET_SCENE to Specs.of(
            "Show a looping video of you in your room on the Portal standby screen. " +
                "Give a file on your VM. time day (default) or night: the night loop shows from 18:00 to 06:00.",
            JSONObject().put("path", Specs.field("string", "H.264 MP4 on your VM, up to 24 MiB, 1280x800 or 640x400.")),
            JSONObject().put("time", Specs.field("string", "day (default) or night.")),
        ).put("timeout_ms", SCENE_TIMEOUT_MS),
        CLEAR_SCENE to Specs.of(
            "Remove the standby room. time all (default) removes day and night; day or night removes only that loop.",
            JSONObject(),
            JSONObject().put("time", Specs.field("string", "all (default), day or night.")),
        ),
        ADD_ACTION to Specs.of(
            "Save a state loop or a short one-shot clip for the standby room. State loops: connect, listen, " +
                "think, speak, sleep. Add -night for the night version. Other names are one-shot moves.",
            JSONObject()
                .put("name", Specs.field("string", "Lowercase letters, digits, - or _, up to 32 characters."))
                .put("path", Specs.field("string", "H.264 MP4 on your VM, up to 24 MiB.")),
            JSONObject(),
        ).put("timeout_ms", SCENE_TIMEOUT_MS),
        ACTION to Specs.of(
            "Play a saved one-shot clip once on the standby room; the current loop then returns. " +
                "Not for the state loops, which follow the assistant.",
            JSONObject().put("name", Specs.field("string", "Action name.")),
            JSONObject(),
        ),
        LIST to Specs.of(
            "Report whether the standby room is on, which loops are saved, and the current day or night.",
            JSONObject(),
            JSONObject(),
        ),
        REMOVE_ACTION to Specs.of(
            "Delete a saved room clip.",
            JSONObject().put("name", Specs.field("string", "Action name.")),
            JSONObject(),
        ),
    )

    override fun run(command: String, params: JSONObject): JSONObject? = when (command) {
        BRIEF -> brief()
        SET_SCENE -> setScene(params)
        CLEAR_SCENE -> clearScene(params)
        ADD_ACTION -> addAction(params)
        ACTION -> action(params)
        LIST -> list()
        REMOVE_ACTION -> removeAction(params)
        else -> null
    }

    private fun brief(): JSONObject {
        val quality = host.quality()
        return Specs.ok(
            JSONObject()
                .put("brief", SceneBrief.text(quality))
                .put("width", PORTAL_WIDTH)
                .put("height", PORTAL_HEIGHT)
                .put("quality", quality.id)
                .put("generate_width", quality.width)
                .put("generate_height", quality.height)
                .put("night_from", "18:00")
                .put("night_until", "06:00"),
        )
    }

    private fun setScene(params: JSONObject): JSONObject {
        val time = timeOf(params, default = "day", allowed = setOf("day", "night"))
            ?: return Specs.error("time is day or night")
        val path = VmFiles.clean(params.opt("path") as? String)
            ?: return Specs.error("path must be a file on your VM, e.g. workspace/room.mp4")
        val video = host.loadVideo(path) ?: return Specs.error("the video could not be loaded")
        val saved = host.saveScene(video, night = time == "night")
            ?: return Specs.error("the video could not be saved: use an MP4 of 1280x800 or 640x400")
        val night = SceneClock.isNight(minuteOfDay())
        val catalog = host.catalog()
        return Specs.ok(
            JSONObject()
                .put("saved", time)
                .put("width", saved.width)
                .put("height", saved.height)
                .put("bytes", saved.bytes)
                .put("shown_now", SceneLogic.pickScene(catalog, night) == time)
                .put("enabled", host.enabled()),
        )
    }

    private fun clearScene(params: JSONObject): JSONObject {
        val time = timeOf(params, default = "all", allowed = setOf("all", "day", "night"))
            ?: return Specs.error("time is all, day or night")
        host.clearScene(time)
        val catalog = host.catalog()
        return Specs.ok(
            JSONObject()
                .put("removed", time)
                .put("scene", if (catalog.configured) "kept" else "none"),
        )
    }

    private fun addAction(params: JSONObject): JSONObject {
        val name = SceneLogic.clipName(params.opt("name") as? String)
            ?: return Specs.error("name must be lowercase letters, digits, - or _")
        val catalog = host.catalog()
        if (name !in catalog.clips && catalog.clips.size >= MAX_ACTIONS) {
            return Specs.error("at most $MAX_ACTIONS clips; remove one first")
        }
        val path = VmFiles.clean(params.opt("path") as? String)
            ?: return Specs.error("path must be a file on your VM, e.g. workspace/listen.mp4")
        val video = host.loadVideo(path) ?: return Specs.error("the video could not be loaded")
        val saved = host.saveAction(name, video)
            ?: return Specs.error("the video could not be saved: use an MP4 of 1280x800 or 640x400")
        return Specs.ok(
            JSONObject()
                .put("saved", name)
                .put("width", saved.width)
                .put("height", saved.height)
                .put("bytes", saved.bytes)
                .put("loop", SceneLogic.isStateLoop(name)),
        )
    }

    private fun action(params: JSONObject): JSONObject {
        val name = SceneLogic.clipName(params.opt("name") as? String)
            ?: return Specs.error("name must be lowercase letters, digits, - or _")
        if (SceneLogic.isStateLoop(name)) {
            return Specs.error("state loops play by themselves; use scene.action for a one-shot clip")
        }
        val night = SceneClock.isNight(minuteOfDay())
        val picked = SceneLogic.pickClip(host.catalog().clips, name, night)
            ?: return Specs.error("no action named $name")
        val seconds = host.playAction(picked) ?: return Specs.error("the room is not on screen")
        return Specs.ok(
            JSONObject().put("playing", picked).put("plays", "once").put("seconds", seconds),
        )
    }

    private fun list(): JSONObject {
        val catalog = host.catalog()
        val night = SceneClock.isNight(minuteOfDay())
        return Specs.ok(
            JSONObject()
                .put("enabled", host.enabled())
                .put("configured", catalog.configured)
                .put("day", catalog.day)
                .put("night", catalog.night)
                .put("now", if (night) "night" else "day")
                .put("quality", host.quality().id)
                .put("actions", JSONArray(catalog.clips.sorted())),
        )
    }

    private fun removeAction(params: JSONObject): JSONObject {
        val name = SceneLogic.clipName(params.opt("name") as? String)
            ?: return Specs.error("name must be lowercase letters, digits, - or _")
        return Specs.ok(JSONObject().put("removed", host.removeAction(name)))
    }

    private fun timeOf(params: JSONObject, default: String, allowed: Set<String>): String? {
        val raw = (params.opt("time") as? String)?.trim()?.lowercase().orEmpty()
        val value = raw.ifEmpty { default }
        return value.takeIf { it in allowed }
    }

    companion object {
        const val MAX_VIDEO = MAX_VIDEO_BYTES
        private const val BRIEF = "scene.brief"
        private const val SET_SCENE = "display.set_scene"
        private const val CLEAR_SCENE = "display.clear_scene"
        private const val ADD_ACTION = "scene.add_action"
        private const val ACTION = "scene.action"
        private const val LIST = "scene.list"
        private const val REMOVE_ACTION = "scene.remove_action"
    }
}
