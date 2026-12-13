package com.mog30.prismcamera.feature.viewfinder.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.ButtonGroupDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.ToggleButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.mog30.prismcamera.core.camera.capability.HyperlapseSettings
import com.mog30.prismcamera.core.camera.capability.HyperlapseSpeed
import com.mog30.prismcamera.core.camera.capture.MultiFrameCaptureProgress
import com.mog30.prismcamera.core.processing.astro.AstroStackMode
import com.mog30.prismcamera.core.ui.theme.tabularNumbers
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Material 3 Expressive Night HDR & Astrophotography controls panel.
 * Strictly uses Connected Button Groups (`Row` + `ToggleButton` + `Role.RadioButton`, never
 * `SegmentedButton`) and tonal `surfaceContainerHigh`.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun NightAndAstroControlsPanel(
    visible: Boolean,
    isAstroSubMode: Boolean,
    astroStackMode: AstroStackMode,
    supportsRawDng: Boolean,
    saveRawDng: Boolean,
    onSetAstroSubMode: (Boolean) -> Unit,
    onSelectAstroStackMode: (AstroStackMode) -> Unit,
    onToggleRawDng: () -> Unit,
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
                            checked = !isAstroSubMode,
                            onCheckedChange = { if (isAstroSubMode) onSetAstroSubMode(false) },
                            shapes = ButtonGroupDefaults.connectedLeadingButtonShapes(),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                            modifier = Modifier.semantics { role = Role.RadioButton },
                        ) {
                            Text(
                                text = "Night HDR",
                                style = MaterialTheme.typography.labelMediumEmphasized,
                            )
                        }
                        ToggleButton(
                            checked = isAstroSubMode,
                            onCheckedChange = { if (!isAstroSubMode) onSetAstroSubMode(true) },
                            shapes = ButtonGroupDefaults.connectedTrailingButtonShapes(),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                            modifier = Modifier.semantics { role = Role.RadioButton },
                        ) {
                            Text(
                                text = "Astro",
                                style = MaterialTheme.typography.labelMediumEmphasized,
                            )
                        }
                    }

                    if (isAstroSubMode && supportsRawDng) {
                        ToggleButton(
                            checked = saveRawDng,
                            onCheckedChange = { onToggleRawDng() },
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                        ) {
                            Text(
                                text = "RAW DNG",
                                style = MaterialTheme.typography.labelSmall.tabularNumbers(),
                            )
                        }
                    } else {
                        Text(
                            text = if (isAstroSubMode) "Tripod · ∞ Focus" else "Handheld Burst",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }

                if (isAstroSubMode) {
                    Spacer(modifier = Modifier.height(8.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "Stacking",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            ToggleButton(
                                checked = astroStackMode == AstroStackMode.STAR_STACK,
                                onCheckedChange = { onSelectAstroStackMode(AstroStackMode.STAR_STACK) },
                                shapes = ButtonGroupDefaults.connectedLeadingButtonShapes(),
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                                modifier = Modifier.semantics { role = Role.RadioButton },
                            ) {
                                Text(
                                    text = AstroStackMode.STAR_STACK.label,
                                    style = MaterialTheme.typography.labelMediumEmphasized,
                                )
                            }
                            ToggleButton(
                                checked = astroStackMode == AstroStackMode.LIGHT_TRAILS,
                                onCheckedChange = { onSelectAstroStackMode(AstroStackMode.LIGHT_TRAILS) },
                                shapes = ButtonGroupDefaults.connectedTrailingButtonShapes(),
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                                modifier = Modifier.semantics { role = Role.RadioButton },
                            ) {
                                Text(
                                    text = AstroStackMode.LIGHT_TRAILS.label,
                                    style = MaterialTheme.typography.labelMediumEmphasized,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

/**
 * Material 3 Expressive live progress pill for multi-frame Night HDR / Astrophotography capture
 * and computational stacking.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun MultiFrameCaptureProgressPill(
    progress: MultiFrameCaptureProgress,
    isAstro: Boolean,
    modifier: Modifier = Modifier,
) {
    val motionScheme = MaterialTheme.motionScheme
    val visible = progress is MultiFrameCaptureProgress.Capturing ||
        progress is MultiFrameCaptureProgress.Processing

    AnimatedVisibility(
        visible = visible,
        enter = fadeIn(animationSpec = motionScheme.fastEffectsSpec()),
        exit = fadeOut(animationSpec = motionScheme.fastEffectsSpec()),
        modifier = modifier,
    ) {
        val rawFraction = when (progress) {
            is MultiFrameCaptureProgress.Capturing -> progress.fraction
            is MultiFrameCaptureProgress.Processing -> progress.progress
            else -> 0f
        }
        val animatedFraction by animateFloatAsState(
            targetValue = rawFraction.coerceIn(0f, 1f),
            animationSpec = motionScheme.defaultEffectsSpec(),
            label = "multiFrameProgress",
        )

        val title = when (progress) {
            is MultiFrameCaptureProgress.Capturing -> {
                val action = if (isAstro) "Capturing sky" else "Hold steady"
                "$action · ${progress.capturedFrames}/${progress.totalFrames}"
            }

            is MultiFrameCaptureProgress.Processing -> progress.stageLabel
            else -> ""
        }
        val trailing = when (progress) {
            is MultiFrameCaptureProgress.Capturing -> {
                val secs = progress.estimatedRemainingMs / 1_000.0
                String.format(Locale.US, "%.1fs", secs)
            }

            is MultiFrameCaptureProgress.Processing -> "${(progress.progress * 100f).roundToInt()}%"
            else -> ""
        }

        Surface(
            modifier = Modifier
                .widthIn(min = 240.dp, max = 320.dp)
                .padding(horizontal = 24.dp),
            shape = MaterialTheme.shapes.largeIncreased,
            color = MaterialTheme.colorScheme.surfaceContainerHighest.copy(alpha = 0.92f),
            contentColor = MaterialTheme.colorScheme.onSurface,
        ) {
            Column(
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.labelMediumEmphasized.tabularNumbers(),
                    )
                    Text(
                        text = trailing,
                        style = MaterialTheme.typography.labelMediumEmphasized.tabularNumbers(),
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
                LinearProgressIndicator(
                    progress = { animatedFraction },
                    modifier = Modifier.fillMaxWidth(),
                    color = MaterialTheme.colorScheme.primary,
                    trackColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                )
            }
        }
    }
}

/**
 * Material 3 Expressive Hyperlapse speed & trajectory stabilization controls.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun HyperlapseControlsPanel(
    visible: Boolean,
    settings: HyperlapseSettings,
    isGyroscopeAvailable: Boolean,
    onSelectSpeed: (HyperlapseSpeed) -> Unit,
    onToggleStabilize: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val motionScheme = MaterialTheme.motionScheme
    val speeds = HyperlapseSpeed.entries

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
                    Text(
                        text = "Hyperlapse · 30 FPS out",
                        style = MaterialTheme.typography.labelMediumEmphasized.tabularNumbers(),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (isGyroscopeAvailable) {
                        ToggleButton(
                            checked = settings.stabilizeTrajectory,
                            onCheckedChange = { onToggleStabilize() },
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                        ) {
                            Text(
                                text = "Trajectory",
                                style = MaterialTheme.typography.labelSmall,
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.height(8.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    speeds.forEachIndexed { index, speed ->
                        val selected = speed == settings.speed
                        val shapes = when (index) {
                            0 -> ButtonGroupDefaults.connectedLeadingButtonShapes()
                            speeds.lastIndex -> ButtonGroupDefaults.connectedTrailingButtonShapes()
                            else -> ButtonGroupDefaults.connectedMiddleButtonShapes()
                        }
                        ToggleButton(
                            checked = selected,
                            onCheckedChange = { if (!selected) onSelectSpeed(speed) },
                            shapes = shapes,
                            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                            modifier = Modifier
                                .weight(1f)
                                .semantics { role = Role.RadioButton },
                        ) {
                            Text(
                                text = speed.label,
                                style = MaterialTheme.typography.labelMediumEmphasized.tabularNumbers(),
                            )
                        }
                    }
                }
            }
        }
    }
}
