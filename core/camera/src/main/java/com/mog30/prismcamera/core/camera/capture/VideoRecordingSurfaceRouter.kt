package com.mog30.prismcamera.core.camera.capture

import android.view.Surface

/**
 * Dependency-inversion contract allowing an external GPU pipeline (`:core:gl` Super-Steady / LUT)
 * to accept [android.media.MediaRecorder] input surfaces without creating a circular dependency
 * from `:core:camera` to `:core:gl`.
 */
interface VideoRecordingSurfaceRouter {
    val isExternalPipelineActive: Boolean

    suspend fun attachRecordingSurface(
        surface: Surface,
        width: Int,
        height: Int,
    ): Boolean

    suspend fun detachRecordingSurface()
}
