package com.mog30.prismcamera.feature.viewfinder

import android.view.Surface
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mog30.prismcamera.core.camera.capability.CameraInventory
import com.mog30.prismcamera.core.camera.capability.CameraSize
import com.mog30.prismcamera.core.camera.capability.LensFacing
import com.mog30.prismcamera.core.camera.capability.PhysicalLensInfo
import com.mog30.prismcamera.core.camera.capture.AutoPhotoCaptureEngine
import com.mog30.prismcamera.core.camera.request.FlashMode
import com.mog30.prismcamera.core.camera.session.CameraSessionState
import com.mog30.prismcamera.core.camera.session.PrismCameraController
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicLong

private data class LocalViewfinderState(
    val hasCameraPermission: Boolean = false,
    val selectedMode: CameraMode = CameraMode.PHOTO,
    val focusIndicator: FocusIndicatorState? = null,
    val statusMessage: String? = null,
)

/**
 * Presentation ViewModel for the viewfinder screen. Contains zero Camera2 API calls; delegates all
 * hardware discovery, session lifecycle, and JPEG capture strictly to `:core:camera`.
 */
class ViewfinderViewModel(
    private val cameraController: PrismCameraController,
    private val captureEngine: AutoPhotoCaptureEngine,
) : ViewModel() {

    private val localState = MutableStateFlow(LocalViewfinderState())
    private val focusTokenCounter = AtomicLong(0L)
    private var focusClearJob: Job? = null
    private var statusClearJob: Job? = null

    private val cameraStreams = combine(
        cameraController.inventory,
        cameraController.sessionState,
        cameraController.flashMode,
        captureEngine.isCapturing,
        captureEngine.latestGalleryUri,
    ) { inventory, sessionState, flashMode, isCapturing, latestPhotoUri ->
        CameraStreamsSnapshot(
            inventory = inventory,
            sessionState = sessionState,
            flashMode = flashMode,
            isCapturing = isCapturing,
            latestPhotoUri = latestPhotoUri,
        )
    }

    val uiState: StateFlow<ViewfinderUiState> = combine(
        cameraStreams,
        localState,
    ) { streams, local ->
        val inventory = streams.inventory
        val streaming = streams.sessionState as? CameraSessionState.Streaming
        val opening = streams.sessionState as? CameraSessionState.Opening

        val activeLogical = streaming?.logicalCamera
            ?: opening?.logicalCamera
            ?: inventory?.primaryBackCamera
            ?: inventory?.primaryFrontCamera

        val activeLens = streaming?.activeLens
            ?: opening?.targetLens
            ?: activeLogical?.defaultLens

        val activeFacing = activeLogical?.facing ?: LensFacing.BACK
        val availableLenses = inventory?.lensesForFacing(activeFacing).orEmpty()

        val resolvedPreviewSize = streaming?.previewSize
            ?: activeLens?.let { cameraController.resolvePreviewSize(it) }
            ?: CameraSize(1920, 1440)

        val errorBanner = (streams.sessionState as? CameraSessionState.Error)?.message

        ViewfinderUiState(
            hasCameraPermission = local.hasCameraPermission,
            sessionState = streams.sessionState,
            selectedMode = local.selectedMode,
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
            flashMode = streams.flashMode,
            isCapturing = streams.isCapturing,
            latestPhotoUri = streams.latestPhotoUri,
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

    fun onResume() {
        if (!localState.value.hasCameraPermission) return
        startCameraPipeline()
    }

    fun onPause() {
        cameraController.close()
        captureEngine.closeImageReader()
    }

    fun onSurfaceAvailable(surface: Surface, previewSize: CameraSize) {
        cameraController.attachPreviewSurface(surface, previewSize)
    }

    fun onSurfaceDestroyed(surface: Surface) {
        cameraController.detachPreviewSurface(surface)
    }

    fun onSelectLens(lens: PhysicalLensInfo) {
        cameraController.switchLens(lens)
    }

    fun onSwitchFacing() {
        cameraController.switchFacing()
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
        localState.update { it.copy(selectedMode = mode) }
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

    fun onCapturePhoto(deviceClockwiseDegrees: Int) {
        if (!uiState.value.isStreaming || captureEngine.isCapturing.value) return
        viewModelScope.launch {
            captureEngine.capturePhoto(deviceClockwiseDegrees)
                .onFailure { error ->
                    showTransientStatus(error.message ?: "Capture failed")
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

    private data class CameraStreamsSnapshot(
        val inventory: CameraInventory?,
        val sessionState: CameraSessionState,
        val flashMode: FlashMode,
        val isCapturing: Boolean,
        val latestPhotoUri: android.net.Uri?,
    )

    companion object {
        private const val FOCUS_INDICATOR_DURATION_MS = 1_500L
        private const val STATUS_BANNER_DURATION_MS = 3_000L
    }
}
