package com.portalmuse.gadget

import com.portalmuse.core.Alarm
import com.portalmuse.core.GentleWake
import com.portalmuse.core.QuietHours
import com.portalmuse.core.Countdown
import com.portalmuse.core.HomeEntity
import com.portalmuse.core.RecipeMove
import com.portalmuse.core.Room
import com.portalmuse.core.Routine
import com.portalmuse.core.Widget
import com.portalmuse.core.TileSet
import com.portalmuse.core.Stations
import android.content.res.Configuration
import android.content.Context
import android.graphics.Bitmap
import android.app.AlertDialog
import com.portalmuse.core.tr
import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Rect
import android.media.AudioManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Base64
import android.util.Log
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowManager
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.TextView
import android.widget.Toast
import com.portalmuse.core.AskResult
import com.portalmuse.core.CameraTurn
import com.portalmuse.core.CameraUser
import com.portalmuse.core.DiagFormat
import com.portalmuse.core.FaceSight
import com.portalmuse.core.QuickAction
import com.portalmuse.core.QuickListen
import com.portalmuse.core.QuickListenEvent
import com.portalmuse.core.QuickPhrase
import com.portalmuse.core.LoadedPicture
import com.portalmuse.core.Notice
import com.portalmuse.core.PhotoResult
import com.portalmuse.core.PresenceConfig
import com.portalmuse.core.PresenceWatch
import com.portalmuse.core.Question
import com.portalmuse.core.ScreenWish
import com.portalmuse.core.WakeAnswer
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.time.LocalDate
import kotlin.concurrent.thread
import kotlin.math.abs

private const val TAG = "PortalMuse"
private const val CORNER_DP = 80
private const val KEYBOARD_MIN_DP = 150
private const val HOLD_MS = 2_000L
private const val RETRY_MS = 15_000L
private const val MAX_HOME_VIDEO_BYTES = 12L * 1024 * 1024
private const val TICK_MS = 5_000L
private const val NIGHT_WAKE_MS = 30_000L
private const val SHORTCUT_SCHEME = "portal-shortcut"
private const val TIMER_SCHEME = "portal-timer"
private const val CARD_SCHEME = "portal-card"
private const val CHIP_SCHEME = "portal-chip"
private const val LIGHT_SCHEME = "portal-light"
private const val QUIET_SCHEME = "portal-quiet"
private const val SCENE_SCHEME = "portal-scene"
/** How often the home page asks the bridge for the state of its buttons. */
private const val HOME_LIGHTS_MS = 30_000L
private const val NEWS_IDLE_MINUTES = 5
private const val NEWS_FROM_FEED = 4
/** Let the photo camera finish closing before presence opens it again. */
private const val CAMERA_HANDOFF_MS = 700L
private const val SENSOR_RETRY_MS = 30_000L
private const val CHIP_ALARMS = 2
private const val QUIET_COLOR = 0xFFF5C451.toInt()

/** Full screen dashboard. Hidden menu: hold the bottom left corner. */
class KioskActivity : Activity(), ScreenPresenter {
    private lateinit var settings: Settings
    private lateinit var menu: MaintenanceMenu
    private lateinit var diagnostics: DiagnosticsPanel
    private var orientationShown = 0
    private lateinit var conversation: ConversationPanel
    private lateinit var phone: CallPanel
    private lateinit var wakeHint: TextView
    private lateinit var shown: ScreenOverlay
    private lateinit var photoFrame: PhotoFrame
    private lateinit var dimmer: NightDimmer
    private lateinit var roomLight: RoomLight
    private lateinit var glow: SunriseGlow
    private lateinit var questions: QuestionPanel
    private lateinit var photos: PhotoPanel
    private lateinit var apps: AppPanel
    private lateinit var feed: FeedPanel
    private lateinit var hub: HubPanel
    private lateinit var alarm: TimerPanel
    private lateinit var wakeUp: AlarmPanel
    private lateinit var lights: LightsPanel
    private lateinit var tiles: TilesPanel
    private lateinit var recipe: RecipePanel
    private var calling = false
    private lateinit var page: WebPanel
    private lateinit var notices: Notices
    private var keyboardShown = false
    /** Last touch: at night, the screen stays lit for a moment afterwards. */
    private var lastTouch = 0L
    /** Last use, touch or panel: the photo frame waits from this point. */
    private var lastUse = SystemClock.elapsedRealtime()
    private var swallowGesture = false
    private val ticker = object : Runnable {
        override fun run() {
            refreshAmbience()
            updateListening()
            if (::phone.isInitialized && !phone.isOpen && !conversation.isOpen) Proactive.check(this@KioskActivity)
            if (SystemClock.elapsedRealtime() - homeLightsAt >= HOME_LIGHTS_MS) showLightsOnHome()
            // A new day changes the count.
            if (countedOn != LocalDate.now()) showCountdownsOnHome()
            handler.postDelayed(this, TICK_MS)
        }
    }
    private var listener: WakeListener? = null
    /** Short phrases while an alarm, a timer or a reply plays. Closed whenever that sound stops. */
    private val quickListen = QuickListen()
    private var quickListener: QuickPhraseListener? = null
    private val presenceWatch = PresenceWatch(PresenceConfig())
    private val cameraTurn = CameraTurn()
    private var presenceCamera: PresenceCamera? = null
    private var levelMeter: LevelMeter? = null
    private var presenceAsleep = false
    private var cameraRunning = false
    private var meterRunning = false
    /** Do not open the presence camera again until the photo or the call has released the device. */
    private var cameraFreeAt = 0L
    private var cameraRetryAt = 0L
    private var meterRetryAt = 0L
    private val reopenPresenceCamera = Runnable { syncPresenceSensors() }
    private var countedOn: LocalDate? = null
    /** The rooms behind the home page's light buttons, in their order. */
    private var homeLights = emptyList<Room>()
    private var homeLightsAt = 0L
    /** The scenes behind the home page's scene buttons, in their order. */
    private var homeScenes = emptyList<HomeEntity>()
    private var resumed = false
    private val avatarChanged: () -> Unit = {
        showAvatarOnHome()
        if (conversation.isOpen) conversation.reloadAvatar()
        if (phone.isOpen) phone.reloadAvatar()
    }
    private lateinit var root: FrameLayout
    private lateinit var web: WebView
    private lateinit var errorBanner: TextView
    private lateinit var pairingBanner: TextView
    private val handler = Handler(Looper.getMainLooper())
    private val openMenu = Runnable { menu.show() }
    private val retry = Runnable { loadDashboard() }
    private var touchStartX = 0f
    private var touchStartY = 0f
    private var loadFailed = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        settings = Settings(this)
        menu = MaintenanceMenu(
            this, settings, onWakeWordChanged = ::restartListening, onQuickPhraseChanged = ::restartQuickListen,
            onHomeChanged = ::homeChanged,
            tell = { conversation.sendShortcut(it) },
            reload = {
                web.clearHistory()
                loadDashboard()
            },
            onDiagnostics = { diagnostics.open() },
            onBrightnessChanged = { if (::roomLight.isInitialized) roomLight.applySettings() },
        )
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        root = FrameLayout(this)
        Ui.apply(settings.theme)
        orientationShown = resources.configuration.orientation
        web = createWebView()
        errorBanner = banner(Gravity.TOP or Gravity.CENTER_HORIZONTAL)
        pairingBanner = banner(Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL)
        root.addView(web, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        // Above the page, under every panel: the warm colour of a gentle wake.
        glow = SunriseGlow(this, root)
        root.addView(errorBanner)
        conversation = ConversationPanel(
            this, root, onCall = { phone.open() }, onMore = ::showMore, onAudio = ::updateQuickListen,
        ) {
            updateListening()
            panelsChanged()
        }
        phone = CallPanel(
            this, root,
            onHangUp = { shown.close() },
            onWakeFailed = { conversation.listenFromWake() },
            onCaptured = { conversation.sendCaptured(it) },
        ) {
            conversation.covered = phone.isOpen
            // A call takes the microphone: the short listener has to release it first.
            updateQuickListen()
            updateListening()
            panelsChanged()
        }
        phone.onNeedCamera = { claimCamera(CameraUser.VIDEO_CALL) }
        phone.onFreeCamera = { freeCamera(CameraUser.VIDEO_CALL) }
        // The Portal's volume buttons set the volume of Muse's voice.
        volumeControlStream = AudioManager.STREAM_MUSIC
        // Above the panels: you look at what Muse shows while talking to it.
        shown = ScreenOverlay(this, root, ::sendShownToPhone) { panelsChanged() }
        page = WebPanel(this, root, ::sendLinkToPhone) { panelsChanged() }
        hub = HubPanel(this, root) { panelsChanged() }
        feed = FeedPanel(this, root, onAsk = { conversation.sendShortcut(it) }, onStale = ::refreshFeed) {
            panelsChanged()
        }
        apps = AppPanel(this, root) { panelsChanged() }
        photoFrame = PhotoFrame(this, root)
        dimmer = NightDimmer(this, root) { if (::roomLight.isInitialized) roomLight.onDimmed() }
        roomLight = RoomLight(this, settings, dimmer, ::showThemeOnHome)
        // A question and the banners go above everything, even at night.
        photos = PhotoPanel(this, root) {
            updateListening()
            panelsChanged()
        }
        photos.onNeedCamera = { claimCamera(CameraUser.CAPTURE) }
        photos.onFreeCamera = { freeCamera(CameraUser.CAPTURE) }
        questions = QuestionPanel(this, root) {
            panelsChanged()
        }
        alarm = TimerPanel(this, root) { panelsChanged() }
        lights = LightsPanel(this, root) { panelsChanged() }
        recipe = RecipePanel(this, root) { panelsChanged() }
        tiles = TilesPanel(this, root) { panelsChanged() }
        wakeUp = AlarmPanel(this, root) { panelsChanged() }
        notices = Notices(this, root) { refreshAmbience() }
        diagnostics = DiagnosticsPanel(this, root) { settings.diagnosticsOnError }
        root.addView(pairingBanner)
        wakeHint = TextView(this).apply {
            text = tr("Say “Hey Muse”", "Dites « Hey Muse »")
            textSize = 16f
            setTextColor(Ui.FAINT)
            visibility = View.GONE
            val margin = Ui.dp(this@KioskActivity, 24)
            layoutParams = FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.BOTTOM or Gravity.START)
                .apply { setMargins(margin, margin, margin, margin + Ui.dp(this@KioskActivity, 10)) }
        }
        // Under the panels, which cover the screen when open.
        root.addView(wakeHint, root.indexOfChild(errorBanner) + 1)
        setContentView(root)
        root.viewTreeObserver.addOnGlobalLayoutListener {
            val visible = Rect()
            root.getWindowVisibleDisplayFrame(visible)
            val hidden = root.rootView.height - visible.bottom
            keyboardShown = hidden > KEYBOARD_MIN_DP * resources.displayMetrics.density
            conversation.keyboardShown = keyboardShown
        }
        // Restores the original Bluetooth name if the app was killed during pairing.
        if (!PairingStatus.open) GadgetService.restoreBluetoothName(this)
        // The service keeps the Muse session, even after leaving the kiosk.
        startForegroundService(Intent(this, GadgetService::class.java).setAction(GadgetService.ACTION_CONNECT))
        loadDashboard()
    }

    /** The text size the owner chose, for every text drawn by the app. */
    override fun attachBaseContext(base: Context) {
        val configuration = Configuration(base.resources.configuration)
        configuration.fontScale = Settings(base).textSize.scale
        super.attachBaseContext(base.createConfigurationContext(configuration))
    }

    /** Turned upright or back: the screens are built again, unless a call or a conversation is going on. */
    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (newConfig.orientation != orientationShown && ::phone.isInitialized && !phone.isOpen && !conversation.isOpen) {
            recreate()
        }
    }

    private fun showThemeOnHome() {
        if (!::web.isInitialized || web.url != Settings.WELCOME_URL) return
        // In a dark room the black theme is drawn on the home page only. Panels keep the colours they were
        // built with: rebuilding them would interrupt a call.
        val theme = if (::roomLight.isInitialized) roomLight.displayedTheme() else settings.theme
        Ui.apply(theme)
        val colors = JSONObject().put("surface", theme.surface).put("accent", theme.accent)
            .put("clock", theme.clock).put("muted", theme.muted).put("scale", settings.textSize.scale.toDouble())
        web.evaluateJavascript("window.setTheme && window.setTheme($colors)", null)
    }

    override fun onStart() {
        super.onStart()
        TimerCenter.onChange = ::timersChanged
        AlarmCenter.onChange = ::alarmsChanged
        AlarmCenter.onSunrise = ::refreshAmbience
        RadioCenter.onChange = ::showChipsOnHome
        AvatarStore.observe(avatarChanged)
        showAvatarOnHome()
        PairingStatus.observe {
            conversation.refresh()
            showShortcutsOnHome()
            updateListening()
            pairingBanner.text = PairingStatus.message
            pairingBanner.visibility = if (PairingStatus.message == null) View.GONE else View.VISIBLE
        }
    }

    override fun onStop() {
        PairingStatus.observe(null)
        AvatarStore.remove(avatarChanged)
        // No listening once the kiosk is off screen: the call is hung up.
        TimerCenter.onChange = null
        AlarmCenter.onChange = null
        AlarmCenter.onSunrise = null
        RadioCenter.onChange = null
        page.close()
        hub.close()
        apps.close()
        feed.close()
        lights.close()
        questions.cancel()
        photos.cancel()
        notices.clear()
        photoFrame.close()
        shown.close()
        phone.close()
        conversation.close("kiosk stopped")
        handler.removeCallbacks(openMenu)
        super.onStop()
    }

    override fun onResume() {
        super.onResume()
        KioskReturn.inFront(this, true)
        web.onResume()
        resumed = true
        ScreenBridge.presenter = this
        updateQuickListen()
        updateListening()
        lastUse = SystemClock.elapsedRealtime()
        showShortcutsOnHome()
        timersChanged()
        alarmsChanged()
        showCardsOnHome()
        showLayoutOnHome()
        showCountdownsOnHome()
        showLightsOnHome()
        showScenesOnHome()
        ticker.run()
        if (::roomLight.isInitialized) roomLight.start()
    }

    override fun onPause() {
        KioskReturn.inFront(this, false)
        resumed = false
        ScreenBridge.presenter = null
        handler.removeCallbacks(ticker)
        if (::roomLight.isInitialized) roomLight.stop()
        updateQuickListen()
        updateListening()
        syncPresenceSensors()
        web.onPause()
        super.onPause()
    }

    override fun onDestroy() {
        quickListener?.stop()
        quickListener = null
        handler.removeCallbacksAndMessages(null)
        stopPresenceCamera()
        stopLevelMeter()
        if (::diagnostics.isInitialized) diagnostics.stop()
        web.destroy()
        super.onDestroy()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) {
            hideSystemBars()
            if (!conversation.isOpen) conversation.refresh()
            showShortcutsOnHome()
        }
        updateQuickListen()
        updateListening()
        if (::phone.isInitialized) syncPresenceSensors()
    }

    /** The sensitivity is only read when listening starts. */
    private fun restartListening() {
        listener?.stop()
        listener = null
        updateListening()
    }

    /**
     * "Hey Muse" only listens if the user enabled it and the kiosk is alone on screen: no menu, voice note or
     * call. It also stays quiet while the short "stop" listener holds the microphone.
     */
    private fun updateListening() {
        if (!::wakeHint.isInitialized || !::phone.isInitialized) return
        val minute = Clock.minuteOfDay()
        val now = System.currentTimeMillis()
        val suppressed = settings.quiet.active(minute, now)
        val wanted = resumed && hasWindowFocus() && settings.wakeWord && !suppressed &&
            !conversation.isOpen && !phone.isOpen && !phone.holdsAudio &&
            !(::photos.isInitialized && photos.isOpen) &&
            !PairingStatus.open && checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED &&
            SecretStore(this).pairing != null && quickListener == null
        if (wanted && listener == null) {
            // The wake listener needs the microphone to itself. Presence loudness then rides that stream.
            stopLevelMeter()
            val phrase = settings.wakePhrase?.takeIf { PhraseWake.available(this) }
            val sensitivity = settings.wakeSensitivity
            val detector: () -> WakeDetector? =
                if (phrase == null) ({ WakeWordEngine.create(sensitivity) })
                else ({
                    val verify = if (settings.wakeVerify) settings.wakeVerifyThreshold else null
                    PhraseWake.detector(applicationContext, phrase, verify)
                })
            val name = if (phrase == null) "Hey Muse" else settings.wakeName
            listener = WakeListener(
                detector, name, ::woken, ::listeningFailed,
                onLevel = ::onPresenceLevel,
                allowWake = ::allowWake,
            ).also { it.start() }
        } else if (!wanted) {
            listener?.stop()
            listener = null
        }
        showListening(settings.wakeWord && suppressed, settings.quiet.untilText(minute, now))
        if (::photos.isInitialized) syncPresenceSensors()
    }

    /** The built-in page shows listening itself, under the avatar; other pages get a label. */
    private fun showListening(quiet: Boolean = false, until: String? = null) {
        val listening = listener != null
        val home = web.url == Settings.WELCOME_URL
        val say = if (!quiet) tr("Say “${settings.wakeName}”", "Dites « ${settings.wakeName} »")
        else if (until == null) tr("Not listening", "Écoute coupée")
        else tr("Not listening until $until", "Écoute coupée jusqu'à $until")
        val button = when {
            !settings.wakeWord -> null
            quiet -> tr("Listen again", "Réécouter")
            else -> tr("Don't listen for 1 h", "Ne pas écouter pendant 1 h")
        }
        wakeHint.text = say
        wakeHint.setTextColor(if (quiet) QUIET_COLOR else Ui.FAINT)
        wakeHint.setOnClickListener(if (quiet) View.OnClickListener { resumeListening() } else null)
        if (home) {
            web.evaluateJavascript(
                "window.setListening && window.setListening($listening, ${JSONObject.quote(say)}, $quiet)", null,
            )
            val script = "window.setQuietButton && window.setQuietButton(" +
                "${button != null}, ${JSONObject.quote(button ?: "")}, $quiet)"
            web.evaluateJavascript(script, null)
        }
        wakeHint.visibility = if ((listening || quiet) && !home) View.VISIBLE else View.GONE
    }

    /** 30 minutes, 1 hour or 2 hours, then listening returns on its own. */
    private fun askQuietPause() {
        val choices = listOf(
            tr("30 minutes", "30 minutes") to QuietHours.THIRTY_MINUTES,
            tr("1 hour", "1 heure") to QuietHours.ONE_HOUR,
            tr("2 hours", "2 heures") to QuietHours.TWO_HOURS,
        )
        AlertDialog.Builder(this, android.R.style.Theme_Material_Light_Dialog_Alert)
            .setTitle(tr("Don't listen for…", "Ne pas écouter pendant…"))
            .setItems(choices.map { it.first }.toTypedArray()) { _, which ->
                settings.changeQuiet { it.pause(choices[which].second, System.currentTimeMillis()) }
                updateListening()
            }
            .setNegativeButton(tr("Cancel", "Annuler"), null)
            .show()
    }

    private fun resumeListening() {
        settings.changeQuiet { it.resume(Clock.minuteOfDay(), System.currentTimeMillis()) }
        updateListening()
    }

    /**
     * Opens the on-device listener only while an alarm, a timer or a spoken reply is playing, and closes it
     * as soon as that stops. Samples never leave the device.
     */
    private fun updateQuickListen() {
        if (!::phone.isInitialized || !::conversation.isInitialized) return
        val enabled = settings.quickPhrases && PhraseWake.available(this) && resumed && hasWindowFocus() &&
            checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        val free = !phone.isOpen && !phone.holdsAudio && !conversation.holdsMicrophone
        when (quickListen.update(
            enabled, AlarmCenter.ringing != null, TimerCenter.ringing.isNotEmpty(), conversation.readingAloud, free,
        )) {
            true -> openQuickListen()
            false -> closeQuickListen()
            null -> Unit
        }
    }

    private fun openQuickListen() {
        if (quickListener != null) return
        listener?.stop()
        listener = null
        showListening()
        val grammar = QuickPhrase.grammar(PhraseWake.modelLanguage(this), settings.snoozeMinutes)
        quickListener = QuickPhraseListener(this, grammar, ::onQuickPhrase, ::quickListenFailed).also { it.start() }
        Trace.info(DiagFormat.quickListen(QuickListenEvent.OPENED))
    }

    private fun closeQuickListen() {
        val running = quickListener ?: return
        quickListener = null
        running.stop()
        Trace.info(DiagFormat.quickListen(QuickListenEvent.CLOSED))
        updateListening()
    }

    /** The recognizer or the microphone did not start. The gate stays open so this does not retry at once. */
    private fun quickListenFailed() {
        quickListener?.stop()
        quickListener = null
        Trace.info(DiagFormat.quickListen(QuickListenEvent.UNAVAILABLE))
        updateListening()
    }

    private fun onQuickPhrase(action: QuickAction) {
        when (action) {
            QuickAction.STOP -> {
                if (AlarmCenter.ringing != null) AlarmCenter.stopRinging()
                if (TimerCenter.ringing.isNotEmpty()) TimerCenter.stopRinging()
                if (conversation.readingAloud) conversation.stopReading()
            }
            // Snooze is for the alarm. A timer or a reply keeps playing, and listening stays with it.
            QuickAction.SNOOZE -> if (AlarmCenter.ringing != null) AlarmCenter.snooze(settings.snoozeMinutes)
        }
    }

    /** The snooze time changed, or the feature was switched: rebuild the listener if it is already open. */
    private fun restartQuickListen() {
        if (::wakeUp.isInitialized) wakeUp.refresh()
        if (quickListener != null) {
            quickListen.update(false, alarm = false, timer = false, speech = false, microphoneFree = true)
            closeQuickListen()
        }
        updateQuickListen()
    }

    private fun panelsChanged() {
        if (!::notices.isInitialized) return
        // A call starts with a clear screen, and its tiles leave with it.
        val changed = phone.isOpen != calling
        calling = phone.isOpen
        if (changed) tiles.close()
        tiles.overCall = phone.isOpen
        phone.tilesBottom = if (tiles.isOpen && phone.isOpen) tiles.bottomDp else 0
        shown.bottomRoom = conversation.isOpen || phone.isOpen
        apps.bottomRoom = conversation.isOpen || phone.isOpen
        page.bottomRoom = conversation.isOpen || phone.isOpen
        RadioCenter.hold(phone.isOpen || conversation.isOpen || AlarmCenter.ringing != null)
        lastUse = SystemClock.elapsedRealtime()
        refreshAmbience()
        pauseHomeAvatar()
    }

    /** A panel asks for attention: no photo frame and no dimming. */
    private fun busy() =
        phone.isOpen || conversation.isOpen || shown.isOpen || questions.isOpen || photos.isOpen || apps.isOpen ||
            feed.isOpen || hub.isOpen || alarm.isOpen || wakeUp.isOpen || page.isOpen || lights.isOpen || tiles.isOpen || recipe.isOpen || PairingStatus.open

    /** Applies night mode and opens or closes the photo frame, depending on the time and inactivity. */
    private fun refreshAmbience() {
        if (!::notices.isInitialized || !::glow.isInitialized) return
        val now = SystemClock.elapsedRealtime()
        presenceWatch.config = settings.presenceConfig()
        val hold = !resumed || busy()
        val pausedStep = presenceWatch.setPaused(hold, now)
        val ticked = if (hold) pausedStep else presenceWatch.tick(now)
        applyWish(pausedStep.wish)
        applyWish(ticked.wish)
        val night = settings.night.isNight(Clock.minuteOfDay(), System.currentTimeMillis())
        val rising = AlarmCenter.paint()
        val wasDimmed = dimmer.dimmed
        val wasRising = glow.showing
        val free = !busy() && !keyboardShown
        // A touch lifts the colour for a moment, as it does the night cover, without stopping the ramp.
        val peek = lastTouch != 0L && now - lastTouch < NIGHT_WAKE_MS && AlarmCenter.ringing == null
        val showGlow = rising != null && !peek
        val watches = settings.presenceSound || settings.presenceCamera
        val wasOpen = photoFrame.isOpen
        val urgent = notices.hasUrgent
        if (showGlow) {
            // The ramp is the light in the room: night mode and an empty-room sleep do not cover it.
            photoFrame.close()
            dimmer.apply(night = false, brightness = rising.brightness)
            glow.show(rising)
        } else if (watches && presenceAsleep && free && !urgent && !peek) {
            glow.show(null)
            val frame = if (!night && settings.screenAllowed) FrameStore.load(this) else null
            val news = if (!night && settings.screenAllowed) ambientNews() else emptyList()
            if (frame == null && news.isEmpty()) {
                photoFrame.close()
                dimmer.apply(night = true, brightness = null)
            } else {
                dimmer.apply(night = false, brightness = null)
                photoFrame.open(frame, news)
            }
        } else {
            glow.show(null)
            val cover = night && free && !urgent && !peek
            dimmer.apply(cover, brightness = null)
            // While someone is here, or the empty-room wait has not finished, stay on the home screen.
            val allowed = !night && free && settings.screenAllowed && !watches
            val frame = if (allowed) FrameStore.load(this) else null
            val news = if (allowed) ambientNews() else emptyList()
            val idleMillis = (frame?.idleMinutes ?: NEWS_IDLE_MINUTES) * 60_000L
            if (frame == null && news.isEmpty()) {
                photoFrame.close()
            } else if (wasOpen || (resumed && hasWindowFocus() && now - lastUse >= idleMillis)) {
                photoFrame.open(frame, news)
            }
        }
        holdNotices()
        syncPresenceSensors()
        // In the dark there is no point decoding the home video.
        if (wasOpen != photoFrame.isOpen || wasDimmed != dimmer.dimmed || wasRising != glow.showing) pauseHomeAvatar()
    }

    private fun applyWish(wish: ScreenWish) {
        if (wish == ScreenWish.UNCHANGED) return
        val now = SystemClock.elapsedRealtime()
        if (wish == ScreenWish.SLEEP) {
            presenceAsleep = true
            return
        }
        presenceAsleep = false
        lastUse = now
        lastTouch = now
    }

    /** Runs on the microphone thread. The samples stay there; only the level is kept. */
    private fun onPresenceLevel(rms: Int) {
        val step = presenceWatch.noteLevel(rms, SystemClock.elapsedRealtime())
        if (step.wish == ScreenWish.UNCHANGED) return
        handler.post {
            applyWish(step.wish)
            if (::notices.isInitialized) refreshAmbience()
        }
    }

    private fun onPresenceFaces(faces: List<FaceSight>) {
        val step = presenceWatch.noteFaces(faces, SystemClock.elapsedRealtime())
        if (step.wish == ScreenWish.UNCHANGED) return
        applyWish(step.wish)
        if (::notices.isInitialized) refreshAmbience()
    }

    /** On the listening thread. A refusal is a status line, with no audio in it. */
    private fun allowWake(): Boolean {
        if (presenceWatch.wake(SystemClock.elapsedRealtime()) == WakeAnswer.ALLOW) return true
        Trace.info(DiagFormat.wakeRefused())
        return false
    }

    private fun claimCamera(user: CameraUser) {
        handler.removeCallbacks(reopenPresenceCamera)
        cameraFreeAt = Long.MAX_VALUE
        cameraTurn.claim(user)
        stopPresenceCamera()
    }

    private fun freeCamera(user: CameraUser) {
        cameraTurn.release(user)
        cameraFreeAt = SystemClock.elapsedRealtime() + CAMERA_HANDOFF_MS
        handler.postDelayed(reopenPresenceCamera, CAMERA_HANDOFF_MS)
    }

    private fun syncPresenceSensors() {
        if (!::phone.isInitialized || !::photos.isInitialized) return
        if (shouldRunCamera()) {
            if (presenceCamera == null) {
                presenceCamera = PresenceCamera(
                    applicationContext,
                    rotation = { settings.photoRotation },
                    onFaces = ::onPresenceFaces,
                    onFailure = {
                        cameraRetryAt = SystemClock.elapsedRealtime() + SENSOR_RETRY_MS
                        stopPresenceCamera()
                    },
                ).also { it.open() }
                cameraTurn.claim(CameraUser.PRESENCE)
                if (!cameraRunning) Trace.info("presence: camera on")
                cameraRunning = true
            }
        } else if (presenceCamera != null) {
            stopPresenceCamera()
            if (cameraTurn.holder == CameraUser.PRESENCE) cameraTurn.release(CameraUser.PRESENCE)
        }
        if (shouldRunMeter()) {
            if (levelMeter == null) {
                levelMeter = LevelMeter(::onPresenceLevel) { reason ->
                    meterRetryAt = SystemClock.elapsedRealtime() + SENSOR_RETRY_MS
                    stopLevelMeter()
                    Toast.makeText(this, reason, Toast.LENGTH_LONG).show()
                }.also { it.start() }
                if (!meterRunning) Trace.info("presence: sound level on")
                meterRunning = true
            }
        } else if (levelMeter != null) {
            stopLevelMeter()
        }
    }

    private fun shouldRunCamera(): Boolean {
        if (!resumed || !hasWindowFocus()) return false
        val now = SystemClock.elapsedRealtime()
        if (now < cameraFreeAt || now < cameraRetryAt) return false
        if (!cameraTurn.presenceMayOpen) return false
        if (!settings.presenceCamera && !settings.faceToWake) return false
        return checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
    }

    private fun shouldRunMeter(): Boolean {
        if (!resumed || !settings.presenceSound || listener != null) return false
        if (SystemClock.elapsedRealtime() < meterRetryAt) return false
        if (phone.isOpen || phone.holdsAudio || conversation.isOpen || photos.isOpen) return false
        return checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
    }

    private fun stopPresenceCamera() {
        val camera = presenceCamera ?: return
        presenceCamera = null
        if (cameraRunning) Trace.info("presence: camera off")
        cameraRunning = false
        camera.close()
    }

    private fun stopLevelMeter() {
        val meter = levelMeter ?: return
        levelMeter = null
        if (meterRunning) Trace.info("presence: sound level off")
        meterRunning = false
        meter.stop()
    }

    /** What Muse has to say on the idle screen: the cards, then the first suggestions of the feed. */
    private fun ambientNews(): List<Info> {
        val muse = settings.museName ?: "Muse"
        val cards = CardStore.load(this).map {
            val kind = if (it.important) tr("Do not miss", "À ne pas manquer") else tr("From $muse", "De la part de $muse")
            Info(kind, it.icon, it.title, it.text, it.important)
        }
        val suggestions = FeedStore.load(this)?.items.orEmpty().take(NEWS_FROM_FEED).map {
            Info(tr("In your feed", "Dans votre fil"), it.icon, it.title, it.text, picture = it.image as? File)
        }
        return cards + suggestions
    }

    /** Shows the exchange when it can; during a call or a conversation the message leaves quietly. */
    private fun toPhone(message: String) {
        if (!conversation.isOpen && !phone.isOpen) return conversation.sendShortcut(message)
        val chat = MuseSession.chat(settings.chatSession())
            ?: return Toast.makeText(this, tr("Muse is unreachable.", "Muse est injoignable."), Toast.LENGTH_LONG).show()
        Toast.makeText(this, tr("Sending to your phone…", "Envoi vers votre téléphone…"), Toast.LENGTH_LONG).show()
        thread(name = "to-phone") {
            try {
                chat.sendText(message)
            } catch (e: IOException) {
                Log.w(TAG, "to phone: failed (${e.javaClass.simpleName})")
            }
        }
    }

    private fun sendShownToPhone(heading: String?) {
        val what = heading?.let { tr(" (“$it”)", " (« $it »)") }.orEmpty()
        toPhone(
            tr(
                "Send to our conversation, so that I have it on my phone, what you just showed on the Portal$what.",
                "Envoie dans notre conversation, pour que je l'aie sur mon téléphone, ce que tu viens d'afficher sur le Portal$what.",
            ),
        )
    }

    private fun sendLinkToPhone(url: String) {
        toPhone(
            tr(
                "Give me this link in our conversation, to open it on my phone: $url",
                "Donne-moi ce lien dans notre conversation, pour l'ouvrir sur mon téléphone : $url",
            ),
        )
    }

    private fun showCardsOnHome() {
        if (!::web.isInitialized || web.url != Settings.WELCOME_URL) return
        val cards = if (settings.screenAllowed) CardStore.load(this) else emptyList()
        val list = JSONArray(
            cards.map {
                JSONObject().put("title", it.title).put("text", it.text.orEmpty()).put("icon", it.icon.orEmpty())
                    .put("important", it.important)
            },
        )
        web.evaluateJavascript("window.setCards && window.setCards($list)", null)
    }

    /** The next three counted dates. */
    private fun showCountdownsOnHome() {
        if (!::web.isInitialized || web.url != Settings.WELCOME_URL) return
        val today = LocalDate.now()
        val soon = Countdown.upcoming(CountdownStore.load(this), today).take(3)
        val list = JSONArray(
            soon.map { JSONObject().put("name", it.name).put("left", Countdown.label(it.daysLeft(today))) },
        )
        countedOn = today
        web.evaluateJavascript("window.setCountdowns && window.setCountdowns($list)", null)
    }

    private fun showLayoutOnHome() {
        if (!::web.isInitialized || web.url != Settings.WELCOME_URL) return
        val hidden = settings.hiddenWidgets
        val shown = JSONObject()
        for (widget in Widget.entries) shown.put(widget.id, widget.id !in hidden)
        web.evaluateJavascript("window.setLayout && window.setLayout($shown)", null)
    }

    /** The buttons of the chosen rooms, with their state as the bridge tells it. */
    private fun showLightsOnHome() {
        if (!::web.isInitialized || web.url != Settings.WELCOME_URL) return
        homeLightsAt = SystemClock.elapsedRealtime()
        val chosen = settings.homeRooms
        if (chosen.isEmpty() || !HueCenter.paired(this)) return drawHomeLights(emptyList())
        thread(name = "home-lights") {
            val rooms = try {
                HueCenter.rooms(applicationContext).filter { it.name in chosen }
            } catch (e: IOException) {
                emptyList()
            }
            web.post { if (web.url == Settings.WELCOME_URL) drawHomeLights(rooms) }
        }
    }

    private fun drawHomeLights(rooms: List<Room>) {
        homeLights = rooms
        val list = JSONArray(rooms.map { JSONObject().put("name", it.name).put("on", it.on) })
        web.evaluateJavascript("window.setLights && window.setLights($list)", null)
    }

    private fun lightTouched(position: Int) {
        val room = homeLights.getOrNull(position) ?: return
        // Shown at once; read again if the order fails.
        drawHomeLights(homeLights.map { if (it == room) it.copy(on = !it.on) else it })
        HueCenter.change(this, room.name, !room.on, null) { ok ->
            if (!ok) {
                Toast.makeText(this, HueCenter.unreachable(), Toast.LENGTH_LONG).show()
                showLightsOnHome()
            }
        }
    }

    /** Scene buttons. They do not toggle: a touch runs the scene. */
    private fun showScenesOnHome() {
        if (!::web.isInitialized || web.url != Settings.WELCOME_URL) return
        val chosen = settings.homeButtons
        if (chosen.isEmpty() || !HouseCenter.ready(this)) return drawHomeScenes(emptyList())
        thread(name = "home-scenes") {
            val scenes = try {
                HouseCenter.buttons(applicationContext)
            } catch (e: IOException) {
                null
            }
            web.post {
                if (web.url == Settings.WELCOME_URL && scenes != null) drawHomeScenes(scenes)
            }
        }
    }

    private fun drawHomeScenes(scenes: List<HomeEntity>) {
        homeScenes = scenes
        val list = JSONArray(scenes.map { JSONObject().put("name", it.name) })
        web.evaluateJavascript("window.setScenes && window.setScenes($list)", null)
    }

    private fun sceneTouched(position: Int) {
        val scene = homeScenes.getOrNull(position) ?: return
        HouseCenter.launch(this, scene.id)
    }

    /** The radio that plays and the next alarms, each removed with a touch. */
    private fun showChipsOnHome() {
        if (!::web.isInitialized || web.url != Settings.WELCOME_URL) return
        val chips = JSONArray()
        RadioCenter.station?.let { chips.put(JSONObject().put("id", "radio").put("text", "📻 ${it.name}")) }
        AlarmCenter.alarms().take(CHIP_ALARMS).forEach {
            val mark = if (it.gentle.enabled) "🌅" else "⏰"
            chips.put(JSONObject().put("id", "alarm-${it.id}").put("text", "$mark ${it.time}"))
        }
        web.evaluateJavascript("window.setChips && window.setChips($chips)", null)
    }

    private fun cardTouched(action: String) {
        val parts = action.split('-')
        val position = parts.getOrNull(1)?.toIntOrNull() ?: return
        val card = CardStore.load(this).getOrNull(position) ?: return
        if (parts[0] == "send") {
            val note = listOfNotNull(card.title, card.text).joinToString(" : ")
            conversation.sendShortcut(
                tr(
                    "Send me this note from the Portal in our conversation, to keep it on my phone: $note",
                    "Envoie-moi dans notre conversation cette note du Portal, pour la garder sur mon téléphone : $note",
                ),
            )
        } else {
            CardStore.remove(this, position)
            showCardsOnHome()
        }
    }

    private fun chipTouched(id: String) {
        if (id == "radio") {
            RadioCenter.stop()
            return
        }
        val alarmId = id.removePrefix("alarm-").toIntOrNull() ?: return
        val found = AlarmCenter.alarms().firstOrNull { it.id == alarmId } ?: return
        editAlarm(found)
    }

    /** Gentle wake, and a Hue room only when the owner allowed the lights. Removing still asks. */
    private fun editAlarm(found: Alarm) {
        val choices = intArrayOf(0, 5, 15, 30)
        val labels = arrayOf(
            tr("Off", "Non"),
            tr("5 minutes", "5 minutes"),
            tr("15 minutes", "15 minutes"),
            tr("30 minutes", "30 minutes"),
        )
        val selected = choices.indexOf(found.gentle.minutes).coerceAtLeast(0)
        val builder = AlertDialog.Builder(this, android.R.style.Theme_Material_Light_Dialog_Alert)
            .setTitle(tr("Gentle wake · ${found.time}", "Réveil en douceur · ${found.time}"))
            .setSingleChoiceItems(labels, selected) { _, which ->
                val latest = AlarmCenter.alarms().firstOrNull { it.id == found.id } ?: return@setSingleChoiceItems
                val wake = GentleWake.of(choices[which], latest.gentle.hueRoom, latest.gentle.hueLevel)
                AlarmCenter.gentle(found.id, wake)
            }
            .setPositiveButton(tr("Remove", "Supprimer")) { _, _ -> confirmRemove(found) }
            .setNegativeButton(tr("Close", "Fermer"), null)
        if (settings.lightsForMuse && HueCenter.paired(this)) {
            builder.setNeutralButton(tr("Room lights", "Lumières")) { _, _ ->
                val latest = AlarmCenter.alarms().firstOrNull { it.id == found.id } ?: return@setNeutralButton
                chooseSunriseRoom(latest)
            }
        }
        builder.show()
    }

    private fun confirmRemove(found: Alarm) {
        AlertDialog.Builder(this, android.R.style.Theme_Material_Light_Dialog_Alert)
            .setTitle(tr("Remove the ${found.time} alarm?", "Supprimer le réveil de ${found.time} ?"))
            .setPositiveButton(tr("Remove", "Supprimer")) { _, _ -> AlarmCenter.cancel(found.id) }
            .setNegativeButton(tr("Keep", "Garder"), null)
            .show()
    }

    /** A room climbs with the screen. Picking one turns a 15 minute ramp on if gentle wake was off. */
    private fun chooseSunriseRoom(alarm: Alarm) {
        val id = alarm.id
        thread(name = "sunrise-rooms") {
            val rooms = try {
                HueCenter.rooms(applicationContext)
            } catch (e: IOException) {
                null
            }
            runOnUiThread {
                if (isFinishing) return@runOnUiThread
                val current = AlarmCenter.alarms().firstOrNull { it.id == id } ?: return@runOnUiThread
                if (rooms == null) {
                    Toast.makeText(this, HueCenter.unreachable(), Toast.LENGTH_LONG).show()
                    return@runOnUiThread
                }
                if (rooms.isEmpty()) {
                    Toast.makeText(this, tr(
                        "No room yet: create one in the Hue app.",
                        "Aucune pièce : créez-en une dans l'application Hue.",
                    ), Toast.LENGTH_LONG).show()
                    return@runOnUiThread
                }
                val labels = ArrayList<String>()
                labels.add(tr("No room", "Aucune pièce"))
                for (room in rooms) {
                    val mark = if (room.id == current.gentle.hueRoom) " · ${current.gentle.hueLevel} %" else ""
                    labels.add(room.name + mark)
                }
                AlertDialog.Builder(this, android.R.style.Theme_Material_Light_Dialog_Alert)
                    .setTitle(tr("Room lights", "Lumières"))
                    .setItems(labels.toTypedArray()) { _, which ->
                        val latest = AlarmCenter.alarms().firstOrNull { it.id == id } ?: return@setItems
                        if (which == 0) {
                            AlarmCenter.gentle(id, GentleWake.of(latest.gentle.minutes, null, latest.gentle.hueLevel))
                        } else {
                            chooseSunriseLevel(latest, rooms[which - 1])
                        }
                    }
                    .setNegativeButton(tr("Close", "Fermer"), null)
                    .show()
            }
        }
    }

    private fun chooseSunriseLevel(alarm: Alarm, room: Room) {
        val levels = intArrayOf(30, 60, 100)
        val labels = levels.map { "$it %" }.toTypedArray()
        val selected = levels.indexOf(alarm.gentle.hueLevel).let { if (it < 0) 1 else it }
        AlertDialog.Builder(this, android.R.style.Theme_Material_Light_Dialog_Alert)
            .setTitle(room.name)
            .setSingleChoiceItems(labels, selected) { dialog, which ->
                val latest = AlarmCenter.alarms().firstOrNull { it.id == alarm.id } ?: alarm
                val minutes = latest.gentle.minutes.takeIf { latest.gentle.enabled } ?: GentleWake.DEFAULT_MINUTES
                AlarmCenter.gentle(alarm.id, GentleWake.of(minutes, room.id, levels[which]))
                dialog.dismiss()
            }
            .setNegativeButton(tr("Close", "Fermer"), null)
            .show()
    }

    private fun alarmsChanged() {
        if (!::notices.isInitialized) return
        if (AlarmCenter.ringing != null || AlarmCenter.paint() != null) photoFrame.close()
        wakeUp.refresh()
        showChipsOnHome()
        updateQuickListen()
        refreshAmbience()
    }

    private fun chooseRoutine() {
        AlertDialog.Builder(this, android.R.style.Theme_Material_Light_Dialog_Alert)
            .setTitle("Routines")
            .setItems(Routine.entries.map { it.label }.toTypedArray()) { _, which ->
                Routines.run(this, Routine.entries[which])
            }
            .setNegativeButton(tr("Close", "Fermer"), null)
            .show()
    }

    private fun chooseRadio() {
        val playing = RadioCenter.station
        val names = Stations.ALL.map { it.name } + listOfNotNull(playing?.let { tr("Stop the radio", "Arrêter la radio") })
        AlertDialog.Builder(this, android.R.style.Theme_Material_Light_Dialog_Alert)
            .setTitle("Radio")
            .setItems(names.toTypedArray()) { _, which ->
                val station = Stations.ALL.getOrNull(which)
                if (station == null) RadioCenter.stop() else RadioCenter.play(this, station)
            }
            .setNegativeButton(tr("Close", "Fermer"), null)
            .show()
    }

    override fun showRecipe() {
        photoFrame.close()
        recipe.open()
    }

    override fun moveRecipe(move: RecipeMove) = recipe.move(move)

    override fun showTiles(set: TileSet, pictures: Map<Int, Bitmap>) {
        photoFrame.close()
        tiles.overCall = phone.isOpen
        tiles.show(set, pictures)
    }

    override fun openUrl(url: String, title: String?) {
        photoFrame.close()
        page.bottomRoom = conversation.isOpen || phone.isOpen
        page.open(url, title)
    }

    /** "More": the Feed, messages, photo, radio and apps, depending on what is allowed. */
    private fun showMore() {
        val tiles = buildList {
            if (settings.screenAllowed) add(HubPanel.Tile(R.drawable.ic_feed, tr("Feed", "Fil")) { feed.open() })
            if (settings.historyShown) {
                add(HubPanel.Tile(R.drawable.ic_history, "Messages") { conversation.showHistory() })
            }
            if (settings.cameraAllowed) add(HubPanel.Tile(R.drawable.ic_camera, "Photo", ::look))
            add(HubPanel.Tile(R.drawable.ic_radio, "Radio", ::chooseRadio))
            if (HueCenter.paired(this@KioskActivity)) {
                add(HubPanel.Tile(R.drawable.ic_light, tr("Lights", "Lumières")) { lights.open() })
            }
            add(HubPanel.Tile(R.drawable.ic_routine, "Routines", ::chooseRoutine))
            if (settings.screenAllowed && Recipes.load(this@KioskActivity) != null) {
                add(HubPanel.Tile(R.drawable.ic_recipe, tr("Recipe", "Recette")) { recipe.open() })
            }
            if (settings.screenAllowed && AppStore.list(this@KioskActivity).isNotEmpty()) {
                add(HubPanel.Tile(R.drawable.ic_apps, tr("Apps", "Applications")) { apps.showList() })
            }
        }
        hub.open(tiles)
    }

    override fun showFeed() {
        // During a call, the feed waits to be opened: it would hide Muse.
        if (phone.isOpen) return
        photoFrame.close()
        // Closing the conversation stops the reply. A voice-note answer was cut off that way, and the wake
        // word then started because nothing was on screen.
        if (conversation.isReadingAloud) {
            Log.i(TAG, "feed: reply still playing, conversation stays open")
            feed.open()
            return
        }
        conversation.close("feed opened")
        feed.open()
    }

    override fun openApp(name: String): Boolean {
        photoFrame.close()
        apps.bottomRoom = conversation.isOpen || phone.isOpen
        return apps.open(name)
    }

    /** A timer started, ended or was cancelled. */
    private fun timersChanged() {
        if (!::notices.isInitialized) return
        if (TimerCenter.ringing.isNotEmpty()) photoFrame.close()
        alarm.refresh()
        showTimersOnHome()
        updateQuickListen()
    }

    private fun showTimersOnHome() {
        if (!::web.isInitialized || web.url != Settings.WELCOME_URL) return
        val timers = JSONArray(
            TimerCenter.running().map { JSONObject().put("id", it.id).put("label", it.label.orEmpty()).put("ends", it.endsAt) },
        )
        web.evaluateJavascript("window.setTimers && window.setTimers($timers)", null)
    }

    override fun showNotice(notice: Notice) {
        notices.show(notice)
        holdNotices()
    }

    private fun holdNotices() {
        notices.held = questions.isOpen || photos.isOpen || dimmer.dimmed
    }

    override fun askQuestion(question: Question, reply: (AskResult) -> Unit) = questions.ask(question, reply)

    override fun cancelQuestion() {
        questions.cancel()
        photos.cancel()
    }

    override fun askPhoto(reason: String?, reply: (PhotoResult) -> Unit): Boolean {
        photoFrame.close()
        return photos.ask(tr(
            "${settings.museName ?: "Muse"} would like to see",
            "${settings.museName ?: "Muse"} aimerait voir",
        ), reason, reply)
    }

    /** "Look at this", started by the user. */
    private fun look() {
        photos.ask(tr(
            "Show ${settings.museName ?: "Muse"}",
            "Montrer à ${settings.museName ?: "Muse"}",
        ), null) { result ->
            if (result is PhotoResult.Taken) conversation.sendPhoto(result.jpeg)
        }
    }

    override fun homeChanged(dimNow: Boolean) {
        if (dimNow) lastTouch = 0L
        conversation.refresh()
        showShortcutsOnHome()
        showCardsOnHome()
        showLayoutOnHome()
        showCountdownsOnHome()
        showLightsOnHome()
        showScenesOnHome()
        feed.refresh()
        updateListening()
        refreshAmbience()
    }

    /** Asks for the feed again in the background: the written reply stays in the conversation. */
    private fun refreshFeed(done: () -> Unit): Boolean {
        val chat = MuseSession.chat(settings.chatSession()) ?: return false
        thread(name = "feed-refresh") {
            try {
                chat.sendText(FeedPanel.QUIET_REFRESH)
            } catch (e: IOException) {
                Log.w(TAG, "feed: request failed (${e.javaClass.simpleName})")
            } catch (e: RuntimeException) {
                Log.w(TAG, "feed: request failed (${e.javaClass.simpleName})")
            } finally {
                handler.post(done)
            }
        }
        return true
    }

    /** The quick action buttons, on the built-in home page and only once paired. */
    private fun showShortcutsOnHome() {
        if (!::web.isInitialized || web.url != Settings.WELCOME_URL) return
        val labels = if (SecretStore(this).pairing != null) settings.shortcuts.map { it.label } else emptyList()
        web.evaluateJavascript("window.setShortcuts && window.setShortcuts(${JSONArray(labels)})", null)
    }

    override fun showPictures(pictures: List<LoadedPicture>, title: String?, durationMillis: Long) {
        photoFrame.close()
        shown.bottomRoom = conversation.isOpen || phone.isOpen
        shown.showPictures(pictures, title, durationMillis)
    }

    override fun showPage(html: String, title: String?, durationMillis: Long) {
        photoFrame.close()
        shown.bottomRoom = conversation.isOpen || phone.isOpen
        shown.showPage(html, title, durationMillis)
    }

    override fun closeScreen() = shown.close()

    /**
     * Slips the avatar into the built-in home page, and nowhere else: a remote dashboard never receives it. The
     * page cannot read the app's files.
     */
    private fun showAvatarOnHome() {
        if (web.url != Settings.WELCOME_URL) return
        thread(name = "avatar-home") {
            val files = AvatarStore.current(this)
            val image = files?.image?.let { dataUrl(it, "image/webp") }
            val video = files?.idle?.takeIf { it.length() <= MAX_HOME_VIDEO_BYTES }?.let { dataUrl(it, "video/mp4") }
            web.post {
                if (web.url == Settings.WELCOME_URL) {
                    web.evaluateJavascript("window.setAvatar(${quote(image)}, ${quote(video)})", null)
                    pauseHomeAvatar()
                }
            }
        }
    }

    /** No point decoding the home video behind a panel. */
    private fun pauseHomeAvatar() {
        if (web.url != Settings.WELCOME_URL || !::shown.isInitialized) return
        val covered = conversation.isOpen || phone.isOpen || shown.isOpen || photoFrame.isOpen || dimmer.dimmed
        web.evaluateJavascript("window.pauseAvatar($covered)", null)
    }

    private fun dataUrl(file: File, type: String): String? = try {
        "data:$type;base64," + Base64.encodeToString(file.readBytes(), Base64.NO_WRAP)
    } catch (e: IOException) {
        null // the file has just been replaced: the next notification reloads it
    }

    /** A "data" address holds no quote or line break. */
    private fun quote(value: String?) = value?.let { "\"$it\"" } ?: "null"

    private fun woken(mic: WakeMic) {
        page.close()
        listener?.stop()
        listener = null
        mic.noteBeep()
        Chime.heard()
        photoFrame.close()
        hub.close()
        apps.close()
        feed.close()
        lights.close()
        phone.open(mic)
    }

    private fun listeningFailed(reason: String) {
        listener = null
        showListening()
        if (::photos.isInitialized) syncPresenceSensors()
        Toast.makeText(this, tr(
            "“${settings.wakeName}” unavailable: $reason.",
            "« ${settings.wakeName} » indisponible : $reason.",
        ), Toast.LENGTH_LONG).show()
    }

    @Deprecated("Back navigates within the page and does not leave the kiosk.")
    override fun onBackPressed() {
        when {
            // A question is closed with its buttons.
            questions.isOpen -> Unit
            photos.isOpen -> photos.cancel()
            apps.isOpen -> apps.close()
            page.isOpen -> if (!page.back()) page.close()
            feed.isOpen -> feed.close()
            hub.isOpen -> hub.close()
            lights.isOpen -> lights.close()
            tiles.isOpen -> tiles.close()
            recipe.isOpen -> recipe.close()
            photoFrame.isOpen -> photoFrame.close()
            shown.isOpen -> shown.close()
            phone.isOpen -> phone.close()
            conversation.isOpen -> conversation.close("back")
            web.canGoBack() -> web.goBack()
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        val granted = grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED
        conversation.onPermissionResult(requestCode, granted)
        conversation.refresh()
        phone.onPermissionResult(requestCode, granted)
        updateQuickListen()
        menu.onPermissionResult(requestCode, granted)
    }

    /** Watches for the long press without consuming the touch: the page stays usable. */
    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        val density = resources.displayMetrics.density
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                // The touch that wakes the screen, leaves the frame or lifts the sunrise touches nothing underneath.
                // A panel in front of that colour, such as the ringing alarm, keeps the touch.
                val inFront = wakeUp.isOpen || questions.isOpen || photos.isOpen || alarm.isOpen ||
                    lights.isOpen || tiles.isOpen || recipe.isOpen
                swallowGesture = !inFront && (photoFrame.isOpen || dimmer.dimmed || glow.showing)
                lastTouch = SystemClock.elapsedRealtime()
                lastUse = lastTouch
                if (settings.presenceSound || settings.presenceCamera) {
                    applyWish(presenceWatch.noteActivity(lastTouch).wish)
                }
                if (::apps.isInitialized) apps.touched()
                if (::feed.isInitialized) feed.touched()
                if (swallowGesture) {
                    photoFrame.close()
                    refreshAmbience()
                    holdNotices()
                    pauseHomeAvatar()
                }
                touchStartX = event.x
                touchStartY = event.y
                val corner = CORNER_DP * density
                if (event.x <= corner && event.y >= root.height - corner) handler.postDelayed(openMenu, HOLD_MS)
            }
            MotionEvent.ACTION_MOVE ->
                if (abs(event.x - touchStartX) > 20 * density || abs(event.y - touchStartY) > 20 * density) {
                    handler.removeCallbacks(openMenu)
                }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_POINTER_DOWN ->
                handler.removeCallbacks(openMenu)
        }
        return swallowGesture || super.dispatchTouchEvent(event)
    }

    @Suppress("DEPRECATION")
    private fun hideSystemBars() {
        window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or
            View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
            View.SYSTEM_UI_FLAG_LAYOUT_STABLE or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or
            View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
    }

    private fun banner(position: Int) = TextView(this).apply {
        setTextColor(Color.WHITE)
        setBackgroundColor(0xE61C56A0.toInt())
        textSize = 18f
        gravity = Gravity.CENTER
        val pad = (16 * resources.displayMetrics.density).toInt()
        setPadding(pad, pad, pad, pad)
        visibility = View.GONE
        layoutParams = FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT, position).apply {
            // The top of the Portal's screen is taken by the system overlay.
            topMargin = 4 * pad
            bottomMargin = pad
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun createWebView() = WebView(this).apply {
        setBackgroundColor(Color.BLACK)
        settings.textZoom = (this@KioskActivity.settings.textSize.scale * 100).toInt()
        settings.javaScriptEnabled = true
        settings.domStorageEnabled = true
        settings.mediaPlaybackRequiresUserGesture = false
        settings.allowFileAccess = false
        settings.allowContentAccess = false
        // A long press does not select text: selecting cancelled the opening of the menu. Input fields keep it
        // (to paste), and the page's own long presses stay active.
        isHapticFeedbackEnabled = false
        setOnLongClickListener { hitTestResult.type != WebView.HitTestResult.EDIT_TEXT_TYPE }
        webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                if (request.url.scheme == TIMER_SCHEME) {
                    if (view.url == Settings.WELCOME_URL) {
                        request.url.schemeSpecificPart.toIntOrNull()?.let { TimerCenter.cancel(it) }
                    }
                    return true
                }
                if (request.url.scheme == CARD_SCHEME || request.url.scheme == CHIP_SCHEME) {
                    if (view.url == Settings.WELCOME_URL) {
                        val target = request.url.schemeSpecificPart
                        if (request.url.scheme == CARD_SCHEME) cardTouched(target) else chipTouched(target)
                    }
                    return true
                }
                if (request.url.scheme == LIGHT_SCHEME || request.url.scheme == SCENE_SCHEME) {
                    if (view.url == Settings.WELCOME_URL) {
                        val index = request.url.schemeSpecificPart.toIntOrNull()
                        if (request.url.scheme == LIGHT_SCHEME) index?.let(::lightTouched)
                        else index?.let(::sceneTouched)
                    }
                    return true
                }
                if (request.url.scheme == QUIET_SCHEME) {
                    if (view.url == Settings.WELCOME_URL) {
                        if (request.url.schemeSpecificPart == "resume") resumeListening() else askQuietPause()
                    }
                    return true
                }
                if (request.url.scheme != SHORTCUT_SCHEME) return request.url.scheme !in listOf("http", "https")
                // Only the built-in page can send a message in the user's name.
                if (view.url == Settings.WELCOME_URL) {
                    val index = request.url.schemeSpecificPart.toIntOrNull()
                    this@KioskActivity.settings.shortcuts.getOrNull(index ?: -1)?.let { conversation.sendShortcut(it.message) }
                }
                return true
            }

            override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                if (!request.isForMainFrame) return
                Log.w(TAG, "page unreachable: ${error.errorCode} ${error.description}")
                showLoadError(tr(
                    "Page unreachable (${error.description}). Trying again in 15 s.",
                    "Page injoignable (${error.description}). Nouvel essai dans 15 s.",
                ))
            }

            override fun onPageFinished(view: WebView, url: String) {
                if (!loadFailed) errorBanner.visibility = View.GONE
                showAvatarOnHome()
                showShortcutsOnHome()
                updateListening()
                showTimersOnHome()
                showCardsOnHome()
                showChipsOnHome()
                showThemeOnHome()
                showLayoutOnHome()
                showCountdownsOnHome()
        showCountdownsOnHome()
                showLightsOnHome()
                showScenesOnHome()
            }

            override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                Log.w(TAG, "renderer stopped, recreating the screen")
                recreate()
                return true
            }
        }
    }

    private fun showLoadError(text: String) {
        loadFailed = true
        errorBanner.text = text
        errorBanner.visibility = View.VISIBLE
        handler.removeCallbacks(retry)
        handler.postDelayed(retry, RETRY_MS)
    }

    private fun loadDashboard() {
        handler.removeCallbacks(retry)
        loadFailed = false
        web.loadUrl(settings.dashboardUrl)
    }
}
