package com.mog30.prismcamera.core.camera.capability

import android.graphics.ImageFormat
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraAccessException
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraExtensionCharacteristics
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CameraMetadata
import android.hardware.camera2.CaptureRequest
import android.media.MediaRecorder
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
        val yuvSizes = characteristics.extractYuvSizes()
        val supportsRaw = CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_RAW in capabilities
        val rawSizes = if (supportsRaw) characteristics.extractRawSizes() else emptyList()

        val fpsRanges = characteristics.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES)
            ?.map { it.lower..it.upper }
            .orEmpty()
        val logicalUltraHighRes = characteristics.extractUltraHighResCapabilities(
            capabilities = capabilities,
            aeFpsRanges = fpsRanges,
            requiresPhysicalPinning = false,
        )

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
                    logicalSupportsUltraHighRes = logicalUltraHighRes.isSupported,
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
                    logicalSupportsUltraHighRes = logicalUltraHighRes.isSupported,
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
                        logicalSupportsUltraHighRes = logicalUltraHighRes.isSupported,
                    ),
                )
            },
        )

        val defaultLens = normalizedLenses.minBy { kotlin.math.abs(it.zoomFactor - 1f) }

        val zoomRange = characteristics.get(CameraCharacteristics.CONTROL_ZOOM_RATIO_RANGE)
            ?.let { it.lower..it.upper }
            ?: (1f..1f)

        val sensorOrientation = characteristics.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 0
        val proCapabilities = characteristics.extractProCapabilities(
            capabilities = capabilities,
            aeFpsRanges = fpsRanges,
        )
        val highSpeedCapabilities = characteristics.extractHighSpeedCapabilities(capabilities)
        val opticalIntrinsics = characteristics.extractOpticalIntrinsics()
        val portraitCapabilities = extractPortraitCapabilities(
            cameraId = cameraId,
            characteristics = characteristics,
            capabilities = capabilities,
        )

        return LogicalCameraInfo(
            cameraId = cameraId,
            facing = facing,
            hardwareLevel = hardwareLevel,
            isLogicalMultiCamera = isLogicalMultiCamera && normalizedLenses.size > 1,
            sensorOrientation = sensorOrientation,
            zoomRatioRange = zoomRange,
            supportedPreviewSizes = previewSizes,
            supportedJpegSizes = jpegSizes,
            supportedYuvSizes = yuvSizes,
            supportedRawSizes = rawSizes,
            supportsRawCapture = supportsRaw && rawSizes.isNotEmpty(),
            supportedAeFpsRanges = fpsRanges,
            physicalLenses = normalizedLenses,
            defaultLens = defaultLens,
            proCapabilities = proCapabilities,
            ultraHighResCapabilities = logicalUltraHighRes,
            highSpeedCapabilities = highSpeedCapabilities,
            opticalIntrinsics = opticalIntrinsics,
            portraitCapabilities = portraitCapabilities,
        )
    }

    private fun buildPhysicalLensInfo(
        physicalCameraId: String,
        logicalCameraId: String,
        isDirectOpenable: Boolean,
        characteristics: CameraCharacteristics,
        fallbackPreviewSizes: List<CameraSize>,
        fallbackJpegSizes: List<CameraSize>,
        logicalSupportsUltraHighRes: Boolean,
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
        val fpsRanges = characteristics.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES)
            ?.map { it.lower..it.upper }
            .orEmpty()
        val proCapabilities = characteristics.extractProCapabilities(
            capabilities = capabilities,
            aeFpsRanges = fpsRanges,
        )
        val ultraHighRes = characteristics.extractUltraHighResCapabilities(
            capabilities = capabilities,
            aeFpsRanges = fpsRanges,
            requiresPhysicalPinning = !logicalSupportsUltraHighRes && physicalCameraId != logicalCameraId,
        )
        val highSpeedCapabilities = characteristics.extractHighSpeedCapabilities(capabilities)
        val opticalIntrinsics = characteristics.extractOpticalIntrinsics()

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
            supportsUltraHighResolution = ultraHighRes.isSupported,
            proCapabilities = proCapabilities,
            ultraHighResCapabilities = ultraHighRes,
            highSpeedCapabilities = highSpeedCapabilities,
            opticalIntrinsics = opticalIntrinsics,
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

    private fun CameraCharacteristics.extractYuvSizes(): List<CameraSize> {
        val map = get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP) ?: return emptyList()
        val yuvSizes = map.getOutputSizes(ImageFormat.YUV_420_888) ?: return emptyList()
        return yuvSizes
            .map(CameraSize::fromAndroidSize)
            .sortedByDescending(CameraSize::area)
    }

    private fun CameraCharacteristics.extractRawSizes(): List<CameraSize> {
        val map = get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP) ?: return emptyList()
        val rawSizes = map.getOutputSizes(ImageFormat.RAW_SENSOR) ?: return emptyList()
        return rawSizes
            .map(CameraSize::fromAndroidSize)
            .sortedByDescending(CameraSize::area)
    }

    private fun CameraCharacteristics.extractProCapabilities(
        capabilities: Set<Int>,
        aeFpsRanges: List<IntRange>,
    ): ProCapabilities {
        val supportsManualSensor =
            CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_MANUAL_SENSOR in capabilities
        val supportsManualPostProcessing =
            CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_MANUAL_POST_PROCESSING in capabilities

        val isoRange = get(CameraCharacteristics.SENSOR_INFO_SENSITIVITY_RANGE)
            ?.let { it.lower..it.upper }
        val exposureTimeRangeNs = get(CameraCharacteristics.SENSOR_INFO_EXPOSURE_TIME_RANGE)
            ?.let { it.lower..it.upper }

        val aeCompRange = get(CameraCharacteristics.CONTROL_AE_COMPENSATION_RANGE)
            ?.let { it.lower..it.upper }
            ?: (0..0)
        val aeCompStepEv = get(CameraCharacteristics.CONTROL_AE_COMPENSATION_STEP)
            ?.toFloat()
            ?: 0f

        val minFocusDistance = get(CameraCharacteristics.LENS_INFO_MINIMUM_FOCUS_DISTANCE) ?: 0f
        val focusCalibration = when (get(CameraCharacteristics.LENS_INFO_FOCUS_DISTANCE_CALIBRATION)) {
            CameraMetadata.LENS_INFO_FOCUS_DISTANCE_CALIBRATION_CALIBRATED ->
                FocusDistanceCalibration.CALIBRATED
            CameraMetadata.LENS_INFO_FOCUS_DISTANCE_CALIBRATION_APPROXIMATE ->
                FocusDistanceCalibration.APPROXIMATE
            else -> FocusDistanceCalibration.UNCALIBRATED
        }

        val afModes = get(CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES)?.toSet().orEmpty()
        val awbModes = get(CameraCharacteristics.CONTROL_AWB_AVAILABLE_MODES)?.toSet().orEmpty()

        val supportsManualFocus =
            minFocusDistance > 0f && CameraMetadata.CONTROL_AF_MODE_OFF in afModes
        val supportsManualWhiteBalance =
            supportsManualPostProcessing && CameraMetadata.CONTROL_AWB_MODE_OFF in awbModes

        val videoProfiles = extractVideoSizeProfiles(aeFpsRanges)

        return ProCapabilities(
            supportsManualSensor = supportsManualSensor,
            supportsManualPostProcessing = supportsManualPostProcessing,
            isoRange = isoRange,
            exposureTimeRangeNs = exposureTimeRangeNs,
            aeCompensationRange = aeCompRange,
            aeCompensationStepEv = aeCompStepEv,
            minFocusDistanceDiopters = minFocusDistance,
            focusDistanceCalibration = focusCalibration,
            supportsManualFocus = supportsManualFocus,
            supportsManualWhiteBalance = supportsManualWhiteBalance,
            supportedVideoProfiles = videoProfiles,
        )
    }

    private fun CameraCharacteristics.extractVideoSizeProfiles(
        aeFpsRanges: List<IntRange>,
    ): List<VideoSizeProfile> {
        val map = get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP) ?: return emptyList()
        return extractVideoSizeProfilesFromMap(map, aeFpsRanges)
    }

    private fun extractVideoSizeProfilesFromMap(
        map: android.hardware.camera2.params.StreamConfigurationMap,
        aeFpsRanges: List<IntRange>,
    ): List<VideoSizeProfile> {
        val videoSizes = map.getOutputSizes(MediaRecorder::class.java) ?: return emptyList()
        val sizesWithDuration = videoSizes.map { androidSize ->
            val minDurationNs = runCatching {
                map.getOutputMinFrameDuration(MediaRecorder::class.java, androidSize)
            }.getOrDefault(0L)
            CameraSize.fromAndroidSize(androidSize) to minDurationNs
        }
        return VideoCapabilityFilter.buildVideoSizeProfiles(
            sizesWithMinDurationNs = sizesWithDuration,
            aeFpsRanges = aeFpsRanges,
        )
    }

    private fun CameraCharacteristics.extractUltraHighResCapabilities(
        capabilities: Set<Int>,
        aeFpsRanges: List<IntRange>,
        requiresPhysicalPinning: Boolean,
    ): UltraHighResCapabilities {
        val hasCapability =
            CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_ULTRA_HIGH_RESOLUTION_SENSOR in capabilities
        if (!hasCapability) return UltraHighResCapabilities.UNSUPPORTED

        val maxResMap =
            get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP_MAXIMUM_RESOLUTION)
                ?: return UltraHighResCapabilities.UNSUPPORTED

        val maxResJpegSizes = maxResMap.getOutputSizes(ImageFormat.JPEG)
            ?.map(CameraSize::fromAndroidSize)
            ?.sortedByDescending(CameraSize::area)
            .orEmpty()

        val maxResPreviewSizes = (
            maxResMap.getOutputSizes(SurfaceHolder::class.java)
                ?: maxResMap.getOutputSizes(SurfaceTexture::class.java)
            )
            ?.map(CameraSize::fromAndroidSize)
            ?.sortedByDescending(CameraSize::area)
            .orEmpty()

        val maxResVideoProfiles = extractVideoSizeProfilesFromMap(maxResMap, aeFpsRanges)

        if (maxResJpegSizes.isEmpty() && maxResVideoProfiles.isEmpty()) {
            return UltraHighResCapabilities.UNSUPPORTED
        }

        val maxResActiveArray =
            get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE_MAXIMUM_RESOLUTION)
                ?.let { CameraSize(it.width(), it.height()) }

        val mandatoryMaxResCombos =
            get(CameraCharacteristics.SCALER_MANDATORY_MAXIMUM_RESOLUTION_STREAM_COMBINATIONS)

        return UltraHighResCapabilities(
            isSupported = true,
            maxResJpegSizes = maxResJpegSizes,
            maxResPreviewSizes = maxResPreviewSizes,
            maxResVideoProfiles = maxResVideoProfiles,
            maxResActiveArraySize = maxResActiveArray,
            hasMandatoryMaxResCombinations = !mandatoryMaxResCombos.isNullOrEmpty(),
            requiresPhysicalPinning = requiresPhysicalPinning,
        )
    }

    private fun CameraCharacteristics.extractHighSpeedCapabilities(
        capabilities: Set<Int>,
    ): HighSpeedCapabilities {
        val hasHighSpeedCap =
            CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_CONSTRAINED_HIGH_SPEED_VIDEO in capabilities
        if (!hasHighSpeedCap) return HighSpeedCapabilities.UNSUPPORTED

        val map = get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
            ?: return HighSpeedCapabilities.UNSUPPORTED

        val highSpeedSizes = runCatching { map.highSpeedVideoSizes }.getOrNull()
            ?: return HighSpeedCapabilities.UNSUPPORTED

        val sizesWithRanges = highSpeedSizes.mapNotNull { androidSize ->
            val fpsRanges = runCatching {
                map.getHighSpeedVideoFpsRangesFor(androidSize)
            }.getOrNull()?.map { it.lower..it.upper }.orEmpty()
            if (fpsRanges.isEmpty()) {
                null
            } else {
                CameraSize.fromAndroidSize(androidSize) to fpsRanges
            }
        }

        val profiles = HighSpeedFilter.buildProfiles(sizesWithRanges)
        if (profiles.isEmpty()) return HighSpeedCapabilities.UNSUPPORTED

        return HighSpeedCapabilities(
            isSupported = true,
            profiles = profiles,
        )
    }

    private fun CameraCharacteristics.extractOpticalIntrinsics(): CameraOpticalIntrinsics {
        val tsSource = when (get(CameraCharacteristics.SENSOR_INFO_TIMESTAMP_SOURCE)) {
            CameraMetadata.SENSOR_INFO_TIMESTAMP_SOURCE_REALTIME -> TimestampSource.REALTIME
            else -> TimestampSource.UNKNOWN
        }
        val activeArray = get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE)
        val activeWidth = activeArray?.width() ?: 0
        val activeHeight = activeArray?.height() ?: 0

        val calibration = get(CameraCharacteristics.LENS_INTRINSIC_CALIBRATION)
        if (calibration != null) {
            OpticalIntrinsicsCalculator.fromHalCalibration(
                calibration = calibration,
                activeWidth = activeWidth,
                activeHeight = activeHeight,
                timestampSource = tsSource,
            )?.let { return it }
        }

        val focalLength = get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)
            ?.firstOrNull()
            ?: 0f
        val physicalSize = get(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE)
        return OpticalIntrinsicsCalculator.fromPhysicalSensor(
            focalLengthMm = focalLength,
            sensorWidthMm = physicalSize?.width ?: 0f,
            sensorHeightMm = physicalSize?.height ?: 0f,
            activeWidth = activeWidth,
            activeHeight = activeHeight,
            timestampSource = tsSource,
        )
    }

    private fun extractPortraitCapabilities(
        cameraId: String,
        characteristics: CameraCharacteristics,
        capabilities: Set<Int>,
    ): PortraitBokehCapabilities {
        val faceDetectModes = characteristics
            .get(CameraCharacteristics.STATISTICS_INFO_AVAILABLE_FACE_DETECT_MODES)
            ?.toSet()
            .orEmpty()
        val supportsFaceDetection = faceDetectModes.any { mode ->
            mode == CameraMetadata.STATISTICS_FACE_DETECT_MODE_SIMPLE ||
                mode == CameraMetadata.STATISTICS_FACE_DETECT_MODE_FULL
        }
        val maxFaceCount = if (supportsFaceDetection) {
            characteristics.get(CameraCharacteristics.STATISTICS_INFO_MAX_FACE_COUNT) ?: 0
        } else {
            0
        }
        val supportsDepthOutput =
            CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_DEPTH_OUTPUT in capabilities

        val extChars = runCatching {
            cameraManager.getCameraExtensionCharacteristics(cameraId)
        }.getOrNull()

        val bokehSupported = runCatching {
            extChars?.isExtensionSupported(CameraExtensionCharacteristics.EXTENSION_BOKEH) == true
        }.getOrDefault(false)

        if (!bokehSupported || extChars == null) {
            return PortraitBokehCapabilities(
                supportsExtensionBokeh = false,
                supportsFaceDetection = supportsFaceDetection,
                maxFaceCount = maxFaceCount,
                supportsDepthOutput = supportsDepthOutput,
            )
        }

        val holderSizes = runCatching {
            extChars.getExtensionSupportedSizes(
                CameraExtensionCharacteristics.EXTENSION_BOKEH,
                SurfaceHolder::class.java,
            )
        }.getOrDefault(emptyList())
            .map(CameraSize::fromAndroidSize)
            .distinct()
            .sortedByDescending { it.area }

        val surfaceTextureSizes = runCatching {
            extChars.getExtensionSupportedSizes(
                CameraExtensionCharacteristics.EXTENSION_BOKEH,
                SurfaceTexture::class.java,
            )
        }.getOrDefault(emptyList())
            .map(CameraSize::fromAndroidSize)
            .distinct()
            .sortedByDescending { it.area }

        val jpegSizes = runCatching {
            extChars.getExtensionSupportedSizes(
                CameraExtensionCharacteristics.EXTENSION_BOKEH,
                ImageFormat.JPEG,
            )
        }.getOrDefault(emptyList())
            .map(CameraSize::fromAndroidSize)
            .distinct()
            .sortedByDescending { it.area }

        val requestKeys = runCatching {
            extChars.getAvailableCaptureRequestKeys(CameraExtensionCharacteristics.EXTENSION_BOKEH)
        }.getOrDefault(emptySet())

        val largestJpeg = jpegSizes.firstOrNull()?.toAndroidSize()
        val latencyMaxMs = if (largestJpeg != null) {
            runCatching {
                extChars.getEstimatedCaptureLatencyRangeMillis(
                    CameraExtensionCharacteristics.EXTENSION_BOKEH,
                    largestJpeg,
                    ImageFormat.JPEG,
                )?.upper ?: 0L
            }.getOrDefault(0L)
        } else {
            0L
        }

        return PortraitBokehCapabilities(
            supportsExtensionBokeh = (holderSizes.isNotEmpty() || surfaceTextureSizes.isNotEmpty()) &&
                jpegSizes.isNotEmpty(),
            supportsExtensionStrength = CaptureRequest.EXTENSION_STRENGTH in requestKeys,
            extensionPreviewSizes = holderSizes,
            extensionSurfaceTextureSizes = surfaceTextureSizes,
            extensionJpegSizes = jpegSizes,
            supportsZoomInExtension = CaptureRequest.CONTROL_ZOOM_RATIO in requestKeys,
            supportsTapFocusInExtension = CaptureRequest.CONTROL_AF_REGIONS in requestKeys &&
                CaptureRequest.CONTROL_AF_TRIGGER in requestKeys,
            supportsFlashInExtension = CaptureRequest.CONTROL_AE_MODE in requestKeys,
            estimatedCaptureLatencyMaxMs = latencyMaxMs,
            supportsFaceDetection = supportsFaceDetection,
            maxFaceCount = maxFaceCount,
            supportsDepthOutput = supportsDepthOutput,
        )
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
