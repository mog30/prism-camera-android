package com.mog30.prismcamera.feature.pro

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mog30.prismcamera.core.camera.capability.CameraSize
import com.mog30.prismcamera.core.camera.capability.ProCapabilities
import com.mog30.prismcamera.core.camera.capability.UltraHighResCapabilities
import com.mog30.prismcamera.core.camera.capability.UltraHighResFilter
import com.mog30.prismcamera.core.camera.capture.ProVideoCaptureEngine
import com.mog30.prismcamera.core.camera.capture.VideoRecordingState
import com.mog30.prismcamera.core.camera.request.CaptureSessionMode
import com.mog30.prismcamera.core.camera.session.CameraSessionState
import com.mog30.prismcamera.core.camera.session.PrismCameraController
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update

/**
 * Isolated ViewModel for `:feature:pro`. Zero Camera2 API usage; delegates all parameter mutations
 * to [PrismCameraController].
 */
class ProControlsViewModel(
    private val cameraController: PrismCameraController,
    videoCaptureEngine: ProVideoCaptureEngine,
) : ViewModel() {

    private val selectedTab = MutableStateFlow<ProControlTab?>(null)

    private val cameraSignals = combine(
        cameraController.sessionState,
        cameraController.sessionMode,
        cameraController.proSettings,
        cameraController.liveTelemetry,
        videoCaptureEngine.recordingState,
    ) { sessionState, mode, settings, telemetry, recordingState ->
        ProCameraSignals(
            sessionState = sessionState,
            sessionMode = mode,
            settings = settings,
            telemetry = telemetry,
            recordingState = recordingState,
        )
    }

    val uiState: StateFlow<ProControlsUiState> = combine(
        cameraSignals,
        selectedTab,
    ) { signals, tab ->
        val isVisible = signals.sessionMode == CaptureSessionMode.PRO_PHOTO ||
            signals.sessionMode == CaptureSessionMode.PRO_VIDEO
        val isVideoMode = signals.sessionMode == CaptureSessionMode.PRO_VIDEO
        val isRecordingLocked = signals.recordingState !is VideoRecordingState.Idle

        val activeLogical = when (val state = signals.sessionState) {
            is CameraSessionState.Streaming -> state.logicalCamera
            is CameraSessionState.Opening -> state.logicalCamera
            else -> null
        }
        val activeLens = when (val state = signals.sessionState) {
            is CameraSessionState.Streaming -> state.activeLens
            is CameraSessionState.Opening -> state.targetLens
            else -> null
        }

        val capabilities = activeLogical?.proCapabilities ?: ProCapabilities.EMPTY
        val ultraHighRes = if (activeLogical != null && activeLens != null) {
            UltraHighResFilter.effectiveCapabilities(activeLogical, activeLens)
        } else {
            UltraHighResCapabilities.UNSUPPORTED
        }
        val photoSizes = activeLogical?.supportedJpegSizes.orEmpty()

        val effectiveTab = if (!isVisible || (isRecordingLocked && tab == ProControlTab.FORMAT)) {
            null
        } else {
            tab
        }

        ProControlsUiState(
            isVisible = isVisible,
            isVideoMode = isVideoMode,
            isRecordingLocked = isRecordingLocked,
            capabilities = capabilities,
            ultraHighRes = ultraHighRes,
            availablePhotoSizes = photoSizes,
            settings = signals.settings,
            telemetry = signals.telemetry,
            selectedTab = effectiveTab,
            isoSteps = ProParameterSteps.isoStepsFor(capabilities.isoRange),
            shutterStepsNs = ProParameterSteps.shutterStepsFor(
                rangeNs = capabilities.exposureTimeRangeNs,
                isVideoMode = isVideoMode,
            ),
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000L),
        initialValue = ProControlsUiState(),
    )

    fun onToggleTab(tab: ProControlTab) {
        selectedTab.update { current -> if (current == tab) null else tab }
    }

    fun onCloseDrawer() {
        selectedTab.value = null
    }

    fun onSetIso(iso: Int?) {
        cameraController.updateProSettings { it.copy(iso = iso) }
    }

    fun onSetExposureTimeNs(exposureTimeNs: Long?) {
        cameraController.updateProSettings { it.copy(exposureTimeNs = exposureTimeNs) }
    }

    fun onSetEvIndex(index: Int) {
        cameraController.updateProSettings {
            it.copy(
                iso = null,
                exposureTimeNs = null,
                exposureCompensationIndex = index,
            )
        }
    }

    fun onSetFocusDiopters(diopters: Float?) {
        cameraController.updateProSettings { it.copy(focusDistanceDiopters = diopters) }
    }

    fun onSetWhiteBalanceKelvin(kelvin: Int?) {
        cameraController.updateProSettings { it.copy(whiteBalanceKelvin = kelvin) }
    }

    fun onSetPhotoResolution(size: CameraSize?) {
        cameraController.updateProSettings { it.copy(photoResolution = size) }
    }

    fun onSetVideoResolution(size: CameraSize?) {
        cameraController.updateProSettings { it.copy(videoResolution = size) }
    }

    fun onSetVideoTargetFps(fps: Int?) {
        cameraController.updateProSettings { it.copy(videoTargetFps = fps) }
    }

    fun onToggleHighRes(enabled: Boolean) {
        cameraController.setHighResEnabled(enabled)
    }

    fun onResetAll() {
        cameraController.resetProSettings()
    }

    private data class ProCameraSignals(
        val sessionState: CameraSessionState,
        val sessionMode: CaptureSessionMode,
        val settings: com.mog30.prismcamera.core.camera.request.ProCameraSettings,
        val telemetry: com.mog30.prismcamera.core.camera.request.LiveCameraTelemetry,
        val recordingState: VideoRecordingState,
    )
}
