package com.mog30.prismcamera.core.camera.session

import android.annotation.SuppressLint
import android.graphics.Rect
import android.hardware.camera2.CameraAccessException
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraConstrainedHighSpeedCaptureSession
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CameraMetadata
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.CaptureResult
import android.hardware.camera2.TotalCaptureResult
import android.hardware.camera2.params.MeteringRectangle
import android.hardware.camera2.params.OutputConfiguration
import android.hardware.camera2.params.SessionConfiguration
import android.os.SystemClock
import android.view.Surface
import com.mog30.prismcamera.core.camera.capability.CameraCapabilityInspector
import com.mog30.prismcamera.core.camera.capability.CameraInventory
import com.mog30.prismcamera.core.camera.capability.CameraSize
import com.mog30.prismcamera.core.camera.capability.HighSpeedCapabilities
import com.mog30.prismcamera.core.camera.capability.HighSpeedFilter
import com.mog30.prismcamera.core.camera.capability.LensFacing
import com.mog30.prismcamera.core.camera.capability.LogicalCameraInfo
import com.mog30.prismcamera.core.camera.capability.PhysicalLensInfo
import com.mog30.prismcamera.core.camera.capability.ResolvedSlowMotionConfig
import com.mog30.prismcamera.core.camera.capability.SensorPixelMode
import com.mog30.prismcamera.core.camera.capability.SizeSelector
import com.mog30.prismcamera.core.camera.capability.SlowMotionSettings
import com.mog30.prismcamera.core.camera.capability.TimestampSource
import com.mog30.prismcamera.core.camera.capability.UltraHighResCapabilities
import com.mog30.prismcamera.core.camera.capability.UltraHighResFilter
import com.mog30.prismcamera.core.camera.request.CaptureSessionMode
import com.mog30.prismcamera.core.camera.request.ColorTemperatureConverter
import com.mog30.prismcamera.core.camera.request.FlashMode
import com.mog30.prismcamera.core.camera.request.LiveCameraTelemetry
import com.mog30.prismcamera.core.camera.request.MeteringRegionCalculator
import com.mog30.prismcamera.core.camera.request.PreviewRequestConfig
import com.mog30.prismcamera.core.camera.request.PreviewRequestFactory
import com.mog30.prismcamera.core.camera.request.ProCameraSettings
import com.mog30.prismcamera.core.camera.request.ProRequestResolver
import com.mog30.prismcamera.core.camera.request.ResolvedCaptureParams
import com.mog30.prismcamera.core.camera.request.WbChannelGains
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.resume

fun interface CaptureResultObserver {
    fun onCaptureCompleted(request: CaptureRequest, result: TotalCaptureResult)
}

/**
 * Output surface plus the sensor pixel mode ([SensorPixelMode.DEFAULT] or
 * [SensorPixelMode.MAXIMUM_RESOLUTION]) required on its [OutputConfiguration].
 */
data class AuxiliarySurfaceSpec(
    val surface: Surface,
    val sensorPixelMode: SensorPixelMode = SensorPixelMode.DEFAULT,
)

/**
 * Provides auxiliary surfaces (such as JPEG ImageReader or MediaRecorder surfaces) right before a
 * [CameraCaptureSession] is configured for the active camera, mode, and Pro settings.
 */
fun interface SessionSurfaceProvider {
    fun prepareAuxiliarySurfaces(
        logicalCamera: LogicalCameraInfo,
        activeLens: PhysicalLensInfo,
        targetAspectRatio: Float,
        sessionMode: CaptureSessionMode,
        proSettings: ProCameraSettings,
    ): List<AuxiliarySurfaceSpec>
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
    val sessionMode: CaptureSessionMode,
    val proSettings: ProCameraSettings,
    val resolvedPro: ResolvedCaptureParams,
    val slowMotionSettings: SlowMotionSettings = SlowMotionSettings.DEFAULT,
    val resolvedSlowMotion: ResolvedSlowMotionConfig? = null,
)

/**
 * Isolated Camera2 controller owning the CameraDevice, CameraCaptureSession, repeating preview /
 * record pipeline, Pro manual parameters, and live hardware telemetry on a dedicated
 * [CameraExecutorThread].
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

    private val _sessionMode = MutableStateFlow(CaptureSessionMode.AUTO_PHOTO)
    val sessionMode: StateFlow<CaptureSessionMode> = _sessionMode.asStateFlow()

    private val _proSettings = MutableStateFlow(ProCameraSettings.AUTO)
    val proSettings: StateFlow<ProCameraSettings> = _proSettings.asStateFlow()

    private val _slowMotionSettings = MutableStateFlow(SlowMotionSettings.DEFAULT)
    val slowMotionSettings: StateFlow<SlowMotionSettings> = _slowMotionSettings.asStateFlow()

    private val _isSuperSteadyEnabled = MutableStateFlow(false)
    val isSuperSteadyEnabled: StateFlow<Boolean> = _isSuperSteadyEnabled.asStateFlow()

    val frameTimingStore = FrameTimingStore()

    private val _liveTelemetry = MutableStateFlow(LiveCameraTelemetry())
    val liveTelemetry: StateFlow<LiveCameraTelemetry> = _liveTelemetry.asStateFlow()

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
    private var currentSessionMode: CaptureSessionMode = CaptureSessionMode.AUTO_PHOTO
    private var currentProSettings: ProCameraSettings = ProCameraSettings.AUTO
    private var currentSlowMotionSettings: SlowMotionSettings = SlowMotionSettings.DEFAULT
    private var currentSuperSteadyEnabled: Boolean = false
    private var latestTelemetry: LiveCameraTelemetry = LiveCameraTelemetry()
    private var lastTelemetryEmitUptimeMs: Long = 0L
    private var pinnedPhysicalCameraId: String? = null
    private var activeMeteringRect: MeteringRectangle? = null
    private var useSingleShotAf: Boolean = false
    private var resetFocusRunnable: Runnable? = null

    private var previewSurface: Surface? = null
    private var extraOutputSurfaces: List<Surface> = emptyList()
    private var recordingTargetSurfaces: List<AuxiliarySurfaceSpec> = emptyList()
    private var isVideoRecordingActive: Boolean = false
    private val pendingSessionConfigCallbacks = mutableListOf<(Boolean) -> Unit>()
    private val sessionSurfaceProviders = LinkedHashSet<SessionSurfaceProvider>()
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
     * Resolves preview buffer size accounting for mode-specific constraints: in
     * [CaptureSessionMode.SLOW_MOTION] the preview surface must match the chosen high-speed video
     * size from [android.hardware.camera2.params.StreamConfigurationMap.getHighSpeedVideoSizes].
     */
    fun resolvePreviewSizeForMode(
        logicalCamera: LogicalCameraInfo,
        activeLens: PhysicalLensInfo,
        mode: CaptureSessionMode,
        slowMotionSettings: SlowMotionSettings = _slowMotionSettings.value,
    ): CameraSize {
        if (mode == CaptureSessionMode.SLOW_MOTION) {
            val hsCaps = HighSpeedFilter.effectiveCapabilities(logicalCamera, activeLens)
            HighSpeedFilter.resolveConfig(slowMotionSettings, hsCaps)?.size?.let { return it }
        }
        val aspectRatio = if (mode == CaptureSessionMode.PRO_VIDEO || mode == CaptureSessionMode.SLOW_MOTION) {
            16f / 9f
        } else {
            4f / 3f
        }
        return resolvePreviewSize(activeLens, targetAspectRatio = aspectRatio)
    }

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
            detachPreviewSurfaceLocked(surface)
        }
    }

    /**
     * Detaches the active preview [Surface] on [CameraExecutorThread] and suspends until the
     * [CameraCaptureSession] has closed, guaranteeing safe BufferQueue handoff to/from OpenGL EGL.
     */
    suspend fun detachPreviewSurfaceAndAwait(surface: Surface? = null) =
        suspendCancellableCoroutine<Unit> { continuation ->
            cameraThread.executor.execute {
                try {
                    detachPreviewSurfaceLocked(surface)
                } finally {
                    if (continuation.isActive) {
                        continuation.resume(Unit)
                    }
                }
            }
        }

    private fun detachPreviewSurfaceLocked(surface: Surface?) {
        if (surface != null && previewSurface != null && previewSurface !== surface) {
            return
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

    /**
     * Adds an auxiliary surface provider (e.g., JPEG ImageReader or MediaRecorder).
     */
    fun addSessionSurfaceProvider(provider: SessionSurfaceProvider) {
        cameraThread.executor.execute {
            val added = sessionSurfaceProviders.add(provider)
            if (added && isOpenRequested && cameraDevice != null && previewSurface?.isValid == true) {
                configureCaptureSessionLocked(sessionGeneration.get())
            }
        }
    }

    /**
     * Removes a previously registered [SessionSurfaceProvider].
     */
    fun removeSessionSurfaceProvider(provider: SessionSurfaceProvider) {
        cameraThread.executor.execute {
            val removed = sessionSurfaceProviders.remove(provider)
            if (removed && isOpenRequested && cameraDevice != null && previewSurface?.isValid == true) {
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
     * Switches between [CaptureSessionMode.AUTO_PHOTO], [CaptureSessionMode.PRO_PHOTO], and
     * [CaptureSessionMode.PRO_VIDEO]. Reconfigures the session only when required by surface
     * topology changes (Photo <-> Video or custom photo resolution).
     */
    fun setSessionMode(mode: CaptureSessionMode) {
        cameraThread.executor.execute {
            if (currentSessionMode == mode) return@execute
            val previousMode = currentSessionMode
            currentSessionMode = mode
            _sessionMode.value = mode

            if (mode != CaptureSessionMode.PRO_VIDEO && mode != CaptureSessionMode.SLOW_MOTION) {
                isVideoRecordingActive = false
                recordingTargetSurfaces = emptyList()
            }
            if (mode != CaptureSessionMode.PRO_VIDEO && currentSuperSteadyEnabled) {
                currentSuperSteadyEnabled = false
                _isSuperSteadyEnabled.value = false
            }

            val logical = activeLogicalCamera
            val lens = activeLens
            if (logical != null && lens != null) {
                val effectiveHighRes = UltraHighResFilter.effectiveCapabilities(logical, lens)
                val coerced = currentProSettings.coercedTo(
                    capabilities = logical.proCapabilities,
                    availablePhotoSizes = logical.supportedJpegSizes,
                    ultraHighRes = effectiveHighRes,
                    isVideoMode = mode == CaptureSessionMode.PRO_VIDEO,
                )
                currentProSettings = coerced
                _proSettings.value = coerced

                val hsCaps = HighSpeedFilter.effectiveCapabilities(logical, lens)
                val coercedSlowMo = currentSlowMotionSettings.coercedTo(hsCaps)
                currentSlowMotionSettings = coercedSlowMo
                _slowMotionSettings.value = coercedSlowMo
            }

            val generation = sessionGeneration.get()
            if (!isOpenRequested || cameraDevice == null || previewSurface?.isValid != true) {
                return@execute
            }

            val topologyChanged =
                (previousMode == CaptureSessionMode.PRO_VIDEO) != (mode == CaptureSessionMode.PRO_VIDEO) ||
                    (previousMode == CaptureSessionMode.SLOW_MOTION) != (mode == CaptureSessionMode.SLOW_MOTION)
            val customPhotoResolutionActive = currentProSettings.photoResolution != null ||
                currentProSettings.isHighResEnabled

            if (topologyChanged || customPhotoResolutionActive || captureSession == null) {
                configureCaptureSessionLocked(generation)
            } else {
                updateRepeatingPreviewRequestLocked(generation)
            }
        }
    }

    /**
     * Updates [SlowMotionSettings] (1/4x vs 1/8x, Auto vs Manual FPS, resolution) and cleanly
     * reconfigures the [CameraConstrainedHighSpeedCaptureSession] when active.
     */
    fun updateSlowMotionSettings(transform: (SlowMotionSettings) -> SlowMotionSettings) {
        cameraThread.executor.execute {
            val previous = currentSlowMotionSettings
            val updatedRaw = transform(previous)
            val logical = activeLogicalCamera
            val lens = activeLens
            val hsCaps = if (logical != null && lens != null) {
                HighSpeedFilter.effectiveCapabilities(logical, lens)
            } else {
                HighSpeedCapabilities.UNSUPPORTED
            }
            val updated = updatedRaw.coercedTo(hsCaps)
            if (updated == previous) return@execute

            val previousConfig = HighSpeedFilter.resolveConfig(previous, hsCaps)
            val updatedConfig = HighSpeedFilter.resolveConfig(updated, hsCaps)

            currentSlowMotionSettings = updated
            _slowMotionSettings.value = updated

            val generation = sessionGeneration.get()
            if (
                currentSessionMode != CaptureSessionMode.SLOW_MOTION ||
                !isOpenRequested ||
                cameraDevice == null ||
                previewSurface?.isValid != true
            ) {
                return@execute
            }

            val sizeChanged = previousConfig?.size != updatedConfig?.size
            if (sizeChanged || captureSession == null) {
                configureCaptureSessionLocked(generation)
            } else {
                updateRepeatingPreviewRequestLocked(generation)
            }
        }
    }

    /**
     * Toggles Ultra High-Res (50MP+ photo / max-res video) mode cleanly, clearing stale resolution
     * picks so the active mode defaults to the best matching max-res or standard stream size.
     */
    fun setHighResEnabled(enabled: Boolean) {
        updateProSettings { current ->
            if (current.isHighResEnabled == enabled) {
                current
            } else {
                current.copy(
                    isHighResEnabled = enabled,
                    photoResolution = null,
                    videoResolution = null,
                )
            }
        }
    }

    /**
     * Updates [ProCameraSettings] in real time. Manual exposure/focus/WB/EV/FPS changes apply
     * immediately via `setSingleRepeatingRequest` without tearing down the session; resolution
     * or High-Res pixel mode changes cleanly reconfigure the session.
     */
    fun updateProSettings(transform: (ProCameraSettings) -> ProCameraSettings) {
        cameraThread.executor.execute {
            val previous = currentProSettings
            val updatedRaw = transform(previous)
            val logical = activeLogicalCamera
            val lens = activeLens
            val effectiveHighRes = if (logical != null && lens != null) {
                UltraHighResFilter.effectiveCapabilities(logical, lens)
            } else {
                UltraHighResCapabilities.UNSUPPORTED
            }
            val updated = if (logical != null) {
                updatedRaw.coercedTo(
                    capabilities = logical.proCapabilities,
                    availablePhotoSizes = logical.supportedJpegSizes,
                    ultraHighRes = effectiveHighRes,
                    isVideoMode = currentSessionMode == CaptureSessionMode.PRO_VIDEO,
                )
            } else {
                updatedRaw
            }
            if (updated == previous) return@execute

            currentProSettings = updated
            _proSettings.value = updated

            if (updated.isManualFocus) {
                clearTapToFocusStateLocked()
            }

            if (previous.isHighResEnabled != updated.isHighResEnabled && logical != null && lens != null) {
                pinnedPhysicalCameraId = if (
                    updated.isHighResEnabled &&
                    effectiveHighRes.requiresPhysicalPinning &&
                    lens.physicalCameraId != logical.cameraId
                ) {
                    lens.physicalCameraId
                } else {
                    null
                }
            }

            val generation = sessionGeneration.get()
            if (!isOpenRequested || cameraDevice == null || previewSurface?.isValid != true) {
                return@execute
            }

            val highResChanged = previous.isHighResEnabled != updated.isHighResEnabled
            val needsReconfigure = highResChanged || when (currentSessionMode) {
                CaptureSessionMode.PRO_PHOTO -> previous.photoResolution != updated.photoResolution
                CaptureSessionMode.PRO_VIDEO -> previous.videoResolution != updated.videoResolution
                CaptureSessionMode.AUTO_PHOTO, CaptureSessionMode.SLOW_MOTION -> false
            }

            if (needsReconfigure) {
                configureCaptureSessionLocked(generation)
            } else if (captureSession != null) {
                updateRepeatingPreviewRequestLocked(generation)
            }
        }
    }

    /**
     * Toggles custom gyro/OpenGL Super-Steady stabilization (available in [CaptureSessionMode.PRO_VIDEO]).
     * Automatically disables conflicting HAL video stabilization (`CONTROL_VIDEO_STABILIZATION_MODE_OFF`)
     * on the live repeating request.
     */
    fun setSuperSteadyEnabled(enabled: Boolean) {
        cameraThread.executor.execute {
            val effective = enabled && currentSessionMode == CaptureSessionMode.PRO_VIDEO
            if (currentSuperSteadyEnabled == effective) return@execute
            currentSuperSteadyEnabled = effective
            _isSuperSteadyEnabled.value = effective
            if (isOpenRequested && cameraDevice != null && captureSession != null) {
                updateRepeatingPreviewRequestLocked(sessionGeneration.get())
            }
        }
    }

    /**
     * Resets all manual Pro overrides back to Auto.
     */
    fun resetProSettings() {
        updateProSettings { ProCameraSettings.AUTO }
    }

    /**
     * Activates or deactivates video recording targets and suspends until the updated
     * [CameraCaptureSession] has been configured (or failed), guaranteeing deterministic
     * handoff with [android.media.MediaRecorder.start] / [android.media.MediaRecorder.stop].
     */
    suspend fun configureRecordingTargets(
        surfaces: List<AuxiliarySurfaceSpec>,
        isRecording: Boolean,
        reconfigureSession: Boolean = true,
    ): Boolean = suspendCancellableCoroutine { continuation ->
        cameraThread.executor.execute {
            recordingTargetSurfaces = if (isRecording) {
                surfaces.filter { it.surface.isValid }
            } else {
                emptyList()
            }
            isVideoRecordingActive = isRecording && recordingTargetSurfaces.isNotEmpty()

            val generation = sessionGeneration.get()
            if (!isOpenRequested || cameraDevice == null || previewSurface?.isValid != true) {
                if (continuation.isActive) continuation.resume(!isRecording)
                return@execute
            }

            if (reconfigureSession) {
                pendingSessionConfigCallbacks += { success ->
                    if (continuation.isActive) continuation.resume(success)
                }
                configureCaptureSessionLocked(generation)
            } else {
                val ok = if (captureSession != null) {
                    updateRepeatingPreviewRequestLocked(generation)
                    true
                } else {
                    false
                }
                if (continuation.isActive) continuation.resume(ok)
            }
        }
    }

    /**
     * Activates or deactivates active video recording targets (fire-and-forget variant).
     */
    fun setRecordingTargets(
        surfaces: List<AuxiliarySurfaceSpec>,
        isRecording: Boolean,
        reconfigureSession: Boolean = false,
    ) {
        cameraThread.executor.execute {
            recordingTargetSurfaces = if (isRecording) {
                surfaces.filter { it.surface.isValid }
            } else {
                emptyList()
            }
            isVideoRecordingActive = isRecording && recordingTargetSurfaces.isNotEmpty()

            val generation = sessionGeneration.get()
            if (!isOpenRequested || cameraDevice == null || previewSurface?.isValid != true) {
                return@execute
            }
            if (reconfigureSession) {
                configureCaptureSessionLocked(generation)
            } else if (captureSession != null) {
                updateRepeatingPreviewRequestLocked(generation)
            }
        }
    }

    /**
     * Triggers an immediate session reconfiguration (e.g., when a video recorder prepares a new
     * persistent or MediaRecorder input surface).
     */
    fun requestSessionReconfigure() {
        cameraThread.executor.execute {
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
            val targetEffectiveHighRes = UltraHighResFilter.effectiveCapabilities(targetLogical, targetLens)
            val previousHighRes = currentProSettings.isHighResEnabled
            val coercedForTarget = currentProSettings.coercedTo(
                capabilities = targetLogical.proCapabilities,
                availablePhotoSizes = targetLogical.supportedJpegSizes,
                ultraHighRes = targetEffectiveHighRes,
                isVideoMode = currentSessionMode == CaptureSessionMode.PRO_VIDEO,
            )
            val highResTopologyChanged = previousHighRes != coercedForTarget.isHighResEnabled ||
                (coercedForTarget.isHighResEnabled && targetEffectiveHighRes.requiresPhysicalPinning)

            if (
                sameLogicalDevice &&
                !pinPhysicalStream &&
                pinnedPhysicalCameraId == null &&
                targetZoomInRange &&
                !highResTopologyChanged
            ) {
                activeLens = targetLens
                currentProSettings = coercedForTarget
                _proSettings.value = coercedForTarget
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
     * [normalizedY] in [0f..1f], unless Manual Focus is actively locked.
     */
    fun triggerTapToFocus(normalizedX: Float, normalizedY: Float) {
        cameraThread.executor.execute {
            val generation = sessionGeneration.get()
            val device = cameraDevice ?: return@execute
            val session = captureSession ?: return@execute
            val surface = previewSurface?.takeIf(Surface::isValid) ?: return@execute
            val chars = activeCharacteristics ?: return@execute
            val logical = activeLogicalCamera ?: return@execute
            val lens = activeLens ?: return@execute

            val resolved = resolveCurrentProParamsLocked(logical, lens)
            if (resolved.useManualFocus) return@execute

            val activeArray = if (resolved.previewSensorPixelMode == SensorPixelMode.MAXIMUM_RESOLUTION) {
                chars.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE_MAXIMUM_RESOLUTION)
                    ?: chars.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE)
            } else {
                chars.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE)
            } ?: return@execute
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

            updateRepeatingPreviewRequestLocked(generation)

            runCatching {
                val targets = buildRepeatingTargetsLocked(surface)
                val triggerBuilder = previewRequestFactory.createPreviewRequestBuilder(
                    cameraDevice = device,
                    characteristics = chars,
                    targets = targets,
                    config = PreviewRequestConfig(
                        zoomRatio = currentZoomRatio,
                        flashMode = currentFlashMode,
                        meteringRectangle = meteringRect,
                        useSingleShotAf = true,
                        resolvedPro = resolved,
                    ),
                )
                triggerBuilder.set(
                    CaptureRequest.CONTROL_AF_TRIGGER,
                    CameraMetadata.CONTROL_AF_TRIGGER_START,
                )
                val builtTrigger = triggerBuilder.build()
                if (session is CameraConstrainedHighSpeedCaptureSession) {
                    val burst = session.createHighSpeedRequestList(builtTrigger)
                    session.captureBurstRequests(
                        burst,
                        cameraThread.executor,
                        createRepeatingCaptureCallback(generation),
                    )
                } else {
                    session.captureSingleRequest(
                        builtTrigger,
                        cameraThread.executor,
                        createRepeatingCaptureCallback(generation),
                    )
                }
            }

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
                    sessionMode = currentSessionMode,
                    proSettings = currentProSettings,
                    resolvedPro = resolveCurrentProParamsLocked(logical, lens),
                    slowMotionSettings = currentSlowMotionSettings,
                    resolvedSlowMotion = resolveSlowMotionConfigLocked(logical, lens),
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
            closeInternalLocked()
        }
    }

    /**
     * Closes the active [CameraCaptureSession] and [CameraDevice] on [CameraExecutorThread] and
     * suspends until teardown finishes so downstream GL / SurfaceTexture resources can release safely.
     */
    suspend fun closeAndAwait() = suspendCancellableCoroutine<Unit> { continuation ->
        sessionGeneration.incrementAndGet()
        cameraThread.executor.execute {
            try {
                closeInternalLocked()
            } finally {
                if (continuation.isActive) {
                    continuation.resume(Unit)
                }
            }
        }
    }

    private fun closeInternalLocked() {
        isOpenRequested = false
        isVideoRecordingActive = false
        recordingTargetSurfaces = emptyList()
        frameTimingStore.clear()
        completePendingSessionCallbacksLocked(success = false)
        clearTapToFocusStateLocked()
        closeSessionAndDeviceLocked()
        _sessionState.value = CameraSessionState.Closed
    }

    /**
     * Permanently closes camera resources and terminates the background [HandlerThread].
     */
    fun release() {
        sessionGeneration.incrementAndGet()
        cameraThread.executor.execute {
            isOpenRequested = false
            isVideoRecordingActive = false
            recordingTargetSurfaces = emptyList()
            completePendingSessionCallbacksLocked(success = false)
            previewSurface = null
            extraOutputSurfaces = emptyList()
            sessionSurfaceProviders.clear()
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

        val effectiveHighRes = UltraHighResFilter.effectiveCapabilities(logicalCamera, targetLens)
        val coercedPro = currentProSettings.coercedTo(
            capabilities = logicalCamera.proCapabilities,
            availablePhotoSizes = logicalCamera.supportedJpegSizes,
            ultraHighRes = effectiveHighRes,
            isVideoMode = currentSessionMode == CaptureSessionMode.PRO_VIDEO,
        )
        currentProSettings = coercedPro
        _proSettings.value = coercedPro

        val effectiveHighSpeed = HighSpeedFilter.effectiveCapabilities(logicalCamera, targetLens)
        val coercedSlowMo = currentSlowMotionSettings.coercedTo(effectiveHighSpeed)
        currentSlowMotionSettings = coercedSlowMo
        _slowMotionSettings.value = coercedSlowMo

        val needsReopenDevice = cameraDevice == null || activeLogicalCamera?.cameraId != logicalCamera.cameraId
        val shouldPinPhysical =
            pinPhysicalStream || (coercedPro.isHighResEnabled && effectiveHighRes.requiresPhysicalPinning)
        val nextPinnedPhysicalId = if (
            shouldPinPhysical &&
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

        val effectiveHighRes = UltraHighResFilter.effectiveCapabilities(logical, lens)
        val resolvedSlowMo = resolveSlowMotionConfigLocked(logical, lens)
        val useHighSpeedSession =
            currentSessionMode == CaptureSessionMode.SLOW_MOTION && resolvedSlowMo != null
        val resolvedPro = resolveCurrentProParamsLocked(logical, lens)

        val providedSpecs = if (useHighSpeedSession) {
            emptyList()
        } else {
            sessionSurfaceProviders
                .flatMap { provider ->
                    provider.prepareAuxiliarySurfaces(
                        logicalCamera = logical,
                        activeLens = lens,
                        targetAspectRatio = targetAspectRatio,
                        sessionMode = currentSessionMode,
                        proSettings = currentProSettings,
                    )
                }
                .filter { it.surface.isValid }
        }
        val extraSpecs = if (useHighSpeedSession) {
            emptyList()
        } else {
            extraOutputSurfaces
                .filter(Surface::isValid)
                .map { AuxiliarySurfaceSpec(it, SensorPixelMode.DEFAULT) }
        }
        val recordingSpecs = recordingTargetSurfaces.filter { it.surface.isValid }

        val auxSpecs = (providedSpecs + extraSpecs + recordingSpecs)
            .filter { it.surface !== surface }
            .distinctBy { it.surface }
            .let { list -> if (useHighSpeedSession) list.take(1) else list }
        val pinnedPhysical = if (useHighSpeedSession) null else pinnedPhysicalCameraId

        val sessionCallback = object : CameraCaptureSession.StateCallback() {
            override fun onConfigured(session: CameraCaptureSession) {
                if (generation != sessionGeneration.get() || !isOpenRequested || cameraDevice !== device) {
                    runCatching { session.close() }
                    completePendingSessionCallbacksLocked(success = false)
                    return
                }
                captureSession = session
                updateRepeatingPreviewRequestLocked(generation)
                completePendingSessionCallbacksLocked(success = true)
            }

            override fun onConfigureFailed(session: CameraCaptureSession) {
                runCatching { session.close() }
                if (generation != sessionGeneration.get()) return
                captureSession = null
                completePendingSessionCallbacksLocked(success = false)
                _sessionState.value = CameraSessionState.Error(
                    reason = CameraErrorReason.SESSION_CONFIG_FAILED,
                    message = "Failed to configure CameraCaptureSession for camera ${device.id}",
                )
            }
        }

        if (useHighSpeedSession) {
            val highSpeedConfigs = (listOf(surface) + auxSpecs.map { it.surface })
                .map { OutputConfiguration(it) }
            val highSpeedSessionConfig = SessionConfiguration(
                SessionConfiguration.SESSION_HIGH_SPEED,
                highSpeedConfigs,
                cameraThread.executor,
                sessionCallback,
            )
            try {
                device.createCaptureSession(highSpeedSessionConfig)
            } catch (accessException: CameraAccessException) {
                completePendingSessionCallbacksLocked(success = false)
                _sessionState.value = CameraSessionState.Error(
                    reason = accessException.toErrorReason(),
                    message = accessException.message ?: "Failed to create high-speed capture session",
                )
            } catch (illegalState: IllegalStateException) {
                completePendingSessionCallbacksLocked(success = false)
                _sessionState.value = CameraSessionState.Error(
                    reason = CameraErrorReason.SESSION_CONFIG_FAILED,
                    message = illegalState.message ?: "Camera device closed during high-speed setup",
                )
            }
            return
        }

        val usesAnyMaxResSurface =
            resolvedPro.previewSensorPixelMode == SensorPixelMode.MAXIMUM_RESOLUTION ||
                auxSpecs.any { it.sensorPixelMode == SensorPixelMode.MAXIMUM_RESOLUTION }

        var sessionConfig = buildSessionConfigurationLocked(
            previewSurface = surface,
            auxSpecs = auxSpecs,
            effectiveHighRes = effectiveHighRes,
            previewPixelMode = resolvedPro.previewSensorPixelMode,
            addMaxResToPreviewFallback = false,
            pinnedPhysical = pinnedPhysical,
            callback = sessionCallback,
        )

        // Pre-flight HAL compatibility check for Ultra High-Res stream combinations.
        if (usesAnyMaxResSurface) {
            val primarySupported = runCatching {
                device.isSessionConfigurationSupported(sessionConfig)
            }.getOrDefault(true)

            if (!primarySupported) {
                val fallbackConfig = buildSessionConfigurationLocked(
                    previewSurface = surface,
                    auxSpecs = auxSpecs,
                    effectiveHighRes = effectiveHighRes,
                    previewPixelMode = resolvedPro.previewSensorPixelMode,
                    addMaxResToPreviewFallback = true,
                    pinnedPhysical = pinnedPhysical,
                    callback = sessionCallback,
                )
                val fallbackSupported = runCatching {
                    device.isSessionConfigurationSupported(fallbackConfig)
                }.getOrDefault(false)

                if (fallbackSupported) {
                    sessionConfig = fallbackConfig
                } else {
                    // HAL rejected max-res stream combination -> fall back cleanly to DEFAULT mode.
                    currentProSettings = currentProSettings.copy(
                        isHighResEnabled = false,
                        photoResolution = null,
                        videoResolution = null,
                    )
                    _proSettings.value = currentProSettings
                    pinnedPhysicalCameraId = null
                    configureCaptureSessionLocked(generation)
                    return
                }
            }
        }

        try {
            device.createCaptureSession(sessionConfig)
        } catch (accessException: CameraAccessException) {
            completePendingSessionCallbacksLocked(success = false)
            _sessionState.value = CameraSessionState.Error(
                reason = accessException.toErrorReason(),
                message = accessException.message ?: "Failed to create capture session",
            )
        } catch (illegalState: IllegalStateException) {
            completePendingSessionCallbacksLocked(success = false)
            _sessionState.value = CameraSessionState.Error(
                reason = CameraErrorReason.SESSION_CONFIG_FAILED,
                message = illegalState.message ?: "Camera device closed during session setup",
            )
        }
    }

    private fun buildSessionConfigurationLocked(
        previewSurface: Surface,
        auxSpecs: List<AuxiliarySurfaceSpec>,
        effectiveHighRes: UltraHighResCapabilities,
        previewPixelMode: SensorPixelMode,
        addMaxResToPreviewFallback: Boolean,
        pinnedPhysical: String?,
        callback: CameraCaptureSession.StateCallback,
    ): SessionConfiguration {
        val previewConfig = OutputConfiguration(previewSurface).apply {
            if (pinnedPhysical != null) {
                setPhysicalCameraId(pinnedPhysical)
            }
            if (effectiveHighRes.isSupported) {
                if (previewPixelMode == SensorPixelMode.MAXIMUM_RESOLUTION) {
                    addSensorPixelModeUsed(CameraMetadata.SENSOR_PIXEL_MODE_MAXIMUM_RESOLUTION)
                } else {
                    addSensorPixelModeUsed(CameraMetadata.SENSOR_PIXEL_MODE_DEFAULT)
                    if (addMaxResToPreviewFallback) {
                        addSensorPixelModeUsed(CameraMetadata.SENSOR_PIXEL_MODE_MAXIMUM_RESOLUTION)
                    }
                }
            }
        }

        val auxConfigs = auxSpecs.map { spec ->
            OutputConfiguration(spec.surface).apply {
                if (pinnedPhysical != null) {
                    setPhysicalCameraId(pinnedPhysical)
                }
                if (effectiveHighRes.isSupported) {
                    val modeInt = when (spec.sensorPixelMode) {
                        SensorPixelMode.DEFAULT -> CameraMetadata.SENSOR_PIXEL_MODE_DEFAULT
                        SensorPixelMode.MAXIMUM_RESOLUTION ->
                            CameraMetadata.SENSOR_PIXEL_MODE_MAXIMUM_RESOLUTION
                    }
                    addSensorPixelModeUsed(modeInt)
                }
            }
        }

        return SessionConfiguration(
            SessionConfiguration.SESSION_REGULAR,
            listOf(previewConfig) + auxConfigs,
            cameraThread.executor,
            callback,
        )
    }

    private fun completePendingSessionCallbacksLocked(success: Boolean) {
        if (pendingSessionConfigCallbacks.isEmpty()) return
        val callbacks = pendingSessionConfigCallbacks.toList()
        pendingSessionConfigCallbacks.clear()
        callbacks.forEach { it(success) }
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
        val resolvedPro = resolveCurrentProParamsLocked(logical, lens)
        val targets = buildRepeatingTargetsLocked(surface)
        val requestConfig = PreviewRequestConfig(
            zoomRatio = currentZoomRatio,
            flashMode = currentFlashMode,
            meteringRectangle = activeMeteringRect,
            useSingleShotAf = useSingleShotAf,
            resolvedPro = resolvedPro,
        )

        try {
            val useRecordTemplate =
                (isVideoRecordingActive && recordingTargetSurfaces.isNotEmpty()) ||
                    session is CameraConstrainedHighSpeedCaptureSession
            val requestBuilder = if (useRecordTemplate) {
                previewRequestFactory.createRecordRequestBuilder(
                    cameraDevice = device,
                    characteristics = chars,
                    targets = targets,
                    config = requestConfig,
                )
            } else {
                previewRequestFactory.createPreviewRequestBuilder(
                    cameraDevice = device,
                    characteristics = chars,
                    targets = targets,
                    config = requestConfig,
                )
            }
            val builtRequest = requestBuilder.build()
            if (session is CameraConstrainedHighSpeedCaptureSession) {
                val highSpeedBurst = session.createHighSpeedRequestList(builtRequest)
                session.setRepeatingBurstRequests(
                    highSpeedBurst,
                    cameraThread.executor,
                    createRepeatingCaptureCallback(generation),
                )
            } else {
                session.setSingleRepeatingRequest(
                    builtRequest,
                    cameraThread.executor,
                    createRepeatingCaptureCallback(generation),
                )
            }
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

    private fun buildRepeatingTargetsLocked(preview: Surface): List<Surface> =
        if (isVideoRecordingActive && recordingTargetSurfaces.isNotEmpty()) {
            (listOf(preview) + recordingTargetSurfaces.map { it.surface }.filter(Surface::isValid)).distinct()
        } else {
            listOf(preview)
        }

    private fun resolveSlowMotionConfigLocked(
        logical: LogicalCameraInfo,
        lens: PhysicalLensInfo,
    ): ResolvedSlowMotionConfig? {
        if (currentSessionMode != CaptureSessionMode.SLOW_MOTION) return null
        val hsCaps = HighSpeedFilter.effectiveCapabilities(logical, lens)
        return HighSpeedFilter.resolveConfig(currentSlowMotionSettings, hsCaps)
    }

    private fun resolveCurrentProParamsLocked(
        logical: LogicalCameraInfo,
        lens: PhysicalLensInfo,
    ): ResolvedCaptureParams = ProRequestResolver.resolve(
        mode = currentSessionMode,
        settings = currentProSettings,
        capabilities = logical.proCapabilities,
        telemetry = latestTelemetry,
        ultraHighRes = UltraHighResFilter.effectiveCapabilities(logical, lens),
        slowMotionConfig = resolveSlowMotionConfigLocked(logical, lens),
        isRecordingActive = isVideoRecordingActive,
        isSuperSteadyEnabled = currentSuperSteadyEnabled,
    )

    private fun restoreContinuousPreviewLocked(generation: Long) {
        if (generation != sessionGeneration.get() || !isOpenRequested) return
        val device = cameraDevice ?: return
        val session = captureSession ?: return
        val surface = previewSurface?.takeIf(Surface::isValid) ?: return
        val chars = activeCharacteristics ?: return
        val logical = activeLogicalCamera ?: return
        val lens = activeLens ?: return

        clearTapToFocusStateLocked()
        val resolvedPro = resolveCurrentProParamsLocked(logical, lens)

        if (!resolvedPro.useManualFocus) {
            runCatching {
                val cancelBuilder = previewRequestFactory.createPreviewRequestBuilder(
                    cameraDevice = device,
                    characteristics = chars,
                    targets = buildRepeatingTargetsLocked(surface),
                    config = PreviewRequestConfig(
                        zoomRatio = currentZoomRatio,
                        flashMode = currentFlashMode,
                        resolvedPro = resolvedPro,
                    ),
                )
                cancelBuilder.set(
                    CaptureRequest.CONTROL_AF_TRIGGER,
                    CameraMetadata.CONTROL_AF_TRIGGER_CANCEL,
                )
                val builtCancel = cancelBuilder.build()
                if (session is CameraConstrainedHighSpeedCaptureSession) {
                    val burst = session.createHighSpeedRequestList(builtCancel)
                    session.captureBurstRequests(
                        burst,
                        cameraThread.executor,
                        createRepeatingCaptureCallback(generation),
                    )
                } else {
                    session.captureSingleRequest(
                        builtCancel,
                        cameraThread.executor,
                        createRepeatingCaptureCallback(generation),
                    )
                }
            }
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

                recordFrameTimingLocked(result, reportedPhysicalId)
                updateTelemetryIfDueLocked(result)

                for (observer in captureResultObservers) {
                    observer.onCaptureCompleted(request, result)
                }
            }
        }

    private fun recordFrameTimingLocked(
        result: TotalCaptureResult,
        reportedPhysicalId: String?,
    ) {
        val sensorTimestampNs = result.get(CaptureResult.SENSOR_TIMESTAMP) ?: return
        val exposureNs = result.get(CaptureResult.SENSOR_EXPOSURE_TIME) ?: 0L
        val rollingSkewNs = result.get(CaptureResult.SENSOR_ROLLING_SHUTTER_SKEW) ?: 0L
        val tsSource = activeLogicalCamera?.opticalIntrinsics?.timestampSource ?: TimestampSource.UNKNOWN
        val clockOffsetNs = if (tsSource == TimestampSource.REALTIME) {
            0L
        } else {
            SystemClock.elapsedRealtimeNanos() - SystemClock.uptimeMillis() * 1_000_000L
        }

        frameTimingStore.record(
            sensorTimestampNs = sensorTimestampNs,
            timestampSource = tsSource,
            clockOffsetToRealtimeNs = clockOffsetNs,
            exposureTimeNs = exposureNs,
            rollingShutterSkewNs = rollingSkewNs,
            zoomRatio = currentZoomRatio,
            activePhysicalCameraId = reportedPhysicalId ?: activeLens?.physicalCameraId,
        )
    }

    private fun updateTelemetryIfDueLocked(result: TotalCaptureResult) {
        val nowMs = SystemClock.elapsedRealtime()
        if (nowMs - lastTelemetryEmitUptimeMs < TELEMETRY_UPDATE_INTERVAL_MS) return
        lastTelemetryEmitUptimeMs = nowMs

        val gains = result.get(CaptureResult.COLOR_CORRECTION_GAINS)
            ?.let(WbChannelGains::fromRggbChannelVector)
        val estimatedKelvin = gains?.let(ColorTemperatureConverter::estimateKelvinFromGains)

        val next = LiveCameraTelemetry(
            iso = result.get(CaptureResult.SENSOR_SENSITIVITY),
            exposureTimeNs = result.get(CaptureResult.SENSOR_EXPOSURE_TIME),
            focusDistanceDiopters = result.get(CaptureResult.LENS_FOCUS_DISTANCE),
            estimatedWhiteBalanceKelvin = estimatedKelvin,
            aperture = result.get(CaptureResult.LENS_APERTURE) ?: activeLens?.aperture,
            frameDurationNs = result.get(CaptureResult.SENSOR_FRAME_DURATION),
        )
        latestTelemetry = next
        if (_liveTelemetry.value != next) {
            _liveTelemetry.value = next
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
        private const val TELEMETRY_UPDATE_INTERVAL_MS = 100L
    }
}
