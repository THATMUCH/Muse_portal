package com.portalmuse.core

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.OutputStream
import java.net.URLEncoder
import java.nio.charset.StandardCharsets

private const val POLL_MS = 100L
private const val DEFAULT_CHUNK = 128 * 1024

/** A file Muse saved on its VM, named by a relative path such as `workspace/room.mp4`. */
object VmFiles {
    private val SAFE = Regex("[A-Za-z0-9._-]+(/[A-Za-z0-9._-]+)*")

    /** The path if it is a relative VM file, otherwise `null`. */
    fun clean(raw: String?): String? {
        val path = raw?.trim()?.trimStart('/') ?: return null
        if (path.isEmpty() || ".." in path.split('/') || !SAFE.matches(path)) return null
        return path
    }

    fun requestPath(path: String): String {
        val encoded = path.split('/').joinToString("/") { segment ->
            URLEncoder.encode(segment, StandardCharsets.UTF_8).replace("+", "%20")
        }
        return "/fs/raw/$encoded"
    }
}

/**
 * Reads a file from Muse's VM over the open session. Only a cleaned relative path is requested.
 * The bytes go to [out] as they arrive, so a large video never sits in memory.
 */
class VmFileClient(
    private val streams: MuseStreams,
    private val chunkBytes: Int = DEFAULT_CHUNK,
    private val timeoutMillis: Long = 30_000,
) {
    fun download(path: String, maxBytes: Int, out: OutputStream, log: (String) -> Unit = {}): Boolean {
        val clean = VmFiles.clean(path) ?: return fail(log, "path refused")
        val request = VmFiles.requestPath(clean)
        var offset = 0
        var size: Int? = null
        try {
            while (true) {
                val part = ByteArrayOutputStream()
                val end = minOf(offset + chunkBytes, size ?: Int.MAX_VALUE) - 1
                val (status, headers) = get(request, listOf("Range" to "bytes=$offset-$end"), part, maxBytes)
                val total = headers["content-range"]?.substringAfterLast('/')?.toIntOrNull()
                if (total != null && total > maxBytes) return fail(log, "file too large")
                size = total ?: size
                if (status == 200 && offset == 0) {
                    part.writeTo(out)
                    return part.size() > 0
                }
                if (status == 416 && total == null && offset > 0) return true
                if (status != 206 || part.size() == 0 || part.size() > chunkBytes) return fail(log, "HTTP $status")
                if (offset + part.size() > maxBytes) return fail(log, "file too large")
                part.writeTo(out)
                offset += part.size()
                if (total != null && offset >= total) return offset == total
                if (total == null && part.size() < chunkBytes) return true
            }
        } catch (e: IOException) {
            return fail(log, e.javaClass.simpleName)
        }
    }

    private fun fail(log: (String) -> Unit, reason: String): Boolean {
        log("vm file: $reason")
        return false
    }

    private fun get(
        path: String, headers: List<Pair<String, String>>, out: ByteArrayOutputStream, maxBytes: Int,
    ): Pair<Int, Map<String, String>> {
        val stream = streams.open(
            ServiceType.DAEMON, "GET", path,
            headers + ("x-app-id" to "musegadget"), ByteArray(0),
        )
        try {
            val status = stream.awaitStatus(timeoutMillis)
            var quiet = System.nanoTime()
            while (true) {
                val chunk = stream.read(POLL_MS) ?: break
                if (chunk.isNotEmpty()) quiet = System.nanoTime()
                if ((System.nanoTime() - quiet) / 1_000_000 > timeoutMillis) throw IOException("answer interrupted")
                out.write(chunk)
                if (out.size() > maxBytes) throw IOException("answer too large")
            }
            return status to stream.headers
        } finally {
            stream.close()
        }
    }
}
