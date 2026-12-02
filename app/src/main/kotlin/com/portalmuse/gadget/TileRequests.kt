package com.portalmuse.gadget

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import java.io.IOException
import kotlin.concurrent.thread

private const val TAG = "PortalMuse"

/**
 * Sends the Muse the request for tiles, in a conversation of its own. One at a time: while one is going, only
 * the latest of those that follow is kept.
 */
object TileRequests {
    private val main = Handler(Looper.getMainLooper())
    private var running = false
    private var next: String? = null

    /** Main thread. */
    fun ask(context: Context, request: String) {
        if (running) {
            next = request
            return
        }
        val app = context.applicationContext
        val settings = Settings(app)
        val chat = MuseSession.chat(settings.tilesSession()) ?: return
        running = true
        // Never the words themselves.
        Log.i(TAG, "tiles asked")
        thread(name = "tiles") {
            try {
                val result = chat.sendTextOrRenew(request) { MuseSession.chat(settings.renewTilesSession()) }
                Log.i(TAG, "tiles request: ${result.javaClass.simpleName}")
            } catch (e: IOException) {
                Log.w(TAG, "tiles request failed (${e.javaClass.simpleName})")
            } catch (e: RuntimeException) {
                Log.w(TAG, "tiles request failed (${e.javaClass.simpleName})")
            } finally {
                main.post {
                    running = false
                    val waiting = next
                    next = null
                    if (waiting != null) ask(app, waiting)
                }
            }
        }
    }
}
