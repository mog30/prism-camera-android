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
import com.mog30.prismcamera.feature.viewfinder.components.CameraModeFloatingToolbar
import com.mog30.prismcamera.feature.viewfinder.components.CameraPermissionScreen
import com.mog30.prismcamera.feature.viewfinder.components.LensSwitcherBar
import com.mog30.prismcamera.feature.viewfinder.components.ShutterControlRow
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

    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { granted ->
        viewModel.onPermissionStatusChanged(granted)
    }

    LaunchedEffect(Unit) {
        val granted = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.CAMERA,
        ) == PackageManager.PERMISSION_GRANTED
        viewModel.onPermissionStatusChanged(granted)
        if (!granted) {
            permissionLauncher.launch(Manifest.permission.CAMERA)
        }
    }

    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        val granted = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.CAMERA,
        ) == PackageManager.PERMISSION_GRANTED
        viewModel.onPermissionStatusChanged(granted)
        if (granted) {
            viewModel.onResume()
        }
    }

    LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) {
        viewModel.onPause()
    }

    if (!uiState.hasCameraPermission) {
        CameraPermissionScreen(
            onRequestPermission = { permissionLauncher.launch(Manifest.permission.CAMERA) },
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
        onSelectLens = viewModel::onSelectLens,
        onSwitchFacing = viewModel::onSwitchFacing,
        onCycleFlashMode = viewModel::onCycleFlashMode,
        onSelectMode = viewModel::onSelectMode,
        onCaptureClick = { viewModel.onCapturePhoto(deviceClockwiseDegrees) },
        onOpenGalleryClick = { uri -> openInSystemGallery(context, uri) },
        modifier = modifier,
    )
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun ViewfinderScreen(
    uiState: ViewfinderUiState,
    isPortrait: Boolean,
    onSurfaceAvailable: (android.view.Surface, com.mog30.prismcamera.core.camera.capability.CameraSize) -> Unit,
    onSurfaceDestroyed: (android.view.Surface) -> Unit,
    onTapToFocus: (Float, Float) -> Unit,
    onSelectLens: (com.mog30.prismcamera.core.camera.capability.PhysicalLensInfo) -> Unit,
    onSwitchFacing: () -> Unit,
    onCycleFlashMode: () -> Unit,
    onSelectMode: (CameraMode) -> Unit,
    onCaptureClick: () -> Unit,
    onOpenGalleryClick: (Uri) -> Unit,
    modifier: Modifier = Modifier,
) {
    val motionScheme = MaterialTheme.motionScheme

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.surfaceContainerLowest),
    ) {
        // Placed before main interactive content and elevated via zIndex(1f) per M3 Expressive a11y spec.
        CameraModeFloatingToolbar(
            isPortrait = isPortrait,
            selectedMode = uiState.selectedMode,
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

        // Live Camera2 preview surface + spring-animated tap-to-focus reticle.
        Box(modifier = Modifier.fillMaxSize()) {
            CameraPreviewSurface(
                previewSize = uiState.previewSize,
                sensorOrientationDegrees = uiState.sensorOrientation,
                onSurfaceAvailable = onSurfaceAvailable,
                onSurfaceDestroyed = onSurfaceDestroyed,
                onTapToFocus = onTapToFocus,
                modifier = Modifier.fillMaxSize(),
            )
            TapToFocusOverlay(
                indicator = uiState.focusIndicator,
                modifier = Modifier.fillMaxSize(),
            )
        }

        // Top HUD bar (flash toggle + zoom / physical ID telemetry).
        TopCameraHudBar(
            flashMode = uiState.flashMode,
            zoomRatio = uiState.zoomRatio,
            activePhysicalCameraId = uiState.activePhysicalCameraId,
            hardwareLevel = uiState.hardwareLevel,
            onCycleFlashMode = onCycleFlashMode,
            modifier = Modifier
                .align(Alignment.TopCenter)
                .statusBarsPadding(),
        )

        // Transient status / error banner using M3 Expressive Effects spring.
        AnimatedVisibility(
            visible = uiState.statusMessage != null,
            enter = fadeIn(animationSpec = motionScheme.fastEffectsSpec()),
            exit = fadeOut(animationSpec = motionScheme.defaultEffectsSpec()),
            modifier = Modifier
                .align(Alignment.TopCenter)
                .statusBarsPadding()
                .padding(top = 68.dp, start = 24.dp, end = 24.dp),
        ) {
            uiState.statusMessage?.let { message ->
                Surface(
                    shape = MaterialTheme.shapes.largeIncreased,
                    color = MaterialTheme.colorScheme.surfaceContainerHighest.copy(alpha = 0.92f),
                    contentColor = MaterialTheme.colorScheme.onSurface,
                ) {
                    Text(
                        text = message,
                        style = MaterialTheme.typography.labelMediumEmphasized,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                    )
                }
            }
        }

        // Bottom control cluster: lens connected button group + shutter deck above FloatingToolbar.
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
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            LensSwitcherBar(
                lenses = uiState.availableLenses,
                activeLens = uiState.activeLens,
                onSelectLens = onSelectLens,
            )

            ShutterControlRow(
                isCapturing = uiState.isCapturing,
                shutterEnabled = uiState.isStreaming,
                canSwitchFacing = uiState.canSwitchFacing,
                latestPhotoUri = uiState.latestPhotoUri,
                onCaptureClick = onCaptureClick,
                onSwitchFacingClick = onSwitchFacing,
                onOpenGalleryClick = onOpenGalleryClick,
            )
        }
    }
}

private fun openInSystemGallery(
    context: android.content.Context,
    uri: Uri,
) {
    val intent = Intent(Intent.ACTION_VIEW).apply {
        setDataAndType(uri, "image/jpeg")
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    runCatching { context.startActivity(intent) }
}
