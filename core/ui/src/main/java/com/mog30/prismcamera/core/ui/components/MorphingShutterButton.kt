package com.mog30.prismcamera.core.ui.components

import android.graphics.Matrix
import android.graphics.Path as AndroidPath
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asComposePath
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.graphics.shapes.Morph
import androidx.graphics.shapes.toPath

/**
 * Material 3 Expressive morphing camera shutter button.
 *
 * Uses [Morph] between [MaterialShapes.Circle] and [MaterialShapes.Cookie9Sided] driven by
 * [MaterialTheme.motionScheme] spatial springs for geometry and effects springs for colors.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun MorphingShutterButton(
    isCapturing: Boolean,
    enabled: Boolean,
    contentDescriptionText: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    diameter: Dp = 80.dp,
) {
    val haptic = LocalHapticFeedback.current
    val interactionSource = remember { MutableInteractionSource() }
    val isPressed by interactionSource.collectIsPressedAsState()

    val motionScheme = MaterialTheme.motionScheme
    val morph = remember {
        Morph(start = MaterialShapes.Circle, end = MaterialShapes.Cookie9Sided)
    }

    val morphProgress by animateFloatAsState(
        targetValue = if (isCapturing || isPressed) 1f else 0f,
        animationSpec = motionScheme.defaultSpatialSpec(),
        label = "shutterMorphProgress",
    )

    val innerScale by animateFloatAsState(
        targetValue = when {
            isCapturing -> 0.78f
            isPressed -> 0.88f
            else -> 1f
        },
        animationSpec = motionScheme.fastSpatialSpec(),
        label = "shutterInnerScale",
    )

    val colorScheme = MaterialTheme.colorScheme
    val fillColor by animateColorAsState(
        targetValue = when {
            !enabled -> colorScheme.surfaceContainerHighest
            isCapturing -> colorScheme.primary
            else -> colorScheme.onSurface
        },
        animationSpec = motionScheme.defaultEffectsSpec(),
        label = "shutterFillColor",
    )

    val ringColor by animateColorAsState(
        targetValue = if (enabled) colorScheme.onSurface else colorScheme.outlineVariant,
        animationSpec = motionScheme.defaultEffectsSpec(),
        label = "shutterRingColor",
    )

    Box(
        modifier = modifier
            .size(diameter)
            .semantics {
                role = Role.Button
                contentDescription = contentDescriptionText
            }
            .clickable(
                enabled = enabled && !isCapturing,
                interactionSource = interactionSource,
                indication = null,
                onClick = {
                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                    onClick()
                },
            ),
        contentAlignment = Alignment.Center,
    ) {
        // Outer expressive ring.
        Box(
            modifier = Modifier
                .size(diameter)
                .drawWithCache {
                    val strokeWidthPx = 4.dp.toPx()
                    val stroke = Stroke(width = strokeWidthPx, cap = StrokeCap.Round)
                    val radius = (size.minDimension - strokeWidthPx) / 2f
                    onDrawBehind {
                        drawCircle(
                            color = ringColor,
                            radius = radius,
                            style = stroke,
                        )
                    }
                },
        )

        // Inner morphing MaterialShapes polygon.
        Box(
            modifier = Modifier
                .size(diameter - 16.dp)
                .graphicsLayer {
                    scaleX = innerScale
                    scaleY = innerScale
                }
                .drawWithCache {
                    val androidPath = AndroidPath()
                    val matrix = Matrix()
                    onDrawBehind {
                        androidPath.rewind()
                        morph.toPath(progress = morphProgress, path = androidPath)
                        matrix.reset()
                        matrix.setScale(size.width, size.height)
                        androidPath.transform(matrix)
                        drawPath(
                            path = androidPath.asComposePath(),
                            color = fillColor,
                        )
                    }
                },
        )
    }
}
