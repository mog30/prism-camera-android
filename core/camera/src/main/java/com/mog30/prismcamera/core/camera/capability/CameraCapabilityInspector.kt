package com.mog30.prismcamera.core.camera.capability

import android.graphics.ImageFormat
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraAccessException
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CameraMetadata
import android.view.SurfaceHolder

class CameraCapabilityInspector(
    private val cameraManager: CameraManager,
) {

    @Throws(CameraAccessException::class)
    fun inspectCameras(): CameraInventory {
        val openableIds = cameraManager.cameraIdList.toSet()
        val backCameras = mutableListOf<LogicalCameraInfo>()
        val frontCameras = mutableListOf<LogicalCameraInfo>()
        val externalCameras = mutableListOf<LogicalCameraInfo>()

        for (cameraId in openableIds) {
            val characteristics = runCatching {
                cameraManager.getCameraCharacteristics(cameraId)
            }.getOrNull() ?: continue

            val logicalInfo = buildLogicalCameraInfo(
                cameraId = cameraId,
                characteristics = characteristics,
                openableIds = openableIds,
            ) ?: continue

            when (logicalInfo.facing) {
                LensFacing.BACK -> backCameras += logicalInfo
                LensFacing.FRONT -> frontCameras += logicalInfo
                LensFacing.EXTERNAL -> externalCameras += logicalInfo
            }
        }

        return CameraInventory(
            backCameras = backCameras.sortedByDescending { it.sortPriority() },
            frontCameras = frontCameras.sortedByDescending { it.sortPriority() },
            externalCameras = externalCameras.sortedByDescending { it.sortPriority() },
        )
    }

    @Throws(CameraAccessException::class)
    fun getCharacteristics(cameraId: String): CameraCharacteristics =
        cameraManager.getCameraCharacteristics(cameraId)

    private fun buildLogicalCameraInfo(
        cameraId: String,
        characteristics: CameraCharacteristics,
        openableIds: Set<String>,
    ): LogicalCameraInfo? {
        val facing = characteristics.toLensFacing()
        val hardwareLevel = characteristics.toHardwareLevel()
        val capabilities = characteristics.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES)
            ?.toSet()
            .orEmpty()

        val previewSizes = characteristics.extractPreviewSizes()
        val jpegSizes = characteristics.extractJpegSizes()
        if (previewSizes.isEmpty()) return null

        val isLogicalMultiCamera =
            CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_LOGICAL_MULTI_CAMERA in capabilities
        val rawPhysicalIds = if (isLogicalMultiCamera) {
            characteristics.physicalCameraIds
        } else {
            emptySet()
        }

        val rawPhysicalLenses = if (rawPhysicalIds.isNotEmpty()) {
            rawPhysicalIds.mapNotNull { physicalId ->
                val physChars = runCatching {
                    cameraManager.getCameraCharacteristics(physicalId)
                }.getOrNull() ?: return@mapNotNull null

                buildPhysicalLensInfo(
                    physicalCameraId = physicalId,
                    logicalCameraId = cameraId,
                    isDirectOpenable = physicalId in openableIds,
                    characteristics = physChars,
                    fallbackPreviewSizes = previewSizes,
                    fallbackJpegSizes = jpegSizes,
                )
            }
        } else {
            listOf(
                buildPhysicalLensInfo(
                    physicalCameraId = cameraId,
                    logicalCameraId = cameraId,
                    isDirectOpenable = true,
                    characteristics = characteristics,
                    fallbackPreviewSizes = previewSizes,
                    fallbackJpegSizes = jpegSizes,
                ),
            )
        }

        val normalizedLenses = normalizeLensZoomFactors(
            rawPhysicalLenses.ifEmpty {
                listOf(
                    buildPhysicalLensInfo(
                        physicalCameraId = cameraId,
                        logicalCameraId = cameraId,
                        isDirectOpenable = true,
                        characteristics = characteristics,
                        fallbackPreviewSizes = previewSizes,
                        fallbackJpegSizes = jpegSizes,
                    ),
                )
            },
        )

        val defaultLens = normalizedLenses.minBy { kotlin.math.abs(it.zoomFactor - 1f) }

        val zoomRange = characteristics.get(CameraCharacteristics.CONTROL_ZOOM_RATIO_RANGE)
            ?.let { it.lower..it.upper }
            ?: (1f..1f)

        val fpsRanges = characteristics.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES)
            ?.map { it.lower..it.upper }
            .orEmpty()

        val sensorOrientation = characteristics.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 0

        return LogicalCameraInfo(
            cameraId = cameraId,
            facing = facing,
            hardwareLevel = hardwareLevel,
            isLogicalMultiCamera = isLogicalMultiCamera && normalizedLenses.size > 1,
            sensorOrientation = sensorOrientation,
            zoomRatioRange = zoomRange,
            supportedPreviewSizes = previewSizes,
            supportedJpegSizes = jpegSizes,
            supportedAeFpsRanges = fpsRanges,
            physicalLenses = normalizedLenses,
            defaultLens = defaultLens,
        )
    }

    private fun buildPhysicalLensInfo(
        physicalCameraId: String,
        logicalCameraId: String,
        isDirectOpenable: Boolean,
        characteristics: CameraCharacteristics,
        fallbackPreviewSizes: List<CameraSize>,
        fallbackJpegSizes: List<CameraSize>,
    ): PhysicalLensInfo {
        val focalLength = characteristics
            .get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)
            ?.firstOrNull()
            ?: 0f
        val sensorSize = characteristics.get(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE)
        val eq35mm = if (sensorSize != null) {
            SizeSelector.computeEquivalent35mmFocalLength(
                focalLengthMm = focalLength,
                sensorWidthMm = sensorSize.width,
                sensorHeightMm = sensorSize.height,
            )
        } else {
            0f
        }
        val aperture = characteristics
            .get(CameraCharacteristics.LENS_INFO_AVAILABLE_APERTURES)
            ?.firstOrNull()
        val sensorOrientation = characteristics.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 0
        val minFocusDistance =
            characteristics.get(CameraCharacteristics.LENS_INFO_MINIMUM_FOCUS_DISTANCE) ?: 0f

        val capabilities = characteristics.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES)
            ?.toSet()
            .orEmpty()

        val previewSizes = characteristics.extractPreviewSizes().ifEmpty { fallbackPreviewSizes }
        val jpegSizes = characteristics.extractJpegSizes().ifEmpty { fallbackJpegSizes }

        return PhysicalLensInfo(
            physicalCameraId = physicalCameraId,
            logicalCameraId = logicalCameraId,
            isDirectOpenable = isDirectOpenable,
            facing = characteristics.toLensFacing(),
            focalLengthMm = focalLength,
            equivalent35mmFocalLengthMm = eq35mm,
            zoomFactor = 1f,
            zoomLabel = "1x",
            aperture = aperture,
            sensorOrientation = sensorOrientation,
            minFocusDistanceDiopters = minFocusDistance,
            supportedPreviewSizes = previewSizes,
            supportedJpegSizes = jpegSizes,
            supportsManualSensor = CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_MANUAL_SENSOR in capabilities,
            supportsRaw = CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_RAW in capabilities,
            supportsUltraHighResolution =
                CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_ULTRA_HIGH_RESOLUTION_SENSOR in capabilities,
        )
    }

    private fun CameraCharacteristics.extractPreviewSizes(): List<CameraSize> {
        val map = get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP) ?: return emptyList()
        val surfaceSizes = map.getOutputSizes(SurfaceHolder::class.java)
            ?: map.getOutputSizes(SurfaceTexture::class.java)
            ?: return emptyList()
        return surfaceSizes
            .map(CameraSize::fromAndroidSize)
            .sortedByDescending(CameraSize::area)
    }

    private fun CameraCharacteristics.extractJpegSizes(): List<CameraSize> {
        val map = get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP) ?: return emptyList()
        val jpegSizes = map.getOutputSizes(ImageFormat.JPEG) ?: return emptyList()
        return jpegSizes
            .map(CameraSize::fromAndroidSize)
            .sortedByDescending(CameraSize::area)
    }

    private fun CameraCharacteristics.toLensFacing(): LensFacing =
        when (get(CameraCharacteristics.LENS_FACING)) {
            CameraMetadata.LENS_FACING_BACK -> LensFacing.BACK
            CameraMetadata.LENS_FACING_FRONT -> LensFacing.FRONT
            else -> LensFacing.EXTERNAL
        }

    private fun CameraCharacteristics.toHardwareLevel(): HardwareLevel =
        when (get(CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL)) {
            CameraMetadata.INFO_SUPPORTED_HARDWARE_LEVEL_3 -> HardwareLevel.LEVEL_3
            CameraMetadata.INFO_SUPPORTED_HARDWARE_LEVEL_FULL -> HardwareLevel.FULL
            CameraMetadata.INFO_SUPPORTED_HARDWARE_LEVEL_LIMITED -> HardwareLevel.LIMITED
            CameraMetadata.INFO_SUPPORTED_HARDWARE_LEVEL_EXTERNAL -> HardwareLevel.EXTERNAL
            else -> HardwareLevel.LEGACY
        }

    private fun LogicalCameraInfo.sortPriority(): Int {
        var score = hardwareLevel.rank * 100
        if (isLogicalMultiCamera) score += 50
        score += physicalLenses.size * 5
        return score
    }
}
