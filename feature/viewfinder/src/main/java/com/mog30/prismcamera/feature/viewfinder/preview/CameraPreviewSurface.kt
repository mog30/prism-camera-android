package com.mog30.prismcamera.feature.viewfinder.preview

import android.content.res.Configuration
import android.view.Surface
import android.view.SurfaceHolder
import android.view.SurfaceView
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.viewinterop.AndroidView
import com.mog30.prismcamera.core.camera.capability.CameraSize

/**
 * Aspect-ratio-accurate Camera2 preview surface backed by [SurfaceView].
 *
 * Configures [SurfaceHolder.setFixedSize] with the sensor-supported [previewSize] so the hardware
 * compositor scales without distortion, and forwards normalized tap coordinates to [onTapToFocus].
 */
@Composable
fun CameraPreviewSurface(
    previewSize: CameraSize,
    sensorOrientationDegrees: Int,
    onSurfaceAvailable: (Surface, CameraSize, Int, Int) -> Unit,
    onSurfaceDestroyed: (Surface) -> Unit,
    onTapToFocus: (normalizedX: Float, normalizedY: Float) -> Unit,
    onPinchZoom: (zoomDeltaFactor: Float) -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val configuration = LocalConfiguration.current
    val isPortrait = configuration.orientation != Configuration.ORIENTATION_LANDSCAPE

    val latestPreviewSize by rememberUpdatedState(previewSize)
    val latestOnSurfaceAvailable by rememberUpdatedState(onSurfaceAvailable)
    val latestOnSurfaceDestroyed by rememberUpdatedState(onSurfaceDestroyed)
    val latestOnTapToFocus by rememberUpdatedState(onTapToFocus)
    val latestOnPinchZoom by rememberUpdatedState(onPinchZoom)

    // Sensor frames are usually landscape (e.g. 1920x1440 with sensorOrientation=90/270).
    // Swap dimensions when display orientation and sensor orientation are orthogonal.
    val swapDimensions = when (((sensorOrientationDegrees % 360) + 360) % 360) {
        90, 270 -> isPortrait
        else -> !isPortrait
    }

    val displayAspectRatio = remember(previewSize, swapDimensions) {
        val w = if (swapDimensions) previewSize.height else previewSize.width
        val h = if (swapDimensions) previewSize.width else previewSize.height
        if (w > 0 && h > 0) w.toFloat() / h.toFloat() else 3f / 4f
    }

    var surfaceBounds by remember { mutableStateOf(IntSize.Zero) }

    Box(
        modifier = modifier.fillMaxSize(),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .aspectRatio(
                    ratio = displayAspectRatio,
                    matchHeightConstraintsFirst = !isPortrait,
                )
                .onSizeChanged { surfaceBounds = it }
                .pointerInput(Unit) {
                    detectTapGestures { offset ->
                        val width = surfaceBounds.width
                        val height = surfaceBounds.height
                        if (width > 0 && height > 0) {
                            val normX = (offset.x / width.toFloat()).coerceIn(0f, 1f)
                            val normY = (offset.y / height.toFloat()).coerceIn(0f, 1f)
                            latestOnTapToFocus(normX, normY)
                        }
                    }
                }
                .pointerInput(Unit) {
                    detectTransformGestures { _, _, zoom, _ ->
                        if (zoom != 1f) {
                            latestOnPinchZoom(zoom)
                        }
                    }
                },
        ) {
            AndroidView(
                modifier = Modifier.fillMaxSize(),
                factory = { context ->
                    SurfaceView(context).apply {
                        holder.setFixedSize(latestPreviewSize.width, latestPreviewSize.height)
                        val callback = object : SurfaceHolder.Callback {
                            override fun surfaceCreated(holder: SurfaceHolder) {
                                val size = latestPreviewSize
                                holder.setFixedSize(size.width, size.height)
                                val frame = holder.surfaceFrame
                                val width = frame?.width()?.takeIf { it > 0 } ?: size.width
                                val height = frame?.height()?.takeIf { it > 0 } ?: size.height
                                latestOnSurfaceAvailable(holder.surface, size, width, height)
                            }

                            override fun surfaceChanged(
                                holder: SurfaceHolder,
                                format: Int,
                                width: Int,
                                height: Int,
                            ) {
                                val size = latestPreviewSize
                                val resolvedWidth = width.takeIf { it > 0 } ?: size.width
                                val resolvedHeight = height.takeIf { it > 0 } ?: size.height
                                latestOnSurfaceAvailable(
                                    holder.surface,
                                    size,
                                    resolvedWidth,
                                    resolvedHeight,
                                )
                            }

                            override fun surfaceDestroyed(holder: SurfaceHolder) {
                                latestOnSurfaceDestroyed(holder.surface)
                            }
                        }
                        tag = callback
                        holder.addCallback(callback)
                    }
                },
                update = { surfaceView ->
                    surfaceView.holder.setFixedSize(previewSize.width, previewSize.height)
                },
                onRelease = { surfaceView ->
                    val callback = surfaceView.tag as? SurfaceHolder.Callback
                    if (callback != null) {
                        surfaceView.holder.removeCallback(callback)
                    }
                    latestOnSurfaceDestroyed(surfaceView.holder.surface)
                },
            )
        }
    }
}
