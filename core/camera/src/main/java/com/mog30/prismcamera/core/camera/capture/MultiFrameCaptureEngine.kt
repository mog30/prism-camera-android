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
import android.media.Image
import android.media.ImageReader
import android.net.Uri
import android.view.Surface
import com.mog30.prismcamera.core.camera.capability.CameraSize
import com.mog30.prismcamera.core.camera.capability.SensorPixelMode
import com.mog30.prismcamera.core.camera.request.CaptureSessionMode
import com.mog30.prismcamera.core.camera.session.ActiveSessionSnapshot
import com.mog30.prismcamera.core.camera.session.AuxiliarySurfaceSpec
import com.mog30.prismcamera.core.camera.session.CameraExecutorThread
import com.mog30.prismcamera.core.camera.session.PrismCameraController
import com.mog30.prismcamera.core.camera.session.SessionSurfaceProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeout
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.resume

private data class RawYuvSnapshot(
    val width: Int,
    val height: Int,
    val yPlane: ByteArray,
    val uPlane: ByteArray,
    val vPlane: ByteArray,
    val timestampNs: Long,
)

private data class FrameCaptureMetadata(
    val timestampNs: Long,
    val exposureTimeNs: Long,
    val iso: Int,
    val result: TotalCaptureResult,
)

/**
 * Isolated Camera2 multi-frame YUV/RAW burst capture engine powering Night Mode and
 * Astrophotography.
 *
 * Guarantees strict `Image.use {}` closure on every hardware frame immediately upon arrival in
 * [ImageReader.OnImageAvailableListener], dynamic hardware-bounded exposure bracketing via
 * [NightExposurePlanner], optional 16-bit DNG export via [android.hardware.camera2.DngCreator],
 * and full resource cleanup on [closeImageReaders] (`ON_PAUSE`).
 */
class MultiFrameCaptureEngine(
    private val cameraController: PrismCameraController,
    private val cameraThread: CameraExecutorThread,
    private val mediaStorePhotoSaver: MediaStorePhotoSaver,
) {
    private val _isCapturing = MutableStateFlow(false)
    val isCapturing: StateFlow<Boolean> = _isCapturing.asStateFlow()

    private val _progress = MutableStateFlow<MultiFrameCaptureProgress>(MultiFrameCaptureProgress.Idle)
    val progress: StateFlow<MultiFrameCaptureProgress> = _progress.asStateFlow()

    private val cancelRequested = AtomicBoolean(false)
    private val activeYuvChannel = AtomicReference<Channel<RawYuvSnapshot>?>(null)
    private val activeRawImageDeferred = AtomicReference<CompletableDeferred<Image>?>(null)

    // Strictly confined to cameraThread.
    private var yuvImageReader: ImageReader? = null
    private var yuvReaderSize: CameraSize? = null
    private var rawImageReader: ImageReader? = null
    private var rawReaderSize: CameraSize? = null

    private val surfaceProvider = SessionSurfaceProvider { logical, _, aspectRatio, sessionMode, _ ->
        if (sessionMode != CaptureSessionMode.NIGHT && sessionMode != CaptureSessionMode.ASTRO) {
            closeImageReadersLocked()
            return@SessionSurfaceProvider emptyList()
        }

        val yuvSize = NightExposurePlanner.chooseOptimalYuvBurstSize(
            available = logical.supportedYuvSizes,
            targetAspectRatio = aspectRatio,
        )
        val specs = mutableListOf<AuxiliarySurfaceSpec>()
        if (yuvSize != null) {
            specs += AuxiliarySurfaceSpec(
                surface = ensureYuvReaderSurfaceLocked(yuvSize),
                sensorPixelMode = SensorPixelMode.DEFAULT,
            )
        }

        if (sessionMode == CaptureSessionMode.ASTRO && logical.supportsRawCapture) {
            val rawSize = logical.supportedRawSizes.firstOrNull()
            if (rawSize != null) {
                specs += AuxiliarySurfaceSpec(
                    surface = ensureRawReaderSurfaceLocked(rawSize),
                    sensorPixelMode = SensorPixelMode.DEFAULT,
                )
            }
        } else {
            closeRawReaderLocked()
        }

        specs
    }

    fun attach() {
        cameraController.addSessionSurfaceProvider(surfaceProvider)
    }

    fun detach() {
        cancelActiveCapture()
        cameraController.removeSessionSurfaceProvider(surfaceProvider)
        closeImageReaders()
    }

    fun cancelActiveCapture() {
        cancelRequested.set(true)
        activeYuvChannel.getAndSet(null)?.close()
        closeRawDeferred(activeRawImageDeferred.getAndSet(null))
    }

    fun closeImageReaders() {
        cameraThread.executor.execute {
            closeImageReadersLocked()
        }
    }

    fun reportProcessingProgress(stageLabel: String, fraction: Float) {
        _progress.value = MultiFrameCaptureProgress.Processing(
            stageLabel = stageLabel,
            progress = fraction.coerceIn(0f, 1f),
        )
    }

    fun reportCompleted(uri: Uri) {
        _progress.value = MultiFrameCaptureProgress.Completed(uri)
    }

    fun reportFailed(message: String) {
        _progress.value = MultiFrameCaptureProgress.Failed(message)
    }

    fun resetProgress() {
        if (!_isCapturing.value) {
            _progress.value = MultiFrameCaptureProgress.Idle
        }
    }

    /**
     * Captures a multi-frame `YUV_420_888` bracketed burst (Night Mode) or sequential long-exposure
     * sequence (Astrophotography), optionally writing a reference 16-bit Adobe DNG when supported.
     */
    suspend fun captureBurst(
        deviceClockwiseDegrees: Int,
        planOverride: MultiFrameCapturePlan? = null,
        saveReferenceDng: Boolean = false,
    ): Result<CapturedMultiFrameBurst> {
        if (!_isCapturing.compareAndSet(false, true)) {
            return Result.failure(IllegalStateException("Multi-frame capture already in progress"))
        }

        cancelRequested.set(false)
        val yuvChannel = Channel<RawYuvSnapshot>(capacity = Channel.UNLIMITED)
        activeYuvChannel.set(yuvChannel)

        return try {
            val snapshot = fetchActiveSessionSnapshot()
                ?: return Result.failure(IllegalStateException("Camera session is not streaming"))
            val regularSession = snapshot.session
                ?: return Result.failure(IllegalStateException("Regular CaptureSession required for multi-frame capture"))
            val (yuvSurface, rawSurface) = getReaderSurfacesOnCameraThread()
            if (yuvSurface == null) {
                return Result.failure(IllegalStateException("YUV ImageReader surface is unavailable"))
            }

            val plan = planOverride ?: when (snapshot.sessionMode) {
                CaptureSessionMode.ASTRO -> NightExposurePlanner.buildAstroPlan(
                    capabilities = snapshot.logicalCamera.proCapabilities,
                )

                else -> NightExposurePlanner.buildNightPlan(
                    capabilities = snapshot.logicalCamera.proCapabilities,
                    telemetry = cameraController.liveTelemetry.value,
                )
            }

            val jpegOrientation = OrientationCalculator.computeJpegOrientation(
                sensorOrientationDegrees = snapshot.logicalCamera.sensorOrientation,
                deviceClockwiseDegrees = deviceClockwiseDegrees,
                facing = snapshot.logicalCamera.facing,
            )

            val shouldCaptureDng = saveReferenceDng &&
                snapshot.sessionMode == CaptureSessionMode.ASTRO &&
                rawSurface != null &&
                snapshot.logicalCamera.supportsRawCapture

            _progress.value = MultiFrameCaptureProgress.Capturing(
                capturedFrames = 0,
                totalFrames = plan.frames.size,
                estimatedRemainingMs = plan.estimatedTotalDurationMs,
            )

            val collectedFrames = ArrayList<CapturedYuvFrame>(plan.frames.size)
            var savedDngUri: Uri? = null

            if (plan.mode == CaptureSessionMode.ASTRO) {
                var remainingMs = plan.estimatedTotalDurationMs
                for (framePlan in plan.frames) {
                    if (cancelRequested.get()) {
                        throw CancellationException("Astrophotography capture cancelled")
                    }
                    val includeRaw = shouldCaptureDng && framePlan.index == 0
                    val rawDeferred = if (includeRaw) {
                        CompletableDeferred<Image>().also { activeRawImageDeferred.set(it) }
                    } else {
                        null
                    }
                    val metaDeferred = CompletableDeferred<FrameCaptureMetadata>()
                    val request = buildMultiFrameRequest(
                        snapshot = snapshot,
                        yuvSurface = yuvSurface,
                        rawSurface = if (includeRaw) rawSurface else null,
                        framePlan = framePlan,
                    )
                    submitSingleFrameOnCameraThread(
                        session = regularSession,
                        request = request,
                        metaDeferred = metaDeferred,
                    )

                    val frameTimeoutMs = ((framePlan.exposureTimeNs ?: 500_000_000L) / 1_000_000L) +
                        FRAME_WAIT_EXTRA_TIMEOUT_MS
                    val yuv = withTimeout(frameTimeoutMs) { yuvChannel.receive() }
                    val meta = withTimeout(frameTimeoutMs) { metaDeferred.await() }

                    if (rawDeferred != null) {
                        val rawImage = runCatching {
                            withTimeout(RAW_WAIT_TIMEOUT_MS) { rawDeferred.await() }
                        }.getOrNull()
                        activeRawImageDeferred.compareAndSet(rawDeferred, null)
                        if (rawImage != null) {
                            savedDngUri = rawImage.use { image ->
                                runCatching {
                                    mediaStorePhotoSaver.saveDng(
                                        characteristics = snapshot.characteristics,
                                        captureResult = meta.result,
                                        rawImage = image,
                                        jpegOrientationDegrees = jpegOrientation,
                                    )
                                }.getOrNull()
                            }
                        }
                    }

                    collectedFrames += CapturedYuvFrame(
                        width = yuv.width,
                        height = yuv.height,
                        yPlane = yuv.yPlane,
                        uPlane = yuv.uPlane,
                        vPlane = yuv.vPlane,
                        sensorTimestampNs = yuv.timestampNs,
                        exposureTimeNs = meta.exposureTimeNs,
                        iso = meta.iso,
                        role = framePlan.role,
                    )

                    val stepMs = ((framePlan.exposureTimeNs ?: 0L) / 1_000_000L)
                    remainingMs = (remainingMs - stepMs).coerceAtLeast(0L)
                    _progress.value = MultiFrameCaptureProgress.Capturing(
                        capturedFrames = collectedFrames.size,
                        totalFrames = plan.frames.size,
                        estimatedRemainingMs = remainingMs,
                    )
                }
            } else {
                // Fast hardware burst for handheld Night Mode to minimize inter-frame camera shake.
                val metaChannel = Channel<FrameCaptureMetadata>(capacity = Channel.UNLIMITED)
                val requests = plan.frames.map { framePlan ->
                    buildMultiFrameRequest(
                        snapshot = snapshot,
                        yuvSurface = yuvSurface,
                        rawSurface = null,
                        framePlan = framePlan,
                    )
                }
                submitBurstOnCameraThread(
                    session = regularSession,
                    requests = requests,
                    metaChannel = metaChannel,
                )

                var remainingMs = plan.estimatedTotalDurationMs
                for (framePlan in plan.frames) {
                    if (cancelRequested.get()) {
                        throw CancellationException("Night Mode capture cancelled")
                    }
                    val frameTimeoutMs = ((framePlan.exposureTimeNs ?: 200_000_000L) / 1_000_000L) +
                        FRAME_WAIT_EXTRA_TIMEOUT_MS
                    val yuv = withTimeout(frameTimeoutMs) { yuvChannel.receive() }
                    val meta = withTimeout(frameTimeoutMs) { metaChannel.receive() }

                    collectedFrames += CapturedYuvFrame(
                        width = yuv.width,
                        height = yuv.height,
                        yPlane = yuv.yPlane,
                        uPlane = yuv.uPlane,
                        vPlane = yuv.vPlane,
                        sensorTimestampNs = yuv.timestampNs,
                        exposureTimeNs = meta.exposureTimeNs,
                        iso = meta.iso,
                        role = framePlan.role,
                    )
                    val stepMs = ((framePlan.exposureTimeNs ?: 100_000_000L) / 1_000_000L)
                    remainingMs = (remainingMs - stepMs).coerceAtLeast(0L)
                    _progress.value = MultiFrameCaptureProgress.Capturing(
                        capturedFrames = collectedFrames.size,
                        totalFrames = plan.frames.size,
                        estimatedRemainingMs = remainingMs,
                    )
                }
                metaChannel.close()
            }

            Result.success(
                CapturedMultiFrameBurst(
                    mode = plan.mode,
                    frames = collectedFrames,
                    jpegOrientationDegrees = jpegOrientation,
                    sensorOrientationDegrees = snapshot.logicalCamera.sensorOrientation,
                    facing = snapshot.logicalCamera.facing,
                    optionalDngUri = savedDngUri,
                ),
            )
        } catch (t: Throwable) {
            if (t is CancellationException) {
                _progress.value = MultiFrameCaptureProgress.Idle
            } else {
                _progress.value = MultiFrameCaptureProgress.Failed(t.message ?: "Multi-frame capture failed")
            }
            Result.failure(t)
        } finally {
            activeYuvChannel.compareAndSet(yuvChannel, null)
            yuvChannel.close()
            closeRawDeferred(activeRawImageDeferred.getAndSet(null))
            cameraController.restoreContinuousPreview()
            _isCapturing.value = false
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    private fun closeRawDeferred(deferred: CompletableDeferred<Image>?) {
        if (deferred == null) return
        if (deferred.isCompleted && !deferred.isCancelled) {
            runCatching { deferred.getCompleted().close() }
        }
        deferred.cancel()
    }

    private fun buildMultiFrameRequest(
        snapshot: ActiveSessionSnapshot,
        yuvSurface: Surface,
        rawSurface: Surface?,
        framePlan: ExposureFramePlan,
    ): CaptureRequest {
        val builder = snapshot.device.createCaptureRequest(CameraDevice.TEMPLATE_STILL_CAPTURE)
        builder.addTarget(yuvSurface)
        if (rawSurface != null && rawSurface.isValid) {
            builder.addTarget(rawSurface)
        }

        val chars = snapshot.characteristics
        builder.set(CaptureRequest.CONTROL_MODE, CameraMetadata.CONTROL_MODE_AUTO)
        builder.set(CaptureRequest.CONTROL_ZOOM_RATIO, snapshot.zoomRatio)
        builder.set(CaptureRequest.FLASH_MODE, CameraMetadata.FLASH_MODE_OFF)

        if (framePlan.useManualAe && framePlan.exposureTimeNs != null && framePlan.iso != null) {
            builder.set(CaptureRequest.CONTROL_AE_MODE, CameraMetadata.CONTROL_AE_MODE_OFF)
            builder.set(CaptureRequest.SENSOR_EXPOSURE_TIME, framePlan.exposureTimeNs)
            builder.set(CaptureRequest.SENSOR_SENSITIVITY, framePlan.iso)
        } else {
            builder.set(CaptureRequest.CONTROL_AE_MODE, CameraMetadata.CONTROL_AE_MODE_ON)
            builder.set(CaptureRequest.CONTROL_AE_EXPOSURE_COMPENSATION, framePlan.evCompensationSteps)
        }

        // Keep AF locked cleanly across all frames in the burst.
        val availableAf = chars.get(CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES)
        if (snapshot.sessionMode == CaptureSessionMode.ASTRO &&
            availableAf != null &&
            CameraMetadata.CONTROL_AF_MODE_OFF in availableAf
        ) {
            // Focus at optical infinity (0.0 diopters) for stars.
            builder.set(CaptureRequest.CONTROL_AF_MODE, CameraMetadata.CONTROL_AF_MODE_OFF)
            builder.set(CaptureRequest.LENS_FOCUS_DISTANCE, 0f)
        } else if (availableAf != null && CameraMetadata.CONTROL_AF_MODE_CONTINUOUS_PICTURE in availableAf) {
            builder.set(CaptureRequest.CONTROL_AF_MODE, CameraMetadata.CONTROL_AF_MODE_CONTINUOUS_PICTURE)
        }

        // Prefer OIS ON for handheld night bursts, OFF on tripod astro.
        val oisModes = chars.get(CameraCharacteristics.LENS_INFO_AVAILABLE_OPTICAL_STABILIZATION)
        if (oisModes != null) {
            val desiredOis = if (snapshot.sessionMode == CaptureSessionMode.ASTRO) {
                CameraMetadata.LENS_OPTICAL_STABILIZATION_MODE_OFF
            } else {
                CameraMetadata.LENS_OPTICAL_STABILIZATION_MODE_ON
            }
            if (desiredOis in oisModes) {
                builder.set(CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE, desiredOis)
            }
        }

        // Minimize aggressive single-frame ISP smearing so multi-frame temporal stacking preserves detail.
        val nrModes = chars.get(CameraCharacteristics.NOISE_REDUCTION_AVAILABLE_NOISE_REDUCTION_MODES)
        if (nrModes != null) {
            val nr = when {
                CameraMetadata.NOISE_REDUCTION_MODE_MINIMAL in nrModes ->
                    CameraMetadata.NOISE_REDUCTION_MODE_MINIMAL
                CameraMetadata.NOISE_REDUCTION_MODE_FAST in nrModes ->
                    CameraMetadata.NOISE_REDUCTION_MODE_FAST
                else -> null
            }
            if (nr != null) builder.set(CaptureRequest.NOISE_REDUCTION_MODE, nr)
        }
        val edgeModes = chars.get(CameraCharacteristics.EDGE_AVAILABLE_EDGE_MODES)
        if (edgeModes != null && CameraMetadata.EDGE_MODE_OFF in edgeModes) {
            builder.set(CaptureRequest.EDGE_MODE, CameraMetadata.EDGE_MODE_OFF)
        }

        return builder.build()
    }

    private fun submitSingleFrameOnCameraThread(
        session: CameraCaptureSession,
        request: CaptureRequest,
        metaDeferred: CompletableDeferred<FrameCaptureMetadata>,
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
                            metaDeferred.complete(result.toFrameMetadata())
                        }

                        override fun onCaptureFailed(
                            session: CameraCaptureSession,
                            request: CaptureRequest,
                            failure: CaptureFailure,
                        ) {
                            metaDeferred.completeExceptionally(
                                IllegalStateException("Frame capture failed (reason=${failure.reason})"),
                            )
                        }
                    },
                )
            }.onFailure { metaDeferred.completeExceptionally(it) }
        }
    }

    private fun submitBurstOnCameraThread(
        session: CameraCaptureSession,
        requests: List<CaptureRequest>,
        metaChannel: Channel<FrameCaptureMetadata>,
    ) {
        cameraThread.executor.execute {
            runCatching {
                session.captureBurstRequests(
                    requests,
                    cameraThread.executor,
                    object : CameraCaptureSession.CaptureCallback() {
                        override fun onCaptureCompleted(
                            session: CameraCaptureSession,
                            request: CaptureRequest,
                            result: TotalCaptureResult,
                        ) {
                            metaChannel.trySend(result.toFrameMetadata())
                        }

                        override fun onCaptureFailed(
                            session: CameraCaptureSession,
                            request: CaptureRequest,
                            failure: CaptureFailure,
                        ) {
                            metaChannel.close(
                                IllegalStateException("Night burst frame failed (reason=${failure.reason})"),
                            )
                        }
                    },
                )
            }.onFailure { metaChannel.close(it) }
        }
    }

    private fun TotalCaptureResult.toFrameMetadata(): FrameCaptureMetadata = FrameCaptureMetadata(
        timestampNs = get(CaptureResult.SENSOR_TIMESTAMP) ?: 0L,
        exposureTimeNs = get(CaptureResult.SENSOR_EXPOSURE_TIME) ?: 0L,
        iso = get(CaptureResult.SENSOR_SENSITIVITY) ?: 0,
        result = this,
    )

    private fun ensureYuvReaderSurfaceLocked(targetSize: CameraSize): Surface {
        val existing = yuvImageReader
        if (existing != null && yuvReaderSize == targetSize && existing.surface.isValid) {
            return existing.surface
        }
        closeYuvReaderLocked()

        val reader = ImageReader.newInstance(
            targetSize.width,
            targetSize.height,
            ImageFormat.YUV_420_888,
            MAX_YUV_IMAGES,
        )
        reader.setOnImageAvailableListener(
            { availableReader ->
                val acquired = runCatching { availableReader.acquireNextImage() }.getOrNull()
                    ?: return@setOnImageAvailableListener

                // Mandatory leak-free Image lifecycle: extract compact planar bytes inside use {}.
                val packed = acquired.use { image ->
                    val planes = image.planes
                    if (planes.size < 3) return@use null
                    val w = image.width
                    val h = image.height
                    val cw = (w + 1) / 2
                    val ch = (h + 1) / 2

                    val yBytes = YuvPlanePacker.packPlane(
                        buffer = planes[0].buffer,
                        planeWidth = w,
                        planeHeight = h,
                        rowStride = planes[0].rowStride,
                        pixelStride = planes[0].pixelStride,
                    )
                    val uBytes = YuvPlanePacker.packPlane(
                        buffer = planes[1].buffer,
                        planeWidth = cw,
                        planeHeight = ch,
                        rowStride = planes[1].rowStride,
                        pixelStride = planes[1].pixelStride,
                    )
                    val vBytes = YuvPlanePacker.packPlane(
                        buffer = planes[2].buffer,
                        planeWidth = cw,
                        planeHeight = ch,
                        rowStride = planes[2].rowStride,
                        pixelStride = planes[2].pixelStride,
                    )
                    RawYuvSnapshot(
                        width = w,
                        height = h,
                        yPlane = yBytes,
                        uPlane = uBytes,
                        vPlane = vBytes,
                        timestampNs = image.timestamp,
                    )
                }

                if (packed != null) {
                    activeYuvChannel.get()?.trySend(packed)
                }
            },
            cameraThread.getHandler(),
        )
        yuvImageReader = reader
        yuvReaderSize = targetSize
        return reader.surface
    }

    private fun ensureRawReaderSurfaceLocked(targetSize: CameraSize): Surface {
        val existing = rawImageReader
        if (existing != null && rawReaderSize == targetSize && existing.surface.isValid) {
            return existing.surface
        }
        closeRawReaderLocked()

        val reader = ImageReader.newInstance(
            targetSize.width,
            targetSize.height,
            ImageFormat.RAW_SENSOR,
            MAX_RAW_IMAGES,
        )
        reader.setOnImageAvailableListener(
            { availableReader ->
                val acquired = runCatching { availableReader.acquireLatestImage() }.getOrNull()
                    ?: return@setOnImageAvailableListener
                val targetDeferred = activeRawImageDeferred.get()
                if (targetDeferred == null || !targetDeferred.complete(acquired)) {
                    // Never leak an unconsumed RAW Image.
                    acquired.close()
                }
            },
            cameraThread.getHandler(),
        )
        rawImageReader = reader
        rawReaderSize = targetSize
        return reader.surface
    }

    private fun closeYuvReaderLocked() {
        val reader = yuvImageReader ?: return
        yuvImageReader = null
        yuvReaderSize = null
        runCatching { reader.close() }
    }

    private fun closeRawReaderLocked() {
        val reader = rawImageReader ?: return
        rawImageReader = null
        rawReaderSize = null
        runCatching { reader.close() }
    }

    private fun closeImageReadersLocked() {
        closeYuvReaderLocked()
        closeRawReaderLocked()
    }

    private suspend fun fetchActiveSessionSnapshot(): ActiveSessionSnapshot? =
        suspendCancellableCoroutine { continuation ->
            cameraController.withActiveSession { snapshot ->
                if (continuation.isActive) {
                    continuation.resume(snapshot)
                }
            }
        }

    private suspend fun getReaderSurfacesOnCameraThread(): Pair<Surface?, Surface?> =
        suspendCancellableCoroutine { continuation ->
            cameraThread.executor.execute {
                val yuv = yuvImageReader?.surface?.takeIf(Surface::isValid)
                val raw = rawImageReader?.surface?.takeIf(Surface::isValid)
                if (continuation.isActive) {
                    continuation.resume(yuv to raw)
                }
            }
        }

    companion object {
        private const val MAX_YUV_IMAGES = 4
        private const val MAX_RAW_IMAGES = 2
        private const val FRAME_WAIT_EXTRA_TIMEOUT_MS = 4_000L
        private const val RAW_WAIT_TIMEOUT_MS = 3_000L
    }
}
