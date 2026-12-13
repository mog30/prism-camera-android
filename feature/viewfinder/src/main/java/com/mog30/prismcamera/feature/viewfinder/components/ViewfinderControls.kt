package com.mog30.prismcamera.feature.viewfinder.components

import android.graphics.Bitmap
import android.net.Uri
import android.util.Size
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CameraAlt
import androidx.compose.material.icons.rounded.Cameraswitch
import androidx.compose.material.icons.rounded.ColorLens
import androidx.compose.material.icons.rounded.FlashAuto
import androidx.compose.material.icons.rounded.FlashOff
import androidx.compose.material.icons.rounded.FlashOn
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.MicOff
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material.icons.rounded.VideoStable
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonGroupDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledIconToggleButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.FloatingToolbarDefaults
import androidx.compose.material3.HorizontalFloatingToolbar
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.ToggleButton
import androidx.compose.material3.VerticalFloatingToolbar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.mog30.prismcamera.core.camera.capability.HardwareLevel
import com.mog30.prismcamera.core.camera.capability.PhysicalLensInfo
import com.mog30.prismcamera.core.camera.capture.VideoRecordingState
import com.mog30.prismcamera.core.camera.request.FlashMode
import com.mog30.prismcamera.core.camera.request.ProValueFormatter
import com.mog30.prismcamera.core.ui.components.MorphingShutterButton
import com.mog30.prismcamera.core.ui.components.ShutterButtonMode
import com.mog30.prismcamera.core.ui.theme.tabularNumbers
import com.mog30.prismcamera.feature.viewfinder.CameraMode
import com.mog30.prismcamera.feature.viewfinder.FocusIndicatorState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Top HUD strip: expressive flash toggle button and translucent telemetry pill (zoom + active
 * physical sensor ID / hardware level).
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun TopCameraHudBar(
    flashMode: FlashMode,
    zoomRatio: Float,
    activePhysicalCameraId: String?,
    hardwareLevel: HardwareLevel?,
    isHighResAvailable: Boolean,
    isHighResEnabled: Boolean,
    highResBadgeLabel: String?,
    isSuperSteadyAvailable: Boolean,
    isSuperSteadyEnabled: Boolean,
    isLutAvailable: Boolean,
    isLutSelected: Boolean,
    lutHudLabel: String?,
    portraitHudLabel: String?,
    nightOrHyperlapseHudLabel: String?,
    slowMoHudLabel: String?,
    controlsLocked: Boolean,
    onCycleFlashMode: () -> Unit,
    onToggleHighRes: () -> Unit,
    onToggleSuperSteady: () -> Unit,
    onToggleLutPanel: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val flashIcon = when (flashMode) {
        FlashMode.OFF -> Icons.Rounded.FlashOff
        FlashMode.AUTO -> Icons.Rounded.FlashAuto
        FlashMode.ON -> Icons.Rounded.FlashOn
    }
    val flashDescription = when (flashMode) {
        FlashMode.OFF -> "Flash off"
        FlashMode.AUTO -> "Flash auto"
        FlashMode.ON -> "Flash on"
    }

    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            FilledIconToggleButton(
                checked = flashMode != FlashMode.OFF,
                onCheckedChange = { onCycleFlashMode() },
                shapes = IconButtonDefaults.toggleableShapes(),
                modifier = Modifier.size(
                    IconButtonDefaults.smallContainerSize(
                        widthOption = IconButtonDefaults.IconButtonWidthOption.Uniform,
                    ),
                ),
            ) {
                Icon(
                    imageVector = flashIcon,
                    contentDescription = flashDescription,
                )
            }

            if (isHighResAvailable && highResBadgeLabel != null) {
                ToggleButton(
                    checked = isHighResEnabled,
                    enabled = !controlsLocked,
                    onCheckedChange = { onToggleHighRes() },
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                ) {
                    Text(
                        text = highResBadgeLabel,
                        style = MaterialTheme.typography.labelMediumEmphasized.tabularNumbers(),
                    )
                }
            }

            if (isSuperSteadyAvailable) {
                FilledIconToggleButton(
                    checked = isSuperSteadyEnabled,
                    enabled = !controlsLocked,
                    onCheckedChange = { onToggleSuperSteady() },
                    shapes = IconButtonDefaults.toggleableShapes(),
                    modifier = Modifier.size(
                        IconButtonDefaults.smallContainerSize(
                            widthOption = IconButtonDefaults.IconButtonWidthOption.Uniform,
                        ),
                    ),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.VideoStable,
                        contentDescription = if (isSuperSteadyEnabled) {
                            "Super-Steady on"
                        } else {
                            "Super-Steady off"
                        },
                    )
                }
            }

            if (isLutAvailable) {
                FilledIconToggleButton(
                    checked = isLutSelected,
                    enabled = !controlsLocked,
                    onCheckedChange = { onToggleLutPanel() },
                    shapes = IconButtonDefaults.toggleableShapes(),
                    modifier = Modifier.size(
                        IconButtonDefaults.smallContainerSize(
                            widthOption = IconButtonDefaults.IconButtonWidthOption.Uniform,
                        ),
                    ),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.ColorLens,
                        contentDescription = if (isLutSelected) {
                            "Live 3D LUT filter active"
                        } else {
                            "Open Live 3D LUT filters"
                        },
                    )
                }
            }
        }

        Surface(
            shape = MaterialTheme.shapes.largeIncreased,
            color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.80f),
            contentColor = MaterialTheme.colorScheme.onSurface,
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = String.format(Locale.US, "%.1fx", zoomRatio),
                    style = MaterialTheme.typography.labelMediumEmphasized.tabularNumbers(),
                    color = MaterialTheme.colorScheme.primary,
                )
                if (isHighResEnabled) {
                    Text(
                        text = "HI-RES",
                        style = MaterialTheme.typography.labelSmall.tabularNumbers(),
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
                if (isSuperSteadyEnabled) {
                    Text(
                        text = "STEADY",
                        style = MaterialTheme.typography.labelSmall.tabularNumbers(),
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
                if (portraitHudLabel != null) {
                    Text(
                        text = portraitHudLabel,
                        style = MaterialTheme.typography.labelSmall.tabularNumbers(),
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
                if (nightOrHyperlapseHudLabel != null) {
                    Text(
                        text = nightOrHyperlapseHudLabel,
                        style = MaterialTheme.typography.labelSmall.tabularNumbers(),
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
                if (lutHudLabel != null) {
                    Text(
                        text = lutHudLabel,
                        style = MaterialTheme.typography.labelSmall.tabularNumbers(),
                        color = MaterialTheme.colorScheme.tertiary,
                    )
                }
                if (slowMoHudLabel != null) {
                    Text(
                        text = slowMoHudLabel,
                        style = MaterialTheme.typography.labelSmall.tabularNumbers(),
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
                if (activePhysicalCameraId != null) {
                    Text(
                        text = "ID $activePhysicalCameraId",
                        style = MaterialTheme.typography.labelMediumEmphasized.tabularNumbers(),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (hardwareLevel != null) {
                    Text(
                        text = hardwareLevel.name,
                        style = MaterialTheme.typography.labelSmall.tabularNumbers(),
                        color = MaterialTheme.colorScheme.secondary,
                    )
                }
            }
        }
    }
}

/**
 * Connected Button Group for switching physical camera modules (`0.6x / 1x / 2x / 5x`).
 *
 * Strictly uses `Row` + `ToggleButton` with [ButtonGroupDefaults.connectedLeadingButtonShapes],
 * [ButtonGroupDefaults.connectedMiddleButtonShapes], [ButtonGroupDefaults.connectedTrailingButtonShapes],
 * and [Role.RadioButton] per UI_GUIDELINES.md (never SegmentedButton).
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun LensSwitcherBar(
    lenses: List<PhysicalLensInfo>,
    activeLens: PhysicalLensInfo?,
    onSelectLens: (PhysicalLensInfo) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (lenses.isEmpty()) return

    Surface(
        modifier = modifier,
        shape = MaterialTheme.shapes.extraLarge,
        color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.72f),
    ) {
        Row(
            modifier = Modifier.padding(4.dp),
            horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            lenses.forEachIndexed { index, lens ->
                val isSelected = activeLens?.physicalCameraId == lens.physicalCameraId &&
                    activeLens.logicalCameraId == lens.logicalCameraId

                val buttonShapes = when {
                    lenses.size == 1 -> null
                    index == 0 -> ButtonGroupDefaults.connectedLeadingButtonShapes()
                    index == lenses.lastIndex -> ButtonGroupDefaults.connectedTrailingButtonShapes()
                    else -> ButtonGroupDefaults.connectedMiddleButtonShapes()
                }

                if (buttonShapes != null) {
                    ToggleButton(
                        checked = isSelected,
                        onCheckedChange = { if (!isSelected) onSelectLens(lens) },
                        shapes = buttonShapes,
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                        modifier = Modifier.semantics { role = Role.RadioButton },
                    ) {
                        Text(
                            text = lens.zoomLabel,
                            style = MaterialTheme.typography.labelMediumEmphasized.tabularNumbers(),
                        )
                    }
                } else {
                    ToggleButton(
                        checked = isSelected,
                        onCheckedChange = { if (!isSelected) onSelectLens(lens) },
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                        modifier = Modifier.semantics { role = Role.RadioButton },
                    ) {
                        Text(
                            text = lens.zoomLabel,
                            style = MaterialTheme.typography.labelMediumEmphasized.tabularNumbers(),
                        )
                    }
                }
            }
        }
    }
}

/**
 * Primary capture deck: latest media thumbnail, morphing shutter button (Photo or Video),
 * and front/back camera flip button.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun ShutterControlRow(
    shutterMode: ShutterButtonMode,
    isShutterActive: Boolean,
    shutterEnabled: Boolean,
    canSwitchFacing: Boolean,
    controlsLocked: Boolean,
    latestMediaUri: Uri?,
    onShutterClick: () -> Unit,
    onSwitchFacingClick: () -> Unit,
    onOpenGalleryClick: (Uri) -> Unit,
    modifier: Modifier = Modifier,
) {
    var flipRotationTarget by remember { mutableFloatStateOf(0f) }
    val flipIconRotation by animateFloatAsState(
        targetValue = flipRotationTarget,
        animationSpec = MaterialTheme.motionScheme.defaultSpatialSpec(),
        label = "cameraFlipRotation",
    )

    val shutterDescription = when (shutterMode) {
        ShutterButtonMode.PHOTO -> "Capture photo"
        ShutterButtonMode.VIDEO -> if (isShutterActive) "Stop recording" else "Start recording"
    }

    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 28.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        LatestPhotoThumbnailButton(
            latestPhotoUri = latestMediaUri,
            enabled = !controlsLocked,
            onOpenGalleryClick = onOpenGalleryClick,
        )

        MorphingShutterButton(
            mode = shutterMode,
            isActive = isShutterActive,
            enabled = shutterEnabled,
            contentDescriptionText = shutterDescription,
            onClick = onShutterClick,
        )

        FilledTonalIconButton(
            onClick = {
                flipRotationTarget += 180f
                onSwitchFacingClick()
            },
            enabled = canSwitchFacing && !controlsLocked,
            shapes = IconButtonDefaults.shapes(),
            modifier = Modifier.size(
                IconButtonDefaults.mediumContainerSize(
                    widthOption = IconButtonDefaults.IconButtonWidthOption.Uniform,
                ),
            ),
        ) {
            Icon(
                imageVector = Icons.Rounded.Cameraswitch,
                contentDescription = "Switch camera facing",
                modifier = Modifier.graphicsLayer { rotationZ = flipIconRotation },
            )
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun RecordingTimerPill(
    recordingState: VideoRecordingState,
    modifier: Modifier = Modifier,
) {
    val active = recordingState as? VideoRecordingState.Recording ?: return
    val totalSeconds = active.elapsedMs / 1_000L
    val minutes = totalSeconds / 60L
    val seconds = totalSeconds % 60L
    val timerText = if (active.hyperlapseSpeedMultiplier != null) {
        val outSeconds = active.outputElapsedMs / 1_000L
        val outMin = outSeconds / 60L
        val outSec = outSeconds % 60L
        String.format(Locale.US, "%02d:%02d → %02d:%02d", minutes, seconds, outMin, outSec)
    } else {
        String.format(Locale.US, "%02d:%02d", minutes, seconds)
    }

    Surface(
        modifier = modifier,
        shape = MaterialTheme.shapes.largeIncreased,
        color = MaterialTheme.colorScheme.surfaceContainerHighest.copy(alpha = 0.88f),
        contentColor = MaterialTheme.colorScheme.onSurface,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(8.dp)
                    .clip(MaterialTheme.shapes.extraSmall)
                    .background(MaterialTheme.colorScheme.error),
            )
            Text(
                text = timerText,
                style = MaterialTheme.typography.labelMediumEmphasized.tabularNumbers(),
                color = MaterialTheme.colorScheme.error,
            )
            val detailsText = buildString {
                append(ProValueFormatter.formatResolution(active.size))
                append(" · ")
                append(active.targetFps)
                append(" FPS")
                active.slowdownLabel?.let { ratio ->
                    append(" · ")
                    append(ratio)
                }
            }
            Text(
                text = detailsText,
                style = MaterialTheme.typography.labelSmall.tabularNumbers(),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Icon(
                imageVector = if (active.hasAudio) Icons.Rounded.Mic else Icons.Rounded.MicOff,
                contentDescription = if (active.hasAudio) "Audio enabled" else "Audio muted",
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(14.dp),
            )
        }
    }
}

@Composable
private fun LatestPhotoThumbnailButton(
    latestPhotoUri: Uri?,
    enabled: Boolean,
    onOpenGalleryClick: (Uri) -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    var thumbnailBitmap by remember { mutableStateOf<Bitmap?>(null) }

    LaunchedEffect(latestPhotoUri) {
        thumbnailBitmap = if (latestPhotoUri != null) {
            withContext(Dispatchers.IO) {
                runCatching {
                    context.contentResolver.loadThumbnail(latestPhotoUri, Size(128, 128), null)
                }.getOrNull()
            }
        } else {
            null
        }
    }

    val shape = MaterialTheme.shapes.large
    Surface(
        modifier = modifier
            .size(56.dp)
            .clip(shape)
            .semantics {
                role = Role.Button
                contentDescription = "Open latest media"
            }
            .clickable(enabled = enabled && latestPhotoUri != null) {
                latestPhotoUri?.let(onOpenGalleryClick)
            },
        shape = shape,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        val bitmap = thumbnailBitmap
        if (bitmap != null) {
            Image(
                bitmap = bitmap.asImageBitmap(),
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        } else {
            Box(
                modifier = Modifier.fillMaxSize(),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Rounded.PhotoLibrary,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

/**
 * Mode selector rendered as [HorizontalFloatingToolbar] in portrait and [VerticalFloatingToolbar]
 * in landscape, strictly using [FloatingToolbarDefaults].
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun CameraModeFloatingToolbar(
    isPortrait: Boolean,
    availableModes: List<CameraMode>,
    selectedMode: CameraMode,
    enabled: Boolean,
    onSelectMode: (CameraMode) -> Unit,
    modifier: Modifier = Modifier,
) {
    val toolbarColors = FloatingToolbarDefaults.standardFloatingToolbarColors()
    val contentPadding = FloatingToolbarDefaults.ContentPadding

    if (isPortrait) {
        HorizontalFloatingToolbar(
            expanded = true,
            colors = toolbarColors,
            contentPadding = contentPadding,
            modifier = modifier.padding(horizontal = 12.dp),
        ) {
            Row(
                modifier = Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                availableModes.forEach { mode ->
                    val selected = mode == selectedMode
                    ToggleButton(
                        checked = selected,
                        enabled = enabled,
                        onCheckedChange = { if (!selected) onSelectMode(mode) },
                        modifier = Modifier.semantics { role = Role.RadioButton },
                    ) {
                        Text(
                            text = mode.label,
                            style = MaterialTheme.typography.labelLargeEmphasized,
                        )
                    }
                }
            }
        }
    } else {
        VerticalFloatingToolbar(
            expanded = true,
            colors = toolbarColors,
            contentPadding = contentPadding,
            modifier = modifier.padding(vertical = 12.dp),
        ) {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(4.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                availableModes.forEach { mode ->
                    val selected = mode == selectedMode
                    ToggleButton(
                        checked = selected,
                        enabled = enabled,
                        onCheckedChange = { if (!selected) onSelectMode(mode) },
                        modifier = Modifier.semantics { role = Role.RadioButton },
                    ) {
                        Text(
                            text = mode.label,
                            style = MaterialTheme.typography.labelLargeEmphasized,
                        )
                    }
                }
            }
        }
    }
}

/**
 * Spring-animated tap-to-focus reticle positioned at normalized preview coordinates.
 * Uses Spatial spring for scale and Effects spring for alpha per UI_GUIDELINES.md.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun TapToFocusOverlay(
    indicator: FocusIndicatorState?,
    modifier: Modifier = Modifier,
) {
    val motionScheme = MaterialTheme.motionScheme
    val reticleSize = 72.dp
    val reticleSizePx = with(LocalDensity.current) { reticleSize.toPx() }

    BoxWithConstraints(modifier = modifier.fillMaxSize()) {
        val maxWidthPx = constraints.maxWidth.toFloat()
        val maxHeightPx = constraints.maxHeight.toFloat()

        AnimatedVisibility(
            visible = indicator != null,
            enter = fadeIn(animationSpec = motionScheme.fastEffectsSpec()) +
                scaleIn(
                    initialScale = 1.35f,
                    animationSpec = motionScheme.fastSpatialSpec(),
                ),
            exit = fadeOut(animationSpec = motionScheme.defaultEffectsSpec()) +
                scaleOut(
                    targetScale = 0.85f,
                    animationSpec = motionScheme.fastSpatialSpec(),
                ),
        ) {
            val active = indicator ?: return@AnimatedVisibility
            val offsetX = (active.normalizedX * maxWidthPx - reticleSizePx / 2f).roundToInt()
            val offsetY = (active.normalizedY * maxHeightPx - reticleSizePx / 2f).roundToInt()

            Surface(
                modifier = Modifier
                    .offset { IntOffset(offsetX, offsetY) }
                    .size(reticleSize),
                shape = MaterialTheme.shapes.largeIncreased,
                color = MaterialTheme.colorScheme.primary.copy(alpha = 0.12f),
                border = BorderStroke(2.dp, MaterialTheme.colorScheme.primary),
            ) {}
        }
    }
}

/**
 * Dark Material 3 Expressive permission prompt shown until CAMERA permission is granted.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun CameraPermissionScreen(
    onRequestPermission: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.surfaceContainerLowest)
            .padding(24.dp),
        contentAlignment = Alignment.Center,
    ) {
        Surface(
            modifier = Modifier.widthIn(max = 360.dp),
            shape = MaterialTheme.shapes.extraLargeIncreased,
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            contentColor = MaterialTheme.colorScheme.onSurface,
        ) {
            Column(
                modifier = Modifier.padding(24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Surface(
                    shape = MaterialTheme.shapes.largeIncreased,
                    color = MaterialTheme.colorScheme.primaryContainer,
                    contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                    modifier = Modifier.size(56.dp),
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = Icons.Rounded.CameraAlt,
                            contentDescription = null,
                        )
                    }
                }
                Spacer(modifier = Modifier.height(16.dp))
                Text(
                    text = "Camera access required",
                    style = MaterialTheme.typography.titleMediumEmphasized,
                    textAlign = TextAlign.Center,
                )
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = "Prism uses Android Camera2 directly to access your physical lenses and capture photos.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )
                Spacer(modifier = Modifier.height(20.dp))
                Button(onClick = onRequestPermission) {
                    Text(
                        text = "Allow camera",
                        style = MaterialTheme.typography.labelLargeEmphasized,
                    )
                }
            }
        }
    }
}
