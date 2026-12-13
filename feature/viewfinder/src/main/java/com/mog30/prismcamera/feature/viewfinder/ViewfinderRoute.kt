package com.mog30.prismcamera.feature.viewfinder

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FloatingToolbarDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mog30.prismcamera.core.camera.capability.CameraSize
import com.mog30.prismcamera.core.camera.capability.HyperlapseSpeed
import com.mog30.prismcamera.core.camera.capability.PortraitBackend
import com.mog30.prismcamera.core.camera.capability.SlowMotionFpsMode
import com.mog30.prismcamera.core.camera.capability.SlowMotionRatio
import com.mog30.prismcamera.core.camera.capture.MultiFrameCaptureProgress
import com.mog30.prismcamera.core.camera.capture.PanoramaCaptureMode
import com.mog30.prismcamera.core.camera.capture.VideoRecordingState
import com.mog30.prismcamera.core.gl.lut.LutPresetId
import com.mog30.prismcamera.core.processing.astro.AstroStackMode
import com.mog30.prismcamera.core.ui.components.ShutterButtonMode
import com.mog30.prismcamera.feature.pro.components.ProControlsOverlay
import com.mog30.prismcamera.feature.pro.components.ProTelemetryStrip
import com.mog30.prismcamera.feature.viewfinder.components.CameraModeFloatingToolbar
import com.mog30.prismcamera.feature.viewfinder.components.CameraPermissionScreen
import com.mog30.prismcamera.feature.viewfinder.components.HyperlapseControlsPanel
import com.mog30.prismcamera.feature.viewfinder.components.LensSwitcherBar
import com.mog30.prismcamera.feature.viewfinder.components.LutFilterPanel
import com.mog30.prismcamera.feature.viewfinder.components.MultiFrameCaptureProgressPill
import com.mog30.prismcamera.feature.viewfinder.components.NightAndAstroControlsPanel
import com.mog30.prismcamera.feature.viewfinder.components.PanoramaControlsPanel
import com.mog30.prismcamera.feature.viewfinder.components.PanoramaGuideOverlay
import com.mog30.prismcamera.feature.viewfinder.components.PanoramaStitchProgressPill
import com.mog30.prismcamera.feature.viewfinder.components.PortraitControlsPanel
import com.mog30.prismcamera.feature.viewfinder.components.RecordingTimerPill
import com.mog30.prismcamera.feature.viewfinder.components.ShutterControlRow
import com.mog30.prismcamera.feature.viewfinder.components.SlowMoControlsPanel
import com.mog30.prismcamera.feature.viewfinder.components.TapToFocusOverlay
import com.mog30.prismcamera.feature.viewfinder.components.TopCameraHudBar
import com.mog30.prismcamera.feature.viewfinder.preview.CameraPreviewSurface
import com.mog30.prismcamera.feature.viewfinder.preview.rememberDeviceClockwiseDegrees
import org.koin.androidx.compose.koinViewModel

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun ViewfinderRoute(
    modifier: Modifier = Modifier,
    viewModel: ViewfinderViewModel = koinViewModel(),
) {
    val context = LocalContext.current
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val deviceClockwiseDegrees by rememberDeviceClockwiseDegrees()
    var audioPermissionRequested by rememberSaveable { mutableStateOf(false) }

    val cameraPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { granted ->
        viewModel.onPermissionStatusChanged(granted)
    }

    val audioPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { granted ->
        viewModel.onAudioPermissionStatusChanged(granted)
    }

    LaunchedEffect(Unit) {
        val cameraGranted = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.CAMERA,
        ) == PackageManager.PERMISSION_GRANTED
        viewModel.onPermissionStatusChanged(cameraGranted)
        if (!cameraGranted) {
            cameraPermissionLauncher.launch(Manifest.permission.CAMERA)
        }

        val audioGranted = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.RECORD_AUDIO,
        ) == PackageManager.PERMISSION_GRANTED
        viewModel.onAudioPermissionStatusChanged(audioGranted)
    }

    // Request RECORD_AUDIO once when entering Pro Video or Portrait Video (still records muted if denied).
    LaunchedEffect(uiState.selectedMode, uiState.isPortraitVideo, uiState.hasCameraPermission) {
        val needsAudio = uiState.isVideoLikeMode && !uiState.isSlowMotionMode && !uiState.isHyperlapseMode
        if (needsAudio && uiState.hasCameraPermission) {
            val audioGranted = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.RECORD_AUDIO,
            ) == PackageManager.PERMISSION_GRANTED
            viewModel.onAudioPermissionStatusChanged(audioGranted)
            if (!audioGranted && !audioPermissionRequested) {
                audioPermissionRequested = true
                audioPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
            }
        }
    }

    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        val granted = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.CAMERA,
        ) == PackageManager.PERMISSION_GRANTED
        viewModel.onPermissionStatusChanged(granted)
        val audioGranted = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.RECORD_AUDIO,
        ) == PackageManager.PERMISSION_GRANTED
        viewModel.onAudioPermissionStatusChanged(audioGranted)
        if (granted) {
            viewModel.onResume()
        }
    }

    LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) {
        viewModel.onPause()
    }

    if (!uiState.hasCameraPermission) {
        CameraPermissionScreen(
            onRequestPermission = { cameraPermissionLauncher.launch(Manifest.permission.CAMERA) },
            modifier = modifier,
        )
        return
    }

    val configuration = LocalConfiguration.current
    val isPortrait = configuration.orientation != Configuration.ORIENTATION_LANDSCAPE

    ViewfinderScreen(
        uiState = uiState,
        isPortrait = isPortrait,
        onSurfaceAvailable = viewModel::onSurfaceAvailable,
        onSurfaceDestroyed = viewModel::onSurfaceDestroyed,
        onTapToFocus = viewModel::onTapToFocus,
        onPinchZoom = viewModel::onPinchZoom,
        onSelectLens = viewModel::onSelectLens,
        onSwitchFacing = viewModel::onSwitchFacing,
        onCycleFlashMode = viewModel::onCycleFlashMode,
        onToggleHighRes = viewModel::onToggleHighRes,
        onToggleSuperSteady = viewModel::onToggleSuperSteady,
        onToggleLutPanel = viewModel::onToggleLutPanel,
        onSelectLutPreset = viewModel::onSelectLutPreset,
        onSetLutIntensity = viewModel::onSetLutIntensity,
        onSetPortraitVideo = viewModel::onSetPortraitVideo,
        onSetPortraitBokehStrength = viewModel::onSetPortraitBokehStrength,
        onSetAstroSubMode = viewModel::onSetAstroSubMode,
        onSelectAstroStackMode = viewModel::onSelectAstroStackMode,
        onToggleAstroRawDng = viewModel::onToggleAstroRawDng,
        onSelectHyperlapseSpeed = viewModel::onSelectHyperlapseSpeed,
        onToggleHyperlapseStabilization = viewModel::onToggleHyperlapseStabilization,
        onSelectPanoramaMode = viewModel::onSelectPanoramaCaptureMode,
        onSelectMode = viewModel::onSelectMode,
        onSelectSlowMotionRatio = viewModel::onSelectSlowMotionRatio,
        onSetSlowMotionFpsMode = viewModel::onSetSlowMotionFpsMode,
        onSelectSlowMotionSize = viewModel::onSelectSlowMotionSize,
        onSelectSlowMotionFps = viewModel::onSelectSlowMotionFps,
        onShutterClick = { viewModel.onPrimaryShutterClick(deviceClockwiseDegrees) },
        onOpenGalleryClick = { uri ->
            openInSystemGallery(
                context = context,
                uri = uri,
                isVideo = uiState.latestMediaIsVideo,
            )
        },
        modifier = modifier,
    )
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun ViewfinderScreen(
    uiState: ViewfinderUiState,
    isPortrait: Boolean,
    onSurfaceAvailable: (android.view.Surface, com.mog30.prismcamera.core.camera.capability.CameraSize, Int, Int) -> Unit,
    onSurfaceDestroyed: (android.view.Surface) -> Unit,
    onTapToFocus: (Float, Float) -> Unit,
    onPinchZoom: (Float) -> Unit,
    onSelectLens: (com.mog30.prismcamera.core.camera.capability.PhysicalLensInfo) -> Unit,
    onSwitchFacing: () -> Unit,
    onCycleFlashMode: () -> Unit,
    onToggleHighRes: () -> Unit,
    onToggleSuperSteady: () -> Unit,
    onToggleLutPanel: () -> Unit,
    onSelectLutPreset: (LutPresetId) -> Unit,
    onSetLutIntensity: (Float) -> Unit,
    onSetPortraitVideo: (Boolean) -> Unit,
    onSetPortraitBokehStrength: (Float) -> Unit,
    onSetAstroSubMode: (Boolean) -> Unit,
    onSelectAstroStackMode: (AstroStackMode) -> Unit,
    onToggleAstroRawDng: () -> Unit,
    onSelectHyperlapseSpeed: (HyperlapseSpeed) -> Unit,
    onToggleHyperlapseStabilization: () -> Unit,
    onSelectPanoramaMode: (PanoramaCaptureMode) -> Unit,
    onSelectMode: (CameraMode) -> Unit,
    onSelectSlowMotionRatio: (SlowMotionRatio) -> Unit,
    onSetSlowMotionFpsMode: (SlowMotionFpsMode) -> Unit,
    onSelectSlowMotionSize: (CameraSize) -> Unit,
    onSelectSlowMotionFps: (Int) -> Unit,
    onShutterClick: () -> Unit,
    onOpenGalleryClick: (Uri) -> Unit,
    modifier: Modifier = Modifier,
) {
    val motionScheme = MaterialTheme.motionScheme
    val shutterMode = if (uiState.isVideoLikeMode || uiState.isPanoramaMode) {
        ShutterButtonMode.VIDEO
    } else {
        ShutterButtonMode.PHOTO
    }
    val isShutterActive = when {
        uiState.isVideoLikeMode -> uiState.isRecordingVideo
        uiState.isPanoramaMode -> uiState.isPanoramaSweeping
        uiState.isNightMode -> uiState.isMultiFrameBusy
        else -> uiState.isCapturing
    }
    val slowMoReady = !uiState.isSlowMotionMode || uiState.resolvedSlowMotion != null
    val shutterEnabled = uiState.isStreaming &&
        slowMoReady &&
        !uiState.isPanoramaStitching &&
        uiState.multiFrameProgress !is MultiFrameCaptureProgress.Processing &&
        uiState.recordingState !is VideoRecordingState.Preparing &&
        uiState.recordingState !is VideoRecordingState.Finalizing
    val slowMoHudLabel = uiState.resolvedSlowMotion?.let { cfg ->
        "${cfg.captureFps} FPS · ${cfg.ratio.label}"
    }
    val nightOrHyperlapseHudLabel = when {
        uiState.isNightMode && uiState.isAstroSubMode -> "ASTRO"
        uiState.isNightMode -> "NIGHT HDR"
        uiState.isPanoramaMode -> if (uiState.panoramaCaptureMode == PanoramaCaptureMode.SPHERICAL_360) {
            "360°"
        } else {
            "PANO"
        }
        uiState.isHyperlapseMode -> "HYPER ${uiState.hyperlapseSettings.speed.label}"
        else -> null
    }
    val lutHudLabel = if (uiState.activeLutFilter.isActive) {
        uiState.availableLutPresets
            .firstOrNull { it.id == uiState.activeLutFilter.presetId }
            ?.shortLabel
            ?.uppercase()
    } else {
        null
    }
    val portraitHudLabel = if (uiState.isPortraitMode) {
        when (uiState.portraitBackend) {
            PortraitBackend.HARDWARE_EXTENSION_BOKEH -> "BOKEH"
            PortraitBackend.GL_BOKEH_FALLBACK -> if (uiState.isPortraitVideo) "BOKEH VID" else "BOKEH"
            null -> "BOKEH"
        }
    } else {
        null
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.surfaceContainerLowest),
    ) {
        // Placed before main interactive content and elevated via zIndex(1f) per M3 Expressive a11y spec.
        CameraModeFloatingToolbar(
            isPortrait = isPortrait,
            availableModes = uiState.availableModes,
            selectedMode = uiState.selectedMode,
            enabled = !uiState.isAnyCaptureBusy,
            onSelectMode = onSelectMode,
            modifier = if (isPortrait) {
                Modifier
                    .align(Alignment.BottomCenter)
                    .navigationBarsPadding()
                    .offset(y = -FloatingToolbarDefaults.ScreenOffset)
                    .zIndex(1f)
            } else {
                Modifier
                    .align(Alignment.CenterEnd)
                    .navigationBarsPadding()
                    .offset(x = -FloatingToolbarDefaults.ScreenOffset)
                    .zIndex(1f)
            },
        )

        // Live Camera2 preview surface + pinch zoom + spring-animated tap-to-focus reticle.
        Box(modifier = Modifier.fillMaxSize()) {
            CameraPreviewSurface(
                previewSize = uiState.previewSize,
                sensorOrientationDegrees = uiState.sensorOrientation,
                onSurfaceAvailable = onSurfaceAvailable,
                onSurfaceDestroyed = onSurfaceDestroyed,
                onTapToFocus = onTapToFocus,
                onPinchZoom = onPinchZoom,
                modifier = Modifier.fillMaxSize(),
            )
            TapToFocusOverlay(
                indicator = uiState.focusIndicator,
                modifier = Modifier.fillMaxSize(),
            )
            PanoramaGuideOverlay(
                tracking = uiState.panoramaTracking,
                modifier = Modifier.align(Alignment.Center),
            )
        }

        // Top HUD stack: flash + zoom/ID telemetry + live Pro sensor readout + recording timer.
        Column(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .statusBarsPadding(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            TopCameraHudBar(
                flashMode = uiState.flashMode,
                zoomRatio = uiState.zoomRatio,
                activePhysicalCameraId = uiState.activePhysicalCameraId,
                hardwareLevel = uiState.hardwareLevel,
                isHighResAvailable = uiState.isHighResAvailable,
                isHighResEnabled = uiState.isHighResEnabled,
                highResBadgeLabel = uiState.highResBadgeLabel,
                isSuperSteadyAvailable = uiState.isSuperSteadyAvailable,
                isSuperSteadyEnabled = uiState.isSuperSteadyEnabled,
                isLutAvailable = uiState.isLutAvailable,
                isLutSelected = uiState.isLutPanelExpanded || uiState.activeLutFilter.isActive,
                lutHudLabel = lutHudLabel,
                portraitHudLabel = portraitHudLabel,
                nightOrHyperlapseHudLabel = nightOrHyperlapseHudLabel,
                slowMoHudLabel = slowMoHudLabel,
                controlsLocked = uiState.isAnyCaptureBusy,
                onCycleFlashMode = onCycleFlashMode,
                onToggleHighRes = onToggleHighRes,
                onToggleSuperSteady = onToggleSuperSteady,
                onToggleLutPanel = onToggleLutPanel,
            )

            MultiFrameCaptureProgressPill(
                progress = uiState.multiFrameProgress,
                isAstro = uiState.isAstroSubMode,
            )

            PanoramaStitchProgressPill(
                stageLabel = uiState.panoramaStitchStage,
                progress = uiState.panoramaStitchProgress,
            )

            AnimatedVisibility(
                visible = uiState.isRecordingVideo,
                enter = fadeIn(animationSpec = motionScheme.fastEffectsSpec()),
                exit = fadeOut(animationSpec = motionScheme.fastEffectsSpec()),
            ) {
                RecordingTimerPill(recordingState = uiState.recordingState)
            }

            ProTelemetryStrip()

            AnimatedVisibility(
                visible = uiState.statusMessage != null,
                enter = fadeIn(animationSpec = motionScheme.fastEffectsSpec()),
                exit = fadeOut(animationSpec = motionScheme.defaultEffectsSpec()),
            ) {
                uiState.statusMessage?.let { message ->
                    Surface(
                        shape = MaterialTheme.shapes.largeIncreased,
                        color = MaterialTheme.colorScheme.surfaceContainerHighest.copy(alpha = 0.92f),
                        contentColor = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.padding(horizontal = 24.dp),
                    ) {
                        Text(
                            text = message,
                            style = MaterialTheme.typography.labelMediumEmphasized,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                        )
                    }
                }
            }
        }

        // Bottom control cluster: Pro manual controls + lens connected button group + shutter deck.
        Column(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .navigationBarsPadding()
                .padding(
                    bottom = if (isPortrait) {
                        FloatingToolbarDefaults.ScreenOffset + 80.dp
                    } else {
                        20.dp
                    },
                ),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            ProControlsOverlay()

            LutFilterPanel(
                visible = uiState.isLutPanelExpanded && uiState.isLutAvailable && !uiState.isRecordingBusy,
                presets = uiState.availableLutPresets,
                activeFilter = uiState.activeLutFilter,
                controlsLocked = uiState.isRecordingBusy || uiState.isCapturing,
                onSelectPreset = onSelectLutPreset,
                onIntensityChange = onSetLutIntensity,
            )

            PortraitControlsPanel(
                visible = uiState.isPortraitMode && !uiState.isAnyCaptureBusy,
                isPortraitVideo = uiState.isPortraitVideo,
                bokehStrength = uiState.portraitBokehStrength,
                backend = uiState.portraitBackend,
                hasDetectedFace = uiState.portraitHasDetectedFace,
                supportsStrengthControl = uiState.supportsPortraitStrengthControl,
                onSetPortraitVideo = onSetPortraitVideo,
                onBokehStrengthChange = onSetPortraitBokehStrength,
            )

            NightAndAstroControlsPanel(
                visible = uiState.isNightMode && !uiState.isAnyCaptureBusy,
                isAstroSubMode = uiState.isAstroSubMode,
                astroStackMode = uiState.astroStackMode,
                supportsRawDng = uiState.supportsAstroRawDng,
                saveRawDng = uiState.saveAstroRawDng,
                onSetAstroSubMode = onSetAstroSubMode,
                onSelectAstroStackMode = onSelectAstroStackMode,
                onToggleRawDng = onToggleAstroRawDng,
            )

            PanoramaControlsPanel(
                visible = uiState.isPanoramaMode && !uiState.isAnyCaptureBusy,
                captureMode = uiState.panoramaCaptureMode,
                onSelectMode = onSelectPanoramaMode,
            )

            HyperlapseControlsPanel(
                visible = uiState.isHyperlapseMode && !uiState.isRecordingBusy,
                settings = uiState.hyperlapseSettings,
                isGyroscopeAvailable = uiState.isGyroscopeAvailable,
                onSelectSpeed = onSelectHyperlapseSpeed,
                onToggleStabilize = onToggleHyperlapseStabilization,
            )

            SlowMoControlsPanel(
                visible = uiState.isSlowMotionMode && !uiState.isRecordingBusy,
                capabilities = uiState.highSpeedCapabilities,
                settings = uiState.slowMotionSettings,
                resolved = uiState.resolvedSlowMotion,
                onSelectRatio = onSelectSlowMotionRatio,
                onSetFpsMode = onSetSlowMotionFpsMode,
                onSelectSize = onSelectSlowMotionSize,
                onSelectFps = onSelectSlowMotionFps,
            )

            if (!uiState.isAnyCaptureBusy) {
                LensSwitcherBar(
                    lenses = uiState.availableLenses,
                    activeLens = uiState.activeLens,
                    onSelectLens = onSelectLens,
                )
            }

            ShutterControlRow(
                shutterMode = shutterMode,
                isShutterActive = isShutterActive,
                shutterEnabled = shutterEnabled,
                canSwitchFacing = uiState.canSwitchFacing,
                controlsLocked = uiState.isAnyCaptureBusy,
                latestMediaUri = uiState.latestMediaUri,
                onShutterClick = onShutterClick,
                onSwitchFacingClick = onSwitchFacing,
                onOpenGalleryClick = onOpenGalleryClick,
            )
        }
    }
}

private fun openInSystemGallery(
    context: android.content.Context,
    uri: Uri,
    isVideo: Boolean,
) {
    val mimeType = if (isVideo) "video/mp4" else "image/jpeg"
    val intent = Intent(Intent.ACTION_VIEW).apply {
        setDataAndType(uri, mimeType)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    runCatching { context.startActivity(intent) }
}
