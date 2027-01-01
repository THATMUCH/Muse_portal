package com.portalmuse.gadget

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageFormat
import android.graphics.Matrix
import android.graphics.Rect
import android.graphics.YuvImage
import android.hardware.camera2.CameraAccessException
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.media.FaceDetector
import android.media.Image
import android.media.ImageReader
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.util.Range
import com.portalmuse.core.FaceSight
import java.io.ByteArrayOutputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

private const val PRESENCE_TAG = "PortalMuse"
/** The first camera. The other one is held by the Portal's services, which we leave alone. */
private const val PRESENCE_CAMERA_ID = "0"
/** One small frame a second: face detection is the costly part, and the picture is not kept. */
private const val SAMPLE_MS = 1_000L
private const val DETECT_WIDTH = 320
private const val MAX_FACES = 3

/**
 * Looks for a face on the device, then throws the picture away. Nothing is written and nothing is sent.
 * Close this before a video call or `camera.capture` opens the camera.
 */
class PresenceCamera(
    private val context: Context,
    private val rotation: () -> Int,
    private val onFaces: (List<FaceSight>) -> Unit,
    private val onFailure: () -> Unit,
) {
    private val thread = HandlerThread("presence-camera").apply { start() }
    private val handler = Handler(thread.looper)
    private val main = Handler(Looper.getMainLooper())
    private var device: CameraDevice? = null
    private var session: CameraCaptureSession? = null
    private var reader: ImageReader? = null
    private var lastSample = 0L
    @Volatile private var closed = false

    /** The camera permission must already be granted. */
    @SuppressLint("MissingPermission")
    fun open() {
        if (closed) return
        handler.post {
            if (closed) return@post
            try {
                openDevice()
            } catch (e: CameraAccessException) {
                fail(e)
            } catch (e: RuntimeException) {
                fail(e)
            }
        }
    }

    /** Blocks until the device is closed, so a photo or a call can open it next. */
    fun close() {
        if (closed) return
        closed = true
        if (Looper.myLooper() == thread.looper) {
            releaseDevice()
            return
        }
        val done = CountDownLatch(1)
        handler.post {
            releaseDevice()
            done.countDown()
        }
        done.await(1, TimeUnit.SECONDS)
    }

    @SuppressLint("MissingPermission")
    private fun openDevice() {
        val manager = context.getSystemService(CameraManager::class.java)
        val characteristics = manager.getCameraCharacteristics(PRESENCE_CAMERA_ID)
        val sizes = characteristics.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
            ?.getOutputSizes(ImageFormat.YUV_420_888)
            ?: return fail(IllegalStateException("no sizes"))
        val small = sizes.minByOrNull { size ->
            kotlin.math.abs(size.width * size.height - DETECT_WIDTH * DETECT_WIDTH * 3 / 4)
        } ?: return fail(IllegalStateException("no sizes"))
        val fps = slowestFps(characteristics)
        reader = ImageReader.newInstance(small.width, small.height, ImageFormat.YUV_420_888, 2).apply {
            setOnImageAvailableListener({ source -> onFrame(source) }, handler)
        }
        manager.openCamera(PRESENCE_CAMERA_ID, object : CameraDevice.StateCallback() {
            override fun onOpened(camera: CameraDevice) {
                if (closed) return camera.close()
                device = camera
                startSession(camera, fps)
            }

            override fun onDisconnected(camera: CameraDevice) {
                camera.close()
                fail(IllegalStateException("disconnected"))
            }

            override fun onError(camera: CameraDevice, error: Int) {
                camera.close()
                fail(IllegalStateException("error $error"))
            }
        }, handler)
    }

    @Suppress("DEPRECATION")
    private fun startSession(camera: CameraDevice, fps: Range<Int>?) {
        val surface = reader?.surface ?: return
        camera.createCaptureSession(listOf(surface), object : CameraCaptureSession.StateCallback() {
            override fun onConfigured(configured: CameraCaptureSession) {
                if (closed) return
                session = configured
                try {
                    val request = camera.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW)
                    request.addTarget(surface)
                    if (fps != null) request.set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, fps)
                    configured.setRepeatingRequest(request.build(), null, handler)
                } catch (e: CameraAccessException) {
                    fail(e)
                } catch (e: RuntimeException) {
                    fail(e)
                }
            }

            override fun onConfigureFailed(configured: CameraCaptureSession) {
                fail(IllegalStateException("configure"))
            }
        }, handler)
    }

    private fun onFrame(source: ImageReader) {
        val frame = source.acquireLatestImage() ?: return
        frame.use {
            if (closed) return
            val now = SystemClock.elapsedRealtime()
            if (now - lastSample < SAMPLE_MS) return
            lastSample = now
            val sights = try {
                detect(it)
            } catch (e: RuntimeException) {
                Log.w(PRESENCE_TAG, "presence: face check failed (${e.javaClass.simpleName})")
                emptyList()
            }
            main.post { if (!closed) onFaces(sights) }
        }
    }

    /** The bitmap exists only for the detector, then it is recycled. */
    @Suppress("DEPRECATION")
    private fun detect(frame: Image): List<FaceSight> {
        if (frame.width % 2 != 0 || frame.height % 2 != 0) return emptyList()
        val jpeg = ByteArrayOutputStream()
        YuvImage(nv21(frame), ImageFormat.NV21, frame.width, frame.height, null)
            .compressToJpeg(Rect(0, 0, frame.width, frame.height), 50, jpeg)
        val options = BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.RGB_565 }
        val decoded = BitmapFactory.decodeByteArray(jpeg.toByteArray(), 0, jpeg.size(), options) ?: return emptyList()
        val ready = rgb565(upright(decoded))
        return try {
            val detector = FaceDetector(ready.width, ready.height, MAX_FACES)
            val found = arrayOfNulls<FaceDetector.Face>(MAX_FACES)
            val count = detector.findFaces(ready, found)
            (0 until count).mapNotNull { found[it] }.map { face ->
                FaceSight(face.confidence(), face.pose(FaceDetector.Face.EULER_Y))
            }
        } finally {
            ready.recycle()
        }
    }

    private fun upright(bitmap: Bitmap): Bitmap {
        val turn = ((rotation() % 360) + 360) % 360
        if (turn == 0) return bitmap
        val matrix = Matrix().apply { postRotate(turn.toFloat()) }
        val turned = Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
        if (turned != bitmap) bitmap.recycle()
        return turned
    }

    private fun rgb565(bitmap: Bitmap): Bitmap {
        val width = (minOf(bitmap.width, DETECT_WIDTH) / 2) * 2
        val height = ((bitmap.height * (width.coerceAtLeast(2) / bitmap.width.toFloat())) / 2).toInt() * 2
        val safeWidth = width.coerceAtLeast(2)
        val safeHeight = height.coerceAtLeast(2)
        val scaled = if (bitmap.width == safeWidth && bitmap.height == safeHeight) bitmap
        else Bitmap.createScaledBitmap(bitmap, safeWidth, safeHeight, true)
        if (scaled != bitmap) bitmap.recycle()
        if (scaled.config == Bitmap.Config.RGB_565) return scaled
        val copy = scaled.copy(Bitmap.Config.RGB_565, false)
        scaled.recycle()
        return copy
    }

    /** The three planes of a YUV image laid out as NV21, whatever their strides. */
    private fun nv21(image: Image): ByteArray {
        val width = image.width
        val height = image.height
        val out = ByteArray(width * height * 3 / 2)
        val luma = image.planes[0]
        for (row in 0 until height) {
            luma.buffer.position(row * luma.rowStride)
            luma.buffer.get(out, row * width, width)
        }
        var position = width * height
        val u = image.planes[1]
        val v = image.planes[2]
        for (row in 0 until height / 2) {
            for (column in 0 until width / 2) {
                out[position++] = v.buffer.get(row * v.rowStride + column * v.pixelStride)
                out[position++] = u.buffer.get(row * u.rowStride + column * u.pixelStride)
            }
        }
        return out
    }

    private fun slowestFps(characteristics: CameraCharacteristics): Range<Int>? =
        characteristics.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES)
            ?.minWithOrNull(compareBy({ it.upper }, { it.lower }))

    private fun fail(error: Exception) {
        if (closed) return
        Log.w(PRESENCE_TAG, "presence: camera unavailable (${error.javaClass.simpleName})")
        main.post {
            if (!closed) onFailure()
        }
    }

    private fun releaseDevice() {
        runCatching { session?.close() }
        runCatching { device?.close() }
        session = null
        device = null
        reader?.close()
        reader = null
        thread.quitSafely()
    }
}
