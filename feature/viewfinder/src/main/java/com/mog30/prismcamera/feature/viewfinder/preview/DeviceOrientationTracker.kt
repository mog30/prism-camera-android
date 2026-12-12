package com.mog30.prismcamera.feature.viewfinder.preview

import android.view.OrientationEventListener
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import com.mog30.prismcamera.core.camera.capture.OrientationCalculator

/**
 * Tracks the physical clockwise rotation of the device in cardinal degrees (0, 90, 180, 270)
 * using [OrientationEventListener] so JPEG EXIF orientation stays accurate even when screen
 * rotation is locked.
 */
@Composable
fun rememberDeviceClockwiseDegrees(): State<Int> {
    val context = LocalContext.current
    val fallbackDegrees = remember(context) {
        val rotation = runCatching { context.display.rotation }.getOrDefault(0)
        OrientationCalculator.surfaceRotationToDeviceClockwiseDegrees(rotation)
    }
    val orientationDegrees = remember { mutableIntStateOf(fallbackDegrees) }

    DisposableEffect(context) {
        val listener = object : OrientationEventListener(context) {
            override fun onOrientationChanged(orientation: Int) {
                if (orientation == ORIENTATION_UNKNOWN) return
                val cardinal = OrientationCalculator.roundToCardinalDegrees(orientation)
                if (orientationDegrees.intValue != cardinal) {
                    orientationDegrees.intValue = cardinal
                }
            }
        }
        if (listener.canDetectOrientation()) {
            listener.enable()
        }
        onDispose {
            listener.disable()
        }
    }

    return orientationDegrees
}
