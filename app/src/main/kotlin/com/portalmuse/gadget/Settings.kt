package com.portalmuse.gadget

import android.content.Context
import com.portalmuse.core.AmbientBrightness
import com.portalmuse.core.AmbientSettings
import com.portalmuse.core.HomeIds
import com.portalmuse.core.TextSize
import com.portalmuse.core.Theme
import com.portalmuse.core.WakeVerification
import com.portalmuse.core.Identity
import com.portalmuse.core.NightSettings
import com.portalmuse.core.PresenceConfig
import com.portalmuse.core.QuietHours
import com.portalmuse.core.QuickPhrase
import com.portalmuse.core.Shortcut
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/** Non-secret settings, in the app's private storage. Tokens do not belong here. */
class Settings(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("settings", Context.MODE_PRIVATE)

    var dashboardUrl: String
        get() = prefs.getString("dashboard_url", null) ?: WELCOME_URL
        set(value) = prefs.edit().putString("dashboard_url", value).apply()

    /** The name the user gave their Muse, once read. */
    var museName: String?
        get() = prefs.getString("muse_name", null)
        set(value) = prefs.edit().putString("muse_name", value).apply()

    /** "Hey Muse" listening: off until the user chooses it. */
    var wakeWord: Boolean
        get() = prefs.getBoolean("wake_word", false)
        set(value) = prefs.edit().putBoolean("wake_word", value).apply()

    /**
     * "Stop" and "snooze" while an alarm, a timer or a reply plays, without the wake word.
     * Off until chosen: the microphone stays closed the rest of the time, and nothing is sent.
     */
    var quickPhrases: Boolean
        get() = prefs.getBoolean("quick_phrases", false)
        set(value) = prefs.edit().putBoolean("quick_phrases", value).apply()

    /** How long a snooze waits, on screen or by voice. One of [QuickPhrase.MINUTES]. */
    var snoozeMinutes: Int
        get() = QuickPhrase.minutes(prefs.getInt("snooze_minutes", QuickPhrase.DEFAULT_MINUTES))
        set(value) = prefs.edit().putInt("snooze_minutes", QuickPhrase.minutes(value)).apply()

    /** Replies in the written conversation are read aloud. */
    var spokenReplies: Boolean
        get() = prefs.getBoolean("spoken_replies", true)
        set(value) = prefs.edit().putBoolean("spoken_replies", value).apply()

    /** A wake phrase chosen by the owner; `null`: "Hey Muse". */
    var wakePhrase: String?
        get() = prefs.getString("wake_phrase", null)
        set(value) = prefs.edit().putString("wake_phrase", value).apply()

    /**
     * After Vosk accepts a phrase of your own, a trained model must agree. Off until chosen, so Vosk alone
     * still decides. "Hey Muse" does not use this.
     */
    var wakeVerify: Boolean
        get() = prefs.getBoolean("wake_verify", false)
        set(value) = prefs.edit().putBoolean("wake_verify", value).apply()

    /** Probability the trained model must reach. Kept inside the range the check allows. */
    var wakeVerifyThreshold: Float
        get() = WakeVerification.threshold(prefs.getFloat("wake_verify_threshold", WakeVerification.DEFAULT_THRESHOLD))
        set(value) = prefs.edit().putFloat("wake_verify_threshold", WakeVerification.threshold(value)).apply()

    /** The words that wake the device, as written on screen. */
    val wakeName: String
        get() = wakePhrase?.split(' ')?.joinToString(" ") { word -> word.replaceFirstChar { it.uppercase() } }
            ?: "Hey Muse"

    /** "Hey Muse" sensitivity: 0 low, 1 normal, 2 high (the SDK's settings). */
    var wakeSensitivity: Int
        get() = prefs.getInt("wake_sensitivity", 1).coerceIn(0, 2)
        set(value) = prefs.edit().putInt("wake_sensitivity", value).apply()

    /** Messages written from the Portal go into a separate conversation. */
    var separateChat: Boolean
        get() = prefs.getBoolean("separate_chat", false)
        set(value) = prefs.edit().putBoolean("separate_chat", value).apply()

    /** That conversation's identifier, created once; `null` for the main one. */
    fun chatSession(): String? {
        if (!separateChat) return null
        return prefs.getString("chat_session", null) ?: java.util.UUID.randomUUID().toString()
            .also { prefs.edit().putString("chat_session", it).apply() }
    }

    fun forgetChatSession() =
        prefs.edit().remove("chat_session").remove("ambient_session").remove("tiles_session").apply()

    /** The conversation of the requests for tiles, created once. */
    fun tilesSession(): String = prefs.getString("tiles_session", null) ?: java.util.UUID.randomUUID().toString()
        .also { prefs.edit().putString("tiles_session", it).apply() }

    /** Errors open the diagnostics panel on their own, over the home screen. Off: they stay in the list and in logcat. */
    var diagnosticsOnError: Boolean
        get() = prefs.getBoolean("diagnostics_on_error", false)
        set(value) = prefs.edit().putBoolean("diagnostics_on_error", value).apply()

    /** Another conversation for the requests for tiles, when Muse takes no more of them in the current one. */
    fun renewTilesSession(): String {
        prefs.edit().remove("tiles_session").apply()
        return tilesSession()
    }

    /** Short sounds in video calls: your turn, not understood. */
    var callSounds: Boolean
        get() = prefs.getBoolean("call_sounds", true)
        set(value) = prefs.edit().putBoolean("call_sounds", value).apply()

    /** After each answer in a call, the Portal asks Muse to show it as tiles. */
    var callTiles: Boolean
        get() = prefs.getBoolean("call_tiles", true)
        set(value) = prefs.edit().putBoolean("call_tiles", value).apply()

    /** The conversation of the automatic screen updates, created once. */
    fun ambientSession(): String = prefs.getString("ambient_session", null) ?: java.util.UUID.randomUUID().toString()
        .also { prefs.edit().putString("ambient_session", it).apply() }

    /** Another conversation for the automatic screen updates, when Muse takes no more of them in the current one. */
    fun renewAmbientSession(): String {
        prefs.edit().remove("ambient_session").apply()
        return ambientSession()
    }

    /** The Portal asks Muse for screen updates on its own. */
    var proactive: Boolean
        get() = prefs.getBoolean("proactive", true)
        set(value) = prefs.edit().putBoolean("proactive", value).apply()

    var proactiveDoneAt: Long
        get() = prefs.getLong("proactive_done", 0)
        set(value) = prefs.edit().putLong("proactive_done", value).apply()

    /** "Look at this" photos that are sent are also stored in Muse's files. */
    var keepPhotos: Boolean
        get() = prefs.getBoolean("keep_photos", true)
        set(value) = prefs.edit().putBoolean("keep_photos", value).apply()

    /** Muse is told after the app crashes. */
    var crashReports: Boolean
        get() = prefs.getBoolean("crash_reports", true)
        set(value) = prefs.edit().putBoolean("crash_reports", value).apply()

    /** Calls show Muse in video; otherwise voice only. */
    var videoCalls: Boolean
        get() = prefs.getBoolean("video_calls", true)
        set(value) = prefs.edit().putBoolean("video_calls", value).apply()

    /**
     * After the wake phrase, if the call hears nothing or cannot connect, open a voice note instead.
     * On until turned off: that path is the same one as a typed message.
     */
    var voiceNoteFallback: Boolean
        get() = prefs.getBoolean("voice_note_fallback", true)
        set(value) = prefs.edit().putBoolean("voice_note_fallback", value).apply()

    /** The latest messages button: the screen is shared, it can be removed. */
    var historyShown: Boolean
        get() = prefs.getBoolean("history_shown", true)
        set(value) = prefs.edit().putBoolean("history_shown", value).apply()

    /** "Look at this" photos: off until the user chooses them. */
    var cameraAllowed: Boolean
        get() = prefs.getBoolean("camera_allowed", false)
        set(value) = prefs.edit().putBoolean("camera_allowed", value).apply()

    /** Room loudness for presence. Off until the owner turns it on. Nothing is recorded. */
    var presenceSound: Boolean
        get() = prefs.getBoolean("presence_sound", false)
        set(value) = prefs.edit().putBoolean("presence_sound", value).apply()

    /** On-device face check for presence. Off until the owner turns it on. Pictures are not kept. */
    var presenceCamera: Boolean
        get() = prefs.getBoolean("presence_camera", false)
        set(value) = prefs.edit().putBoolean("presence_camera", value).apply()

    /** Wake phrase only when a face looks at the screen. Off until the owner turns it on. */
    var faceToWake: Boolean
        get() = prefs.getBoolean("face_to_wake", false)
        set(value) = prefs.edit().putBoolean("face_to_wake", value).apply()

    /** How long an empty room waits before the screen sleeps. */
    var presenceEmptyMinutes: Int
        get() = prefs.getInt("presence_empty_minutes", PresenceConfig.DEFAULT_EMPTY_MINUTES).coerceIn(1, 180)
        set(value) = prefs.edit().putInt("presence_empty_minutes", value.coerceIn(1, 180)).apply()

    fun presenceConfig() = PresenceConfig(
        sound = presenceSound,
        camera = presenceCamera,
        faceToWake = faceToWake,
        emptyAfterMillis = presenceEmptyMinutes * 60_000L,
    )

    /** Photo rotation, in degrees, set on screen. */
    var photoRotation: Int
        get() = prefs.getInt("photo_rotation", 0)
        set(value) = prefs.edit().putInt("photo_rotation", value).apply()

    /** Muse may use Bluetooth: off until the user chooses it. */
    var theme: Theme
        get() = Theme.byId(prefs.getString("theme", null))
        set(value) = prefs.edit().putString("theme", value.id).apply()

    var textSize: TextSize
        get() = TextSize.byId(prefs.getString("text_size", null))
        set(value) = prefs.edit().putString("text_size", value.id).apply()

    /** The parts of the home page the owner turned off, by identifier. */
    var hiddenWidgets: Set<String>
        get() = prefs.getStringSet("hidden_widgets", null).orEmpty().toSet()
        set(value) = prefs.edit().putStringSet("hidden_widgets", value).apply()

    /** The rooms whose lights have a button on the home page. */
    var homeRooms: Set<String>
        get() = prefs.getStringSet("home_rooms", null).orEmpty().toSet()
        set(value) = prefs.edit().putStringSet("home_rooms", value).apply()

    /** Whether Muse may switch the Hue lights, once a bridge is paired. */
    var lightsForMuse: Boolean
        get() = prefs.getBoolean("lights_for_muse", true)
        set(value) = prefs.edit().putBoolean("lights_for_muse", value).apply()

    /**
     * Whether Muse may run the Home Assistant allow list. Off until the person allows it, and still nothing
     * is called until an address, a token and an allow list exist.
     */
    var homeForMuse: Boolean
        get() = prefs.getBoolean("home_for_muse", false)
        set(value) = prefs.edit().putBoolean("home_for_muse", value).apply()

    /** Scene, script and switch ids the person chose. Anything else is dropped. */
    var homeAllowed: Set<String>
        get() = prefs.getStringSet("home_allowed", null).orEmpty().filter(HomeIds::isAllowed).toSet()
        set(value) {
            val kept = value.filter(HomeIds::isAllowed).toSet()
            val buttons = prefs.getStringSet("home_buttons", null).orEmpty().filter { HomeIds.isScene(it) && it in kept }
            prefs.edit().putStringSet("home_allowed", kept).putStringSet("home_buttons", buttons.toSet()).apply()
        }

    /** Scenes from [homeAllowed] with a button on the home page. */
    var homeButtons: Set<String>
        get() {
            val allowed = homeAllowed
            return prefs.getStringSet("home_buttons", null).orEmpty()
                .filter { HomeIds.isScene(it) && it in allowed }.toSet()
        }
        set(value) {
            val allowed = homeAllowed
            prefs.edit().putStringSet("home_buttons", value.filter { HomeIds.isScene(it) && it in allowed }.toSet())
                .apply()
        }

    var bluetoothAllowed: Boolean
        get() = prefs.getBoolean("bluetooth_allowed", false)
        set(value) = prefs.edit().putBoolean("bluetooth_allowed", value).apply()

    /** Bluetooth devices accepted on screen: address to name. */
    val bluetoothDevices: Map<String, String>
        get() = try {
            val stored = JSONObject(prefs.getString("bluetooth_devices", null) ?: "{}")
            stored.keys().asSequence().associateWith { stored.getString(it) }
        } catch (e: JSONException) {
            emptyMap()
        }

    fun rememberBluetoothDevice(address: String, name: String?) = synchronized(Settings) {
        val next = JSONObject(bluetoothDevices + (address to name.orEmpty()))
        prefs.edit().putString("bluetooth_devices", next.toString()).apply()
    }

    fun forgetBluetoothDevices() = prefs.edit().remove("bluetooth_devices").apply()

    /** Muse may use the screen (pictures, pages, banners, questions, frame, shortcuts, night). */
    var screenAllowed: Boolean
        get() = prefs.getBoolean("screen_allowed", true)
        set(value) = prefs.edit().putBoolean("screen_allowed", value).apply()

    /** The home buttons chosen by Muse; empty for the original ones. */
    var customShortcuts: List<Shortcut>
        get() = try {
            val list = JSONArray(prefs.getString("shortcuts", null) ?: "[]")
            (0 until list.length()).map { list.getJSONObject(it) }
                .map { Shortcut(it.getString("label"), it.getString("message")) }
        } catch (e: JSONException) {
            emptyList()
        }
        set(value) {
            val list = JSONArray(value.map { JSONObject().put("label", it.label).put("message", it.message) })
            prefs.edit().putString("shortcuts", list.toString()).apply()
        }

    val shortcuts: List<Shortcut>
        get() = customShortcuts.takeIf { screenAllowed && it.isNotEmpty() } ?: Shortcut.DEFAULTS

    val night: NightSettings
        get() {
            val default = NightSettings()
            val forced = prefs.getInt("night_forced", -1)
            return NightSettings(
                scheduled = prefs.getBoolean("night_scheduled", default.scheduled),
                startMinute = prefs.getInt("night_start", default.startMinute),
                endMinute = prefs.getInt("night_end", default.endMinute),
                forced = if (forced < 0) null else forced == 1,
                forcedUntil = prefs.getLong("night_forced_until", 0),
            )
        }

    /** The menu and Muse can both change night mode: one change at a time. */
    fun changeNight(change: (NightSettings) -> NightSettings): NightSettings = synchronized(Settings) {
        val next = change(night)
        prefs.edit()
            .putBoolean("night_scheduled", next.scheduled)
            .putInt("night_start", next.startMinute)
            .putInt("night_end", next.endMinute)
            .putInt("night_forced", next.forced?.let { if (it) 1 else 0 } ?: -1)
            .putLong("night_forced_until", next.forcedUntil)
            .apply()
        next
    }

    /**
     * Backlight that follows the room. Applied only when a light sensor exists; without one the menu hides
     * this and the window is left alone. Automatic is the starting point, with a darker or brighter shift.
     */
    var roomLight: AmbientSettings
        get() = AmbientSettings(
            automatic = prefs.getBoolean("light_auto", true),
            offset = prefs.getInt("light_offset", 0),
            darkTheme = prefs.getBoolean("light_dark", false),
        )
        set(value) {
            prefs.edit()
                .putBoolean("light_auto", value.automatic)
                .putInt(
                    "light_offset",
                    value.offset.coerceIn(AmbientBrightness.OFFSET_MIN, AmbientBrightness.OFFSET_MAX),
                )
                .putBoolean("light_dark", value.darkTheme)
                .apply()
        }

    /** Quiet hours and a one-gesture pause. Stored here so both survive a restart. */
    val quiet: QuietHours
        get() {
            val default = QuietHours()
            val forced = prefs.getInt("quiet_forced", -1)
            return QuietHours(
                scheduled = prefs.getBoolean("quiet_scheduled", default.scheduled),
                startMinute = prefs.getInt("quiet_start", default.startMinute),
                endMinute = prefs.getInt("quiet_end", default.endMinute),
                pausedUntil = prefs.getLong("quiet_paused_until", 0),
                forced = if (forced < 0) null else forced == 1,
                forcedUntil = prefs.getLong("quiet_forced_until", 0),
            )
        }

    /** The menu, the home button and Muse can all change quiet hours: one change at a time. */
    fun changeQuiet(change: (QuietHours) -> QuietHours): QuietHours = synchronized(Settings) {
        val next = change(quiet)
        prefs.edit()
            .putBoolean("quiet_scheduled", next.scheduled)
            .putInt("quiet_start", next.startMinute)
            .putInt("quiet_end", next.endMinute)
            .putLong("quiet_paused_until", next.pausedUntil)
            .putInt("quiet_forced", next.forced?.let { if (it) 1 else 0 } ?: -1)
            .putLong("quiet_forced_until", next.forcedUntil)
            .apply()
        next
    }

    /** The Portal's Bluetooth name before pairing, to restore afterwards. */
    var savedBluetoothName: String?
        get() = prefs.getString("saved_bt_name", null)
        set(value) {
            prefs.edit().putString("saved_bt_name", value).commit()
        }

    /** Created exactly once, never changed afterwards. */
    @Synchronized
    fun identity(): Identity {
        prefs.getString("identity_mac", null)?.let { return Identity(it) }
        val identity = Identity.generate()
        check(prefs.edit().putString("identity_mac", identity.mac).commit()) { "identity not saved" }
        return identity
    }

    companion object {
        const val WELCOME_URL = "file:///android_asset/welcome.html"
    }
}
