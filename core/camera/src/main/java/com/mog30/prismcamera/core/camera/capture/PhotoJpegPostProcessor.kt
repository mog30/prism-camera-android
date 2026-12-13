package com.mog30.prismcamera.core.camera.capture

/**
 * Dependency-inversion hook allowing `:core:gl` / `:core:processing` to post-process captured
 * JPEG payloads (e.g., applying a live 3D LUT or software portrait bokeh) before MediaStore
 * persistence without introducing a circular dependency on `:core:camera`.
 */
interface PhotoJpegPostProcessor {
    val isProcessingActive: Boolean

    suspend fun processJpeg(jpegBytes: ByteArray): ByteArray
}
