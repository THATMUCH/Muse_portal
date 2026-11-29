package com.portalmuse.gadget

import android.os.Handler
import android.os.Looper
import android.util.Log
import com.portalmuse.core.DiagEntry
import com.portalmuse.core.DiagFormat
import com.portalmuse.core.DiagLevel
import com.portalmuse.core.DiagnosticsLog
import java.util.concurrent.CopyOnWriteArrayList

/** The in-app diagnostics log, and the same lines under logcat tag `PortalMuse`. */
object Trace {
    private const val TAG = "PortalMuse"
    val log = DiagnosticsLog()
    private val main = Handler(Looper.getMainLooper())
    private val listeners = CopyOnWriteArrayList<(DiagEntry) -> Unit>()

    fun listen(listener: (DiagEntry) -> Unit) {
        listeners.add(listener)
    }

    fun unlisten(listener: (DiagEntry) -> Unit) {
        listeners.remove(listener)
    }

    fun info(message: String) = add(DiagLevel.INFO, message)

    fun error(message: String) = add(DiagLevel.ERROR, message)

    /** A line that already comes from core: the wording decides info or error. */
    fun note(message: String) = add(DiagFormat.levelOf(message), message)

    private fun add(level: DiagLevel, message: String) {
        val entry = if (level == DiagLevel.ERROR) log.error(message) else log.info(message)
        if (level == DiagLevel.ERROR) Log.e(TAG, entry.message) else Log.i(TAG, entry.message)
        main.post {
            for (listener in listeners) listener(entry)
        }
    }
}
