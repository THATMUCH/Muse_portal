package com.portalmuse.gadget

import android.content.Context
import android.util.Log
import com.portalmuse.core.WakeVerification
import com.portalmuse.core.WakeVerifier
import org.tensorflow.lite.DataType
import org.tensorflow.lite.Interpreter
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest

private const val TAG = "PortalMuse"
private const val MODEL_ASSET = "wake-verify/model.tflite"
private const val MODEL_DIR = "wake-verify"
private const val MODEL_FILE = "model.tflite"

/**
 * The trained check. A model is a file on the device, never a voice recording in the repository.
 * Hey Muse does not come through here, and nothing is loaded while the check is off.
 */
internal object WakeModel {
    sealed class Opened {
        data class Ready(val verifier: WakeVerifier) : Opened()
        data object Missing : Opened()
        data object Incompatible : Opened()
    }

    fun open(context: Context): Opened {
        val file = when (val asset = readAsset(context)) {
            Asset.Absent -> File(context.filesDir, "$MODEL_DIR/$MODEL_FILE")
            Asset.TooBig -> return Opened.Incompatible
            is Asset.Bytes -> unpack(context, asset.bytes) ?: return Opened.Incompatible
        }
        if (!file.isFile) return Opened.Missing
        if (!WakeVerification.acceptableSize(file.length())) return Opened.Incompatible
        val header = ByteArray(8)
        try {
            file.inputStream().use { stream ->
                if (stream.read(header) != header.size) return Opened.Incompatible
            }
        } catch (e: IOException) {
            Log.e(TAG, "wake verify: ${e.javaClass.simpleName}")
            return Opened.Incompatible
        }
        if (!WakeVerification.tfliteHeader(header)) return Opened.Incompatible
        return try {
            Opened.Ready(TfliteWakeVerifier(file))
        } catch (e: UnsatisfiedLinkError) {
            Log.e(TAG, "wake verify: library missing")
            Opened.Incompatible
        } catch (e: RuntimeException) {
            Log.e(TAG, "wake verify: ${e.javaClass.simpleName}")
            Opened.Incompatible
        }
    }

    private sealed class Asset {
        data object Absent : Asset()
        data object TooBig : Asset()
        class Bytes(val bytes: ByteArray) : Asset()
    }

    /** [Asset.Absent] when this build has no model. A file past the size limit is [Asset.TooBig]. */
    private fun readAsset(context: Context): Asset {
        if (MODEL_FILE !in context.assets.list("wake-verify").orEmpty()) return Asset.Absent
        return try {
            val bytes = context.assets.open(MODEL_ASSET).use { readLimited(it, WakeVerification.MAX_MODEL_BYTES) }
            if (bytes == null) Asset.TooBig else Asset.Bytes(bytes)
        } catch (e: IOException) {
            Asset.Absent
        }
    }

    private fun unpack(context: Context, bytes: ByteArray): File? {
        if (!WakeVerification.acceptableSize(bytes.size.toLong())) return null
        val dir = File(context.filesDir, MODEL_DIR)
        if (!dir.isDirectory && !dir.mkdirs()) return null
        val target = File(dir, MODEL_FILE)
        val stamp = File(dir, "stamp")
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
        if (target.isFile && stamp.isFile && stamp.readText() == digest) return target
        target.writeBytes(bytes)
        stamp.writeText(digest)
        return target
    }

    private fun readLimited(input: InputStream, maxBytes: Long): ByteArray? {
        val out = java.io.ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        var total = 0L
        while (true) {
            val n = input.read(buffer)
            if (n < 0) break
            total += n
            if (total > maxBytes) return null
            out.write(buffer, 0, n)
        }
        return out.toByteArray()
    }
}

/**
 * Runs a float32 PCM model: one window of 16 kHz samples in, one probability out.
 * One thread, without XNNPACK, so an older Portal CPU is not asked for a newer one.
 */
private class TfliteWakeVerifier(file: File) : WakeVerifier {
    private val interpreter: Interpreter
    private val samples: Int

    init {
        val options = Interpreter.Options().apply {
            setNumThreads(1)
            setUseXNNPACK(false)
        }
        val created = Interpreter(file, options)
        val input = created.getInputTensor(0)
        val shape = input.shape()
        val length = when {
            shape.size == 1 -> shape[0]
            shape.size == 2 && shape[0] == 1 -> shape[1]
            else -> -1
        }
        val output = created.getOutputTensor(0)
        if (input.dataType() != DataType.FLOAT32 || !WakeVerification.modelLength(length) ||
            output.dataType() != DataType.FLOAT32 || output.numElements() < 1
        ) {
            created.close()
            throw IllegalArgumentException("shape")
        }
        interpreter = created
        samples = length
    }

    override fun score(pcm: ShortArray): Float {
        val floats = WakeVerification.pcmFloats(pcm, samples) ?: return Float.NaN
        val input = ByteBuffer.allocateDirect(samples * 4).order(ByteOrder.nativeOrder())
        for (value in floats) input.putFloat(value)
        input.rewind()
        val output = ByteBuffer.allocateDirect(interpreter.getOutputTensor(0).numBytes()).order(ByteOrder.nativeOrder())
        interpreter.run(input, output)
        output.rewind()
        return output.float
    }

    override fun close() = interpreter.close()
}
