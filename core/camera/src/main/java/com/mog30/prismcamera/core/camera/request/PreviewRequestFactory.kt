package com.mog30.prismcamera.core.camera.request

import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraMetadata
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.params.MeteringRectangle
import android.view.Surface

enum class FlashMode {
    OFF,
    AUTO,
    ON,
}

data class PreviewRequestConfig(
    val zoomRatio: Float = 1f,
    val flashMode: FlashMode = FlashMode.OFF,
    val enableOpticalStabilization: Boolean = true,
    val meteringRectangle: MeteringRectangle? = null,
    val useSingleShotAf: Boolean = false,
)

data class StillCaptureRequestConfig(
    val zoomRatio: Float = 1f,
    val flashMode: FlashMode = FlashMode.OFF,
    val jpegOrientationDegrees: Int = 0,
    val jpegQuality: Byte = 95,
    val enableOpticalStabilization: Boolean = true,
    val meteringRectangle: MeteringRectangle? = null,
)

class PreviewRequestFactory {

    fun createPreviewRequestBuilder(
        cameraDevice: CameraDevice,
        characteristics: CameraCharacteristics,
        targets: List<Surface>,
        config: PreviewRequestConfig = PreviewRequestConfig(),
    ): CaptureRequest.Builder {
        val builder = cameraDevice.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW)
        targets.forEach(builder::addTarget)

        builder.set(CaptureRequest.CONTROL_MODE, CameraMetadata.CONTROL_MODE_AUTO)
        applyAfMode(builder, characteristics, preferSingleShot = config.useSingleShotAf)
        applyAeAndFlashMode(builder, characteristics, config.flashMode)
        applyAwbAuto(builder, characteristics)
        applyZoomRatio(builder, characteristics, config.zoomRatio)
        applyMeteringRegions(builder, characteristics, config.meteringRectangle)
        if (config.enableOpticalStabilization) {
            applyOpticalStabilization(builder, characteristics)
        }

        return builder
    }

    fun createStillCaptureRequestBuilder(
        cameraDevice: CameraDevice,
        characteristics: CameraCharacteristics,
        stillTarget: Surface,
        config: StillCaptureRequestConfig,
    ): CaptureRequest.Builder {
        val builder = cameraDevice.createCaptureRequest(CameraDevice.TEMPLATE_STILL_CAPTURE)
        builder.addTarget(stillTarget)

        builder.set(CaptureRequest.CONTROL_MODE, CameraMetadata.CONTROL_MODE_AUTO)
        applyAfMode(builder, characteristics, preferSingleShot = false)
        applyAeAndFlashMode(builder, characteristics, config.flashMode)
        applyAwbAuto(builder, characteristics)
        applyZoomRatio(builder, characteristics, config.zoomRatio)
        applyMeteringRegions(builder, characteristics, config.meteringRectangle)
        if (config.enableOpticalStabilization) {
            applyOpticalStabilization(builder, characteristics)
        }

        builder.set(CaptureRequest.JPEG_ORIENTATION, config.jpegOrientationDegrees)
        builder.set(CaptureRequest.JPEG_QUALITY, config.jpegQuality)

        return builder
    }

    private fun applyAfMode(
        builder: CaptureRequest.Builder,
        characteristics: CameraCharacteristics,
        preferSingleShot: Boolean,
    ) {
        val availableAfModes = characteristics.get(CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES)
            ?: return
        val chosenMode = when {
            preferSingleShot && CameraMetadata.CONTROL_AF_MODE_AUTO in availableAfModes ->
                CameraMetadata.CONTROL_AF_MODE_AUTO
            CameraMetadata.CONTROL_AF_MODE_CONTINUOUS_PICTURE in availableAfModes ->
                CameraMetadata.CONTROL_AF_MODE_CONTINUOUS_PICTURE
            CameraMetadata.CONTROL_AF_MODE_AUTO in availableAfModes ->
                CameraMetadata.CONTROL_AF_MODE_AUTO
            else -> null
        }
        if (chosenMode != null) {
            builder.set(CaptureRequest.CONTROL_AF_MODE, chosenMode)
        }
    }

    private fun applyAeAndFlashMode(
        builder: CaptureRequest.Builder,
        characteristics: CameraCharacteristics,
        flashMode: FlashMode,
    ) {
        val hasFlash = characteristics.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
        val availableAeModes = characteristics.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_MODES)
            ?: return

        val desiredAeMode = when {
            !hasFlash || flashMode == FlashMode.OFF -> CameraMetadata.CONTROL_AE_MODE_ON
            flashMode == FlashMode.AUTO &&
                CameraMetadata.CONTROL_AE_MODE_ON_AUTO_FLASH in availableAeModes ->
                CameraMetadata.CONTROL_AE_MODE_ON_AUTO_FLASH
            flashMode == FlashMode.ON &&
                CameraMetadata.CONTROL_AE_MODE_ON_ALWAYS_FLASH in availableAeModes ->
                CameraMetadata.CONTROL_AE_MODE_ON_ALWAYS_FLASH
            else -> CameraMetadata.CONTROL_AE_MODE_ON
        }

        if (desiredAeMode in availableAeModes) {
            builder.set(CaptureRequest.CONTROL_AE_MODE, desiredAeMode)
        }
        if (desiredAeMode == CameraMetadata.CONTROL_AE_MODE_ON) {
            builder.set(CaptureRequest.FLASH_MODE, CameraMetadata.FLASH_MODE_OFF)
        }
    }

    private fun applyAwbAuto(
        builder: CaptureRequest.Builder,
        characteristics: CameraCharacteristics,
    ) {
        val availableAwbModes =
            characteristics.get(CameraCharacteristics.CONTROL_AWB_AVAILABLE_MODES) ?: return
        if (CameraMetadata.CONTROL_AWB_MODE_AUTO in availableAwbModes) {
            builder.set(CaptureRequest.CONTROL_AWB_MODE, CameraMetadata.CONTROL_AWB_MODE_AUTO)
        }
    }

    private fun applyZoomRatio(
        builder: CaptureRequest.Builder,
        characteristics: CameraCharacteristics,
        zoomRatio: Float,
    ) {
        val zoomRange = characteristics.get(CameraCharacteristics.CONTROL_ZOOM_RATIO_RANGE) ?: return
        val clampedZoom = zoomRatio.coerceIn(zoomRange.lower, zoomRange.upper)
        builder.set(CaptureRequest.CONTROL_ZOOM_RATIO, clampedZoom)
    }

    private fun applyMeteringRegions(
        builder: CaptureRequest.Builder,
        characteristics: CameraCharacteristics,
        meteringRectangle: MeteringRectangle?,
    ) {
        if (meteringRectangle == null) return
        val maxAfRegions = characteristics.get(CameraCharacteristics.CONTROL_MAX_REGIONS_AF) ?: 0
        val maxAeRegions = characteristics.get(CameraCharacteristics.CONTROL_MAX_REGIONS_AE) ?: 0
        val regions = arrayOf(meteringRectangle)
        if (maxAfRegions > 0) {
            builder.set(CaptureRequest.CONTROL_AF_REGIONS, regions)
        }
        if (maxAeRegions > 0) {
            builder.set(CaptureRequest.CONTROL_AE_REGIONS, regions)
        }
    }

    private fun applyOpticalStabilization(
        builder: CaptureRequest.Builder,
        characteristics: CameraCharacteristics,
    ) {
        val oisModes =
            characteristics.get(CameraCharacteristics.LENS_INFO_AVAILABLE_OPTICAL_STABILIZATION)
                ?: return
        if (CameraMetadata.LENS_OPTICAL_STABILIZATION_MODE_ON in oisModes) {
            builder.set(
                CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE,
                CameraMetadata.LENS_OPTICAL_STABILIZATION_MODE_ON,
            )
        }
    }
}
