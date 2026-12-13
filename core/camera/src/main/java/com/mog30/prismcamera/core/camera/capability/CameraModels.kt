package com.mog30.prismcamera.core.camera.capability

import android.util.Size

enum class LensFacing {
    BACK,
    FRONT,
    EXTERNAL,
}

enum class HardwareLevel(val rank: Int) {
    LEGACY(0),
    EXTERNAL(1),
    LIMITED(2),
    FULL(3),
    LEVEL_3(4),
    ;

    val isFullOrHigher: Boolean
        get() = rank >= FULL.rank
}

data class CameraSize(
    val width: Int,
    val height: Int,
) {
    val area: Long
        get() = width.toLong() * height.toLong()

    val aspectRatio: Float
        get() = if (height == 0) 0f else width.toFloat() / height.toFloat()

    fun toAndroidSize(): Size = Size(width, height)

    companion object {
        fun fromAndroidSize(size: Size): CameraSize = CameraSize(size.width, size.height)
    }
}

data class PhysicalLensInfo(
    val physicalCameraId: String,
    val logicalCameraId: String,
    val isDirectOpenable: Boolean,
    val facing: LensFacing,
    val focalLengthMm: Float,
    val equivalent35mmFocalLengthMm: Float,
    val zoomFactor: Float,
    val zoomLabel: String,
    val aperture: Float?,
    val sensorOrientation: Int,
    val minFocusDistanceDiopters: Float,
    val supportedPreviewSizes: List<CameraSize>,
    val supportedJpegSizes: List<CameraSize>,
    val supportsManualSensor: Boolean,
    val supportsRaw: Boolean,
    val supportsUltraHighResolution: Boolean,
    val proCapabilities: ProCapabilities = ProCapabilities.EMPTY,
    val ultraHighResCapabilities: UltraHighResCapabilities = UltraHighResCapabilities.UNSUPPORTED,
    val highSpeedCapabilities: HighSpeedCapabilities = HighSpeedCapabilities.UNSUPPORTED,
    val opticalIntrinsics: CameraOpticalIntrinsics = CameraOpticalIntrinsics.DEFAULT,
)

data class LogicalCameraInfo(
    val cameraId: String,
    val facing: LensFacing,
    val hardwareLevel: HardwareLevel,
    val isLogicalMultiCamera: Boolean,
    val sensorOrientation: Int,
    val zoomRatioRange: ClosedFloatingPointRange<Float>,
    val supportedPreviewSizes: List<CameraSize>,
    val supportedJpegSizes: List<CameraSize>,
    val supportedYuvSizes: List<CameraSize> = emptyList(),
    val supportedRawSizes: List<CameraSize> = emptyList(),
    val supportsRawCapture: Boolean = false,
    val supportedAeFpsRanges: List<IntRange>,
    val physicalLenses: List<PhysicalLensInfo>,
    val defaultLens: PhysicalLensInfo,
    val proCapabilities: ProCapabilities = ProCapabilities.EMPTY,
    val ultraHighResCapabilities: UltraHighResCapabilities = UltraHighResCapabilities.UNSUPPORTED,
    val highSpeedCapabilities: HighSpeedCapabilities = HighSpeedCapabilities.UNSUPPORTED,
    val opticalIntrinsics: CameraOpticalIntrinsics = CameraOpticalIntrinsics.DEFAULT,
    val portraitCapabilities: PortraitBokehCapabilities = PortraitBokehCapabilities.FALLBACK_ONLY,
)

data class CameraInventory(
    val backCameras: List<LogicalCameraInfo>,
    val frontCameras: List<LogicalCameraInfo>,
    val externalCameras: List<LogicalCameraInfo>,
) {
    val primaryBackCamera: LogicalCameraInfo?
        get() = backCameras.firstOrNull { it.isLogicalMultiCamera && it.hardwareLevel.isFullOrHigher }
            ?: backCameras.firstOrNull { it.hardwareLevel.isFullOrHigher }
            ?: backCameras.firstOrNull()

    val primaryFrontCamera: LogicalCameraInfo?
        get() = frontCameras.firstOrNull { it.hardwareLevel.isFullOrHigher }
            ?: frontCameras.firstOrNull()

    val allCameras: List<LogicalCameraInfo>
        get() = backCameras + frontCameras + externalCameras

    val supportsHighSpeedVideo: Boolean
        get() = allCameras.any { logical ->
            logical.highSpeedCapabilities.isSupported ||
                logical.physicalLenses.any { it.highSpeedCapabilities.isSupported }
        }

    fun findLogicalCamera(cameraId: String): LogicalCameraInfo? =
        allCameras.firstOrNull { it.cameraId == cameraId }

    fun lensesForFacing(facing: LensFacing): List<PhysicalLensInfo> {
        val primary = when (facing) {
            LensFacing.BACK -> primaryBackCamera
            LensFacing.FRONT -> primaryFrontCamera
            LensFacing.EXTERNAL -> externalCameras.firstOrNull()
        } ?: return emptyList()

        // If the primary logical camera already aggregates multiple physical sensors, use its lenses.
        if (primary.isLogicalMultiCamera && primary.physicalLenses.size > 1) {
            return primary.physicalLenses
        }

        // Otherwise gather distinct standalone cameras for the same facing (common on HALs that
        // expose ultrawide/tele as separate IDs in cameraIdList rather than one logical camera).
        val camerasOfFacing = when (facing) {
            LensFacing.BACK -> backCameras
            LensFacing.FRONT -> frontCameras
            LensFacing.EXTERNAL -> externalCameras
        }
        val standaloneLenses = camerasOfFacing
            .flatMap { it.physicalLenses }
            .distinctBy { it.physicalCameraId }

        return normalizeLensZoomFactors(standaloneLenses)
    }
}
