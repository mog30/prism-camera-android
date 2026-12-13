package com.mog30.prismcamera.feature.viewfinder.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.mog30.prismcamera.core.camera.capture.PanoramaCaptureMode
import com.mog30.prismcamera.core.sensors.panorama.PanoramaSweepDirection
import com.mog30.prismcamera.core.sensors.panorama.PanoramaTrackingSnapshot
import com.mog30.prismcamera.core.ui.theme.tabularNumbers
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Material 3 Expressive Panorama mode selector (`Standard` 180° / `360°` Spherical) built strictly
 * with Connected Button Group (`Row` + `ToggleButton` + `Role.RadioButton`, never `SegmentedButton`).
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun PanoramaControlsPanel(
    visible: Boolean,
    captureMode: PanoramaCaptureMode,
    onSelectMode: (PanoramaCaptureMode) -> Unit,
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
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    ToggleButton(
                        checked = captureMode == PanoramaCaptureMode.STANDARD,
                        onCheckedChange = {
                            if (captureMode != PanoramaCaptureMode.STANDARD) {
                                onSelectMode(PanoramaCaptureMode.STANDARD)
                            }
                        },
                        shapes = ButtonGroupDefaults.connectedLeadingButtonShapes(),
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                        modifier = Modifier.semantics { role = Role.RadioButton },
                    ) {
                        Text(
                            text = PanoramaCaptureMode.STANDARD.label,
                            style = MaterialTheme.typography.labelMediumEmphasized,
                        )
                    }
                    ToggleButton(
                        checked = captureMode == PanoramaCaptureMode.SPHERICAL_360,
                        onCheckedChange = {
                            if (captureMode != PanoramaCaptureMode.SPHERICAL_360) {
                                onSelectMode(PanoramaCaptureMode.SPHERICAL_360)
                            }
                        },
                        shapes = ButtonGroupDefaults.connectedTrailingButtonShapes(),
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                        modifier = Modifier.semantics { role = Role.RadioButton },
                    ) {
                        Text(
                            text = PanoramaCaptureMode.SPHERICAL_360.label,
                            style = MaterialTheme.typography.labelMediumEmphasized.tabularNumbers(),
                        )
                    }
                }

                Text(
                    text = if (captureMode == PanoramaCaptureMode.SPHERICAL_360) {
                        "360° Wrap"
                    } else {
                        "180° Wide"
                    },
                    style = MaterialTheme.typography.labelMediumEmphasized.tabularNumbers(),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

/**
 * Live M3 Expressive horizon-level & sweep-progress guide displayed over the viewfinder while a
 * Panorama or 360° sweep is active.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun PanoramaGuideOverlay(
    tracking: PanoramaTrackingSnapshot,
    modifier: Modifier = Modifier,
) {
    val motionScheme = MaterialTheme.motionScheme

    AnimatedVisibility(
        visible = tracking.isActive,
        enter = fadeIn(animationSpec = motionScheme.fastEffectsSpec()),
        exit = fadeOut(animationSpec = motionScheme.fastEffectsSpec()),
        modifier = modifier,
    ) {
        val clampedPitch = tracking.pitchOffsetDegrees.coerceIn(-18f, 18f)
        val indicatorOffsetY by animateDpAsState(
            targetValue = (clampedPitch / 18f * 22f).dp,
            animationSpec = motionScheme.fastSpatialSpec(),
            label = "panoPitchOffset",
        )
        val isLevel = abs(tracking.pitchOffsetDegrees) <= 4.0f
        val dotColor by animateColorAsState(
            targetValue = when {
                tracking.isPanningTooFast -> MaterialTheme.colorScheme.error
                isLevel -> MaterialTheme.colorScheme.primary
                else -> MaterialTheme.colorScheme.tertiary
            },
            animationSpec = motionScheme.fastEffectsSpec(),
            label = "panoLevelColor",
        )
        val animatedProgress by animateFloatAsState(
            targetValue = tracking.progressFraction,
            animationSpec = motionScheme.defaultEffectsSpec(),
            label = "panoSweepProgress",
        )

        val instruction = when {
            tracking.isPanningTooFast -> "Slow down"
            !isLevel -> if (tracking.pitchOffsetDegrees > 0f) "Tilt slightly down" else "Tilt slightly up"
            tracking.direction == PanoramaSweepDirection.LEFT_TO_RIGHT -> "Pan steadily right →"
            tracking.direction == PanoramaSweepDirection.RIGHT_TO_LEFT -> "← Pan steadily left"
            else -> "Pan steadily left or right"
        }

        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 24.dp),
            shape = MaterialTheme.shapes.extraLarge,
            color = MaterialTheme.colorScheme.surfaceContainerHighest.copy(alpha = 0.84f),
            contentColor = MaterialTheme.colorScheme.onSurface,
        ) {
            Column(
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = instruction,
                        style = MaterialTheme.typography.labelMediumEmphasized,
                        color = if (tracking.isPanningTooFast) {
                            MaterialTheme.colorScheme.error
                        } else {
                            MaterialTheme.colorScheme.onSurface
                        },
                    )
                    Text(
                        text = "${tracking.sweepDegrees.roundToInt()}° / ${tracking.maxSweepDegrees.roundToInt()}° · ${tracking.capturedCount}f",
                        style = MaterialTheme.typography.labelMediumEmphasized.tabularNumbers(),
                        color = MaterialTheme.colorScheme.primary,
                    )
                }

                // Horizon alignment rail with live pitch dot.
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(52.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(2.dp)
                            .background(MaterialTheme.colorScheme.outlineVariant),
                    )
                    Box(
                        modifier = Modifier
                            .offset(y = indicatorOffsetY)
                            .size(14.dp)
                            .clip(MaterialTheme.shapes.small)
                            .background(dotColor),
                    )
                }

                LinearProgressIndicator(
                    progress = { animatedProgress },
                    modifier = Modifier.fillMaxWidth(),
                    color = MaterialTheme.colorScheme.primary,
                    trackColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                )
            }
        }
    }
}

/**
 * Top HUD progress pill shown while [com.mog30.prismcamera.core.processing.panorama.PanoramaStitcher]
 * is projecting and blending captured keyframes.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun PanoramaStitchProgressPill(
    stageLabel: String?,
    progress: Float,
    modifier: Modifier = Modifier,
) {
    val motionScheme = MaterialTheme.motionScheme

    AnimatedVisibility(
        visible = stageLabel != null,
        enter = fadeIn(animationSpec = motionScheme.fastEffectsSpec()),
        exit = fadeOut(animationSpec = motionScheme.fastEffectsSpec()),
        modifier = modifier,
    ) {
        val animatedProgress by animateFloatAsState(
            targetValue = progress.coerceIn(0f, 1f),
            animationSpec = motionScheme.defaultEffectsSpec(),
            label = "panoStitchProgress",
        )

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
                        text = stageLabel.orEmpty(),
                        style = MaterialTheme.typography.labelMediumEmphasized,
                    )
                    Text(
                        text = "${(progress.coerceIn(0f, 1f) * 100f).roundToInt()}%",
                        style = MaterialTheme.typography.labelMediumEmphasized.tabularNumbers(),
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
                LinearProgressIndicator(
                    progress = { animatedProgress },
                    modifier = Modifier.fillMaxWidth(),
                    color = MaterialTheme.colorScheme.primary,
                    trackColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                )
            }
        }
    }
}
