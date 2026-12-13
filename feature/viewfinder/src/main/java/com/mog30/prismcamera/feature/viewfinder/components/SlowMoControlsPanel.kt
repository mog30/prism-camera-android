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
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.ToggleButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.mog30.prismcamera.core.camera.capability.CameraSize
import com.mog30.prismcamera.core.camera.capability.HighSpeedCapabilities
import com.mog30.prismcamera.core.camera.capability.ResolvedSlowMotionConfig
import com.mog30.prismcamera.core.camera.capability.SlowMotionFpsMode
import com.mog30.prismcamera.core.camera.capability.SlowMotionRatio
import com.mog30.prismcamera.core.camera.capability.SlowMotionSettings
import com.mog30.prismcamera.core.camera.request.ProValueFormatter
import com.mog30.prismcamera.core.ui.theme.tabularNumbers

/**
 * Material 3 Expressive control panel for Slow-Mo & Super Slow-Mo (1/4x and 1/8x, Auto/Manual FPS).
 *
 * Uses Connected Button Groups (`Row` + `ToggleButton` + `ButtonGroupDefaults.connected*ButtonShapes()`
 * + `Role.RadioButton`, never `SegmentedButton`) and strictly enforces tabular numerals (`tnum`).
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun SlowMoControlsPanel(
    visible: Boolean,
    capabilities: HighSpeedCapabilities,
    settings: SlowMotionSettings,
    resolved: ResolvedSlowMotionConfig?,
    onSelectRatio: (SlowMotionRatio) -> Unit,
    onSetFpsMode: (SlowMotionFpsMode) -> Unit,
    onSelectSize: (CameraSize) -> Unit,
    onSelectFps: (Int) -> Unit,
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
        if (!capabilities.isSupported || resolved == null) {
            Surface(
                shape = MaterialTheme.shapes.largeIncreased,
                color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.85f),
                contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
            ) {
                Text(
                    text = "Slow-Mo unavailable on this lens",
                    style = MaterialTheme.typography.labelMediumEmphasized,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                )
            }
            return@AnimatedVisibility
        }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            // Expandable Manual resolution & FPS selector drawer.
            AnimatedVisibility(
                visible = settings.fpsMode == SlowMotionFpsMode.MANUAL,
                enter = fadeIn(animationSpec = motionScheme.fastEffectsSpec()) +
                    expandVertically(animationSpec = motionScheme.fastSpatialSpec()),
                exit = fadeOut(animationSpec = motionScheme.fastEffectsSpec()) +
                    shrinkVertically(animationSpec = motionScheme.fastSpatialSpec()),
            ) {
                ManualHighSpeedDrawer(
                    capabilities = capabilities,
                    resolved = resolved,
                    onSelectSize = onSelectSize,
                    onSelectFps = onSelectFps,
                )
            }

            // Primary Slow-Mo strip: 1/4x / 1/8x Connected Button Group + Auto/Manual FPS toggle.
            Surface(
                shape = MaterialTheme.shapes.extraLarge,
                color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.84f),
                contentColor = MaterialTheme.colorScheme.onSurface,
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    val ratios = SlowMotionRatio.entries
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        ratios.forEachIndexed { index, ratio ->
                            val supported = capabilities.supportsRatio(ratio)
                            val selected = resolved.ratio == ratio
                            val shapes = when (index) {
                                0 -> ButtonGroupDefaults.connectedLeadingButtonShapes()
                                ratios.lastIndex -> ButtonGroupDefaults.connectedTrailingButtonShapes()
                                else -> ButtonGroupDefaults.connectedMiddleButtonShapes()
                            }
                            ToggleButton(
                                checked = selected,
                                enabled = supported,
                                onCheckedChange = { if (!selected) onSelectRatio(ratio) },
                                shapes = shapes,
                                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                                modifier = Modifier.semantics { role = Role.RadioButton },
                            ) {
                                Text(
                                    text = ratio.label,
                                    style = MaterialTheme.typography.labelMediumEmphasized.tabularNumbers(),
                                )
                            }
                        }
                    }

                    val isManual = settings.fpsMode == SlowMotionFpsMode.MANUAL
                    ToggleButton(
                        checked = isManual,
                        onCheckedChange = { checked ->
                            onSetFpsMode(
                                if (checked) SlowMotionFpsMode.MANUAL else SlowMotionFpsMode.AUTO,
                            )
                        },
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                    ) {
                        val label = if (isManual) {
                            "${resolved.captureFps} FPS"
                        } else {
                            "AUTO ${resolved.captureFps}"
                        }
                        Text(
                            text = label,
                            style = MaterialTheme.typography.labelMediumEmphasized.tabularNumbers(),
                        )
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun ManualHighSpeedDrawer(
    capabilities: HighSpeedCapabilities,
    resolved: ResolvedSlowMotionConfig,
    onSelectSize: (CameraSize) -> Unit,
    onSelectFps: (Int) -> Unit,
) {
    val activeProfile = capabilities.profileFor(resolved.size) ?: capabilities.profiles.firstOrNull()
    val fpsOptions = activeProfile?.availableCaptureFps.orEmpty()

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
            Text(
                text = "High-speed resolution (px)",
                style = MaterialTheme.typography.labelMediumEmphasized,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(modifier = Modifier.height(6.dp))
            Row(
                modifier = Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                capabilities.profiles.forEach { profile ->
                    val selected = profile.size == resolved.size
                    ToggleButton(
                        checked = selected,
                        onCheckedChange = { if (!selected) onSelectSize(profile.size) },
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

            if (fpsOptions.isNotEmpty()) {
                Spacer(modifier = Modifier.height(10.dp))
                Text(
                    text = "Capture frame rate (max ${capabilities.maxSupportedFps} FPS)",
                    style = MaterialTheme.typography.labelMediumEmphasized.tabularNumbers(),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(modifier = Modifier.height(6.dp))
                Row(
                    horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    fpsOptions.forEachIndexed { index, fps ->
                        val selected = fps == resolved.captureFps
                        val shapes = when {
                            fpsOptions.size == 1 -> null
                            index == 0 -> ButtonGroupDefaults.connectedLeadingButtonShapes()
                            index == fpsOptions.lastIndex -> ButtonGroupDefaults.connectedTrailingButtonShapes()
                            else -> ButtonGroupDefaults.connectedMiddleButtonShapes()
                        }
                        if (shapes != null) {
                            ToggleButton(
                                checked = selected,
                                onCheckedChange = { if (!selected) onSelectFps(fps) },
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
                                onCheckedChange = { if (!selected) onSelectFps(fps) },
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
    }
}
