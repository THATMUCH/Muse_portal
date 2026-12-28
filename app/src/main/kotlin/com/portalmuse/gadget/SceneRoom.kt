package com.portalmuse.gadget

import android.app.Activity
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.SurfaceTexture
import android.media.MediaPlayer
import android.util.Log
import android.view.Gravity
import android.view.Surface
import android.view.TextureView
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import android.widget.TextClock
import com.portalmuse.core.SceneClock
import com.portalmuse.core.SceneState
import java.io.File
import java.io.IOException

private const val TAG = "PortalMuse"

/**
 * The living standby room: a looping video of Muse, with the clock over it. The next clip is prepared on a
 * second view so the last frame stays on screen instead of flashing black.
 */
class SceneRoom(private val activity: Activity, root: FrameLayout) {
    private val front = TextureView(activity).apply { isOpaque = false }
    private val back = TextureView(activity).apply { isOpaque = false }
    private val clock = TextClock(activity).apply {
        format24Hour = "HH:mm"
        format12Hour = "HH:mm"
        textSize = 64f
        setTextColor(Color.WHITE)
        setShadowLayer(12f, 0f, 2f, Color.BLACK)
        val room = Ui.dp(activity, 16)
        setPadding(room, room, room, room)
    }

    private val panel = FrameLayout(activity).apply {
        setBackgroundColor(Color.BLACK)
        visibility = View.GONE
        addView(front, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        addView(back, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        addView(
            clock,
            FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.BOTTOM or Gravity.START).apply {
                val margin = Ui.dp(activity, 16)
                setMargins(margin, margin, margin, margin)
            },
        )
    }

    private var frontSurface: Surface? = null
    private var backSurface: Surface? = null
    private var shownView = front
    private var spareView = back
    private var showing: MediaPlayer? = null
    private var incoming: MediaPlayer? = null
    private var playing: File? = null
    private var looping = true
    private var pending: Pair<File, Boolean>? = null
    private var onOnceEnded: (() -> Unit)? = null

    var state = SceneState.IDLE
        private set

    init {
        root.addView(panel, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        listen(front) { frontSurface = it; resumePending() }
        listen(back) { backSurface = it }
        front.alpha = 0f
        back.alpha = 0f
    }

    val isOpen get() = panel.visibility == View.VISIBLE

    fun showClock(visible: Boolean) {
        clock.visibility = if (visible) View.VISIBLE else View.GONE
    }

    /** Opens the room on the loop for [state]. */
    fun open(state: SceneState) {
        this.state = state
        val file = SceneStore.clip(activity, state, night()) ?: return close()
        panel.visibility = View.VISIBLE
        play(file, loop = true)
    }

    fun update(state: SceneState) {
        if (!isOpen) return open(state)
        this.state = state
        val file = SceneStore.clip(activity, state, night()) ?: return
        play(file, loop = true)
    }

    /** Plays a one-shot clip, then returns to the current state loop. */
    fun playOnce(file: File, then: () -> Unit) {
        panel.visibility = View.VISIBLE
        onOnceEnded = then
        play(file, loop = false)
    }

    fun close() {
        if (!isOpen && showing == null && incoming == null) return
        panel.visibility = View.GONE
        releaseAll()
        playing = null
        pending = null
        onOnceEnded = null
        state = SceneState.IDLE
        shownView = front
        spareView = back
    }

    private fun night() = SceneClock.isNight(Clock.minuteOfDay())

    private fun resumePending() {
        pending?.let { play(it.first, it.second) }
    }

    private fun play(file: File, loop: Boolean) {
        if (file == playing && looping == loop && showing != null) return
        val first = showing == null
        val surface = if (first) surfaceOf(shownView) else surfaceOf(spareView)
        if (surface == null) {
            pending = file to loop
            return
        }
        pending = null
        looping = loop
        playing = file
        incoming?.release()
        val created = MediaPlayer()
        incoming = created
        val view = if (first) shownView else spareView
        try {
            created.setDataSource(file.path)
            created.setSurface(surface)
            created.isLooping = loop
            created.setVolume(0f, 0f)
            created.setOnVideoSizeChangedListener { _, width, height -> crop(view, width, height) }
            created.setOnInfoListener { player, what, _ ->
                if (player === incoming && what == MediaPlayer.MEDIA_INFO_VIDEO_RENDERING_START) swapIn()
                false
            }
            created.setOnCompletionListener { player ->
                if (player === showing && !looping) {
                    val next = onOnceEnded
                    onOnceEnded = null
                    next?.invoke()
                }
            }
            created.setOnErrorListener { _, what, extra ->
                Log.w(TAG, "scene: unreadable video ($what, $extra)")
                true
            }
            created.setOnPreparedListener { it.start() }
            created.prepareAsync()
        } catch (e: IOException) {
            Log.w(TAG, "scene: unreadable video")
            created.release()
            if (incoming === created) incoming = null
        } catch (e: IllegalStateException) {
            created.release()
            if (incoming === created) incoming = null
        }
    }

    private fun swapIn() {
        val next = incoming ?: return
        val previous = showing
        showing = next
        incoming = null
        if (previous == null) {
            shownView.alpha = 1f
        } else {
            spareView.alpha = 1f
            shownView.alpha = 0f
            val previousView = shownView
            shownView = spareView
            spareView = previousView
            previous.release()
        }
        clock.bringToFront()
    }

    private fun surfaceOf(view: TextureView) = if (view === front) frontSurface else backSurface

    private fun crop(view: TextureView, width: Int, height: Int) {
        if (width <= 0 || height <= 0 || view.width == 0 || view.height == 0) return
        val scale = maxOf(view.width / width.toFloat(), view.height / height.toFloat())
        view.setTransform(
            Matrix().apply {
                setScale(
                    width * scale / view.width, height * scale / view.height,
                    view.width / 2f, view.height / 2f,
                )
            },
        )
    }

    private fun listen(view: TextureView, ready: (Surface) -> Unit) {
        view.surfaceTextureListener = object : TextureView.SurfaceTextureListener {
            override fun onSurfaceTextureAvailable(texture: SurfaceTexture, width: Int, height: Int) {
                ready(Surface(texture))
            }

            override fun onSurfaceTextureDestroyed(texture: SurfaceTexture): Boolean {
                if (view === front) {
                    releaseAll()
                    frontSurface?.release()
                    frontSurface = null
                } else {
                    backSurface?.release()
                    backSurface = null
                }
                return true
            }

            override fun onSurfaceTextureSizeChanged(texture: SurfaceTexture, width: Int, height: Int) = Unit
            override fun onSurfaceTextureUpdated(texture: SurfaceTexture) = Unit
        }
    }

    private fun releaseAll() {
        incoming?.release()
        showing?.release()
        incoming = null
        showing = null
        front.alpha = 0f
        back.alpha = 0f
    }
}
