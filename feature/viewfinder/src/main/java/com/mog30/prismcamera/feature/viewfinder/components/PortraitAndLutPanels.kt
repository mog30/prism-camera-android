package com.mog30.prismcamera.feature.viewfinder.components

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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.ButtonGroupDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.ToggleButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.mog30.prismcamera.core.camera.capability.PortraitBackend
import com.mog30.prismcamera.core.gl.lut.LutFilterSpec
import com.mog30.prismcamera.core.gl.lut.LutPreset
import com.mog30.prismcamera.core.gl.lut.LutPresetId
import com.mog30.prismcamera.core.ui.theme.tabularNumbers
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Material 3 Expressive Live 3D LUT filter picker and intensity slider.
 * Uses Connected Button Group (`Row` + `ToggleButton` + `Role.RadioButton`, never `SegmentedButton`)
 * and non-deprecated `Slider(state = SliderState(...))` with tabular numerals (`tnum`).
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun LutFilterPanel(
    visible: Boolean,
    presets: List<LutPreset>,
    activeFilter: LutFilterSpec,
    controlsLocked: Boolean,
    onSelectPreset: (LutPresetId) -> Unit,
    onIntensityChange: (Float) -> Unit,
    modifier: Modifier = Modifier,
) {
    val motionScheme = MaterialTheme.motionScheme

    AnimatedVisibility(
        visible = visible && presets.isNotEmpty(),
        enter = fadeIn(animationSpec = motionScheme.fastEffectsSpec()) +
            expandVertically(animationSpec = motionScheme.defaultSpatialSpec()),
        exit = fadeOut(animationSpec = motionScheme.fastEffectsSpec()) +
            shrinkVertically(animationSpec = motionScheme.defaultSpatialSpec()),
        modifier = modifier,
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp),
            shape = MaterialTheme.shapes.extraLarge,
            color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.86f),
            contentColor = MaterialTheme.colorScheme.onSurface,
        ) {
            Column(
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "3D LUT Filter",
                        style = MaterialTheme.typography.labelMediumEmphasized,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    val activePresetLabel = presets.firstOrNull { it.id == activeFilter.presetId }?.label
                        ?: "Original"
                    val summaryText = if (activeFilter.presetId == LutPresetId.NONE) {
                        activePresetLabel
                    } else {
                        val pct = (activeFilter.clampedIntensity * 100f).roundToInt()
                        "$activePresetLabel · $pct%"
                    }
                    Text(
                        text = summaryText,
                        style = MaterialTheme.typography.labelMediumEmphasized.tabularNumbers(),
                        color = MaterialTheme.colorScheme.primary,
                    )
                }

                Spacer(modifier = Modifier.height(8.dp))

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    presets.forEachIndexed { index, preset ->
                        val selected = preset.id == activeFilter.presetId
                        val shapes = when {
                            presets.size == 1 -> null
                            index == 0 -> ButtonGroupDefaults.connectedLeadingButtonShapes()
                            index == presets.lastIndex -> ButtonGroupDefaults.connectedTrailingButtonShapes()
                            else -> ButtonGroupDefaults.connectedMiddleButtonShapes()
                        }

                        if (shapes != null) {
                            ToggleButton(
                                checked = selected,
                                enabled = !controlsLocked,
                                onCheckedChange = { if (!selected) onSelectPreset(preset.id) },
                                shapes = shapes,
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                                modifier = Modifier.semantics { role = Role.RadioButton },
                            ) {
                                Text(
                                    text = preset.shortLabel,
                                    style = MaterialTheme.typography.labelMediumEmphasized,
                                )
                            }
                        } else {
                            ToggleButton(
                                checked = selected,
                                enabled = !controlsLocked,
                                onCheckedChange = { if (!selected) onSelectPreset(preset.id) },
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                                modifier = Modifier.semantics { role = Role.RadioButton },
                            ) {
                                Text(
                                    text = preset.shortLabel,
                                    style = MaterialTheme.typography.labelMediumEmphasized,
                                )
                            }
                        }
                    }
                }

                if (activeFilter.presetId != LutPresetId.NONE) {
                    Spacer(modifier = Modifier.height(6.dp))
                    ExpressiveNormalizedSlider(
                        value = activeFilter.clampedIntensity,
                        onValueChange = onIntensityChange,
                    )
                }
            }
        }
    }
}

/**
 * Material 3 Expressive Portrait Mode controls: Photo / Video Connected Button Group, hardware vs
 * GPU bokeh backend status, face-lock telemetry, and live blur/aperture strength slider.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun PortraitControlsPanel(
    visible: Boolean,
    isPortraitVideo: Boolean,
    bokehStrength: Float,
    backend: PortraitBackend?,
    hasDetectedFace: Boolean,
    supportsStrengthControl: Boolean,
    onSetPortraitVideo: (Boolean) -> Unit,
    onBokehStrengthChange: (Float) -> Unit,
    modifier: Modifier = Modifier,
) {
    val motionScheme = MaterialTheme.motionScheme

    AnimatedVisibility(
        visible = visible,
        enter = fadeIn(animationSpec = motionScheme.fastEffectsSpec()) +
            expandVertically(animationSpec = motionScheme.defaultSpatialSpec()),
        exit = fadeOut(animationSpec = motionScheme.fastEffectsSpec()) +
            shrinkVertically(animationSpec = motionScheme.defaultSpatialSpec()),
        modifier = modifier,
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp),
            shape = MaterialTheme.shapes.extraLarge,
            color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.86f),
            contentColor = MaterialTheme.colorScheme.onSurface,
        ) {
            Column(
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        ToggleButton(
                            checked = !isPortraitVideo,
                            onCheckedChange = { if (isPortraitVideo) onSetPortraitVideo(false) },
                            shapes = ButtonGroupDefaults.connectedLeadingButtonShapes(),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                            modifier = Modifier.semantics { role = Role.RadioButton },
                        ) {
                            Text(
                                text = "Photo",
                                style = MaterialTheme.typography.labelMediumEmphasized,
                            )
                        }
                        ToggleButton(
                            checked = isPortraitVideo,
                            onCheckedChange = { if (!isPortraitVideo) onSetPortraitVideo(true) },
                            shapes = ButtonGroupDefaults.connectedTrailingButtonShapes(),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                            modifier = Modifier.semantics { role = Role.RadioButton },
                        ) {
                            Text(
                                text = "Video",
                                style = MaterialTheme.typography.labelMediumEmphasized,
                            )
                        }
                    }

                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        val backendLabel = when (backend) {
                            PortraitBackend.HARDWARE_EXTENSION_BOKEH -> "HAL Bokeh"
                            PortraitBackend.GL_BOKEH_FALLBACK ->
                                if (hasDetectedFace) "Face · GPU" else "GPU Bokeh"
                            null -> "Bokeh"
                        }
                        Text(
                            text = backendLabel,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Text(
                            text = formatSimulatedAperture(bokehStrength),
                            style = MaterialTheme.typography.labelMediumEmphasized.tabularNumbers(),
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                }

                if (supportsStrengthControl) {
                    Spacer(modifier = Modifier.height(6.dp))
                    ExpressiveNormalizedSlider(
                        value = bokehStrength,
                        onValueChange = onBokehStrengthChange,
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ExpressiveNormalizedSlider(
    value: Float,
    onValueChange: (Float) -> Unit,
) {
    val clampedInitial = value.coerceIn(0f, 1f)
    val sliderState = remember {
        SliderState(
            clampedInitial,
            0,
            0f..1f,
        )
    }

    LaunchedEffect(value) {
        val clamped = value.coerceIn(0f, 1f)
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
        modifier = Modifier.fillMaxWidth(),
    )
}

private fun formatSimulatedAperture(bokehStrength: Float): String {
    val clamped = bokehStrength.coerceIn(0f, 1f)
    // Maps 0% blur -> f/16.0, 100% blur -> f/1.4 smoothly on an optical stop curve.
    val fStop = 16.0 * Math.pow(1.4 / 16.0, clamped.toDouble())
    return String.format(Locale.US, "f/%.1f", fStop)
}
