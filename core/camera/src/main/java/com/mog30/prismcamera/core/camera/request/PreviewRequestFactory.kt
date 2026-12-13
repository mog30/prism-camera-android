package com.mog30.prismcamera.core.camera.request

import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraMetadata
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.params.ColorSpaceTransform
import android.hardware.camera2.params.MeteringRectangle
import android.util.Range
import android.view.Surface
import com.mog30.prismcamera.core.camera.capability.SensorPixelMode

enum class FlashMode {
    OFF,
    AUTO,
    ON,
}

data class PreviewRequestConfig(
    val zoomRatio: Float = 1f,
    val flashMode: FlashMode = FlashMode.OFF,
    val enableOpticalStabilization: Boolean = true,
    val enableFaceDetection: Boolean = false,
    val meteringRectangle: MeteringRectangle? = null,
    val useSingleShotAf: Boolean = false,
    val resolvedPro: ResolvedCaptureParams = ResolvedCaptureParams.AUTO,
)

data class StillCaptureRequestConfig(
    val zoomRatio: Float = 1f,
    val flashMode: FlashMode = FlashMode.OFF,
    val jpegOrientationDegrees: Int = 0,
    val jpegQuality: Byte = 95,
    val enableOpticalStabilization: Boolean = true,
    val meteringRectangle: MeteringRectangle? = null,
    val resolvedPro: ResolvedCaptureParams = ResolvedCaptureParams.AUTO,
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
        applyCommonControls(
            builder = builder,
            characteristics = characteristics,
            zoomRatio = config.zoomRatio,
            flashMode = config.flashMode,
            enableOpticalStabilization = config.enableOpticalStabilization,
            meteringRectangle = config.meteringRectangle,
            preferSingleShotAf = config.useSingleShotAf,
            resolvedPro = config.resolvedPro,
            sensorPixelMode = config.resolvedPro.previewSensorPixelMode,
            enableFaceDetection = config.enableFaceDetection,
        )
        return builder
    }

    fun createRecordRequestBuilder(
        cameraDevice: CameraDevice,
        characteristics: CameraCharacteristics,
        targets: List<Surface>,
        config: PreviewRequestConfig = PreviewRequestConfig(),
    ): CaptureRequest.Builder {
        val builder = cameraDevice.createCaptureRequest(CameraDevice.TEMPLATE_RECORD)
        targets.forEach(builder::addTarget)
        applyCommonControls(
            builder = builder,
            characteristics = characteristics,
            zoomRatio = config.zoomRatio,
            flashMode = config.flashMode,
            enableOpticalStabilization = config.enableOpticalStabilization,
            meteringRectangle = config.meteringRectangle,
            preferSingleShotAf = config.useSingleShotAf,
            resolvedPro = config.resolvedPro,
            sensorPixelMode = config.resolvedPro.captureSensorPixelMode,
            enableFaceDetection = config.enableFaceDetection,
        )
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
        applyCommonControls(
            builder = builder,
            characteristics = characteristics,
            zoomRatio = config.zoomRatio,
            flashMode = config.flashMode,
            enableOpticalStabilization = config.enableOpticalStabilization,
            meteringRectangle = config.meteringRectangle,
            preferSingleShotAf = false,
            resolvedPro = config.resolvedPro,
            sensorPixelMode = config.resolvedPro.captureSensorPixelMode,
        )

        builder.set(CaptureRequest.JPEG_ORIENTATION, config.jpegOrientationDegrees)
        builder.set(CaptureRequest.JPEG_QUALITY, config.jpegQuality)

        return builder
    }

    private fun applyCommonControls(
        builder: CaptureRequest.Builder,
        characteristics: CameraCharacteristics,
        zoomRatio: Float,
        flashMode: FlashMode,
        enableOpticalStabilization: Boolean,
        meteringRectangle: MeteringRectangle?,
        preferSingleShotAf: Boolean,
        resolvedPro: ResolvedCaptureParams,
        sensorPixelMode: SensorPixelMode,
        enableFaceDetection: Boolean = false,
    ) {
        builder.set(CaptureRequest.CONTROL_MODE, CameraMetadata.CONTROL_MODE_AUTO)

        applySensorPixelMode(builder, characteristics, sensorPixelMode)
        applyFocus(builder, characteristics, preferSingleShotAf, resolvedPro)
        applyExposureAndFlash(builder, characteristics, flashMode, resolvedPro)
        applyWhiteBalance(builder, characteristics, resolvedPro)
        applyZoomRatio(builder, characteristics, zoomRatio)
        applyTargetFpsRange(builder, characteristics, resolvedPro)
        applyFaceDetection(builder, characteristics, enableFaceDetection)

        if (!resolvedPro.useManualFocus && !resolvedPro.useManualAe) {
            applyMeteringRegions(builder, characteristics, meteringRectangle)
        }
        if (enableOpticalStabilization) {
            applyOpticalStabilization(builder, characteristics)
        }
        applyVideoStabilization(builder, characteristics, resolvedPro)
    }

    private fun applyFaceDetection(
        builder: CaptureRequest.Builder,
        characteristics: CameraCharacteristics,
        enableFaceDetection: Boolean,
    ) {
        val availableModes = characteristics
            .get(CameraCharacteristics.STATISTICS_INFO_AVAILABLE_FACE_DETECT_MODES)
            ?: return
        val mode = if (enableFaceDetection) {
            when {
                CameraMetadata.STATISTICS_FACE_DETECT_MODE_SIMPLE in availableModes ->
                    CameraMetadata.STATISTICS_FACE_DETECT_MODE_SIMPLE
                CameraMetadata.STATISTICS_FACE_DETECT_MODE_FULL in availableModes ->
                    CameraMetadata.STATISTICS_FACE_DETECT_MODE_FULL
                else -> CameraMetadata.STATISTICS_FACE_DETECT_MODE_OFF
            }
        } else {
            CameraMetadata.STATISTICS_FACE_DETECT_MODE_OFF
        }
        if (mode in availableModes) {
            builder.set(CaptureRequest.STATISTICS_FACE_DETECT_MODE, mode)
        }
    }

    private fun applySensorPixelMode(
        builder: CaptureRequest.Builder,
        characteristics: CameraCharacteristics,
        sensorPixelMode: SensorPixelMode,
    ) {
        val capabilities = characteristics.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES)
            ?: return
        if (CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_ULTRA_HIGH_RESOLUTION_SENSOR !in capabilities) {
            return
        }
        val modeValue = when (sensorPixelMode) {
            SensorPixelMode.DEFAULT -> CameraMetadata.SENSOR_PIXEL_MODE_DEFAULT
            SensorPixelMode.MAXIMUM_RESOLUTION -> CameraMetadata.SENSOR_PIXEL_MODE_MAXIMUM_RESOLUTION
        }
        builder.set(CaptureRequest.SENSOR_PIXEL_MODE, modeValue)
    }

    private fun applyFocus(
        builder: CaptureRequest.Builder,
        characteristics: CameraCharacteristics,
        preferSingleShot: Boolean,
        resolvedPro: ResolvedCaptureParams,
    ) {
        val availableAfModes = characteristics.get(CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES)
            ?: return

        if (
            resolvedPro.useManualFocus &&
            resolvedPro.manualFocusDistanceDiopters != null &&
            CameraMetadata.CONTROL_AF_MODE_OFF in availableAfModes
        ) {
            builder.set(CaptureRequest.CONTROL_AF_MODE, CameraMetadata.CONTROL_AF_MODE_OFF)
            builder.set(
                CaptureRequest.LENS_FOCUS_DISTANCE,
                resolvedPro.manualFocusDistanceDiopters,
            )
            return
        }

        val chosenMode = when {
            preferSingleShot && CameraMetadata.CONTROL_AF_MODE_AUTO in availableAfModes ->
                CameraMetadata.CONTROL_AF_MODE_AUTO
            resolvedPro.isVideoMode &&
                CameraMetadata.CONTROL_AF_MODE_CONTINUOUS_VIDEO in availableAfModes ->
                CameraMetadata.CONTROL_AF_MODE_CONTINUOUS_VIDEO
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

    private fun applyExposureAndFlash(
        builder: CaptureRequest.Builder,
        characteristics: CameraCharacteristics,
        flashMode: FlashMode,
        resolvedPro: ResolvedCaptureParams,
    ) {
        val availableAeModes = characteristics.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_MODES)
            ?: return

        if (
            resolvedPro.useManualAe &&
            resolvedPro.manualIso != null &&
            resolvedPro.manualExposureTimeNs != null &&
            CameraMetadata.CONTROL_AE_MODE_OFF in availableAeModes
        ) {
            builder.set(CaptureRequest.CONTROL_AE_MODE, CameraMetadata.CONTROL_AE_MODE_OFF)
            builder.set(CaptureRequest.SENSOR_SENSITIVITY, resolvedPro.manualIso)
            builder.set(CaptureRequest.SENSOR_EXPOSURE_TIME, resolvedPro.manualExposureTimeNs)
            builder.set(CaptureRequest.FLASH_MODE, CameraMetadata.FLASH_MODE_OFF)
            return
        }

        val hasFlash = characteristics.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
        val desiredAeMode = when {
            !hasFlash || flashMode == FlashMode.OFF -> CameraMetadata.CONTROL_AE_MODE_ON
            resolvedPro.isVideoMode && flashMode == FlashMode.ON -> CameraMetadata.CONTROL_AE_MODE_ON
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
            val torchMode = if (hasFlash && resolvedPro.isVideoMode && flashMode == FlashMode.ON) {
                CameraMetadata.FLASH_MODE_TORCH
            } else {
                CameraMetadata.FLASH_MODE_OFF
            }
            builder.set(CaptureRequest.FLASH_MODE, torchMode)
        }

        val evRange = characteristics.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_RANGE)
        if (evRange != null) {
            val clampedEv = resolvedPro.exposureCompensationIndex.coerceIn(evRange.lower, evRange.upper)
            builder.set(CaptureRequest.CONTROL_AE_EXPOSURE_COMPENSATION, clampedEv)
        }
    }

    private fun applyWhiteBalance(
        builder: CaptureRequest.Builder,
        characteristics: CameraCharacteristics,
        resolvedPro: ResolvedCaptureParams,
    ) {
        val availableAwbModes =
            characteristics.get(CameraCharacteristics.CONTROL_AWB_AVAILABLE_MODES) ?: return

        if (
            resolvedPro.useManualWhiteBalance &&
            resolvedPro.whiteBalanceGains != null &&
            CameraMetadata.CONTROL_AWB_MODE_OFF in availableAwbModes
        ) {
            builder.set(CaptureRequest.CONTROL_AWB_MODE, CameraMetadata.CONTROL_AWB_MODE_OFF)
            builder.set(
                CaptureRequest.COLOR_CORRECTION_MODE,
                CameraMetadata.COLOR_CORRECTION_MODE_TRANSFORM_MATRIX,
            )
            builder.set(CaptureRequest.COLOR_CORRECTION_TRANSFORM, IDENTITY_COLOR_TRANSFORM)
            builder.set(
                CaptureRequest.COLOR_CORRECTION_GAINS,
                resolvedPro.whiteBalanceGains.toRggbChannelVector(),
            )
            return
        }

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

    private fun applyTargetFpsRange(
        builder: CaptureRequest.Builder,
        characteristics: CameraCharacteristics,
        resolvedPro: ResolvedCaptureParams,
    ) {
        val requested = resolvedPro.targetFpsRange ?: return
        if (resolvedPro.isHighSpeedMode) {
            builder.set(
                CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE,
                Range(requested.first, requested.last),
            )
            return
        }
        val available =
            characteristics.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES)
                ?: return
        val exactMatch = available.firstOrNull {
            it.lower == requested.first && it.upper == requested.last
        }
        if (exactMatch != null) {
            builder.set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, exactMatch)
        } else {
            builder.set(
                CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE,
                Range(requested.first, requested.last),
            )
        }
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

    private fun applyVideoStabilization(
        builder: CaptureRequest.Builder,
        characteristics: CameraCharacteristics,
        resolvedPro: ResolvedCaptureParams,
    ) {
        if (!resolvedPro.disableHalEis) return
        val eisModes =
            characteristics.get(CameraCharacteristics.CONTROL_AVAILABLE_VIDEO_STABILIZATION_MODES)
                ?: return
        if (CameraMetadata.CONTROL_VIDEO_STABILIZATION_MODE_OFF in eisModes) {
            builder.set(
                CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE,
                CameraMetadata.CONTROL_VIDEO_STABILIZATION_MODE_OFF,
            )
        }
    }

    companion object {
        private val IDENTITY_COLOR_TRANSFORM = ColorSpaceTransform(
            intArrayOf(
                1, 1, 0, 1, 0, 1,
                0, 1, 1, 1, 0, 1,
                0, 1, 0, 1, 1, 1,
            ),
        )
    }
}
