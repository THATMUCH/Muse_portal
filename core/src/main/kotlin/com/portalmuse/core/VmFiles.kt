package com.portalmuse.core

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.URLEncoder

private const val POLL_MS = 100L
private const val TIMEOUT_MS = 45_000L

/** Reads a file from Muse's files (`GET /fs/raw/…`) over the already open session. */
class VmFiles(
    private val streams: MuseStreams,
    private val timeoutMillis: Long = TIMEOUT_MS,
) {
    /** The whole file, or `null` if refused, incomplete or larger than [maxBytes]. */
    fun download(path: String, maxBytes: Int): ByteArray? {
        val safe = ProactiveAudio.path(path) ?: return null
        val encoded = safe.split('/').joinToString("/") { URLEncoder.encode(it, "UTF-8").replace("+", "%20") }
        val stream = try {
            streams.open(
                ServiceType.DAEMON, "GET", "/fs/raw/$encoded",
                listOf("x-app-id" to "musegadget"), ByteArray(0),
            )
        } catch (e: IOException) {
            return null
        }
        return try {
            val status = stream.awaitStatus(timeoutMillis)
            if (status !in 200..299) return null
            val out = ByteArrayOutputStream()
            val deadline = System.nanoTime() + timeoutMillis * 1_000_000
            while (true) {
                val chunk = stream.read(POLL_MS) ?: break
                if (chunk.isNotEmpty()) out.write(chunk)
                if (out.size() > maxBytes) return null
                if (System.nanoTime() > deadline) return null
            }
            out.toByteArray().takeIf { it.isNotEmpty() }
        } catch (e: IOException) {
            null
        } finally {
            stream.close()
        }
    }
}
