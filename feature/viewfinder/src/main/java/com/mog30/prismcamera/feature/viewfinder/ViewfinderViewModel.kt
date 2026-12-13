package com.mog30.prismcamera.feature.viewfinder

import android.net.Uri
import android.os.SystemClock
import android.view.Surface
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mog30.prismcamera.core.camera.capability.CameraInventory
import com.mog30.prismcamera.core.camera.capability.CameraOpticalIntrinsics
import com.mog30.prismcamera.core.camera.capability.CameraSize
import com.mog30.prismcamera.core.camera.capability.HighSpeedCapabilities
import com.mog30.prismcamera.core.camera.capability.HighSpeedFilter
import com.mog30.prismcamera.core.camera.capability.HyperlapseSettings
import com.mog30.prismcamera.core.camera.capability.HyperlapseSpeed
import com.mog30.prismcamera.core.camera.capability.LensFacing
import com.mog30.prismcamera.core.camera.capability.PhysicalLensInfo
import com.mog30.prismcamera.core.camera.capability.PortraitBackend
import com.mog30.prismcamera.core.camera.capability.PortraitBokehCapabilities
import com.mog30.prismcamera.core.camera.capability.PortraitCapabilityResolver
import com.mog30.prismcamera.core.camera.capability.SlowMotionFpsMode
import com.mog30.prismcamera.core.camera.capability.SlowMotionRatio
import com.mog30.prismcamera.core.camera.capability.SlowMotionSettings
import com.mog30.prismcamera.core.camera.capability.UltraHighResCapabilities
import com.mog30.prismcamera.core.camera.capability.UltraHighResFilter
import com.mog30.prismcamera.core.camera.capture.AutoPhotoCaptureEngine
import com.mog30.prismcamera.core.camera.capture.MultiFrameCaptureEngine
import com.mog30.prismcamera.core.camera.capture.MultiFrameCaptureProgress
import com.mog30.prismcamera.core.camera.capture.PanoramaCaptureEngine
import com.mog30.prismcamera.core.camera.capture.PanoramaCaptureMode
import com.mog30.prismcamera.core.camera.capture.ProVideoCaptureEngine
import com.mog30.prismcamera.core.camera.capture.VideoRecordingState
import com.mog30.prismcamera.core.camera.request.CaptureSessionMode
import com.mog30.prismcamera.core.camera.request.FlashMode
import com.mog30.prismcamera.core.camera.request.PortraitFocusMask
import com.mog30.prismcamera.core.camera.request.ProCameraSettings
import com.mog30.prismcamera.core.camera.session.CameraSessionState
import com.mog30.prismcamera.core.camera.session.PrismCameraController
import com.mog30.prismcamera.core.gl.lut.BuiltInLutLibrary
import com.mog30.prismcamera.core.gl.lut.LutFilterSpec
import com.mog30.prismcamera.core.gl.lut.LutPhotoPostProcessor
import com.mog30.prismcamera.core.gl.lut.LutPresetId
import com.mog30.prismcamera.core.gl.pipeline.CameraGlPipeline
import com.mog30.prismcamera.core.processing.astro.AstroStackMode
import com.mog30.prismcamera.core.processing.astro.AstroStackProcessor
import com.mog30.prismcamera.core.processing.night.NightStackProcessor
import com.mog30.prismcamera.core.processing.panorama.PanoramaExportProcessor
import com.mog30.prismcamera.core.sensors.engine.CameraMotionSensorEngine
import com.mog30.prismcamera.core.sensors.panorama.PanoramaMotionTracker
import com.mog30.prismcamera.core.sensors.panorama.PanoramaTrackingSnapshot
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
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicLong

private data class LocalViewfinderState(
    val hasCameraPermission: Boolean = false,
    val hasAudioPermission: Boolean = false,
    val activeLutFilter: LutFilterSpec = LutFilterSpec.NONE,
    val isLutPanelExpanded: Boolean = false,
    val astroStackMode: AstroStackMode = AstroStackMode.STAR_STACK,
    val saveAstroRawDng: Boolean = false,
    val panoramaCaptureMode: PanoramaCaptureMode = PanoramaCaptureMode.STANDARD,
    val panoramaTracking: PanoramaTrackingSnapshot = PanoramaTrackingSnapshot(),
    val panoramaStitchStage: String? = null,
    val panoramaStitchProgress: Float = 0f,
    val latestStackedPhotoUri: Uri? = null,
    val latestStackedPhotoTimestamp: Long = 0L,
    val focusIndicator: FocusIndicatorState? = null,
    val statusMessage: String? = null,
)

/**
 * Presentation ViewModel for the viewfinder screen. Contains zero Camera2 API calls; delegates all
 * hardware discovery, session lifecycle, photo/video capture, multi-frame Night/Astro stacking,
 * Hyperlapse stabilization, Portrait Bokeh, Panorama stitching, and Live 3D LUT strictly to `:core:*` layers.
 */
class ViewfinderViewModel(
    private val cameraController: PrismCameraController,
    private val captureEngine: AutoPhotoCaptureEngine,
    private val multiFrameCaptureEngine: MultiFrameCaptureEngine,
    private val panoramaCaptureEngine: PanoramaCaptureEngine,
    private val videoCaptureEngine: ProVideoCaptureEngine,
    private val sensorEngine: CameraMotionSensorEngine,
    private val panoramaMotionTracker: PanoramaMotionTracker,
    private val glPipeline: CameraGlPipeline,
    private val photoPostProcessor: LutPhotoPostProcessor,
    private val nightStackProcessor: NightStackProcessor,
    private val astroStackProcessor: AstroStackProcessor,
    private val panoramaExportProcessor: PanoramaExportProcessor,
) : ViewModel() {

    private val localState = MutableStateFlow(LocalViewfinderState())
    private val focusTokenCounter = AtomicLong(0L)
    private val pipelineMutex = Mutex()
    private var focusClearJob: Job? = null
    private var statusClearJob: Job? = null
    private var multiFrameJob: Job? = null
    private var panoramaSweepJob: Job? = null
    private var panoramaStitchJob: Job? = null

    private var displaySurface: Surface? = null
    private var displayPreviewSize: CameraSize = CameraSize(1920, 1440)
    private var displaySurfaceWidth: Int = 0
    private var displaySurfaceHeight: Int = 0
    private var preferredPortraitVideo: Boolean = false
    private var preferredAstroSubMode: Boolean = false
    private var activePanoramaFov: Pair<Float, Float> = 64f to 48f
    private var activePanoramaDeviceDegrees: Int = 0

    @Volatile
    private var isGlPipelineActive: Boolean = false

    @Volatile
    private var isCameraResumed: Boolean = false

    init {
        viewModelScope.launch {
            cameraController.sessionState.collect { sessionState ->
                val streaming = sessionState as? CameraSessionState.Streaming ?: return@collect
                val mode = cameraController.sessionMode.value
                val needsSensors = cameraController.isSuperSteadyEnabled.value ||
                    mode == CaptureSessionMode.NIGHT ||
                    mode == CaptureSessionMode.PANORAMA ||
                    mode == CaptureSessionMode.PANORAMA_360 ||
                    (mode == CaptureSessionMode.HYPERLAPSE && cameraController.hyperlapseSettings.value.stabilizeTrajectory)
                if (needsSensors) {
                    sensorEngine.updateCameraGeometry(
                        sensorOrientationDegrees = streaming.sensorOrientation,
                        isFrontFacing = streaming.logicalCamera.facing == LensFacing.FRONT,
                    )
                }
                if (isGlPipelineActive) {
                    val stabActive = cameraController.isSuperSteadyEnabled.value ||
                        (mode == CaptureSessionMode.HYPERLAPSE && cameraController.hyperlapseSettings.value.stabilizeTrajectory)
                    glPipeline.updateOpticalContext(
                        intrinsics = streaming.activeLens.opticalIntrinsics,
                        zoomRatio = streaming.zoomRatio,
                        stabilizationActive = stabActive,
                    )
                    glPipeline.updateInputBufferSize(streaming.previewSize)
                }
            }
        }

        // If hardware EXTENSION_BOKEH falls back to GL_BOKEH_FALLBACK at runtime, spin up GL bokeh seamlessly.
        viewModelScope.launch {
            cameraController.activePortraitBackend.collect { backend ->
                if (
                    isCameraResumed &&
                    backend == PortraitBackend.GL_BOKEH_FALLBACK &&
                    !isGlPipelineActive
                ) {
                    pipelineMutex.withLock {
                        reconcileGlPipelineLocked()
                    }
                }
            }
        }
    }

    private val settingsStreams = combine(
        cameraController.sessionMode,
        cameraController.flashMode,
        cameraController.proSettings,
        cameraController.slowMotionSettings,
        cameraController.isSuperSteadyEnabled,
    ) { sessionMode, flashMode, proSettings, slowMotionSettings, isSuperSteadyEnabled ->
        CameraSettingsStreams(
            sessionMode = sessionMode,
            flashMode = flashMode,
            proSettings = proSettings,
            slowMotionSettings = slowMotionSettings,
            isSuperSteadyEnabled = isSuperSteadyEnabled,
        )
    }

    private val portraitAndHyperlapseStreams = combine(
        cameraController.portraitBokehStrength,
        cameraController.activePortraitBackend,
        cameraController.portraitFocusMask,
        cameraController.hyperlapseSettings,
        multiFrameCaptureEngine.progress,
    ) { bokehStrength, backend, focusMask, hyperlapseSettings, multiFrameProgress ->
        ExtendedModeStreamsSnapshot(
            bokehStrength = bokehStrength,
            backend = backend,
            focusMask = focusMask,
            hyperlapseSettings = hyperlapseSettings,
            multiFrameProgress = multiFrameProgress,
        )
    }

    private val primaryCameraStreams = combine(
        cameraController.inventory,
        cameraController.sessionState,
        settingsStreams,
        portraitAndHyperlapseStreams,
    ) { inventory, sessionState, settings, extended ->
        PrimaryCameraStreams(
            inventory = inventory,
            sessionState = sessionState,
            sessionMode = settings.sessionMode,
            flashMode = settings.flashMode,
            proSettings = settings.proSettings,
            slowMotionSettings = settings.slowMotionSettings,
            isSuperSteadyEnabled = settings.isSuperSteadyEnabled,
            extended = extended,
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

        val hasGyro = sensorEngine.isGyroscopeAvailable
        val availableModes = buildList {
            add(CameraMode.PHOTO)
            add(CameraMode.PORTRAIT)
            add(CameraMode.NIGHT)
            if (hasGyro) {
                add(CameraMode.PANORAMA)
            }
            add(CameraMode.PRO_PHOTO)
            add(CameraMode.PRO_VIDEO)
            add(CameraMode.HYPERLAPSE)
            if (inventory?.supportsHighSpeedVideo == true) {
                add(CameraMode.SLOW_MOTION)
            }
        }

        val selectedMode = when (camera.sessionMode) {
            CaptureSessionMode.AUTO_PHOTO -> CameraMode.PHOTO
            CaptureSessionMode.PORTRAIT_PHOTO, CaptureSessionMode.PORTRAIT_VIDEO -> CameraMode.PORTRAIT
            CaptureSessionMode.NIGHT, CaptureSessionMode.ASTRO -> CameraMode.NIGHT
            CaptureSessionMode.PANORAMA, CaptureSessionMode.PANORAMA_360 -> CameraMode.PANORAMA
            CaptureSessionMode.PRO_PHOTO -> CameraMode.PRO_PHOTO
            CaptureSessionMode.PRO_VIDEO -> CameraMode.PRO_VIDEO
            CaptureSessionMode.HYPERLAPSE -> CameraMode.HYPERLAPSE
            CaptureSessionMode.SLOW_MOTION -> CameraMode.SLOW_MOTION
        }

        val isPortraitMode = selectedMode == CameraMode.PORTRAIT
        val isPortraitVideo = camera.sessionMode == CaptureSessionMode.PORTRAIT_VIDEO
        val isNightMode = selectedMode == CameraMode.NIGHT
        val isAstroSubMode = camera.sessionMode == CaptureSessionMode.ASTRO
        val isPanoramaMode = selectedMode == CameraMode.PANORAMA
        val isHyperlapseMode = selectedMode == CameraMode.HYPERLAPSE
        val isSlowMoMode = selectedMode == CameraMode.SLOW_MOTION
        val isVideoMode = selectedMode == CameraMode.PRO_VIDEO

        val effectiveHighRes = if (activeLogical != null && activeLens != null) {
            UltraHighResFilter.effectiveCapabilities(activeLogical, activeLens)
        } else {
            UltraHighResCapabilities.UNSUPPORTED
        }
        val isHighResAvailable = when {
            isSlowMoMode || isPortraitMode || isNightMode || isHyperlapseMode || isPanoramaMode -> false
            isVideoMode -> effectiveHighRes.supportsHighResVideo
            else -> effectiveHighRes.supportsHighResPhoto
        }
        val isHighResEnabled = isHighResAvailable && camera.proSettings.isHighResEnabled
        val highResBadgeLabel = when {
            isSlowMoMode || isPortraitMode || isNightMode || isHyperlapseMode || isPanoramaMode -> null
            isVideoMode -> effectiveHighRes.defaultHighResVideoProfile()?.let { "${it.size.height}p" }
            else -> effectiveHighRes.primaryPhotoBadgeLabel
        }
        val isSuperSteadyAvailable = isVideoMode && hasGyro
        val isSuperSteadyEnabled = isSuperSteadyAvailable && camera.isSuperSteadyEnabled

        val resolvedPortraitConfig = if (isPortraitMode) {
            PortraitCapabilityResolver.resolve(
                mode = camera.sessionMode,
                capabilities = activeLogical?.portraitCapabilities ?: PortraitBokehCapabilities.FALLBACK_ONLY,
                bokehStrength = camera.extended.bokehStrength,
                useSurfaceTexturePreview = local.activeLutFilter.isActive,
            )
        } else {
            null
        }
        val effectivePortraitBackend = if (isPortraitMode) {
            camera.extended.backend ?: resolvedPortraitConfig?.backend
        } else {
            null
        }
        val supportsPortraitStrengthControl = when (effectivePortraitBackend) {
            PortraitBackend.HARDWARE_EXTENSION_BOKEH ->
                activeLogical?.portraitCapabilities?.supportsExtensionStrength == true
            PortraitBackend.GL_BOKEH_FALLBACK -> true
            null -> true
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

        val lutAllowed = !isSlowMoMode && !isNightMode && !isPanoramaMode
        val usesGlPreview = !isSlowMoMode && !isNightMode && !isPanoramaMode && (
            isSuperSteadyEnabled ||
                (isHyperlapseMode && camera.extended.hyperlapseSettings.stabilizeTrajectory && hasGyro) ||
                (lutAllowed && local.activeLutFilter.isActive) ||
                effectivePortraitBackend == PortraitBackend.GL_BOKEH_FALLBACK
            )

        val resolvedPreviewSize = if (activeLogical != null && activeLens != null) {
            cameraController.resolvePreviewSizeForMode(
                logicalCamera = activeLogical,
                activeLens = activeLens,
                mode = camera.sessionMode,
                slowMotionSettings = camera.slowMotionSettings,
                useSurfaceTexturePreview = usesGlPreview,
            )
        } else {
            streaming?.previewSize ?: CameraSize(1920, 1440)
        }

        val lastPhotoTs = captureEngine.lastCapturedPhoto.value?.timestampMillis ?: 0L
        val bestPhotoUri = if (local.latestStackedPhotoUri != null && local.latestStackedPhotoTimestamp >= lastPhotoTs) {
            local.latestStackedPhotoUri
        } else {
            capture.latestPhotoUri
        }
        val bestPhotoTs = maxOf(lastPhotoTs, local.latestStackedPhotoTimestamp)
        val useVideoThumb = capture.latestVideoUri != null &&
            (bestPhotoUri == null || capture.lastRecordedVideoTimestamp >= bestPhotoTs)
        val latestMediaUri = if (useVideoThumb) capture.latestVideoUri else bestPhotoUri

        val errorBanner = (camera.sessionState as? CameraSessionState.Error)?.message

        ViewfinderUiState(
            hasCameraPermission = local.hasCameraPermission,
            hasAudioPermission = local.hasAudioPermission,
            sessionState = camera.sessionState,
            availableModes = availableModes,
            selectedMode = selectedMode,
            isPortraitVideo = isPortraitVideo,
            portraitBokehStrength = camera.extended.bokehStrength,
            portraitBackend = effectivePortraitBackend,
            portraitHasDetectedFace = isPortraitMode && camera.extended.focusMask.hasDetectedFace,
            supportsPortraitStrengthControl = supportsPortraitStrengthControl,
            isAstroSubMode = isAstroSubMode,
            astroStackMode = local.astroStackMode,
            supportsAstroRawDng = activeLogical?.supportsRawCapture == true,
            saveAstroRawDng = local.saveAstroRawDng && activeLogical?.supportsRawCapture == true,
            multiFrameProgress = camera.extended.multiFrameProgress,
            panoramaCaptureMode = local.panoramaCaptureMode,
            panoramaTracking = local.panoramaTracking,
            panoramaStitchStage = local.panoramaStitchStage,
            panoramaStitchProgress = local.panoramaStitchProgress,
            hyperlapseSettings = camera.extended.hyperlapseSettings,
            isGyroscopeAvailable = hasGyro,
            activeLutFilter = if (lutAllowed) local.activeLutFilter else LutFilterSpec.NONE,
            availableLutPresets = BuiltInLutLibrary.presets,
            isLutPanelExpanded = lutAllowed && local.isLutPanelExpanded,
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
            isSuperSteadyAvailable = isSuperSteadyAvailable,
            isSuperSteadyEnabled = isSuperSteadyEnabled,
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
        isCameraResumed = true
        startCameraPipeline()
    }

    fun onPause() {
        isCameraResumed = false
        multiFrameCaptureEngine.cancelActiveCapture()
        multiFrameJob?.cancel()
        multiFrameJob = null
        abortPanoramaSweepInternal()
        panoramaStitchJob?.cancel()
        panoramaStitchJob = null
        viewModelScope.launch {
            withContext(NonCancellable) {
                pipelineMutex.withLock {
                    if (videoCaptureEngine.isRecordingOrBusy) {
                        videoCaptureEngine.stopIfRecording()
                    }
                    videoCaptureEngine.setExternalSurfaceRouter(null)
                    captureEngine.setPhotoPostProcessor(null)
                    glPipeline.setHyperlapseCaptureCadence(null)
                    cameraController.closeAndAwait()
                    glPipeline.stopAndRelease()
                    isGlPipelineActive = false
                    sensorEngine.stop()
                    captureEngine.closeImageReader()
                    multiFrameCaptureEngine.closeImageReaders()
                    panoramaCaptureEngine.closeImageReader()
                }
            }
        }
    }

    fun onSurfaceAvailable(
        surface: Surface,
        previewSize: CameraSize,
        surfaceWidth: Int,
        surfaceHeight: Int,
    ) {
        viewModelScope.launch {
            pipelineMutex.withLock {
                displaySurface = surface
                displayPreviewSize = previewSize
                displaySurfaceWidth = surfaceWidth
                displaySurfaceHeight = surfaceHeight
                if (isGlPipelineActive) {
                    glPipeline.updateInputBufferSize(previewSize)
                    glPipeline.setDisplaySurface(surface, surfaceWidth, surfaceHeight)
                } else {
                    cameraController.attachPreviewSurface(surface, previewSize)
                }
            }
        }
    }

    fun onSurfaceDestroyed(surface: Surface) {
        viewModelScope.launch {
            withContext(NonCancellable) {
                pipelineMutex.withLock {
                    if (displaySurface === surface) {
                        displaySurface = null
                        displaySurfaceWidth = 0
                        displaySurfaceHeight = 0
                    }
                    if (isGlPipelineActive) {
                        glPipeline.setDisplaySurface(null, 0, 0)
                    } else {
                        cameraController.detachPreviewSurface(surface)
                    }
                }
            }
        }
    }

    fun onSelectLens(lens: PhysicalLensInfo) {
        if (uiState.value.isAnyCaptureBusy) return
        cameraController.switchLens(lens)
    }

    fun onSwitchFacing() {
        if (uiState.value.isAnyCaptureBusy) return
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
        if (uiState.value.isAnyCaptureBusy) return
        val targetSessionMode = when (mode) {
            CameraMode.PORTRAIT -> if (preferredPortraitVideo) {
                CaptureSessionMode.PORTRAIT_VIDEO
            } else {
                CaptureSessionMode.PORTRAIT_PHOTO
            }

            CameraMode.NIGHT -> if (preferredAstroSubMode) {
                CaptureSessionMode.ASTRO
            } else {
                CaptureSessionMode.NIGHT
            }

            CameraMode.PANORAMA -> if (localState.value.panoramaCaptureMode == PanoramaCaptureMode.SPHERICAL_360) {
                CaptureSessionMode.PANORAMA_360
            } else {
                CaptureSessionMode.PANORAMA
            }

            else -> mode.sessionMode
        }
        if (mode == CameraMode.SLOW_MOTION || mode == CameraMode.NIGHT || mode == CameraMode.PANORAMA) {
            localState.update { it.copy(isLutPanelExpanded = false) }
        }
        viewModelScope.launch {
            pipelineMutex.withLock {
                cameraController.setSessionMode(targetSessionMode)
                reconcileGlPipelineLocked(overrideMode = targetSessionMode)
            }
        }
    }

    fun onSetAstroSubMode(isAstro: Boolean) {
        if (uiState.value.isAnyCaptureBusy) return
        preferredAstroSubMode = isAstro
        val targetMode = if (isAstro) CaptureSessionMode.ASTRO else CaptureSessionMode.NIGHT
        viewModelScope.launch {
            pipelineMutex.withLock {
                cameraController.setSessionMode(targetMode)
                reconcileGlPipelineLocked(overrideMode = targetMode)
            }
        }
    }

    fun onSelectAstroStackMode(mode: AstroStackMode) {
        if (uiState.value.isAnyCaptureBusy) return
        localState.update { it.copy(astroStackMode = mode) }
    }

    fun onToggleAstroRawDng() {
        if (uiState.value.isAnyCaptureBusy) return
        localState.update { it.copy(saveAstroRawDng = !it.saveAstroRawDng) }
    }

    fun onCancelMultiFrameCapture() {
        multiFrameCaptureEngine.cancelActiveCapture()
    }

    fun onSelectPanoramaCaptureMode(mode: PanoramaCaptureMode) {
        if (uiState.value.isAnyCaptureBusy) return
        localState.update { it.copy(panoramaCaptureMode = mode) }
        val targetSessionMode = if (mode == PanoramaCaptureMode.SPHERICAL_360) {
            CaptureSessionMode.PANORAMA_360
        } else {
            CaptureSessionMode.PANORAMA
        }
        viewModelScope.launch {
            pipelineMutex.withLock {
                cameraController.setSessionMode(targetSessionMode)
                reconcileGlPipelineLocked(overrideMode = targetSessionMode)
            }
        }
    }

    fun onSelectHyperlapseSpeed(speed: HyperlapseSpeed) {
        if (videoCaptureEngine.isRecordingOrBusy) return
        cameraController.updateHyperlapseSettings { it.copy(speed = speed) }
        viewModelScope.launch {
            pipelineMutex.withLock {
                reconcileGlPipelineLocked()
            }
        }
    }

    fun onToggleHyperlapseStabilization() {
        if (videoCaptureEngine.isRecordingOrBusy || !sensorEngine.isGyroscopeAvailable) return
        val nextStable = !cameraController.hyperlapseSettings.value.stabilizeTrajectory
        cameraController.updateHyperlapseSettings { it.copy(stabilizeTrajectory = nextStable) }
        viewModelScope.launch {
            pipelineMutex.withLock {
                reconcileGlPipelineLocked()
            }
        }
    }

    fun onSetPortraitVideo(isVideo: Boolean) {
        if (uiState.value.isAnyCaptureBusy) return
        preferredPortraitVideo = isVideo
        val targetMode = if (isVideo) {
            CaptureSessionMode.PORTRAIT_VIDEO
        } else {
            CaptureSessionMode.PORTRAIT_PHOTO
        }
        viewModelScope.launch {
            pipelineMutex.withLock {
                cameraController.setSessionMode(targetMode)
                reconcileGlPipelineLocked(overrideMode = targetMode)
            }
        }
    }

    fun onSetPortraitBokehStrength(strength: Float) {
        val clamped = strength.coerceIn(0f, 1f)
        cameraController.setPortraitBokehStrength(clamped)
        viewModelScope.launch {
            pipelineMutex.withLock {
                val mode = cameraController.sessionMode.value
                val backend = resolvePortraitBackend(mode)
                val swBokehActive = mode == CaptureSessionMode.PORTRAIT_VIDEO ||
                    (mode == CaptureSessionMode.PORTRAIT_PHOTO && backend == PortraitBackend.GL_BOKEH_FALLBACK)
                glPipeline.setPortraitBokeh(enabled = swBokehActive, strength = clamped)
                photoPostProcessor.setPortraitBokeh(
                    enabled = mode == CaptureSessionMode.PORTRAIT_PHOTO && backend == PortraitBackend.GL_BOKEH_FALLBACK,
                    strength = clamped,
                )
            }
        }
    }

    fun onToggleLutPanel() {
        if (!uiState.value.isLutAvailable) return
        localState.update { it.copy(isLutPanelExpanded = !it.isLutPanelExpanded) }
    }

    fun onSelectLutPreset(presetId: LutPresetId) {
        if (!uiState.value.isLutAvailable || videoCaptureEngine.isRecordingOrBusy) return
        val next = localState.value.activeLutFilter.copy(presetId = presetId)
        localState.update { it.copy(activeLutFilter = next) }
        viewModelScope.launch {
            pipelineMutex.withLock {
                reconcileGlPipelineLocked()
            }
        }
    }

    fun onSetLutIntensity(intensity: Float) {
        if (!uiState.value.isLutAvailable) return
        val clamped = intensity.coerceIn(0f, 1f)
        val next = localState.value.activeLutFilter.copy(intensity = clamped)
        localState.update { it.copy(activeLutFilter = next) }
        glPipeline.setLutFilter(next)
        photoPostProcessor.setLutFilter(next)
    }

    fun onToggleSuperSteady() {
        val state = uiState.value
        if (!state.isSuperSteadyAvailable || state.isAnyCaptureBusy) {
            return
        }
        val enable = !state.isSuperSteadyEnabled
        viewModelScope.launch {
            pipelineMutex.withLock {
                cameraController.setSuperSteadyEnabled(enable)
                reconcileGlPipelineLocked(overrideSuperSteady = enable)
            }
        }
    }

    fun onToggleHighRes() {
        val state = uiState.value
        if (!state.isHighResAvailable || state.isAnyCaptureBusy) {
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

        when {
            state.isPanoramaMode -> {
                if (state.isPanoramaStitching) return
                if (state.isPanoramaSweeping) {
                    finishAndStitchPanorama()
                } else {
                    startPanoramaSweep(deviceClockwiseDegrees)
                }
            }

            state.isNightMode -> {
                if (state.multiFrameProgress is MultiFrameCaptureProgress.Capturing) {
                    multiFrameCaptureEngine.cancelActiveCapture()
                    return
                }
                if (state.isMultiFrameBusy) return
                handleMultiFrameCapture(
                    deviceClockwiseDegrees = deviceClockwiseDegrees,
                    isAstro = state.isAstroSubMode,
                    astroStackMode = state.astroStackMode,
                    saveRawDng = state.saveAstroRawDng,
                )
            }

            state.isVideoLikeMode -> {
                if (state.isSlowMotionMode && state.resolvedSlowMotion == null) {
                    showTransientStatus("Slow-Mo is unavailable on this lens")
                    return
                }
                val recordAudio = !state.isSlowMotionMode && !state.isHyperlapseMode && state.hasAudioPermission
                handleVideoShutterToggle(deviceClockwiseDegrees, recordAudio)
            }

            else -> {
                if (captureEngine.isCapturing.value) return
                viewModelScope.launch {
                    captureEngine.capturePhoto(deviceClockwiseDegrees)
                        .onFailure { error ->
                            showTransientStatus(error.message ?: "Capture failed")
                        }
                }
            }
        }
    }

    private fun handleMultiFrameCapture(
        deviceClockwiseDegrees: Int,
        isAstro: Boolean,
        astroStackMode: AstroStackMode,
        saveRawDng: Boolean,
    ) {
        multiFrameJob?.cancel()
        multiFrameJob = viewModelScope.launch {
            val intrinsics = (cameraController.sessionState.value as? CameraSessionState.Streaming)
                ?.activeLens
                ?.opticalIntrinsics
                ?: CameraOpticalIntrinsics.DEFAULT

            val burstResult = multiFrameCaptureEngine.captureBurst(
                deviceClockwiseDegrees = deviceClockwiseDegrees,
                saveReferenceDng = isAstro && saveRawDng,
            )
            val burst = burstResult.getOrElse { error ->
                if (error !is kotlinx.coroutines.CancellationException) {
                    showTransientStatus(error.message ?: "Multi-frame capture failed")
                }
                return@launch
            }

            val processResult = if (isAstro) {
                astroStackProcessor.processAndSave(
                    burst = burst,
                    stackMode = astroStackMode,
                    onProgress = { stage, fraction ->
                        multiFrameCaptureEngine.reportProcessingProgress(stage, fraction)
                    },
                )
            } else {
                nightStackProcessor.processAndSave(
                    burst = burst,
                    intrinsics = intrinsics,
                    onProgress = { stage, fraction ->
                        multiFrameCaptureEngine.reportProcessingProgress(stage, fraction)
                    },
                )
            }

            processResult
                .onSuccess { saved ->
                    localState.update {
                        it.copy(
                            latestStackedPhotoUri = saved.uri,
                            latestStackedPhotoTimestamp = saved.timestampMillis,
                        )
                    }
                    multiFrameCaptureEngine.reportCompleted(saved.uri)
                    val msg = when {
                        isAstro && burst.optionalDngUri != null -> "Saved ${astroStackMode.label} + RAW DNG"
                        isAstro -> "Saved ${astroStackMode.label}"
                        else -> "Saved Night HDR"
                    }
                    showTransientStatus(msg)
                    delay(1_200L)
                    multiFrameCaptureEngine.resetProgress()
                }
                .onFailure { error ->
                    val message = error.message ?: "Stack processing failed"
                    multiFrameCaptureEngine.reportFailed(message)
                    showTransientStatus(message)
                    delay(1_500L)
                    multiFrameCaptureEngine.resetProgress()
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
        abortPanoramaSweepInternal()
        panoramaCaptureEngine.detach()
        multiFrameCaptureEngine.detach()
        videoCaptureEngine.setExternalSurfaceRouter(null)
        captureEngine.setPhotoPostProcessor(null)
        glPipeline.setHyperlapseCaptureCadence(null)
        glPipeline.stopAndRelease()
        isGlPipelineActive = false
        sensorEngine.stop()
        captureEngine.detach()
        cameraController.close()
    }

    private fun startPanoramaSweep(deviceClockwiseDegrees: Int) {
        if (!sensorEngine.isGyroscopeAvailable) {
            showTransientStatus("Gyroscope required for Panorama")
            return
        }
        val streaming = cameraController.sessionState.value as? CameraSessionState.Streaming ?: return
        val mode = localState.value.panoramaCaptureMode
        val (fxNorm, fyNorm) = streaming.activeLens.opticalIntrinsics.effectiveFocalNorm(streaming.zoomRatio)
        val rawFovX = PanoramaMotionTracker.computeFovDegrees(fxNorm)
        val rawFovY = PanoramaMotionTracker.computeFovDegrees(fyNorm)
        val isPortraitSensor = ((streaming.sensorOrientation % 360) + 360) % 360 in listOf(90, 270)
        val hFov = if (isPortraitSensor) rawFovY else rawFovX
        val vFov = if (isPortraitSensor) rawFovX else rawFovY
        activePanoramaFov = hFov to vFov
        activePanoramaDeviceDegrees = deviceClockwiseDegrees

        panoramaCaptureEngine.beginSession()
        val initialSnap = panoramaMotionTracker.start(
            maxSweepDegrees = mode.maxSweepDegrees,
            horizontalFovDegrees = hFov,
            startTimestampNs = SystemClock.elapsedRealtimeNanos(),
        )
        localState.update { it.copy(panoramaTracking = initialSnap) }

        panoramaSweepJob?.cancel()
        panoramaSweepJob = viewModelScope.launch {
            var captureInFlight = false
            while (panoramaCaptureEngine.isSweeping.value) {
                val nowNs = SystemClock.elapsedRealtimeNanos()
                val snap = panoramaMotionTracker.updateFromGyroAt(nowNs)
                localState.update { it.copy(panoramaTracking = snap) }

                if (snap.shouldCaptureKeyFrame && !captureInFlight) {
                    captureInFlight = true
                    panoramaCaptureEngine.captureKeyFrame(
                        yawDegrees = snap.yawDegrees,
                        pitchDegrees = snap.pitchOffsetDegrees,
                        rollDegrees = snap.rollOffsetDegrees,
                    ).onSuccess {
                        panoramaMotionTracker.markKeyFrameCaptured(snap.sweepDegrees)
                        localState.update { it.copy(panoramaTracking = panoramaMotionTracker.currentSnapshot()) }
                    }
                    captureInFlight = false
                }

                if (panoramaMotionTracker.currentSnapshot().isSweepComplete) {
                    finishAndStitchPanorama()
                    break
                }
                delay(PANORAMA_POLL_INTERVAL_MS)
            }
        }
    }

    private fun finishAndStitchPanorama() {
        panoramaSweepJob?.cancel()
        panoramaSweepJob = null
        panoramaMotionTracker.stop()
        localState.update { it.copy(panoramaTracking = PanoramaTrackingSnapshot()) }

        val mode = localState.value.panoramaCaptureMode
        val (hFov, vFov) = activePanoramaFov
        val sequence = panoramaCaptureEngine.finishSession(
            mode = mode,
            horizontalFovDegrees = hFov,
            verticalFovDegrees = vFov,
            deviceClockwiseDegrees = activePanoramaDeviceDegrees,
        )
        if (sequence == null || sequence.frames.size < 2) {
            showTransientStatus("Pan slowly to capture at least 2 frames")
            return
        }

        panoramaStitchJob?.cancel()
        panoramaStitchJob = viewModelScope.launch {
            localState.update {
                it.copy(panoramaStitchStage = "Stitching panorama", panoramaStitchProgress = 0.05f)
            }
            panoramaExportProcessor.stitchAndSave(
                sequence = sequence,
                onProgress = { stage, fraction ->
                    localState.update {
                        it.copy(panoramaStitchStage = stage, panoramaStitchProgress = fraction)
                    }
                },
            ).onSuccess { saved ->
                localState.update {
                    it.copy(
                        latestStackedPhotoUri = saved.uri,
                        latestStackedPhotoTimestamp = saved.timestampMillis,
                        panoramaStitchStage = null,
                        panoramaStitchProgress = 0f,
                    )
                }
                val label = if (mode == PanoramaCaptureMode.SPHERICAL_360) {
                    "Saved 360° Panorama"
                } else {
                    "Saved Panorama"
                }
                showTransientStatus(label)
            }.onFailure { error ->
                localState.update {
                    it.copy(panoramaStitchStage = null, panoramaStitchProgress = 0f)
                }
                showTransientStatus(error.message ?: "Panorama stitching failed")
            }
        }
    }

    private fun abortPanoramaSweepInternal() {
        panoramaSweepJob?.cancel()
        panoramaSweepJob = null
        panoramaMotionTracker.stop()
        panoramaCaptureEngine.abortSession()
        localState.update {
            it.copy(
                panoramaTracking = PanoramaTrackingSnapshot(),
                panoramaStitchStage = null,
                panoramaStitchProgress = 0f,
            )
        }
    }

    private fun startCameraPipeline() {
        viewModelScope.launch {
            pipelineMutex.withLock {
                runCatching {
                    cameraController.loadInventory()
                    captureEngine.attach()
                    multiFrameCaptureEngine.attach()
                    panoramaCaptureEngine.attach()
                    captureEngine.setPhotoPostProcessor(photoPostProcessor)
                    reconcileGlPipelineLocked(reattachDirectWhenInactive = true)
                    cameraController.openCamera()
                    captureEngine.refreshLatestGalleryUri()
                }.onFailure { error ->
                    showTransientStatus(error.message ?: "Unable to initialize camera")
                }
            }
        }
    }

    private fun resolvePortraitBackend(mode: CaptureSessionMode): PortraitBackend? {
        if (mode != CaptureSessionMode.PORTRAIT_PHOTO && mode != CaptureSessionMode.PORTRAIT_VIDEO) {
            return null
        }
        val activeBackend = cameraController.activePortraitBackend.value
        if (activeBackend != null) return activeBackend

        val streaming = cameraController.sessionState.value as? CameraSessionState.Streaming
        val logical = streaming?.logicalCamera
            ?: cameraController.inventory.value?.primaryBackCamera
            ?: cameraController.inventory.value?.primaryFrontCamera
        return PortraitCapabilityResolver.resolve(
            mode = mode,
            capabilities = logical?.portraitCapabilities ?: PortraitBokehCapabilities.FALLBACK_ONLY,
            bokehStrength = cameraController.portraitBokehStrength.value,
            useSurfaceTexturePreview = localState.value.activeLutFilter.isActive,
        ).backend
    }

    private suspend fun reconcileGlPipelineLocked(
        overrideMode: CaptureSessionMode? = null,
        overrideSuperSteady: Boolean? = null,
        reattachDirectWhenInactive: Boolean = false,
    ) {
        val mode = overrideMode ?: cameraController.sessionMode.value
        val streaming = cameraController.sessionState.value as? CameraSessionState.Streaming
        val ui = uiState.value
        val hasGyro = sensorEngine.isGyroscopeAvailable
        val hyperlapseSettings = cameraController.hyperlapseSettings.value

        var superSteadyActive = (overrideSuperSteady ?: cameraController.isSuperSteadyEnabled.value) &&
            mode == CaptureSessionMode.PRO_VIDEO &&
            hasGyro

        var hyperlapseStabActive = mode == CaptureSessionMode.HYPERLAPSE &&
            hyperlapseSettings.stabilizeTrajectory &&
            hasGyro

        if (mode == CaptureSessionMode.HYPERLAPSE) {
            cameraController.setSuperSteadyEnabled(hyperlapseStabActive)
        }

        val needsNightGyroPrior = mode == CaptureSessionMode.NIGHT && hasGyro
        val needsPanoramaGyro = (mode == CaptureSessionMode.PANORAMA || mode == CaptureSessionMode.PANORAMA_360) && hasGyro
        val lutAllowed = mode != CaptureSessionMode.SLOW_MOTION &&
            mode != CaptureSessionMode.NIGHT &&
            mode != CaptureSessionMode.ASTRO &&
            mode != CaptureSessionMode.PANORAMA &&
            mode != CaptureSessionMode.PANORAMA_360
        val lutFilter = localState.value.activeLutFilter
        val lutActive = lutAllowed && lutFilter.isActive

        val portraitBackend = resolvePortraitBackend(mode)
        val bokehStrength = cameraController.portraitBokehStrength.value
        val swPortraitBokehActive = mode == CaptureSessionMode.PORTRAIT_VIDEO ||
            (mode == CaptureSessionMode.PORTRAIT_PHOTO && portraitBackend == PortraitBackend.GL_BOKEH_FALLBACK)

        if (superSteadyActive || hyperlapseStabActive || needsNightGyroPrior || needsPanoramaGyro) {
            val sensorOrientation = streaming?.sensorOrientation ?: ui.sensorOrientation
            val isFrontFacing = (streaming?.logicalCamera?.facing ?: ui.activeFacing) == LensFacing.FRONT
            val started = sensorEngine.start(
                sensorOrientationDegrees = sensorOrientation,
                isFrontFacing = isFrontFacing,
            )
            if (!started) {
                superSteadyActive = false
                hyperlapseStabActive = false
                cameraController.setSuperSteadyEnabled(false)
                if (mode == CaptureSessionMode.PRO_VIDEO) {
                    showTransientStatus("Gyroscope unavailable for Super-Steady")
                }
            }
        } else {
            sensorEngine.stop()
        }

        val glStabilizationActive = superSteadyActive || hyperlapseStabActive
        glPipeline.setHyperlapseCaptureCadence(
            if (mode == CaptureSessionMode.HYPERLAPSE) hyperlapseSettings.speed.multiplier else null,
        )

        // Keep JPEG post-processor strictly synced with active LUT + software Portrait Photo bokeh.
        photoPostProcessor.setLutFilter(if (lutActive) lutFilter else LutFilterSpec.NONE)
        photoPostProcessor.setPortraitBokeh(
            enabled = mode == CaptureSessionMode.PORTRAIT_PHOTO &&
                portraitBackend == PortraitBackend.GL_BOKEH_FALLBACK,
            strength = bokehStrength,
        )

        val needsGlPipeline = mode != CaptureSessionMode.SLOW_MOTION &&
            mode != CaptureSessionMode.NIGHT &&
            mode != CaptureSessionMode.ASTRO &&
            mode != CaptureSessionMode.PANORAMA &&
            mode != CaptureSessionMode.PANORAMA_360 &&
            (glStabilizationActive || lutActive || swPortraitBokehActive)

        if (needsGlPipeline) {
            val intrinsics = streaming?.activeLens?.opticalIntrinsics
                ?: ui.activeLens?.opticalIntrinsics
                ?: CameraOpticalIntrinsics.DEFAULT
            val zoomRatio = streaming?.zoomRatio ?: ui.zoomRatio
            val previewSize = streaming?.previewSize ?: ui.previewSize

            val wasActive = isGlPipelineActive
            if (!wasActive) {
                cameraController.detachPreviewSurfaceAndAwait(displaySurface)
            }

            glPipeline.updateOpticalContext(
                intrinsics = intrinsics,
                zoomRatio = zoomRatio,
                stabilizationActive = glStabilizationActive,
            )
            glPipeline.setLutFilter(if (lutActive) lutFilter else LutFilterSpec.NONE)
            glPipeline.setPortraitBokeh(enabled = swPortraitBokehActive, strength = bokehStrength)

            isGlPipelineActive = true
            videoCaptureEngine.setExternalSurfaceRouter(glPipeline)
            if (!wasActive) {
                glPipeline.start(previewSize) { glInputSurface, size ->
                    cameraController.attachPreviewSurface(glInputSurface, size)
                }
                displaySurface?.takeIf(Surface::isValid)?.let { surf ->
                    val width = displaySurfaceWidth.takeIf { it > 0 } ?: previewSize.width
                    val height = displaySurfaceHeight.takeIf { it > 0 } ?: previewSize.height
                    glPipeline.setDisplaySurface(surf, width, height)
                }
            } else {
                glPipeline.updateInputBufferSize(previewSize)
            }
        } else {
            val wasActive = isGlPipelineActive
            if (wasActive) {
                videoCaptureEngine.setExternalSurfaceRouter(null)
                cameraController.detachPreviewSurfaceAndAwait()
                glPipeline.stopAndRelease()
                isGlPipelineActive = false
            }
            if (wasActive || reattachDirectWhenInactive) {
                displaySurface?.takeIf(Surface::isValid)?.let { surf ->
                    cameraController.attachPreviewSurface(surf, displayPreviewSize)
                }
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
        val isSuperSteadyEnabled: Boolean,
    )

    private data class ExtendedModeStreamsSnapshot(
        val bokehStrength: Float,
        val backend: PortraitBackend?,
        val focusMask: PortraitFocusMask,
        val hyperlapseSettings: HyperlapseSettings,
        val multiFrameProgress: MultiFrameCaptureProgress,
    )

    private data class PrimaryCameraStreams(
        val inventory: CameraInventory?,
        val sessionState: CameraSessionState,
        val sessionMode: CaptureSessionMode,
        val flashMode: FlashMode,
        val proSettings: ProCameraSettings,
        val slowMotionSettings: SlowMotionSettings,
        val isSuperSteadyEnabled: Boolean,
        val extended: ExtendedModeStreamsSnapshot,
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
        private const val PANORAMA_POLL_INTERVAL_MS = 33L
    }
}
