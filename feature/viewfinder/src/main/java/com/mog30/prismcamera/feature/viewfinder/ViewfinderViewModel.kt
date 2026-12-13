package com.mog30.prismcamera.feature.viewfinder

import android.net.Uri
import android.view.Surface
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mog30.prismcamera.core.camera.capability.CameraInventory
import com.mog30.prismcamera.core.camera.capability.CameraSize
import com.mog30.prismcamera.core.camera.capability.HighSpeedCapabilities
import com.mog30.prismcamera.core.camera.capability.HighSpeedFilter
import com.mog30.prismcamera.core.camera.capability.LensFacing
import com.mog30.prismcamera.core.camera.capability.PhysicalLensInfo
import com.mog30.prismcamera.core.camera.capability.SlowMotionFpsMode
import com.mog30.prismcamera.core.camera.capability.SlowMotionRatio
import com.mog30.prismcamera.core.camera.capability.SlowMotionSettings
import com.mog30.prismcamera.core.camera.capability.UltraHighResCapabilities
import com.mog30.prismcamera.core.camera.capability.UltraHighResFilter
import com.mog30.prismcamera.core.camera.capture.AutoPhotoCaptureEngine
import com.mog30.prismcamera.core.camera.capture.ProVideoCaptureEngine
import com.mog30.prismcamera.core.camera.capture.VideoRecordingState
import com.mog30.prismcamera.core.camera.request.CaptureSessionMode
import com.mog30.prismcamera.core.camera.request.FlashMode
import com.mog30.prismcamera.core.camera.request.ProCameraSettings
import com.mog30.prismcamera.core.camera.session.CameraSessionState
import com.mog30.prismcamera.core.camera.session.PrismCameraController
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicLong

private data class LocalViewfinderState(
    val hasCameraPermission: Boolean = false,
    val hasAudioPermission: Boolean = false,
    val focusIndicator: FocusIndicatorState? = null,
    val statusMessage: String? = null,
)

/**
 * Presentation ViewModel for the viewfinder screen. Contains zero Camera2 API calls; delegates all
 * hardware discovery, session lifecycle, photo capture, Pro Video, and Slow-Mo strictly to `:core:camera`.
 */
class ViewfinderViewModel(
    private val cameraController: PrismCameraController,
    private val captureEngine: AutoPhotoCaptureEngine,
    private val videoCaptureEngine: ProVideoCaptureEngine,
) : ViewModel() {

    private val localState = MutableStateFlow(LocalViewfinderState())
    private val focusTokenCounter = AtomicLong(0L)
    private var focusClearJob: Job? = null
    private var statusClearJob: Job? = null

    private val settingsStreams = combine(
        cameraController.sessionMode,
        cameraController.flashMode,
        cameraController.proSettings,
        cameraController.slowMotionSettings,
    ) { sessionMode, flashMode, proSettings, slowMotionSettings ->
        CameraSettingsStreams(
            sessionMode = sessionMode,
            flashMode = flashMode,
            proSettings = proSettings,
            slowMotionSettings = slowMotionSettings,
        )
    }

    private val primaryCameraStreams = combine(
        cameraController.inventory,
        cameraController.sessionState,
        settingsStreams,
    ) { inventory, sessionState, settings ->
        PrimaryCameraStreams(
            inventory = inventory,
            sessionState = sessionState,
            sessionMode = settings.sessionMode,
            flashMode = settings.flashMode,
            proSettings = settings.proSettings,
            slowMotionSettings = settings.slowMotionSettings,
        )
    }

    private val captureStreams = combine(
        captureEngine.isCapturing,
        captureEngine.latestGalleryUri,
        videoCaptureEngine.recordingState,
        videoCaptureEngine.latestVideoUri,
        videoCaptureEngine.lastRecordedVideo,
    ) { isCapturing, latestPhotoUri, recordingState, latestVideoUri, lastRecordedVideo ->
        CaptureStreamsSnapshot(
            isCapturing = isCapturing,
            latestPhotoUri = latestPhotoUri,
            recordingState = recordingState,
            latestVideoUri = latestVideoUri,
            lastRecordedVideoTimestamp = lastRecordedVideo?.timestampMillis ?: 0L,
        )
    }

    val uiState: StateFlow<ViewfinderUiState> = combine(
        primaryCameraStreams,
        captureStreams,
        localState,
    ) { camera, capture, local ->
        val inventory = camera.inventory
        val streaming = camera.sessionState as? CameraSessionState.Streaming
        val opening = camera.sessionState as? CameraSessionState.Opening

        val activeLogical = streaming?.logicalCamera
            ?: opening?.logicalCamera
            ?: inventory?.primaryBackCamera
            ?: inventory?.primaryFrontCamera

        val activeLens = streaming?.activeLens
            ?: opening?.targetLens
            ?: activeLogical?.defaultLens

        val activeFacing = activeLogical?.facing ?: LensFacing.BACK
        val availableLenses = inventory?.lensesForFacing(activeFacing).orEmpty()

        val availableModes = buildList {
            add(CameraMode.PHOTO)
            add(CameraMode.PRO_PHOTO)
            add(CameraMode.PRO_VIDEO)
            if (inventory?.supportsHighSpeedVideo == true) {
                add(CameraMode.SLOW_MOTION)
            }
        }

        val selectedMode = CameraMode.entries.firstOrNull { it.sessionMode == camera.sessionMode }
            ?: CameraMode.PHOTO

        val effectiveHighRes = if (activeLogical != null && activeLens != null) {
            UltraHighResFilter.effectiveCapabilities(activeLogical, activeLens)
        } else {
            UltraHighResCapabilities.UNSUPPORTED
        }
        val isSlowMoMode = selectedMode == CameraMode.SLOW_MOTION
        val isVideoMode = selectedMode == CameraMode.PRO_VIDEO
        val isHighResAvailable = when {
            isSlowMoMode -> false
            isVideoMode -> effectiveHighRes.supportsHighResVideo
            else -> effectiveHighRes.supportsHighResPhoto
        }
        val isHighResEnabled = isHighResAvailable && camera.proSettings.isHighResEnabled
        val highResBadgeLabel = when {
            isSlowMoMode -> null
            isVideoMode -> effectiveHighRes.defaultHighResVideoProfile()?.let { "${it.size.height}p" }
            else -> effectiveHighRes.primaryPhotoBadgeLabel
        }

        val highSpeedCapabilities = if (activeLogical != null && activeLens != null) {
            HighSpeedFilter.effectiveCapabilities(activeLogical, activeLens)
        } else {
            HighSpeedCapabilities.UNSUPPORTED
        }
        val resolvedSlowMotion = if (isSlowMoMode) {
            HighSpeedFilter.resolveConfig(camera.slowMotionSettings, highSpeedCapabilities)
        } else {
            null
        }

        val resolvedPreviewSize = if (activeLogical != null && activeLens != null) {
            cameraController.resolvePreviewSizeForMode(
                logicalCamera = activeLogical,
                activeLens = activeLens,
                mode = camera.sessionMode,
                slowMotionSettings = camera.slowMotionSettings,
            )
        } else {
            streaming?.previewSize ?: CameraSize(1920, 1440)
        }

        val lastPhotoTs = captureEngine.lastCapturedPhoto.value?.timestampMillis ?: 0L
        val useVideoThumb = capture.latestVideoUri != null &&
            (capture.latestPhotoUri == null || capture.lastRecordedVideoTimestamp >= lastPhotoTs)
        val latestMediaUri = if (useVideoThumb) capture.latestVideoUri else capture.latestPhotoUri

        val errorBanner = (camera.sessionState as? CameraSessionState.Error)?.message

        ViewfinderUiState(
            hasCameraPermission = local.hasCameraPermission,
            hasAudioPermission = local.hasAudioPermission,
            sessionState = camera.sessionState,
            availableModes = availableModes,
            selectedMode = selectedMode,
            activeFacing = activeFacing,
            availableLenses = availableLenses,
            activeLens = activeLens,
            activePhysicalCameraId = streaming?.activePhysicalCameraId,
            hardwareLevel = activeLogical?.hardwareLevel,
            previewSize = resolvedPreviewSize,
            sensorOrientation = streaming?.sensorOrientation
                ?: activeLogical?.sensorOrientation
                ?: 90,
            zoomRatio = streaming?.zoomRatio ?: activeLens?.zoomFactor ?: 1f,
            zoomRange = activeLogical?.zoomRatioRange ?: (1f..1f),
            flashMode = camera.flashMode,
            isHighResAvailable = isHighResAvailable,
            isHighResEnabled = isHighResEnabled,
            highResBadgeLabel = highResBadgeLabel,
            highSpeedCapabilities = highSpeedCapabilities,
            slowMotionSettings = camera.slowMotionSettings,
            resolvedSlowMotion = resolvedSlowMotion,
            isCapturing = capture.isCapturing,
            recordingState = capture.recordingState,
            latestMediaUri = latestMediaUri,
            latestMediaIsVideo = useVideoThumb,
            canSwitchFacing = inventory != null &&
                inventory.primaryBackCamera != null &&
                inventory.primaryFrontCamera != null,
            focusIndicator = local.focusIndicator,
            statusMessage = local.statusMessage ?: errorBanner,
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000L),
        initialValue = ViewfinderUiState(),
    )

    fun onPermissionStatusChanged(granted: Boolean) {
        val wasGranted = localState.value.hasCameraPermission
        localState.update { it.copy(hasCameraPermission = granted) }
        if (granted && !wasGranted) {
            startCameraPipeline()
        }
    }

    fun onAudioPermissionStatusChanged(granted: Boolean) {
        localState.update { it.copy(hasAudioPermission = granted) }
    }

    fun onResume() {
        if (!localState.value.hasCameraPermission) return
        startCameraPipeline()
    }

    fun onPause() {
        if (videoCaptureEngine.isRecordingOrBusy) {
            viewModelScope.launch {
                withContext(NonCancellable) {
                    videoCaptureEngine.stopIfRecording()
                    cameraController.close()
                    captureEngine.closeImageReader()
                }
            }
        } else {
            cameraController.close()
            captureEngine.closeImageReader()
        }
    }

    fun onSurfaceAvailable(surface: Surface, previewSize: CameraSize) {
        cameraController.attachPreviewSurface(surface, previewSize)
    }

    fun onSurfaceDestroyed(surface: Surface) {
        cameraController.detachPreviewSurface(surface)
    }

    fun onSelectLens(lens: PhysicalLensInfo) {
        if (videoCaptureEngine.isRecordingOrBusy) return
        cameraController.switchLens(lens)
    }

    fun onSwitchFacing() {
        if (videoCaptureEngine.isRecordingOrBusy) return
        cameraController.switchFacing()
    }

    fun onPinchZoom(zoomDeltaFactor: Float) {
        if (!uiState.value.isStreaming) return
        val currentZoom = uiState.value.zoomRatio
        val nextZoom = currentZoom * zoomDeltaFactor
        cameraController.setZoomRatio(nextZoom)
    }

    fun onCycleFlashMode() {
        val next = when (cameraController.flashMode.value) {
            FlashMode.OFF -> FlashMode.AUTO
            FlashMode.AUTO -> FlashMode.ON
            FlashMode.ON -> FlashMode.OFF
        }
        cameraController.setFlashMode(next)
    }

    fun onSelectMode(mode: CameraMode) {
        if (videoCaptureEngine.isRecordingOrBusy) return
        cameraController.setSessionMode(mode.sessionMode)
    }

    fun onToggleHighRes() {
        val state = uiState.value
        if (!state.isHighResAvailable || videoCaptureEngine.isRecordingOrBusy || captureEngine.isCapturing.value) {
            return
        }
        cameraController.setHighResEnabled(!state.isHighResEnabled)
    }

    fun onSelectSlowMotionRatio(ratio: SlowMotionRatio) {
        if (videoCaptureEngine.isRecordingOrBusy) return
        cameraController.updateSlowMotionSettings { current ->
            current.copy(ratio = ratio)
        }
    }

    fun onSetSlowMotionFpsMode(mode: SlowMotionFpsMode) {
        if (videoCaptureEngine.isRecordingOrBusy) return
        cameraController.updateSlowMotionSettings { current ->
            if (mode == SlowMotionFpsMode.AUTO) {
                current.copy(fpsMode = mode, manualSize = null, manualTargetFps = null)
            } else {
                current.copy(fpsMode = mode)
            }
        }
    }

    fun onSelectSlowMotionSize(size: CameraSize) {
        if (videoCaptureEngine.isRecordingOrBusy) return
        cameraController.updateSlowMotionSettings { current ->
            current.copy(fpsMode = SlowMotionFpsMode.MANUAL, manualSize = size)
        }
    }

    fun onSelectSlowMotionFps(fps: Int) {
        if (videoCaptureEngine.isRecordingOrBusy) return
        cameraController.updateSlowMotionSettings { current ->
            current.copy(fpsMode = SlowMotionFpsMode.MANUAL, manualTargetFps = fps)
        }
    }

    fun onTapToFocus(normalizedX: Float, normalizedY: Float) {
        if (!uiState.value.isStreaming) return
        val token = focusTokenCounter.incrementAndGet()
        localState.update {
            it.copy(
                focusIndicator = FocusIndicatorState(
                    normalizedX = normalizedX,
                    normalizedY = normalizedY,
                    token = token,
                ),
            )
        }
        cameraController.triggerTapToFocus(normalizedX, normalizedY)

        focusClearJob?.cancel()
        focusClearJob = viewModelScope.launch {
            delay(FOCUS_INDICATOR_DURATION_MS)
            localState.update { current ->
                if (current.focusIndicator?.token == token) {
                    current.copy(focusIndicator = null)
                } else {
                    current
                }
            }
        }
    }

    fun onPrimaryShutterClick(deviceClockwiseDegrees: Int) {
        val state = uiState.value
        if (!state.isStreaming) return

        if (state.isVideoLikeMode) {
            if (state.isSlowMotionMode && state.resolvedSlowMotion == null) {
                showTransientStatus("Slow-Mo is unavailable on this lens")
                return
            }
            val recordAudio = !state.isSlowMotionMode && state.hasAudioPermission
            handleVideoShutterToggle(deviceClockwiseDegrees, recordAudio)
        } else {
            if (captureEngine.isCapturing.value) return
            viewModelScope.launch {
                captureEngine.capturePhoto(deviceClockwiseDegrees)
                    .onFailure { error ->
                        showTransientStatus(error.message ?: "Capture failed")
                    }
            }
        }
    }

    private fun handleVideoShutterToggle(
        deviceClockwiseDegrees: Int,
        recordAudio: Boolean,
    ) {
        viewModelScope.launch {
            when (videoCaptureEngine.recordingState.value) {
                is VideoRecordingState.Idle -> {
                    videoCaptureEngine.startRecording(
                        deviceClockwiseDegrees = deviceClockwiseDegrees,
                        recordAudio = recordAudio,
                    ).onFailure { error ->
                        showTransientStatus(error.message ?: "Failed to start recording")
                    }
                }

                is VideoRecordingState.Recording -> {
                    videoCaptureEngine.stopRecording()
                        .onFailure { error ->
                            showTransientStatus(error.message ?: "Failed to save video")
                        }
                }

                VideoRecordingState.Preparing, VideoRecordingState.Finalizing -> Unit
            }
        }
    }

    override fun onCleared() {
        super.onCleared()
        captureEngine.detach()
        cameraController.close()
    }

    private fun startCameraPipeline() {
        viewModelScope.launch {
            runCatching {
                cameraController.loadInventory()
                captureEngine.attach()
                cameraController.openCamera()
                captureEngine.refreshLatestGalleryUri()
            }.onFailure { error ->
                showTransientStatus(error.message ?: "Unable to initialize camera")
            }
        }
    }

    private fun showTransientStatus(message: String) {
        localState.update { it.copy(statusMessage = message) }
        statusClearJob?.cancel()
        statusClearJob = viewModelScope.launch {
            delay(STATUS_BANNER_DURATION_MS)
            localState.update { current ->
                if (current.statusMessage == message) current.copy(statusMessage = null) else current
            }
        }
    }

    private data class CameraSettingsStreams(
        val sessionMode: CaptureSessionMode,
        val flashMode: FlashMode,
        val proSettings: ProCameraSettings,
        val slowMotionSettings: SlowMotionSettings,
    )

    private data class PrimaryCameraStreams(
        val inventory: CameraInventory?,
        val sessionState: CameraSessionState,
        val sessionMode: CaptureSessionMode,
        val flashMode: FlashMode,
        val proSettings: ProCameraSettings,
        val slowMotionSettings: SlowMotionSettings,
    )

    private data class CaptureStreamsSnapshot(
        val isCapturing: Boolean,
        val latestPhotoUri: Uri?,
        val recordingState: VideoRecordingState,
        val latestVideoUri: Uri?,
        val lastRecordedVideoTimestamp: Long,
    )

    companion object {
        private const val FOCUS_INDICATOR_DURATION_MS = 1_500L
        private const val STATUS_BANNER_DURATION_MS = 3_000L
    }
}
