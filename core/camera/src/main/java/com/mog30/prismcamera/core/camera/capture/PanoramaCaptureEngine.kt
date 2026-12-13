package com.mog30.prismcamera.core.camera.capture

import android.graphics.ImageFormat
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraMetadata
import android.hardware.camera2.CaptureFailure
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.CaptureResult
import android.hardware.camera2.TotalCaptureResult
import android.media.ImageReader
import android.view.Surface
import com.mog30.prismcamera.core.camera.capability.CameraSize
import com.mog30.prismcamera.core.camera.capability.LensFacing
import com.mog30.prismcamera.core.camera.capability.SensorPixelMode
import com.mog30.prismcamera.core.camera.request.CaptureSessionMode
import com.mog30.prismcamera.core.camera.session.ActiveSessionSnapshot
import com.mog30.prismcamera.core.camera.session.AuxiliarySurfaceSpec
import com.mog30.prismcamera.core.camera.session.CameraExecutorThread
import com.mog30.prismcamera.core.camera.session.PrismCameraController
import com.mog30.prismcamera.core.camera.session.SessionSurfaceProvider
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.resume

private data class PanoRawYuvFrame(
    val width: Int,
    val height: Int,
    val yPlane: ByteArray,
    val uPlane: ByteArray,
    val vPlane: ByteArray,
    val timestampNs: Long,
)

/**
 * Isolated Camera2 keyframe capture engine for Standard and 360° Panorama sweeps.
 *
 * Maintains a dedicated lean `YUV_420_888` [ImageReader] strictly while in
 * [CaptureSessionMode.PANORAMA] / [CaptureSessionMode.PANORAMA_360], locks AE & AWB after the
 * anchor frame for seam-consistent exposure across the entire sweep, closes every hardware [android.media.Image]
 * immediately inside `use {}`, and cleans up all resources on [closeImageReader] (`ON_PAUSE`).
 */
class PanoramaCaptureEngine(
    private val cameraController: PrismCameraController,
    private val cameraThread: CameraExecutorThread,
) {
    private val captureMutex = Mutex()
    private val framesLock = Any()
    private val collectedFrames = mutableListOf<PanoramaKeyFrame>()
    private val pendingYuvDeferred = AtomicReference<CompletableDeferred<PanoRawYuvFrame>?>(null)

    private val _isSweeping = MutableStateFlow(false)
    val isSweeping: StateFlow<Boolean> = _isSweeping.asStateFlow()

    private val _capturedKeyFrameCount = MutableStateFlow(0)
    val capturedKeyFrameCount: StateFlow<Int> = _capturedKeyFrameCount.asStateFlow()

    private var lockedSensorOrientation: Int = 90
    private var lockedFacing: LensFacing = LensFacing.BACK
    private var lockedAnchorExposureNs: Long? = null
    private var lockedAnchorIso: Int? = null

    // Strictly confined to cameraThread.
    private var yuvImageReader: ImageReader? = null
    private var yuvReaderSize: CameraSize? = null

    private val surfaceProvider = SessionSurfaceProvider { logical, _, aspectRatio, sessionMode, _ ->
        if (sessionMode != CaptureSessionMode.PANORAMA && sessionMode != CaptureSessionMode.PANORAMA_360) {
            closeImageReaderLocked()
            return@SessionSurfaceProvider emptyList()
        }
        val size = PanoramaSizeSelector.chooseKeyframeYuvSize(
            available = logical.supportedYuvSizes,
            targetAspectRatio = aspectRatio,
        ) ?: return@SessionSurfaceProvider emptyList()

        listOf(
            AuxiliarySurfaceSpec(
                surface = ensureYuvReaderSurfaceLocked(size),
                sensorPixelMode = SensorPixelMode.DEFAULT,
            ),
        )
    }

    fun attach() {
        cameraController.addSessionSurfaceProvider(surfaceProvider)
    }

    fun detach() {
        abortSession()
        cameraController.removeSessionSurfaceProvider(surfaceProvider)
        closeImageReader()
    }

    fun beginSession() {
        synchronized(framesLock) {
            collectedFrames.clear()
            lockedAnchorExposureNs = null
            lockedAnchorIso = null
        }
        _capturedKeyFrameCount.value = 0
        _isSweeping.value = true
    }

    /**
     * Captures a single overlapping panorama keyframe tagged with its gyroscope orientation angles
     * `(yawDegrees, pitchDegrees, rollDegrees)`.
     */
    suspend fun captureKeyFrame(
        yawDegrees: Float,
        pitchDegrees: Float,
        rollDegrees: Float,
    ): Result<PanoramaKeyFrame> = captureMutex.withLock {
        if (!_isSweeping.value) {
            return Result.failure(IllegalStateException("Panorama sweep session is not active"))
        }

        val yuvDeferred = CompletableDeferred<PanoRawYuvFrame>()
        pendingYuvDeferred.set(yuvDeferred)

        return try {
            val snapshot = fetchActiveSessionSnapshot()
                ?: return Result.failure(IllegalStateException("Camera session is not streaming"))
            val regularSession = snapshot.session
                ?: return Result.failure(IllegalStateException("Regular CaptureSession required for panorama"))
            val yuvSurface = getYuvSurfaceOnCameraThread()
                ?: return Result.failure(IllegalStateException("Panorama YUV surface unavailable"))

            lockedSensorOrientation = snapshot.logicalCamera.sensorOrientation
            lockedFacing = snapshot.logicalCamera.facing

            val isFirstFrame = synchronized(framesLock) { collectedFrames.isEmpty() }
            val metaDeferred = CompletableDeferred<TotalCaptureResult>()
            val request = buildKeyFrameRequest(
                snapshot = snapshot,
                yuvSurface = yuvSurface,
                lockExposureAndWb = !isFirstFrame,
            )

            submitKeyFrameRequestOnCameraThread(
                session = regularSession,
                request = request,
                metaDeferred = metaDeferred,
            )

            val rawYuv = withTimeout(KEYFRAME_CAPTURE_TIMEOUT_MS) { yuvDeferred.await() }
            val result = withTimeout(KEYFRAME_CAPTURE_TIMEOUT_MS) { metaDeferred.await() }

            val expNs = result.get(CaptureResult.SENSOR_EXPOSURE_TIME) ?: 0L
            val iso = result.get(CaptureResult.SENSOR_SENSITIVITY) ?: 0

            val keyFrame = synchronized(framesLock) {
                if (collectedFrames.isEmpty()) {
                    if (expNs > 0L) lockedAnchorExposureNs = expNs
                    if (iso > 0) lockedAnchorIso = iso
                }
                val idx = collectedFrames.size
                val frame = PanoramaKeyFrame(
                    index = idx,
                    yuvFrame = CapturedYuvFrame(
                        width = rawYuv.width,
                        height = rawYuv.height,
                        yPlane = rawYuv.yPlane,
                        uPlane = rawYuv.uPlane,
                        vPlane = rawYuv.vPlane,
                        sensorTimestampNs = rawYuv.timestampNs,
                        exposureTimeNs = expNs,
                        iso = iso,
                        role = NightBracketRole.REFERENCE_BASE,
                    ),
                    yawDegrees = yawDegrees,
                    pitchDegrees = pitchDegrees,
                    rollDegrees = rollDegrees,
                )
                collectedFrames += frame
                frame
            }
            _capturedKeyFrameCount.value = keyFrame.index + 1
            Result.success(keyFrame)
        } catch (t: Throwable) {
            Result.failure(t)
        } finally {
            pendingYuvDeferred.compareAndSet(yuvDeferred, null)
            yuvDeferred.cancel()
        }
    }

    fun finishSession(
        mode: PanoramaCaptureMode,
        horizontalFovDegrees: Float,
        verticalFovDegrees: Float,
        deviceClockwiseDegrees: Int,
    ): CapturedPanoramaSequence? {
        val framesSnapshot = synchronized(framesLock) {
            val copy = collectedFrames.toList()
            collectedFrames.clear()
            lockedAnchorExposureNs = null
            lockedAnchorIso = null
            copy
        }
        _isSweeping.value = false
        _capturedKeyFrameCount.value = 0

        if (framesSnapshot.isEmpty()) return null
        val jpegOrientation = OrientationCalculator.computeJpegOrientation(
            sensorOrientationDegrees = lockedSensorOrientation,
            deviceClockwiseDegrees = deviceClockwiseDegrees,
            facing = lockedFacing,
        )
        return CapturedPanoramaSequence(
            mode = mode,
            frames = framesSnapshot,
            horizontalFovDegrees = horizontalFovDegrees,
            verticalFovDegrees = verticalFovDegrees,
            jpegOrientationDegrees = jpegOrientation,
            sensorOrientationDegrees = lockedSensorOrientation,
            facing = lockedFacing,
        )
    }

    fun abortSession() {
        _isSweeping.value = false
        pendingYuvDeferred.getAndSet(null)?.cancel()
        synchronized(framesLock) {
            collectedFrames.clear()
            lockedAnchorExposureNs = null
            lockedAnchorIso = null
        }
        _capturedKeyFrameCount.value = 0
    }

    fun closeImageReader() {
        cameraThread.executor.execute {
            closeImageReaderLocked()
        }
    }

    private fun buildKeyFrameRequest(
        snapshot: ActiveSessionSnapshot,
        yuvSurface: Surface,
        lockExposureAndWb: Boolean,
    ): CaptureRequest {
        val builder = snapshot.device.createCaptureRequest(CameraDevice.TEMPLATE_STILL_CAPTURE)
        builder.addTarget(yuvSurface)
        builder.set(CaptureRequest.CONTROL_MODE, CameraMetadata.CONTROL_MODE_AUTO)
        builder.set(CaptureRequest.CONTROL_ZOOM_RATIO, snapshot.zoomRatio)
        builder.set(CaptureRequest.FLASH_MODE, CameraMetadata.FLASH_MODE_OFF)

        val anchorExp = lockedAnchorExposureNs
        val anchorIso = lockedAnchorIso
        if (lockExposureAndWb &&
            snapshot.logicalCamera.proCapabilities.supportsManualExposure &&
            anchorExp != null &&
            anchorIso != null
        ) {
            builder.set(CaptureRequest.CONTROL_AE_MODE, CameraMetadata.CONTROL_AE_MODE_OFF)
            builder.set(CaptureRequest.SENSOR_EXPOSURE_TIME, anchorExp)
            builder.set(CaptureRequest.SENSOR_SENSITIVITY, anchorIso)
        } else {
            builder.set(CaptureRequest.CONTROL_AE_MODE, CameraMetadata.CONTROL_AE_MODE_ON)
            builder.set(CaptureRequest.CONTROL_AE_LOCK, lockExposureAndWb)
        }
        builder.set(CaptureRequest.CONTROL_AWB_LOCK, lockExposureAndWb)

        val availableAf = snapshot.characteristics.get(CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES)
        if (availableAf != null && CameraMetadata.CONTROL_AF_MODE_CONTINUOUS_PICTURE in availableAf) {
            builder.set(CaptureRequest.CONTROL_AF_MODE, CameraMetadata.CONTROL_AF_MODE_CONTINUOUS_PICTURE)
        }

        val oisModes = snapshot.characteristics.get(CameraCharacteristics.LENS_INFO_AVAILABLE_OPTICAL_STABILIZATION)
        if (oisModes != null && CameraMetadata.LENS_OPTICAL_STABILIZATION_MODE_ON in oisModes) {
            builder.set(
                CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE,
                CameraMetadata.LENS_OPTICAL_STABILIZATION_MODE_ON,
            )
        }

        return builder.build()
    }

    private fun submitKeyFrameRequestOnCameraThread(
        session: CameraCaptureSession,
        request: CaptureRequest,
        metaDeferred: CompletableDeferred<TotalCaptureResult>,
    ) {
        cameraThread.executor.execute {
            runCatching {
                session.captureSingleRequest(
                    request,
                    cameraThread.executor,
                    object : CameraCaptureSession.CaptureCallback() {
                        override fun onCaptureCompleted(
                            session: CameraCaptureSession,
                            request: CaptureRequest,
                            result: TotalCaptureResult,
                        ) {
                            metaDeferred.complete(result)
                        }

                        override fun onCaptureFailed(
                            session: CameraCaptureSession,
                            request: CaptureRequest,
                            failure: CaptureFailure,
                        ) {
                            metaDeferred.completeExceptionally(
                                IllegalStateException("Panorama keyframe failed (reason=${failure.reason})"),
                            )
                        }
                    },
                )
            }.onFailure { metaDeferred.completeExceptionally(it) }
        }
    }

    private fun ensureYuvReaderSurfaceLocked(targetSize: CameraSize): Surface {
        val existing = yuvImageReader
        if (existing != null && yuvReaderSize == targetSize && existing.surface.isValid) {
            return existing.surface
        }
        closeImageReaderLocked()

        val reader = ImageReader.newInstance(
            targetSize.width,
            targetSize.height,
            ImageFormat.YUV_420_888,
            MAX_PANO_IMAGES,
        )
        reader.setOnImageAvailableListener(
            { availableReader ->
                val acquired = runCatching { availableReader.acquireLatestImage() }.getOrNull()
                    ?: return@setOnImageAvailableListener

                // Mandatory leak-free Image lifecycle: always copy planes inside use {}.
                val packed = acquired.use { image ->
                    val planes = image.planes
                    if (planes.size < 3) return@use null
                    val w = image.width
                    val h = image.height
                    val cw = (w + 1) / 2
                    val ch = (h + 1) / 2
                    PanoRawYuvFrame(
                        width = w,
                        height = h,
                        yPlane = YuvPlanePacker.packPlane(
                            planes[0].buffer,
                            w,
                            h,
                            planes[0].rowStride,
                            planes[0].pixelStride,
                        ),
                        uPlane = YuvPlanePacker.packPlane(
                            planes[1].buffer,
                            cw,
                            ch,
                            planes[1].rowStride,
                            planes[1].pixelStride,
                        ),
                        vPlane = YuvPlanePacker.packPlane(
                            planes[2].buffer,
                            cw,
                            ch,
                            planes[2].rowStride,
                            planes[2].pixelStride,
                        ),
                        timestampNs = image.timestamp,
                    )
                }

                if (packed != null) {
                    pendingYuvDeferred.get()?.complete(packed)
                }
            },
            cameraThread.getHandler(),
        )
        yuvImageReader = reader
        yuvReaderSize = targetSize
        return reader.surface
    }

    private fun closeImageReaderLocked() {
        val reader = yuvImageReader ?: return
        yuvImageReader = null
        yuvReaderSize = null
        runCatching { reader.close() }
    }

    private suspend fun fetchActiveSessionSnapshot(): ActiveSessionSnapshot? =
        suspendCancellableCoroutine { continuation ->
            cameraController.withActiveSession { snapshot ->
                if (continuation.isActive) continuation.resume(snapshot)
            }
        }

    private suspend fun getYuvSurfaceOnCameraThread(): Surface? =
        suspendCancellableCoroutine { continuation ->
            cameraThread.executor.execute {
                val surface = yuvImageReader?.surface?.takeIf(Surface::isValid)
                if (continuation.isActive) continuation.resume(surface)
            }
        }

    companion object {
        private const val MAX_PANO_IMAGES = 3
        private const val KEYFRAME_CAPTURE_TIMEOUT_MS = 2_500L
    }
}
