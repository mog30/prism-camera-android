package com.mog30.prismcamera.core.camera.session

import android.annotation.SuppressLint
import android.graphics.Rect
import android.hardware.camera2.CameraAccessException
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CameraMetadata
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.CaptureResult
import android.hardware.camera2.TotalCaptureResult
import android.hardware.camera2.params.MeteringRectangle
import android.hardware.camera2.params.OutputConfiguration
import android.hardware.camera2.params.SessionConfiguration
import android.view.Surface
import com.mog30.prismcamera.core.camera.capability.CameraCapabilityInspector
import com.mog30.prismcamera.core.camera.capability.CameraInventory
import com.mog30.prismcamera.core.camera.capability.CameraSize
import com.mog30.prismcamera.core.camera.capability.LensFacing
import com.mog30.prismcamera.core.camera.capability.LogicalCameraInfo
import com.mog30.prismcamera.core.camera.capability.PhysicalLensInfo
import com.mog30.prismcamera.core.camera.capability.SizeSelector
import com.mog30.prismcamera.core.camera.request.FlashMode
import com.mog30.prismcamera.core.camera.request.MeteringRegionCalculator
import com.mog30.prismcamera.core.camera.request.PreviewRequestConfig
import com.mog30.prismcamera.core.camera.request.PreviewRequestFactory
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.atomic.AtomicLong

fun interface CaptureResultObserver {
    fun onCaptureCompleted(request: CaptureRequest, result: TotalCaptureResult)
}

/**
 * Provides auxiliary surfaces (such as JPEG/RAW ImageReader surfaces) right before a
 * [CameraCaptureSession] is configured for [logicalCamera] and [activeLens].
 */
fun interface SessionSurfaceProvider {
    fun prepareAuxiliarySurfaces(
        logicalCamera: LogicalCameraInfo,
        activeLens: PhysicalLensInfo,
        targetAspectRatio: Float,
    ): List<Surface>
}

data class ActiveSessionSnapshot(
    val device: CameraDevice,
    val session: CameraCaptureSession,
    val previewSurface: Surface,
    val characteristics: CameraCharacteristics,
    val logicalCamera: LogicalCameraInfo,
    val activeLens: PhysicalLensInfo,
    val zoomRatio: Float,
    val flashMode: FlashMode,
    val activeMeteringRect: MeteringRectangle?,
)

/**
 * Isolated Camera2 controller owning the CameraDevice, CameraCaptureSession, and repeating preview
 * pipeline on a dedicated background [CameraExecutorThread].
 */
class PrismCameraController(
    private val cameraManager: CameraManager,
    private val capabilityInspector: CameraCapabilityInspector,
    private val cameraThread: CameraExecutorThread,
    private val previewRequestFactory: PreviewRequestFactory,
) {
    private val _inventory = MutableStateFlow<CameraInventory?>(null)
    val inventory: StateFlow<CameraInventory?> = _inventory.asStateFlow()

    private val _sessionState = MutableStateFlow<CameraSessionState>(CameraSessionState.Closed)
    val sessionState: StateFlow<CameraSessionState> = _sessionState.asStateFlow()

    private val _flashMode = MutableStateFlow(FlashMode.OFF)
    val flashMode: StateFlow<FlashMode> = _flashMode.asStateFlow()

    private val captureResultObservers = CopyOnWriteArraySet<CaptureResultObserver>()
    private val sessionGeneration = AtomicLong(0L)

    // State strictly confined to cameraThread.
    private var isOpenRequested = false
    private var cameraDevice: CameraDevice? = null
    private var captureSession: CameraCaptureSession? = null
    private var activeLogicalCamera: LogicalCameraInfo? = null
    private var activeLens: PhysicalLensInfo? = null
    private var activeCharacteristics: CameraCharacteristics? = null
    private var activePreviewSize: CameraSize? = null
    private var currentZoomRatio: Float = 1f
    private var currentFlashMode: FlashMode = FlashMode.OFF
    private var pinnedPhysicalCameraId: String? = null
    private var activeMeteringRect: MeteringRectangle? = null
    private var useSingleShotAf: Boolean = false
    private var resetFocusRunnable: Runnable? = null

    private var previewSurface: Surface? = null
    private var extraOutputSurfaces: List<Surface> = emptyList()
    private var sessionSurfaceProvider: SessionSurfaceProvider? = null
    private var targetAspectRatio: Float = 4f / 3f

    /**
     * Dynamically inspects all available Camera2 devices and caches the resulting [CameraInventory].
     */
    suspend fun loadInventory(forceRefresh: Boolean = false): CameraInventory {
        if (!forceRefresh) {
            _inventory.value?.let { return it }
        }
        return withContext(cameraThread.getDispatcher()) {
            val discovered = capabilityInspector.inspectCameras()
            _inventory.value = discovered
            discovered
        }
    }

    /**
     * Resolves the best preview buffer size for [lens] given target aspect ratio and view bounds.
     */
    fun resolvePreviewSize(
        lens: PhysicalLensInfo,
        targetAspectRatio: Float = 4f / 3f,
        maxWidth: Int = 1920,
        maxHeight: Int = 1440,
    ): CameraSize = SizeSelector.chooseOptimalPreviewSize(
        available = lens.supportedPreviewSizes,
        targetAspectRatio = targetAspectRatio,
        maxWidth = maxWidth,
        maxHeight = maxHeight,
    )

    /**
     * Attaches the viewfinder [Surface] and (re)configures the active capture session if a camera
     * is already open.
     */
    fun attachPreviewSurface(surface: Surface, previewSize: CameraSize) {
        cameraThread.executor.execute {
            if (!surface.isValid) return@execute
            previewSurface = surface
            activePreviewSize = previewSize
            if (previewSize.height > 0) {
                val ratio = previewSize.width.toFloat() / previewSize.height.toFloat()
                targetAspectRatio = if (ratio >= 1f) ratio else 1f / ratio
            }
            if (isOpenRequested && cameraDevice != null) {
                configureCaptureSessionLocked(sessionGeneration.get())
            }
        }
    }

    /**
     * Detaches the viewfinder [Surface] (e.g., on surfaceDestroyed) and closes the active capture
     * session immediately so Camera2 never writes to an abandoned surface.
     */
    fun detachPreviewSurface(surface: Surface? = null) {
        cameraThread.executor.execute {
            if (surface != null && previewSurface != null && previewSurface !== surface) {
                return@execute
            }
            previewSurface = null
            closeSessionLocked()
            if (isOpenRequested) {
                val logical = activeLogicalCamera
                val lens = activeLens
                if (logical != null && lens != null) {
                    _sessionState.value = CameraSessionState.Opening(logical, lens)
                }
            }
        }
    }

    /**
     * Registers a provider that creates auxiliary surfaces (e.g., JPEG ImageReader) sized for the
     * active lens whenever a capture session is configured.
     */
    fun setSessionSurfaceProvider(provider: SessionSurfaceProvider?) {
        cameraThread.executor.execute {
            sessionSurfaceProvider = provider
            if (isOpenRequested && cameraDevice != null && previewSurface?.isValid == true) {
                configureCaptureSessionLocked(sessionGeneration.get())
            }
        }
    }

    /**
     * Registers static auxiliary output surfaces to be included in the CameraCaptureSession.
     */
    fun setExtraOutputSurfaces(surfaces: List<Surface>) {
        cameraThread.executor.execute {
            extraOutputSurfaces = surfaces.filter(Surface::isValid)
            if (isOpenRequested && cameraDevice != null && previewSurface?.isValid == true) {
                configureCaptureSessionLocked(sessionGeneration.get())
            }
        }
    }

    /**
     * Opens the specified [lens] (or the primary back camera's default lens if omitted).
     */
    fun openCamera(
        lens: PhysicalLensInfo? = null,
        pinPhysicalStream: Boolean = false,
    ) {
        cameraThread.startIfNeeded()
        cameraThread.executor.execute {
            val currentInventory = _inventory.value ?: runCatching {
                capabilityInspector.inspectCameras().also { _inventory.value = it }
            }.getOrElse { error ->
                _sessionState.value = CameraSessionState.Error(
                    reason = CameraErrorReason.UNKNOWN,
                    message = error.message ?: "Failed to inspect camera capabilities",
                )
                return@execute
            }

            val targetLogical = when {
                lens != null -> currentInventory.findLogicalCamera(lens.logicalCameraId)
                activeLogicalCamera != null -> activeLogicalCamera
                else -> currentInventory.primaryBackCamera ?: currentInventory.primaryFrontCamera
            }

            if (targetLogical == null) {
                _sessionState.value = CameraSessionState.Error(
                    reason = CameraErrorReason.NO_CAMERA_AVAILABLE,
                    message = "No compatible Camera2 device found",
                )
                return@execute
            }

            val targetLens = lens ?: activeLens?.takeIf { it.logicalCameraId == targetLogical.cameraId }
                ?: targetLogical.defaultLens

            openLogicalCameraLocked(
                logicalCamera = targetLogical,
                targetLens = targetLens,
                pinPhysicalStream = pinPhysicalStream,
            )
        }
    }

    /**
     * Switches to [targetLens]. Uses zero-blink zoom ratio switching when staying within the same
     * logical multi-camera, or cleanly reopens the device when switching physical/standalone IDs.
     */
    fun switchLens(
        targetLens: PhysicalLensInfo,
        pinPhysicalStream: Boolean = false,
    ) {
        cameraThread.executor.execute {
            val currentInventory = _inventory.value ?: return@execute
            val targetLogical = currentInventory.findLogicalCamera(targetLens.logicalCameraId)
                ?: return@execute

            clearTapToFocusStateLocked()

            val sameLogicalDevice =
                cameraDevice != null &&
                    activeLogicalCamera?.cameraId == targetLogical.cameraId &&
                    captureSession != null
            val targetZoomInRange = targetLens.zoomFactor in targetLogical.zoomRatioRange

            if (sameLogicalDevice && !pinPhysicalStream && pinnedPhysicalCameraId == null && targetZoomInRange) {
                activeLens = targetLens
                currentZoomRatio = targetLens.zoomFactor
                updateRepeatingPreviewRequestLocked(sessionGeneration.get())
                return@execute
            }

            openLogicalCameraLocked(
                logicalCamera = targetLogical,
                targetLens = targetLens,
                pinPhysicalStream = pinPhysicalStream,
            )
        }
    }

    /**
     * Toggles between back and front camera facings.
     */
    fun switchFacing() {
        cameraThread.executor.execute {
            val currentInventory = _inventory.value ?: return@execute
            val currentFacing = activeLogicalCamera?.facing ?: LensFacing.BACK
            val nextLogical = when (currentFacing) {
                LensFacing.BACK -> currentInventory.primaryFrontCamera ?: currentInventory.primaryBackCamera
                LensFacing.FRONT, LensFacing.EXTERNAL ->
                    currentInventory.primaryBackCamera ?: currentInventory.primaryFrontCamera
            } ?: return@execute

            clearTapToFocusStateLocked()

            openLogicalCameraLocked(
                logicalCamera = nextLogical,
                targetLens = nextLogical.defaultLens,
                pinPhysicalStream = false,
            )
        }
    }

    /**
     * Updates live zoom ratio on the active repeating request, clamped to hardware bounds.
     */
    fun setZoomRatio(zoomRatio: Float) {
        cameraThread.executor.execute {
            val logical = activeLogicalCamera ?: return@execute
            val clamped = zoomRatio.coerceIn(logical.zoomRatioRange.start, logical.zoomRatioRange.endInclusive)
            if (clamped == currentZoomRatio) return@execute
            currentZoomRatio = clamped
            if (captureSession != null && cameraDevice != null) {
                updateRepeatingPreviewRequestLocked(sessionGeneration.get())
            }
        }
    }

    /**
     * Sets flash mode for subsequent preview AE and still capture requests.
     */
    fun setFlashMode(mode: FlashMode) {
        cameraThread.executor.execute {
            if (currentFlashMode == mode) return@execute
            currentFlashMode = mode
            _flashMode.value = mode
            if (captureSession != null && cameraDevice != null) {
                updateRepeatingPreviewRequestLocked(sessionGeneration.get())
            }
        }
    }

    /**
     * Triggers one-shot Tap-to-Focus & Tap-to-Meter at normalized preview coordinates [normalizedX],
     * [normalizedY] in [0f..1f], then automatically restores continuous autofocus after a timeout.
     */
    fun triggerTapToFocus(normalizedX: Float, normalizedY: Float) {
        cameraThread.executor.execute {
            val generation = sessionGeneration.get()
            val device = cameraDevice ?: return@execute
            val session = captureSession ?: return@execute
            val surface = previewSurface?.takeIf(Surface::isValid) ?: return@execute
            val chars = activeCharacteristics ?: return@execute
            val logical = activeLogicalCamera ?: return@execute

            val activeArray = chars.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE)
                ?: return@execute
            val maxAfRegions = chars.get(CameraCharacteristics.CONTROL_MAX_REGIONS_AF) ?: 0
            val maxAeRegions = chars.get(CameraCharacteristics.CONTROL_MAX_REGIONS_AE) ?: 0
            if (maxAfRegions == 0 && maxAeRegions == 0) return@execute

            val sensorRect = MeteringRegionCalculator.computeMeteringRect(
                normalizedX = normalizedX,
                normalizedY = normalizedY,
                activeArrayWidth = activeArray.width(),
                activeArrayHeight = activeArray.height(),
                sensorOrientationDegrees = logical.sensorOrientation,
                facing = logical.facing,
                zoomRatio = currentZoomRatio,
            )
            val meteringRect = MeteringRectangle(
                Rect(sensorRect.left, sensorRect.top, sensorRect.right, sensorRect.bottom),
                MeteringRectangle.METERING_WEIGHT_MAX,
            )

            cancelScheduledFocusResetLocked()
            activeMeteringRect = meteringRect
            useSingleShotAf = true

            // First update repeating request with AF/AE regions in single-shot AF mode.
            updateRepeatingPreviewRequestLocked(generation)

            // Then fire one-shot AF trigger to lock focus on the tapped region.
            runCatching {
                val triggerBuilder = previewRequestFactory.createPreviewRequestBuilder(
                    cameraDevice = device,
                    characteristics = chars,
                    targets = listOf(surface),
                    config = PreviewRequestConfig(
                        zoomRatio = currentZoomRatio,
                        flashMode = currentFlashMode,
                        meteringRectangle = meteringRect,
                        useSingleShotAf = true,
                    ),
                )
                triggerBuilder.set(
                    CaptureRequest.CONTROL_AF_TRIGGER,
                    CameraMetadata.CONTROL_AF_TRIGGER_START,
                )
                session.captureSingleRequest(
                    triggerBuilder.build(),
                    cameraThread.executor,
                    createRepeatingCaptureCallback(generation),
                )
            }

            // Return to continuous picture AF after 4 seconds so focus never stays permanently locked.
            val resetRunnable = Runnable {
                if (generation != sessionGeneration.get()) return@Runnable
                restoreContinuousPreviewLocked(generation)
            }
            resetFocusRunnable = resetRunnable
            cameraThread.getHandler().postDelayed(resetRunnable, TAP_TO_FOCUS_RESET_DELAY_MS)
        }
    }

    /**
     * Cancels any active AF trigger / metering lock and restores continuous preview.
     */
    fun restoreContinuousPreview() {
        cameraThread.executor.execute {
            restoreContinuousPreviewLocked(sessionGeneration.get())
        }
    }

    /**
     * Executes an operation with access to the live Camera2 session snapshot strictly on the
     * dedicated [CameraExecutorThread].
     */
    fun withActiveSession(
        block: (ActiveSessionSnapshot?) -> Unit,
    ) {
        cameraThread.executor.execute {
            val device = cameraDevice
            val session = captureSession
            val surface = previewSurface?.takeIf(Surface::isValid)
            val chars = activeCharacteristics
            val logical = activeLogicalCamera
            val lens = activeLens
            if (device == null || session == null || surface == null || chars == null || logical == null || lens == null) {
                block(null)
                return@execute
            }
            block(
                ActiveSessionSnapshot(
                    device = device,
                    session = session,
                    previewSurface = surface,
                    characteristics = chars,
                    logicalCamera = logical,
                    activeLens = lens,
                    zoomRatio = currentZoomRatio,
                    flashMode = currentFlashMode,
                    activeMeteringRect = activeMeteringRect,
                ),
            )
        }
    }

    fun addCaptureResultObserver(observer: CaptureResultObserver) {
        captureResultObservers += observer
    }

    fun removeCaptureResultObserver(observer: CaptureResultObserver) {
        captureResultObservers -= observer
    }

    /**
     * Closes the active [CameraCaptureSession] and [CameraDevice]. Must be invoked on ON_PAUSE.
     */
    fun close() {
        sessionGeneration.incrementAndGet()
        cameraThread.executor.execute {
            isOpenRequested = false
            clearTapToFocusStateLocked()
            closeSessionAndDeviceLocked()
            _sessionState.value = CameraSessionState.Closed
        }
    }

    /**
     * Permanently closes camera resources and terminates the background [HandlerThread].
     */
    fun release() {
        sessionGeneration.incrementAndGet()
        cameraThread.executor.execute {
            isOpenRequested = false
            previewSurface = null
            extraOutputSurfaces = emptyList()
            sessionSurfaceProvider = null
            clearTapToFocusStateLocked()
            closeSessionAndDeviceLocked()
            _sessionState.value = CameraSessionState.Closed
            cameraThread.quitSafely()
        }
    }

    @SuppressLint("MissingPermission")
    private fun openLogicalCameraLocked(
        logicalCamera: LogicalCameraInfo,
        targetLens: PhysicalLensInfo,
        pinPhysicalStream: Boolean,
    ) {
        val generation = sessionGeneration.incrementAndGet()
        isOpenRequested = true

        val needsReopenDevice = cameraDevice == null || activeLogicalCamera?.cameraId != logicalCamera.cameraId
        val nextPinnedPhysicalId = if (
            pinPhysicalStream &&
            logicalCamera.isLogicalMultiCamera &&
            targetLens.physicalCameraId != logicalCamera.cameraId
        ) {
            targetLens.physicalCameraId
        } else {
            null
        }

        activeLogicalCamera = logicalCamera
        activeLens = targetLens
        pinnedPhysicalCameraId = nextPinnedPhysicalId
        currentZoomRatio = if (nextPinnedPhysicalId != null) {
            1f
        } else {
            targetLens.zoomFactor.coerceIn(
                logicalCamera.zoomRatioRange.start,
                logicalCamera.zoomRatioRange.endInclusive,
            )
        }

        activeCharacteristics = runCatching {
            capabilityInspector.getCharacteristics(logicalCamera.cameraId)
        }.getOrElse { error ->
            _sessionState.value = CameraSessionState.Error(
                reason = CameraErrorReason.UNKNOWN,
                message = error.message ?: "Unable to read characteristics for camera ${logicalCamera.cameraId}",
            )
            return
        }

        _sessionState.value = CameraSessionState.Opening(logicalCamera, targetLens)

        if (!needsReopenDevice) {
            if (previewSurface?.isValid == true) {
                configureCaptureSessionLocked(generation)
            }
            return
        }

        closeSessionAndDeviceLocked()

        try {
            cameraManager.openCamera(
                logicalCamera.cameraId,
                cameraThread.executor,
                createDeviceStateCallback(generation, logicalCamera),
            )
        } catch (securityException: SecurityException) {
            _sessionState.value = CameraSessionState.Error(
                reason = CameraErrorReason.PERMISSION_DENIED,
                message = securityException.message ?: "CAMERA permission denied",
            )
        } catch (accessException: CameraAccessException) {
            _sessionState.value = CameraSessionState.Error(
                reason = accessException.toErrorReason(),
                message = accessException.message ?: "Camera access error",
            )
        } catch (illegalArgument: IllegalArgumentException) {
            _sessionState.value = CameraSessionState.Error(
                reason = CameraErrorReason.NO_CAMERA_AVAILABLE,
                message = illegalArgument.message ?: "Invalid camera ID ${logicalCamera.cameraId}",
            )
        }
    }

    private fun createDeviceStateCallback(
        generation: Long,
        logicalCamera: LogicalCameraInfo,
    ): CameraDevice.StateCallback = object : CameraDevice.StateCallback() {
        override fun onOpened(device: CameraDevice) {
            if (generation != sessionGeneration.get() || !isOpenRequested) {
                runCatching { device.close() }
                return
            }
            cameraDevice = device
            if (previewSurface?.isValid == true) {
                configureCaptureSessionLocked(generation)
            }
        }

        override fun onDisconnected(device: CameraDevice) {
            runCatching { device.close() }
            if (generation != sessionGeneration.get()) return
            cameraDevice = null
            captureSession = null
            _sessionState.value = CameraSessionState.Closed
        }

        override fun onError(device: CameraDevice, error: Int) {
            runCatching { device.close() }
            if (generation != sessionGeneration.get()) return
            cameraDevice = null
            captureSession = null
            _sessionState.value = CameraSessionState.Error(
                reason = error.toDeviceErrorReason(),
                message = "CameraDevice ${logicalCamera.cameraId} error code: $error",
            )
        }
    }

    private fun configureCaptureSessionLocked(generation: Long) {
        if (generation != sessionGeneration.get() || !isOpenRequested) return
        val device = cameraDevice ?: return
        val surface = previewSurface?.takeIf(Surface::isValid) ?: return
        val logical = activeLogicalCamera ?: return
        val lens = activeLens ?: return

        closeSessionLocked()

        val providedSurfaces = sessionSurfaceProvider
            ?.prepareAuxiliarySurfaces(logical, lens, targetAspectRatio)
            .orEmpty()
            .filter(Surface::isValid)
        val validExtraSurfaces = extraOutputSurfaces.filter(Surface::isValid)
        val allSurfaces = (listOf(surface) + providedSurfaces + validExtraSurfaces).distinct()
        val pinnedPhysical = pinnedPhysicalCameraId

        val outputConfigs = allSurfaces.map { targetSurface ->
            OutputConfiguration(targetSurface).apply {
                if (pinnedPhysical != null) {
                    setPhysicalCameraId(pinnedPhysical)
                }
            }
        }

        val sessionConfig = SessionConfiguration(
            SessionConfiguration.SESSION_REGULAR,
            outputConfigs,
            cameraThread.executor,
            object : CameraCaptureSession.StateCallback() {
                override fun onConfigured(session: CameraCaptureSession) {
                    if (generation != sessionGeneration.get() || !isOpenRequested || cameraDevice !== device) {
                        runCatching { session.close() }
                        return
                    }
                    captureSession = session
                    updateRepeatingPreviewRequestLocked(generation)
                }

                override fun onConfigureFailed(session: CameraCaptureSession) {
                    runCatching { session.close() }
                    if (generation != sessionGeneration.get()) return
                    captureSession = null
                    _sessionState.value = CameraSessionState.Error(
                        reason = CameraErrorReason.SESSION_CONFIG_FAILED,
                        message = "Failed to configure CameraCaptureSession for camera ${device.id}",
                    )
                }
            },
        )

        try {
            device.createCaptureSession(sessionConfig)
        } catch (accessException: CameraAccessException) {
            _sessionState.value = CameraSessionState.Error(
                reason = accessException.toErrorReason(),
                message = accessException.message ?: "Failed to create capture session",
            )
        } catch (illegalState: IllegalStateException) {
            _sessionState.value = CameraSessionState.Error(
                reason = CameraErrorReason.SESSION_CONFIG_FAILED,
                message = illegalState.message ?: "Camera device closed during session setup",
            )
        }
    }

    private fun updateRepeatingPreviewRequestLocked(generation: Long) {
        if (generation != sessionGeneration.get() || !isOpenRequested) return
        val device = cameraDevice ?: return
        val session = captureSession ?: return
        val surface = previewSurface?.takeIf(Surface::isValid) ?: return
        val chars = activeCharacteristics ?: return
        val logical = activeLogicalCamera ?: return
        val lens = activeLens ?: return

        val previewSize = activePreviewSize ?: lens.supportedPreviewSizes.first()

        try {
            val requestBuilder = previewRequestFactory.createPreviewRequestBuilder(
                cameraDevice = device,
                characteristics = chars,
                targets = listOf(surface),
                config = PreviewRequestConfig(
                    zoomRatio = currentZoomRatio,
                    flashMode = currentFlashMode,
                    meteringRectangle = activeMeteringRect,
                    useSingleShotAf = useSingleShotAf,
                ),
            )
            session.setSingleRepeatingRequest(
                requestBuilder.build(),
                cameraThread.executor,
                createRepeatingCaptureCallback(generation),
            )
            val previousPhysicalId = (_sessionState.value as? CameraSessionState.Streaming)
                ?.activePhysicalCameraId
                ?: pinnedPhysicalCameraId
                ?: lens.physicalCameraId

            _sessionState.value = CameraSessionState.Streaming(
                logicalCamera = logical,
                activeLens = lens,
                activePhysicalCameraId = previousPhysicalId,
                previewSize = previewSize,
                zoomRatio = currentZoomRatio,
                sensorOrientation = logical.sensorOrientation,
            )
        } catch (accessException: CameraAccessException) {
            _sessionState.value = CameraSessionState.Error(
                reason = accessException.toErrorReason(),
                message = accessException.message ?: "Failed to start repeating preview request",
            )
        } catch (illegalState: IllegalStateException) {
            _sessionState.value = CameraSessionState.Error(
                reason = CameraErrorReason.SESSION_CONFIG_FAILED,
                message = illegalState.message ?: "Capture session closed while updating request",
            )
        }
    }

    private fun restoreContinuousPreviewLocked(generation: Long) {
        if (generation != sessionGeneration.get() || !isOpenRequested) return
        val device = cameraDevice ?: return
        val session = captureSession ?: return
        val surface = previewSurface?.takeIf(Surface::isValid) ?: return
        val chars = activeCharacteristics ?: return

        clearTapToFocusStateLocked()

        runCatching {
            val cancelBuilder = previewRequestFactory.createPreviewRequestBuilder(
                cameraDevice = device,
                characteristics = chars,
                targets = listOf(surface),
                config = PreviewRequestConfig(
                    zoomRatio = currentZoomRatio,
                    flashMode = currentFlashMode,
                ),
            )
            cancelBuilder.set(
                CaptureRequest.CONTROL_AF_TRIGGER,
                CameraMetadata.CONTROL_AF_TRIGGER_CANCEL,
            )
            session.captureSingleRequest(
                cancelBuilder.build(),
                cameraThread.executor,
                createRepeatingCaptureCallback(generation),
            )
        }
        updateRepeatingPreviewRequestLocked(generation)
    }

    private fun clearTapToFocusStateLocked() {
        cancelScheduledFocusResetLocked()
        activeMeteringRect = null
        useSingleShotAf = false
    }

    private fun cancelScheduledFocusResetLocked() {
        val pending = resetFocusRunnable ?: return
        resetFocusRunnable = null
        cameraThread.getHandler().removeCallbacks(pending)
    }

    private fun createRepeatingCaptureCallback(generation: Long): CameraCaptureSession.CaptureCallback =
        object : CameraCaptureSession.CaptureCallback() {
            override fun onCaptureCompleted(
                session: CameraCaptureSession,
                request: CaptureRequest,
                result: TotalCaptureResult,
            ) {
                if (generation != sessionGeneration.get()) return

                val reportedPhysicalId =
                    result.get(CaptureResult.LOGICAL_MULTI_CAMERA_ACTIVE_PHYSICAL_ID)
                val current = _sessionState.value
                if (
                    reportedPhysicalId != null &&
                    current is CameraSessionState.Streaming &&
                    current.activePhysicalCameraId != reportedPhysicalId
                ) {
                    _sessionState.value = current.copy(activePhysicalCameraId = reportedPhysicalId)
                }

                for (observer in captureResultObservers) {
                    observer.onCaptureCompleted(request, result)
                }
            }
        }

    private fun closeSessionLocked() {
        val session = captureSession ?: return
        captureSession = null
        runCatching { session.stopRepeating() }
        runCatching { session.close() }
    }

    private fun closeSessionAndDeviceLocked() {
        closeSessionLocked()
        val device = cameraDevice ?: return
        cameraDevice = null
        runCatching { device.close() }
    }

    private fun CameraAccessException.toErrorReason(): CameraErrorReason = when (reason) {
        CameraAccessException.CAMERA_IN_USE -> CameraErrorReason.CAMERA_IN_USE
        CameraAccessException.MAX_CAMERAS_IN_USE -> CameraErrorReason.MAX_CAMERAS_IN_USE
        CameraAccessException.CAMERA_DISABLED -> CameraErrorReason.CAMERA_DISABLED
        CameraAccessException.CAMERA_ERROR -> CameraErrorReason.CAMERA_DEVICE_ERROR
        CameraAccessException.CAMERA_DISCONNECTED -> CameraErrorReason.CAMERA_DEVICE_ERROR
        else -> CameraErrorReason.UNKNOWN
    }

    private fun Int.toDeviceErrorReason(): CameraErrorReason = when (this) {
        CameraDevice.StateCallback.ERROR_CAMERA_IN_USE -> CameraErrorReason.CAMERA_IN_USE
        CameraDevice.StateCallback.ERROR_MAX_CAMERAS_IN_USE -> CameraErrorReason.MAX_CAMERAS_IN_USE
        CameraDevice.StateCallback.ERROR_CAMERA_DISABLED -> CameraErrorReason.CAMERA_DISABLED
        CameraDevice.StateCallback.ERROR_CAMERA_DEVICE -> CameraErrorReason.CAMERA_DEVICE_ERROR
        CameraDevice.StateCallback.ERROR_CAMERA_SERVICE -> CameraErrorReason.CAMERA_SERVICE_ERROR
        else -> CameraErrorReason.UNKNOWN
    }

    companion object {
        private const val TAP_TO_FOCUS_RESET_DELAY_MS = 4_000L
    }
}
