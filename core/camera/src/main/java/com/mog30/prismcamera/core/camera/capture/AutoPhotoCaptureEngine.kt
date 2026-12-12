package com.mog30.prismcamera.core.camera.capture

import android.graphics.ImageFormat
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraMetadata
import android.hardware.camera2.CaptureFailure
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.CaptureResult
import android.hardware.camera2.TotalCaptureResult
import android.media.ImageReader
import android.net.Uri
import android.view.Surface
import com.mog30.prismcamera.core.camera.capability.CameraSize
import com.mog30.prismcamera.core.camera.capability.LogicalCameraInfo
import com.mog30.prismcamera.core.camera.capability.PhysicalLensInfo
import com.mog30.prismcamera.core.camera.capability.SizeSelector
import com.mog30.prismcamera.core.camera.request.PreviewRequestConfig
import com.mog30.prismcamera.core.camera.request.PreviewRequestFactory
import com.mog30.prismcamera.core.camera.request.StillCaptureRequestConfig
import com.mog30.prismcamera.core.camera.session.ActiveSessionSnapshot
import com.mog30.prismcamera.core.camera.session.CameraExecutorThread
import com.mog30.prismcamera.core.camera.session.CaptureResultObserver
import com.mog30.prismcamera.core.camera.session.PrismCameraController
import com.mog30.prismcamera.core.camera.session.SessionSurfaceProvider
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.resume

private data class CapturedJpegPayload(
    val bytes: ByteArray,
    val width: Int,
    val height: Int,
)

/**
 * Manages the Camera2 JPEG [ImageReader], AF/AE precapture convergence state machine, single-shot
 * still capture requests, and MediaStore persistence.
 */
class AutoPhotoCaptureEngine(
    private val cameraController: PrismCameraController,
    private val cameraThread: CameraExecutorThread,
    private val previewRequestFactory: PreviewRequestFactory,
    private val mediaStorePhotoSaver: MediaStorePhotoSaver,
) {
    private val _isCapturing = MutableStateFlow(false)
    val isCapturing: StateFlow<Boolean> = _isCapturing.asStateFlow()

    private val _lastCapturedPhoto = MutableStateFlow<CapturedPhoto?>(null)
    val lastCapturedPhoto: StateFlow<CapturedPhoto?> = _lastCapturedPhoto.asStateFlow()

    private val _latestGalleryUri = MutableStateFlow<Uri?>(null)
    val latestGalleryUri: StateFlow<Uri?> = _latestGalleryUri.asStateFlow()

    private val pendingJpegDeferred = AtomicReference<CompletableDeferred<CapturedJpegPayload>?>(null)

    // Strictly confined to cameraThread.
    private var jpegImageReader: ImageReader? = null
    private var jpegReaderSize: CameraSize? = null

    private val surfaceProvider = SessionSurfaceProvider { logical, lens, aspectRatio ->
        val surface = ensureImageReaderSurfaceLocked(logical, lens, aspectRatio)
        if (surface != null) listOf(surface) else emptyList()
    }

    /**
     * Attaches this capture engine to [PrismCameraController] so every configured capture session
     * automatically includes a properly sized JPEG [ImageReader] surface.
     */
    fun attach() {
        cameraController.setSessionSurfaceProvider(surfaceProvider)
    }

    /**
     * Detaches the capture engine and closes the underlying [ImageReader].
     */
    fun detach() {
        cameraController.setSessionSurfaceProvider(null)
        closeImageReader()
    }

    suspend fun refreshLatestGalleryUri() {
        val uri = mediaStorePhotoSaver.queryLatestPhotoUri()
        if (uri != null) {
            _latestGalleryUri.value = uri
        }
    }

    /**
     * Executes a full Auto Photo JPEG capture:
     * 1. Runs AF lock / AE precapture convergence with a safety timeout.
     * 2. Submits a [android.hardware.camera2.CameraDevice.TEMPLATE_STILL_CAPTURE] request.
     * 3. Copies JPEG bytes while closing the [android.media.Image] inside `use {}`.
     * 4. Restores continuous preview and persists the JPEG to MediaStore.
     */
    suspend fun capturePhoto(deviceClockwiseDegrees: Int): Result<CapturedPhoto> {
        if (!_isCapturing.compareAndSet(false, true)) {
            return Result.failure(IllegalStateException("Capture already in progress"))
        }

        val deferred = CompletableDeferred<CapturedJpegPayload>()
        pendingJpegDeferred.set(deferred)

        return try {
            val snapshot = fetchActiveSessionSnapshot()
                ?: return Result.failure(IllegalStateException("Camera session is not streaming"))

            val targetSurface = getImageReaderSurfaceOnCameraThread()
                ?: return Result.failure(IllegalStateException("JPEG ImageReader surface is unavailable"))

            // 1. Run AF / AE precapture convergence (bounded by timeout so dark scenes never hang).
            awaitAfAePrecapture(snapshot)

            // 2. Compute accurate EXIF JPEG orientation from sensor mounting + device rotation.
            val jpegOrientation = OrientationCalculator.computeJpegOrientation(
                sensorOrientationDegrees = snapshot.logicalCamera.sensorOrientation,
                deviceClockwiseDegrees = deviceClockwiseDegrees,
                facing = snapshot.logicalCamera.facing,
            )

            // 3. Fire TEMPLATE_STILL_CAPTURE request on cameraThread.
            submitStillCaptureRequest(
                snapshot = snapshot,
                stillSurface = targetSurface,
                jpegOrientation = jpegOrientation,
                payloadDeferred = deferred,
            )

            // 4. Await JPEG payload from ImageReader.OnImageAvailableListener.
            val payload = withTimeout(IMAGE_AVAILABLE_TIMEOUT_MS) {
                deferred.await()
            }

            // 5. Persist JPEG to MediaStore on Dispatchers.IO.
            val saved = mediaStorePhotoSaver.saveJpeg(
                jpegBytes = payload.bytes,
                width = payload.width,
                height = payload.height,
            )
            _lastCapturedPhoto.value = saved
            _latestGalleryUri.value = saved.uri
            Result.success(saved)
        } catch (t: Throwable) {
            Result.failure(t)
        } finally {
            pendingJpegDeferred.compareAndSet(deferred, null)
            deferred.cancel()
            cameraController.restoreContinuousPreview()
            _isCapturing.value = false
        }
    }

    fun closeImageReader() {
        cameraThread.executor.execute {
            closeImageReaderLocked()
        }
    }

    private fun ensureImageReaderSurfaceLocked(
        logicalCamera: LogicalCameraInfo,
        activeLens: PhysicalLensInfo,
        targetAspectRatio: Float,
    ): Surface? {
        val candidates = logicalCamera.supportedJpegSizes.ifEmpty { activeLens.supportedJpegSizes }
        if (candidates.isEmpty()) return null

        val targetSize = SizeSelector.chooseOptimalJpegSize(
            available = candidates,
            targetAspectRatio = targetAspectRatio,
        )

        val existing = jpegImageReader
        if (existing != null && jpegReaderSize == targetSize && existing.surface.isValid) {
            return existing.surface
        }

        closeImageReaderLocked()

        val reader = ImageReader.newInstance(
            targetSize.width,
            targetSize.height,
            ImageFormat.JPEG,
            MAX_CONCURRENT_IMAGES,
        )
        reader.setOnImageAvailableListener(
            { availableReader ->
                val acquired = runCatching { availableReader.acquireLatestImage() }.getOrNull()
                    ?: return@setOnImageAvailableListener

                // Mandatory leak-free Image lifecycle: always close inside use {}.
                val payload = acquired.use { image ->
                    val plane = image.planes.firstOrNull() ?: return@use null
                    val buffer = plane.buffer
                    val bytes = ByteArray(buffer.remaining())
                    buffer.get(bytes)
                    CapturedJpegPayload(
                        bytes = bytes,
                        width = image.width,
                        height = image.height,
                    )
                }

                if (payload != null) {
                    pendingJpegDeferred.get()?.complete(payload)
                }
            },
            cameraThread.getHandler(),
        )
        jpegImageReader = reader
        jpegReaderSize = targetSize
        return reader.surface
    }

    private fun closeImageReaderLocked() {
        val reader = jpegImageReader ?: return
        jpegImageReader = null
        jpegReaderSize = null
        runCatching { reader.close() }
    }

    private suspend fun fetchActiveSessionSnapshot(): ActiveSessionSnapshot? =
        suspendCancellableCoroutine { continuation ->
            cameraController.withActiveSession { snapshot ->
                if (continuation.isActive) {
                    continuation.resume(snapshot)
                }
            }
        }

    private suspend fun getImageReaderSurfaceOnCameraThread(): Surface? =
        suspendCancellableCoroutine { continuation ->
            cameraThread.executor.execute {
                val surface = jpegImageReader?.surface?.takeIf(Surface::isValid)
                if (continuation.isActive) {
                    continuation.resume(surface)
                }
            }
        }

    private suspend fun awaitAfAePrecapture(snapshot: ActiveSessionSnapshot) {
        val hasMovableFocus = snapshot.activeLens.minFocusDistanceDiopters > 0f
        val availableAeModes =
            snapshot.characteristics.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_MODES)
        val supportsAePrecapture = availableAeModes != null &&
            availableAeModes.any { mode ->
                mode == CameraMetadata.CONTROL_AE_MODE_ON ||
                    mode == CameraMetadata.CONTROL_AE_MODE_ON_AUTO_FLASH ||
                    mode == CameraMetadata.CONTROL_AE_MODE_ON_ALWAYS_FLASH
            }

        if (!hasMovableFocus && !supportsAePrecapture) return

        val settled = CompletableDeferred<Unit>()
        val observer = CaptureResultObserver { _, result ->
            val afState = result.get(CaptureResult.CONTROL_AF_STATE)
            val aeState = result.get(CaptureResult.CONTROL_AE_STATE)

            val afReady = !hasMovableFocus ||
                afState == null ||
                afState == CaptureResult.CONTROL_AF_STATE_FOCUSED_LOCKED ||
                afState == CaptureResult.CONTROL_AF_STATE_NOT_FOCUSED_LOCKED ||
                afState == CaptureResult.CONTROL_AF_STATE_PASSIVE_FOCUSED ||
                afState == CaptureResult.CONTROL_AF_STATE_PASSIVE_UNFOCUSED ||
                afState == CaptureResult.CONTROL_AF_STATE_INACTIVE

            val aeReady = !supportsAePrecapture ||
                aeState == null ||
                aeState == CaptureResult.CONTROL_AE_STATE_CONVERGED ||
                aeState == CaptureResult.CONTROL_AE_STATE_LOCKED ||
                aeState == CaptureResult.CONTROL_AE_STATE_FLASH_REQUIRED ||
                aeState == CaptureResult.CONTROL_AE_STATE_INACTIVE

            if (afReady && aeReady) {
                settled.complete(Unit)
            }
        }

        cameraController.addCaptureResultObserver(observer)
        try {
            cameraThread.executor.execute {
                runCatching {
                    val triggerBuilder = previewRequestFactory.createPreviewRequestBuilder(
                        cameraDevice = snapshot.device,
                        characteristics = snapshot.characteristics,
                        targets = listOf(snapshot.previewSurface),
                        config = PreviewRequestConfig(
                            zoomRatio = snapshot.zoomRatio,
                            flashMode = snapshot.flashMode,
                            meteringRectangle = snapshot.activeMeteringRect,
                        ),
                    )
                    if (hasMovableFocus) {
                        triggerBuilder.set(
                            CaptureRequest.CONTROL_AF_TRIGGER,
                            CameraMetadata.CONTROL_AF_TRIGGER_START,
                        )
                    }
                    if (supportsAePrecapture) {
                        triggerBuilder.set(
                            CaptureRequest.CONTROL_AE_PRECAPTURE_TRIGGER,
                            CameraMetadata.CONTROL_AE_PRECAPTURE_TRIGGER_START,
                        )
                    }
                    snapshot.session.captureSingleRequest(
                        triggerBuilder.build(),
                        cameraThread.executor,
                        object : CameraCaptureSession.CaptureCallback() {
                            override fun onCaptureFailed(
                                session: CameraCaptureSession,
                                request: CaptureRequest,
                                failure: CaptureFailure,
                            ) {
                                settled.complete(Unit)
                            }
                        },
                    )
                }.onFailure {
                    settled.complete(Unit)
                }
            }

            withTimeoutOrNull(PRECAPTURE_CONVERGENCE_TIMEOUT_MS) {
                settled.await()
            }
        } finally {
            cameraController.removeCaptureResultObserver(observer)
        }
    }

    private fun submitStillCaptureRequest(
        snapshot: ActiveSessionSnapshot,
        stillSurface: Surface,
        jpegOrientation: Int,
        payloadDeferred: CompletableDeferred<CapturedJpegPayload>,
    ) {
        cameraThread.executor.execute {
            try {
                val stillBuilder = previewRequestFactory.createStillCaptureRequestBuilder(
                    cameraDevice = snapshot.device,
                    characteristics = snapshot.characteristics,
                    stillTarget = stillSurface,
                    config = StillCaptureRequestConfig(
                        zoomRatio = snapshot.zoomRatio,
                        flashMode = snapshot.flashMode,
                        jpegOrientationDegrees = jpegOrientation,
                        meteringRectangle = snapshot.activeMeteringRect,
                    ),
                )
                snapshot.session.captureSingleRequest(
                    stillBuilder.build(),
                    cameraThread.executor,
                    object : CameraCaptureSession.CaptureCallback() {
                        override fun onCaptureFailed(
                            session: CameraCaptureSession,
                            request: CaptureRequest,
                            failure: CaptureFailure,
                        ) {
                            payloadDeferred.completeExceptionally(
                                IllegalStateException(
                                    "Still capture failed (reason=${failure.reason})",
                                ),
                            )
                        }
                    },
                )
            } catch (t: Throwable) {
                payloadDeferred.completeExceptionally(t)
            }
        }
    }

    companion object {
        private const val MAX_CONCURRENT_IMAGES = 2
        private const val PRECAPTURE_CONVERGENCE_TIMEOUT_MS = 1_200L
        private const val IMAGE_AVAILABLE_TIMEOUT_MS = 5_000L
    }
}
