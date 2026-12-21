package app.shilex.android.camera

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageFormat
import android.graphics.Matrix
import android.hardware.camera2.CameraAccessException
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CameraMetadata
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.params.OutputConfiguration
import android.hardware.camera2.params.SessionConfiguration
import android.media.ExifInterface
import android.media.ImageReader
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.util.Size
import androidx.core.content.ContextCompat
import app.shilex.android.Diag
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume
import kotlin.math.abs

/**
 * Captures a single JPEG frame silently in the backend using Camera2 + [ImageReader]
 * without opening any camera UI, viewfinder, or preview on the phone screen.
 * Runs a brief AE/AF warm-up burst before capturing so photos aren't dark or blurry,
 * then closes camera hardware immediately.
 */
object SilentCameraCapture {
    sealed interface Outcome {
        data class Captured(val jpeg: ByteArray, val lens: CameraLens, val width: Int, val height: Int) : Outcome
        data class Failed(val code: String, val message: String) : Outcome
    }

    private val captureMutex = Mutex()
    private const val CAPTURE_TIMEOUT_MS = 9_000L
    private const val WARMUP_MS = 420L
    private const val MIN_WARMUP_FRAMES = 3
    private const val MAX_OUTPUT_SIDE = 1024
    private const val JPEG_QUALITY = 84

    suspend fun captureSingleFrame(context: Context, lens: CameraLens): Outcome = captureMutex.withLock {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            return Outcome.Failed("needs_permission", "Camera permission is not granted.")
        }
        val appContext = context.applicationContext
        val manager = appContext.getSystemService(CameraManager::class.java)
            ?: return Outcome.Failed("no_camera", "Camera service is unavailable on this device.")

        val selection = pickCameraId(manager, lens)
            ?: return Outcome.Failed("no_camera", "No ${lens.label.lowercase()} camera is available on this device.")

        val rawResult = withContext(Dispatchers.IO) {
            withTimeoutOrNull(CAPTURE_TIMEOUT_MS) {
                openAndCapture(manager, selection.cameraId, selection.actualLens, selection.characteristics)
            }
        } ?: return Outcome.Failed("timeout", "Camera took too long to respond in the backend.")

        return rawResult
    }

    private data class CameraPick(
        val cameraId: String,
        val actualLens: CameraLens,
        val characteristics: CameraCharacteristics,
    )

    private fun pickCameraId(manager: CameraManager, preferred: CameraLens): CameraPick? {
        val ids = runCatching { manager.cameraIdList }.getOrNull().orEmpty()
        if (ids.isEmpty()) return null
        val targetFacing = if (preferred == CameraLens.Front) {
            CameraCharacteristics.LENS_FACING_FRONT
        } else {
            CameraCharacteristics.LENS_FACING_BACK
        }
        var fallback: CameraPick? = null
        for (id in ids) {
            val chars = runCatching { manager.getCameraCharacteristics(id) }.getOrNull() ?: continue
            val facing = chars.get(CameraCharacteristics.LENS_FACING) ?: continue
            val pick = CameraPick(
                cameraId = id,
                actualLens = if (facing == CameraCharacteristics.LENS_FACING_FRONT) CameraLens.Front else CameraLens.Back,
                characteristics = chars,
            )
            if (facing == targetFacing) return pick
            if (fallback == null) fallback = pick
        }
        return fallback
    }

    private fun chooseJpegSize(characteristics: CameraCharacteristics): Size {
        val map = characteristics.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
        val sizes = map?.getOutputSizes(ImageFormat.JPEG)?.toList().orEmpty()
        if (sizes.isEmpty()) return Size(1280, 720)
        // Prefer fast mid-res capture (~1280x720..1600x1200) for fast Gemini analysis + clean sharpness.
        return sizes
            .filter { maxOf(it.width, it.height) in 640..1600 }
            .minByOrNull { abs((it.width * it.height) - (1280 * 720)) }
            ?: sizes.minByOrNull { abs(maxOf(it.width, it.height) - 1280) }
            ?: sizes.first()
    }

    @SuppressLint("MissingPermission")
    private suspend fun openAndCapture(
        manager: CameraManager,
        cameraId: String,
        actualLens: CameraLens,
        characteristics: CameraCharacteristics,
    ): Outcome = suspendCancellableCoroutine { cont ->
        val finished = AtomicBoolean(false)
        val thread = HandlerThread("jarvis-silent-camera").apply { start() }
        val handler = Handler(thread.looper)
        val size = chooseJpegSize(characteristics)
        val imageReader = ImageReader.newInstance(size.width, size.height, ImageFormat.JPEG, 2)

        var cameraDevice: CameraDevice? = null
        var captureSession: CameraCaptureSession? = null

        fun cleanup() {
            runCatching { captureSession?.close() }
            captureSession = null
            runCatching { cameraDevice?.close() }
            cameraDevice = null
            runCatching { imageReader.setOnImageAvailableListener(null, null) }
            runCatching { imageReader.close() }
            runCatching { thread.quitSafely() }
        }

        fun finishWith(outcome: Outcome) {
            if (!finished.compareAndSet(false, true)) return
            cleanup()
            if (cont.isActive) cont.resume(outcome)
        }

        cont.invokeOnCancellation {
            if (finished.compareAndSet(false, true)) cleanup()
        }

        val afModes = characteristics.get(CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES) ?: IntArray(0)
        val aeModes = characteristics.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_MODES) ?: IntArray(0)
        val sensorOrientation = characteristics.get(CameraCharacteristics.SENSOR_ORIENTATION)
            ?: if (actualLens == CameraLens.Front) 270 else 90

        val startedAt = SystemClock.elapsedRealtime()
        var warmupFrames = 0
        var captureTriggered = false
        var latestWarmupBytes: ByteArray? = null

        fun triggerFinalStill(session: CameraCaptureSession, device: CameraDevice) {
            if (captureTriggered || finished.get()) return
            captureTriggered = true
            runCatching { session.stopRepeating() }
            val still = runCatching {
                device.createCaptureRequest(CameraDevice.TEMPLATE_STILL_CAPTURE).apply {
                    addTarget(imageReader.surface)
                    if (CameraMetadata.CONTROL_AF_MODE_CONTINUOUS_PICTURE in afModes) {
                        set(CaptureRequest.CONTROL_AF_MODE, CameraMetadata.CONTROL_AF_MODE_CONTINUOUS_PICTURE)
                    }
                    if (CameraMetadata.CONTROL_AE_MODE_ON in aeModes) {
                        set(CaptureRequest.CONTROL_AE_MODE, CameraMetadata.CONTROL_AE_MODE_ON)
                    }
                    set(CaptureRequest.JPEG_ORIENTATION, sensorOrientation)
                }.build()
            }.getOrNull()

            if (still == null) {
                val backup = latestWarmupBytes
                if (backup != null) {
                    finishWith(normalizeJpeg(backup, actualLens, sensorOrientation))
                } else {
                    finishWith(Outcome.Failed("capture_failed", "Could not prepare silent camera frame."))
                }
                return
            }

            runCatching {
                session.capture(
                    still,
                    object : CameraCaptureSession.CaptureCallback() {},
                    handler,
                )
            }.onFailure { err ->
                val backup = latestWarmupBytes
                if (backup != null) {
                    finishWith(normalizeJpeg(backup, actualLens, sensorOrientation))
                } else {
                    finishWith(Outcome.Failed("capture_failed", "Camera capture failed (${err.javaClass.simpleName})."))
                }
            }

            // Safety fallback: if HAL drops STILL callback, finalize with converged warm-up frame.
            handler.postDelayed(
                {
                    if (!finished.get()) {
                        val backup = latestWarmupBytes
                        if (backup != null) {
                            finishWith(normalizeJpeg(backup, actualLens, sensorOrientation))
                        } else {
                            finishWith(Outcome.Failed("timeout", "Camera frame was not delivered."))
                        }
                    }
                },
                1_600L,
            )
        }

        imageReader.setOnImageAvailableListener(
            { reader ->
                val image = runCatching { reader.acquireLatestImage() }.getOrNull() ?: return@setOnImageAvailableListener
                val bytes = try {
                    val buf = image.planes[0].buffer
                    ByteArray(buf.remaining()).also { buf.get(it) }
                } catch (_: Exception) {
                    null
                } finally {
                    image.close()
                }
                if (bytes == null || finished.get()) return@setOnImageAvailableListener

                if (captureTriggered) {
                    finishWith(normalizeJpeg(bytes, actualLens, sensorOrientation))
                } else {
                    warmupFrames++
                    latestWarmupBytes = bytes
                    val session = captureSession
                    val device = cameraDevice
                    if (session != null && device != null && warmupFrames >= MIN_WARMUP_FRAMES &&
                        SystemClock.elapsedRealtime() - startedAt >= WARMUP_MS
                    ) {
                        triggerFinalStill(session, device)
                    }
                }
            },
            handler,
        )

        val sessionCallback = object : CameraCaptureSession.StateCallback() {
            override fun onConfigured(session: CameraCaptureSession) {
                if (finished.get()) return
                captureSession = session
                val device = cameraDevice ?: return
                val preview = runCatching {
                    device.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
                        addTarget(imageReader.surface)
                        if (CameraMetadata.CONTROL_AF_MODE_CONTINUOUS_PICTURE in afModes) {
                            set(CaptureRequest.CONTROL_AF_MODE, CameraMetadata.CONTROL_AF_MODE_CONTINUOUS_PICTURE)
                        }
                        if (CameraMetadata.CONTROL_AE_MODE_ON in aeModes) {
                            set(CaptureRequest.CONTROL_AE_MODE, CameraMetadata.CONTROL_AE_MODE_ON)
                        }
                        set(CaptureRequest.JPEG_ORIENTATION, sensorOrientation)
                    }.build()
                }.getOrNull()

                if (preview == null) {
                    finishWith(Outcome.Failed("session_failed", "Could not start silent camera session."))
                    return
                }

                runCatching {
                    session.setRepeatingRequest(preview, null, handler)
                }.onFailure { err ->
                    finishWith(Outcome.Failed("session_failed", "Camera stream failed (${err.javaClass.simpleName})."))
                    return
                }

                // Trigger still capture once AE/AWB warm-up window passes even on low-fps cameras.
                handler.postDelayed(
                    {
                        if (!finished.get() && !captureTriggered) {
                            triggerFinalStill(session, device)
                        }
                    },
                    WARMUP_MS + 250L,
                )
            }

            override fun onConfigureFailed(session: CameraCaptureSession) {
                finishWith(Outcome.Failed("session_failed", "Camera configuration failed for ${actualLens.label.lowercase()} lens."))
            }
        }

        val stateCallback = object : CameraDevice.StateCallback() {
            override fun onOpened(device: CameraDevice) {
                if (finished.get()) {
                    runCatching { device.close() }
                    return
                }
                cameraDevice = device
                try {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                        val executor = Executor { cmd -> handler.post(cmd) }
                        val config = SessionConfiguration(
                            SessionConfiguration.SESSION_REGULAR,
                            listOf(OutputConfiguration(imageReader.surface)),
                            executor,
                            sessionCallback,
                        )
                        device.createCaptureSession(config)
                    } else {
                        @Suppress("DEPRECATION")
                        device.createCaptureSession(listOf(imageReader.surface), sessionCallback, handler)
                    }
                } catch (e: Exception) {
                    finishWith(Outcome.Failed("session_failed", "Unable to start ${actualLens.label.lowercase()} camera (${e.javaClass.simpleName})."))
                }
            }

            override fun onDisconnected(device: CameraDevice) {
                finishWith(Outcome.Failed("disconnected", "Camera disconnected in the backend."))
            }

            override fun onError(device: CameraDevice, error: Int) {
                finishWith(Outcome.Failed("camera_error", "Camera error $error while opening ${actualLens.label.lowercase()} camera."))
            }
        }

        try {
            Diag.i("camera: silent backend capture ($cameraId, ${actualLens.id}, ${size.width}x${size.height})")
            manager.openCamera(cameraId, stateCallback, handler)
        } catch (e: SecurityException) {
            finishWith(Outcome.Failed("needs_permission", "Camera permission is required."))
        } catch (e: CameraAccessException) {
            finishWith(Outcome.Failed("camera_in_use", "Camera is currently busy with another app."))
        } catch (e: Exception) {
            finishWith(Outcome.Failed("camera_error", "Could not access camera (${e.javaClass.simpleName})."))
        }
    }

    /** Ensures upright rotation and compact JPEG byte size <= 1024px max dimension for fast AI vision. */
    private fun normalizeJpeg(
        rawBytes: ByteArray,
        lens: CameraLens,
        sensorOrientation: Int,
    ): Outcome {
        val raw = BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.size)
            ?: return Outcome.Failed("decode_failed", "Captured frame could not be processed.")

        var rotated: Bitmap? = null
        var scaled: Bitmap? = null
        return try {
            val exif = runCatching {
                ExifInterface(ByteArrayInputStream(rawBytes))
                    .getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_UNDEFINED)
            }.getOrDefault(ExifInterface.ORIENTATION_UNDEFINED)

            val matrix = Matrix()
            when (exif) {
                ExifInterface.ORIENTATION_ROTATE_90 -> matrix.postRotate(90f)
                ExifInterface.ORIENTATION_ROTATE_180 -> matrix.postRotate(180f)
                ExifInterface.ORIENTATION_ROTATE_270 -> matrix.postRotate(270f)
                ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.postScale(-1f, 1f)
                ExifInterface.ORIENTATION_NORMAL -> Unit
                else -> {
                    // Some HALs omit EXIF orientation when JPEG_ORIENTATION wasn't baked into pixels.
                    if (raw.width > raw.height && (sensorOrientation == 90 || sensorOrientation == 270)) {
                        matrix.postRotate(sensorOrientation.toFloat())
                    }
                }
            }

            val oriented = if (!matrix.isIdentity) {
                Bitmap.createBitmap(raw, 0, 0, raw.width, raw.height, matrix, true).also { rotated = it }
            } else {
                raw
            }

            val longest = maxOf(oriented.width, oriented.height)
            val finalBmp = if (longest > MAX_OUTPUT_SIDE) {
                val ratio = MAX_OUTPUT_SIDE.toFloat() / longest.toFloat()
                val w = (oriented.width * ratio).toInt().coerceAtLeast(1)
                val h = (oriented.height * ratio).toInt().coerceAtLeast(1)
                Bitmap.createScaledBitmap(oriented, w, h, true).also { scaled = it }
            } else {
                oriented
            }

            val outBytes = ByteArrayOutputStream().also {
                finalBmp.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, it)
            }.toByteArray()

            Outcome.Captured(outBytes, lens, finalBmp.width, finalBmp.height)
        } catch (e: Exception) {
            Outcome.Failed("encode_failed", "Could not prepare captured image (${e.javaClass.simpleName}).")
        } finally {
            if (scaled != null && scaled !== rotated && scaled !== raw && !scaled!!.isRecycled) scaled!!.recycle()
            if (rotated != null && rotated !== raw && !rotated!!.isRecycled) rotated!!.recycle()
            if (!raw.isRecycled) raw.recycle()
        }
    }
}
