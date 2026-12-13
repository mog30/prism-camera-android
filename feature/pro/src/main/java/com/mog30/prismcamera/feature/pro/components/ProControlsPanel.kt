package com.mog30.prismcamera.feature.pro.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.ButtonGroupDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.ToggleButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mog30.prismcamera.core.camera.capability.CameraSize
import com.mog30.prismcamera.core.camera.request.ColorTemperatureConverter
import com.mog30.prismcamera.core.camera.request.LiveCameraTelemetry
import com.mog30.prismcamera.core.camera.request.ProValueFormatter
import com.mog30.prismcamera.core.ui.theme.tabularNumbers
import com.mog30.prismcamera.feature.pro.ProControlTab
import com.mog30.prismcamera.feature.pro.ProControlsUiState
import com.mog30.prismcamera.feature.pro.ProControlsViewModel
import com.mog30.prismcamera.feature.pro.ProParameterSteps
import org.koin.androidx.compose.koinViewModel
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Compact live telemetry strip rendered beneath the top HUD in Pro Photo / Pro Video modes.
 * Strictly enforces tabular numerals (`tnum`) so live sensor readouts never jitter.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun ProTelemetryStrip(
    modifier: Modifier = Modifier,
    viewModel: ProControlsViewModel = koinViewModel(),
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val motionScheme = MaterialTheme.motionScheme

    AnimatedVisibility(
        visible = uiState.isVisible,
        enter = fadeIn(animationSpec = motionScheme.fastEffectsSpec()),
        exit = fadeOut(animationSpec = motionScheme.fastEffectsSpec()),
        modifier = modifier,
    ) {
        ProTelemetryContent(telemetry = uiState.telemetry)
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun ProTelemetryContent(
    telemetry: LiveCameraTelemetry,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier,
        shape = MaterialTheme.shapes.largeIncreased,
        color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.78f),
        contentColor = MaterialTheme.colorScheme.onSurface,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            telemetry.iso?.let { iso ->
                Text(
                    text = ProValueFormatter.formatIso(iso),
                    style = MaterialTheme.typography.labelSmall.tabularNumbers(),
                )
            }
            telemetry.exposureTimeNs?.let { expNs ->
                Text(
                    text = ProValueFormatter.formatShutterSpeed(expNs),
                    style = MaterialTheme.typography.labelSmall.tabularNumbers(),
                )
            }
            telemetry.aperture?.let { aperture ->
                Text(
                    text = String.format(Locale.US, "f/%.1f", aperture),
                    style = MaterialTheme.typography.labelSmall.tabularNumbers(),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            telemetry.estimatedWhiteBalanceKelvin?.let { kelvin ->
                Text(
                    text = ProValueFormatter.formatKelvin(kelvin),
                    style = MaterialTheme.typography.labelSmall.tabularNumbers(),
                    color = MaterialTheme.colorScheme.secondary,
                )
            }
        }
    }
}

/**
 * Complete Material 3 Expressive Pro Photo & Pro Video manual control overlay.
 * Binds directly to [ProControlsViewModel] so `:feature:viewfinder` stays decoupled from Pro logic.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun ProControlsOverlay(
    modifier: Modifier = Modifier,
    viewModel: ProControlsViewModel = koinViewModel(),
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val motionScheme = MaterialTheme.motionScheme

    AnimatedVisibility(
        visible = uiState.isVisible,
        enter = fadeIn(animationSpec = motionScheme.fastEffectsSpec()) +
            expandVertically(animationSpec = motionScheme.defaultSpatialSpec()),
        exit = fadeOut(animationSpec = motionScheme.fastEffectsSpec()) +
            shrinkVertically(animationSpec = motionScheme.defaultSpatialSpec()),
        modifier = modifier,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            // Precision drawer for the currently selected Pro parameter.
            AnimatedVisibility(
                visible = uiState.selectedTab != null,
                enter = fadeIn(animationSpec = motionScheme.fastEffectsSpec()) +
                    expandVertically(animationSpec = motionScheme.fastSpatialSpec()),
                exit = fadeOut(animationSpec = motionScheme.fastEffectsSpec()) +
                    shrinkVertically(animationSpec = motionScheme.fastSpatialSpec()),
            ) {
                val activeTab = uiState.selectedTab ?: return@AnimatedVisibility
                ProParameterDrawer(
                    tab = activeTab,
                    uiState = uiState,
                    onSetIso = viewModel::onSetIso,
                    onSetExposureTimeNs = viewModel::onSetExposureTimeNs,
                    onSetEvIndex = viewModel::onSetEvIndex,
                    onSetFocusDiopters = viewModel::onSetFocusDiopters,
                    onSetWhiteBalanceKelvin = viewModel::onSetWhiteBalanceKelvin,
                    onSetPhotoResolution = viewModel::onSetPhotoResolution,
                    onSetVideoResolution = viewModel::onSetVideoResolution,
                    onSetVideoTargetFps = viewModel::onSetVideoTargetFps,
                    onToggleHighRes = viewModel::onToggleHighRes,
                )
            }

            // Parameter selector strip.
            ProParameterTabRow(
                uiState = uiState,
                onToggleTab = viewModel::onToggleTab,
                onResetAll = viewModel::onResetAll,
            )
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun ProParameterTabRow(
    uiState: ProControlsUiState,
    onToggleTab: (ProControlTab) -> Unit,
    onResetAll: () -> Unit,
) {
    val scrollState = rememberScrollState()

    Surface(
        shape = MaterialTheme.shapes.extraLarge,
        color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.84f),
        contentColor = MaterialTheme.colorScheme.onSurface,
    ) {
        Row(
            modifier = Modifier
                .horizontalScroll(scrollState)
                .padding(horizontal = 8.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            ProControlTab.entries.forEach { tab ->
                val enabled = when (tab) {
                    ProControlTab.ISO, ProControlTab.SHUTTER -> uiState.capabilities.supportsManualExposure
                    ProControlTab.EV -> uiState.capabilities.supportsExposureCompensation
                    ProControlTab.FOCUS -> uiState.capabilities.supportsManualFocus
                    ProControlTab.WB -> uiState.capabilities.supportsManualWhiteBalance
                    ProControlTab.FORMAT -> !uiState.isRecordingLocked &&
                        (if (uiState.isVideoMode) {
                            uiState.effectiveVideoProfiles.isNotEmpty()
                        } else {
                            uiState.effectivePhotoSizes.isNotEmpty()
                        })
                }
                val isOpen = uiState.selectedTab == tab
                val isOverridden = isTabOverridden(tab, uiState)
                val valueSummary = summarizeTabValue(tab, uiState)

                ToggleButton(
                    checked = isOpen || isOverridden,
                    enabled = enabled,
                    onCheckedChange = { onToggleTab(tab) },
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(
                            text = if (tab == ProControlTab.FORMAT && uiState.isVideoMode) "VID" else tab.shortLabel,
                            style = MaterialTheme.typography.labelSmall,
                        )
                        Text(
                            text = valueSummary,
                            style = MaterialTheme.typography.labelMediumEmphasized.tabularNumbers(),
                        )
                    }
                }
            }

            if (uiState.hasAnyManualOverride && !uiState.isRecordingLocked) {
                FilledTonalIconButton(
                    onClick = onResetAll,
                    shapes = IconButtonDefaults.shapes(),
                    modifier = Modifier.size(
                        IconButtonDefaults.smallContainerSize(
                            widthOption = IconButtonDefaults.IconButtonWidthOption.Uniform,
                        ),
                    ),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Refresh,
                        contentDescription = "Reset Pro parameters to Auto",
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun ProParameterDrawer(
    tab: ProControlTab,
    uiState: ProControlsUiState,
    onSetIso: (Int?) -> Unit,
    onSetExposureTimeNs: (Long?) -> Unit,
    onSetEvIndex: (Int) -> Unit,
    onSetFocusDiopters: (Float?) -> Unit,
    onSetWhiteBalanceKelvin: (Int?) -> Unit,
    onSetPhotoResolution: (CameraSize?) -> Unit,
    onSetVideoResolution: (CameraSize?) -> Unit,
    onSetVideoTargetFps: (Int?) -> Unit,
    onToggleHighRes: (Boolean) -> Unit,
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.extraLargeIncreased,
        color = MaterialTheme.colorScheme.surfaceContainerHighest.copy(alpha = 0.90f),
        contentColor = MaterialTheme.colorScheme.onSurface,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp),
        ) {
            when (tab) {
                ProControlTab.ISO -> IsoControlContent(uiState, onSetIso)
                ProControlTab.SHUTTER -> ShutterControlContent(uiState, onSetExposureTimeNs)
                ProControlTab.EV -> EvControlContent(uiState, onSetEvIndex)
                ProControlTab.FOCUS -> FocusControlContent(uiState, onSetFocusDiopters)
                ProControlTab.WB -> WhiteBalanceControlContent(uiState, onSetWhiteBalanceKelvin)
                ProControlTab.FORMAT -> FormatControlContent(
                    uiState = uiState,
                    onSetPhotoResolution = onSetPhotoResolution,
                    onSetVideoResolution = onSetVideoResolution,
                    onSetVideoTargetFps = onSetVideoTargetFps,
                    onToggleHighRes = onToggleHighRes,
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun DrawerHeader(
    title: String,
    valueText: String,
    isAuto: Boolean,
    onResetAuto: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.labelMediumEmphasized,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                text = valueText,
                style = MaterialTheme.typography.titleMediumEmphasized.tabularNumbers(),
                color = MaterialTheme.colorScheme.primary,
            )
        }
        ToggleButton(
            checked = isAuto,
            onCheckedChange = { if (!isAuto) onResetAuto() },
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
        ) {
            Text(
                text = "AUTO",
                style = MaterialTheme.typography.labelMediumEmphasized,
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ProParameterSlider(
    value: Float,
    valueRange: ClosedFloatingPointRange<Float>,
    steps: Int = 0,
    onValueChange: (Float) -> Unit,
) {
    val clampedInitial = value.coerceIn(valueRange.start, valueRange.endInclusive)
    val sliderState = remember(valueRange, steps) {
        SliderState(
            clampedInitial,
            steps,
            valueRange,
        )
    }

    LaunchedEffect(value, valueRange) {
        val clamped = value.coerceIn(valueRange.start, valueRange.endInclusive)
        if (abs(sliderState.value - clamped) > 1e-4f) {
            sliderState.value = clamped
        }
    }

    Slider(
        state = sliderState,
        onValueChange = { updated ->
            sliderState.value = updated
            onValueChange(updated)
        },
    )
}

@Composable
private fun IsoControlContent(
    uiState: ProControlsUiState,
    onSetIso: (Int?) -> Unit,
) {
    val steps = uiState.isoSteps
    if (steps.isEmpty()) return

    val currentIso = uiState.settings.iso ?: uiState.telemetry.iso ?: steps.first()
    val currentIndex = ProParameterSteps.nearestIndex(steps, currentIso) { a, b -> (a - b).toDouble() }

    DrawerHeader(
        title = "ISO",
        valueText = if (uiState.settings.iso == null) {
            "AUTO ($currentIso)"
        } else {
            ProValueFormatter.formatIso(currentIso)
        },
        isAuto = uiState.settings.iso == null,
        onResetAuto = { onSetIso(null) },
    )
    ProParameterSlider(
        value = currentIndex.toFloat(),
        onValueChange = { raw ->
            val idx = raw.roundToInt().coerceIn(0, steps.lastIndex)
            onSetIso(steps[idx])
        },
        valueRange = 0f..steps.lastIndex.toFloat().coerceAtLeast(1f),
        steps = (steps.size - 2).coerceAtLeast(0),
    )
}

@Composable
private fun ShutterControlContent(
    uiState: ProControlsUiState,
    onSetExposureTimeNs: (Long?) -> Unit,
) {
    val steps = uiState.shutterStepsNs
    if (steps.isEmpty()) return

    val currentExp = uiState.settings.exposureTimeNs ?: uiState.telemetry.exposureTimeNs ?: steps.first()
    val currentIndex = ProParameterSteps.nearestIndex(steps, currentExp) { a, b -> (a - b).toDouble() }

    DrawerHeader(
        title = "Shutter",
        valueText = if (uiState.settings.exposureTimeNs == null) {
            "AUTO (${ProValueFormatter.formatShutterSpeed(currentExp)})"
        } else {
            ProValueFormatter.formatShutterSpeed(currentExp)
        },
        isAuto = uiState.settings.exposureTimeNs == null,
        onResetAuto = { onSetExposureTimeNs(null) },
    )
    ProParameterSlider(
        value = currentIndex.toFloat(),
        onValueChange = { raw ->
            val idx = raw.roundToInt().coerceIn(0, steps.lastIndex)
            onSetExposureTimeNs(steps[idx])
        },
        valueRange = 0f..steps.lastIndex.toFloat().coerceAtLeast(1f),
        steps = (steps.size - 2).coerceAtLeast(0),
    )
}

@Composable
private fun EvControlContent(
    uiState: ProControlsUiState,
    onSetEvIndex: (Int) -> Unit,
) {
    val range = uiState.capabilities.aeCompensationRange
    val stepEv = uiState.capabilities.aeCompensationStepEv
    val currentEvIndex = uiState.settings.exposureCompensationIndex
    val lockedByManualAe = uiState.settings.isManualExposure

    DrawerHeader(
        title = "EV",
        valueText = if (lockedByManualAe) {
            "Manual AE"
        } else {
            ProValueFormatter.formatEv(currentEvIndex, stepEv)
        },
        isAuto = !lockedByManualAe && currentEvIndex == 0,
        onResetAuto = { onSetEvIndex(0) },
    )
    ProParameterSlider(
        value = currentEvIndex.toFloat(),
        onValueChange = { raw ->
            onSetEvIndex(raw.roundToInt().coerceIn(range.first, range.last))
        },
        valueRange = range.first.toFloat()..range.last.toFloat(),
        steps = ((range.last - range.first) - 1).coerceAtLeast(0),
    )
}

@Composable
private fun FocusControlContent(
    uiState: ProControlsUiState,
    onSetFocusDiopters: (Float?) -> Unit,
) {
    val maxDiopters = uiState.capabilities.minFocusDistanceDiopters.coerceAtLeast(0.1f)
    val currentFocus = uiState.settings.focusDistanceDiopters
        ?: uiState.telemetry.focusDistanceDiopters
        ?: 0f

    DrawerHeader(
        title = "Focus",
        valueText = if (uiState.settings.focusDistanceDiopters == null) {
            "AF (${ProValueFormatter.formatFocusDiopters(currentFocus)})"
        } else {
            ProValueFormatter.formatFocusDiopters(currentFocus)
        },
        isAuto = uiState.settings.focusDistanceDiopters == null,
        onResetAuto = { onSetFocusDiopters(null) },
    )
    ProParameterSlider(
        value = currentFocus.coerceIn(0f, maxDiopters),
        onValueChange = { diopters ->
            onSetFocusDiopters(diopters.coerceIn(0f, maxDiopters))
        },
        valueRange = 0f..maxDiopters,
    )
}

@Composable
private fun WhiteBalanceControlContent(
    uiState: ProControlsUiState,
    onSetWhiteBalanceKelvin: (Int?) -> Unit,
) {
    val currentKelvin = uiState.settings.whiteBalanceKelvin
        ?: uiState.telemetry.estimatedWhiteBalanceKelvin
        ?: ColorTemperatureConverter.NEUTRAL_DAYLIGHT_KELVIN

    DrawerHeader(
        title = "WB",
        valueText = if (uiState.settings.whiteBalanceKelvin == null) {
            "AWB (${ProValueFormatter.formatKelvin(currentKelvin)})"
        } else {
            ProValueFormatter.formatKelvin(currentKelvin)
        },
        isAuto = uiState.settings.whiteBalanceKelvin == null,
        onResetAuto = { onSetWhiteBalanceKelvin(null) },
    )
    ProParameterSlider(
        value = currentKelvin.toFloat(),
        onValueChange = { raw ->
            val snapped = ((raw / 100f).roundToInt() * 100)
                .coerceIn(ColorTemperatureConverter.MIN_KELVIN, ColorTemperatureConverter.MAX_KELVIN)
            onSetWhiteBalanceKelvin(snapped)
        },
        valueRange = ColorTemperatureConverter.MIN_KELVIN.toFloat()..
            ColorTemperatureConverter.MAX_KELVIN.toFloat(),
    )
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun FormatControlContent(
    uiState: ProControlsUiState,
    onSetPhotoResolution: (CameraSize?) -> Unit,
    onSetVideoResolution: (CameraSize?) -> Unit,
    onSetVideoTargetFps: (Int?) -> Unit,
    onToggleHighRes: (Boolean) -> Unit,
) {
    if (!uiState.isVideoMode) {
        val photoSizes = uiState.effectivePhotoSizes
        val selectedSize = uiState.settings.photoResolution ?: photoSizes.firstOrNull()
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = if (uiState.isHighResActive) "High-Res photo (px)" else "Photo resolution (px)",
                style = MaterialTheme.typography.labelMediumEmphasized,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (uiState.isHighResAvailable) {
                ToggleButton(
                    checked = uiState.isHighResActive,
                    onCheckedChange = onToggleHighRes,
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                ) {
                    Text(
                        text = uiState.highResToggleLabel ?: "HI-RES",
                        style = MaterialTheme.typography.labelMediumEmphasized.tabularNumbers(),
                    )
                }
            }
        }
        Spacer(modifier = Modifier.height(8.dp))
        Row(
            modifier = Modifier.horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            photoSizes.take(8).forEach { size ->
                val selected = size == selectedSize
                ToggleButton(
                    checked = selected,
                    onCheckedChange = { if (!selected) onSetPhotoResolution(size) },
                    modifier = Modifier.semantics { role = Role.RadioButton },
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(
                            text = ProValueFormatter.formatResolution(size),
                            style = MaterialTheme.typography.labelMediumEmphasized.tabularNumbers(),
                        )
                        Text(
                            text = ProValueFormatter.formatMegapixels(size),
                            style = MaterialTheme.typography.labelSmall.tabularNumbers(),
                        )
                    }
                }
            }
        }
        return
    }

    val profiles = uiState.effectiveVideoProfiles
    val activeProfile = uiState.activeVideoProfile
    val targetFpsOptions = activeProfile?.availableTargetFps.orEmpty()
    val activeFps = uiState.settings.videoTargetFps
        ?: activeProfile?.bestFpsRangeFor(30)?.last
        ?: targetFpsOptions.lastOrNull()

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = if (uiState.isHighResActive) "High-Res video (px)" else "Video resolution (px)",
            style = MaterialTheme.typography.labelMediumEmphasized,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (uiState.isHighResAvailable) {
            ToggleButton(
                checked = uiState.isHighResActive,
                onCheckedChange = onToggleHighRes,
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
            ) {
                Text(
                    text = uiState.highResToggleLabel ?: "HI-RES",
                    style = MaterialTheme.typography.labelMediumEmphasized.tabularNumbers(),
                )
            }
        }
    }
    Spacer(modifier = Modifier.height(6.dp))
    Row(
        modifier = Modifier.horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        profiles.take(8).forEach { profile ->
            val selected = profile.size == activeProfile?.size
            ToggleButton(
                checked = selected,
                onCheckedChange = { if (!selected) onSetVideoResolution(profile.size) },
                modifier = Modifier.semantics { role = Role.RadioButton },
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
            ) {
                Text(
                    text = ProValueFormatter.formatResolution(profile.size),
                    style = MaterialTheme.typography.labelMediumEmphasized.tabularNumbers(),
                )
            }
        }
    }

    if (targetFpsOptions.isNotEmpty()) {
        Spacer(modifier = Modifier.height(10.dp))
        Text(
            text = "Frame rate (FPS)",
            style = MaterialTheme.typography.labelMediumEmphasized,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(modifier = Modifier.height(6.dp))
        // Connected Button Group strictly per UI_GUIDELINES.md (never SegmentedButton).
        Row(
            horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            targetFpsOptions.forEachIndexed { index, fps ->
                val selected = fps == activeFps
                val shapes = when {
                    targetFpsOptions.size == 1 -> null
                    index == 0 -> ButtonGroupDefaults.connectedLeadingButtonShapes()
                    index == targetFpsOptions.lastIndex -> ButtonGroupDefaults.connectedTrailingButtonShapes()
                    else -> ButtonGroupDefaults.connectedMiddleButtonShapes()
                }
                if (shapes != null) {
                    ToggleButton(
                        checked = selected,
                        onCheckedChange = { if (!selected) onSetVideoTargetFps(fps) },
                        shapes = shapes,
                        modifier = Modifier.semantics { role = Role.RadioButton },
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                    ) {
                        Text(
                            text = ProValueFormatter.formatFps(fps),
                            style = MaterialTheme.typography.labelMediumEmphasized.tabularNumbers(),
                        )
                    }
                } else {
                    ToggleButton(
                        checked = selected,
                        onCheckedChange = { if (!selected) onSetVideoTargetFps(fps) },
                        modifier = Modifier.semantics { role = Role.RadioButton },
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                    ) {
                        Text(
                            text = ProValueFormatter.formatFps(fps),
                            style = MaterialTheme.typography.labelMediumEmphasized.tabularNumbers(),
                        )
                    }
                }
            }
        }
    }
}

private fun isTabOverridden(tab: ProControlTab, uiState: ProControlsUiState): Boolean = when (tab) {
    ProControlTab.ISO -> uiState.settings.iso != null
    ProControlTab.SHUTTER -> uiState.settings.exposureTimeNs != null
    ProControlTab.EV -> !uiState.settings.isManualExposure && uiState.settings.exposureCompensationIndex != 0
    ProControlTab.FOCUS -> uiState.settings.focusDistanceDiopters != null
    ProControlTab.WB -> uiState.settings.whiteBalanceKelvin != null
    ProControlTab.FORMAT -> uiState.isHighResActive || if (uiState.isVideoMode) {
        uiState.settings.videoResolution != null || uiState.settings.videoTargetFps != null
    } else {
        uiState.settings.photoResolution != null
    }
}

private fun summarizeTabValue(tab: ProControlTab, uiState: ProControlsUiState): String = when (tab) {
    ProControlTab.ISO -> uiState.settings.iso?.toString() ?: "AUTO"
    ProControlTab.SHUTTER -> uiState.settings.exposureTimeNs?.let(ProValueFormatter::formatShutterSpeed)
        ?: "AUTO"
    ProControlTab.EV -> if (uiState.settings.isManualExposure) {
        "—"
    } else {
        ProValueFormatter.formatEv(
            uiState.settings.exposureCompensationIndex,
            uiState.capabilities.aeCompensationStepEv,
        ).removeSuffix(" EV")
    }
    ProControlTab.FOCUS -> uiState.settings.focusDistanceDiopters?.let(ProValueFormatter::formatFocusDiopters)
        ?: "AF"
    ProControlTab.WB -> uiState.settings.whiteBalanceKelvin?.let(ProValueFormatter::formatKelvin)
        ?: "AWB"
    ProControlTab.FORMAT -> if (uiState.isVideoMode) {
        val profile = uiState.activeVideoProfile
        val fps = uiState.settings.videoTargetFps ?: profile?.bestFpsRangeFor(30)?.last
        if (profile != null && fps != null) "${profile.size.height}p$fps" else "AUTO"
    } else {
        val size = uiState.settings.photoResolution ?: uiState.effectivePhotoSizes.firstOrNull()
        size?.let(ProValueFormatter::formatMegapixels) ?: "AUTO"
    }
}
