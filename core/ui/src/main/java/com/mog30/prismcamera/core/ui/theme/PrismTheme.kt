package com.mog30.prismcamera.core.ui.theme

import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MotionScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle

/**
 * Always-dark Material 3 Expressive theme for Prism Camera.
 * Uses Android dynamic dark color scheme (minSdk 36) and expressive spring physics.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun PrismTheme(
    content: @Composable () -> Unit,
) {
    val context = LocalContext.current
    val colorScheme = dynamicDarkColorScheme(context)

    MaterialTheme(
        colorScheme = colorScheme,
        motionScheme = MotionScheme.expressive(),
        content = content,
    )
}

/**
 * Enforces tabular numerals (`tnum`) so dynamic HUD values (zoom, timers, ISO, shutter speed)
 * never jitter horizontally during live updates.
 */
fun TextStyle.tabularNumbers(): TextStyle = copy(fontFeatureSettings = "tnum")
