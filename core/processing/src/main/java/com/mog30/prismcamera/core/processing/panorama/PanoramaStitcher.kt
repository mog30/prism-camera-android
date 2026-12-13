package com.mog30.prismcamera.core.processing.panorama

import com.mog30.prismcamera.core.camera.capture.CapturedPanoramaSequence

enum class PanoramaProjection {
    CYLINDRICAL,
    EQUIRECTANGULAR_360,
}

enum class StitchBackendKind {
    GEOMETRIC_CPU,
    LOCAL_AI_ONNX,
    LOCAL_AI_LITERT,
}

class PanoramaStitchResult(
    val width: Int,
    val height: Int,
    val argbPixels: IntArray,
    val projection: PanoramaProjection,
    val backendUsed: StitchBackendKind,
    val horizontalCoverageDegrees: Float,
)

/**
 * Clean, backend-agnostic panorama stitching contract.
 *
 * Allows seamless replacement or augmentation of the default geometric stitcher
 * ([GeometricPanoramaStitcher]) with a future on-device neural stitching / seam-blending model
 * (ONNX Runtime or LiteRT) without modifying camera capture or UI layers.
 */
interface PanoramaStitcher {
    val backendKind: StitchBackendKind
    val isAvailable: Boolean

    suspend fun stitch(
        sequence: CapturedPanoramaSequence,
        onProgress: (stageLabel: String, fraction: Float) -> Unit = { _, _ -> },
    ): Result<PanoramaStitchResult>
}

/**
 * Dedicated extension contract for a future local neural panorama stitcher (ONNX Runtime / LiteRT).
 */
interface LocalAiPanoramaStitcher : PanoramaStitcher {
    val modelIdentifier: String
}

/**
 * Default placeholder stub when no local ONNX/LiteRT panorama model is bundled yet.
 */
class LocalAiPanoramaStitcherStub(
    override val backendKind: StitchBackendKind = StitchBackendKind.LOCAL_AI_LITERT,
    override val modelIdentifier: String = "prism-pano-stitch-v1-unbundled",
) : LocalAiPanoramaStitcher {
    override val isAvailable: Boolean = false

    override suspend fun stitch(
        sequence: CapturedPanoramaSequence,
        onProgress: (stageLabel: String, fraction: Float) -> Unit,
    ): Result<PanoramaStitchResult> =
        Result.failure(UnsupportedOperationException("Local AI panorama model '$modelIdentifier' is not installed"))
}

/**
 * Orchestrating [PanoramaStitcher] that prefers an installed local AI backend when available and
 * transparently falls back to [geometricFallback] otherwise.
 */
class DelegatingPanoramaStitcher(
    private val localAiStitcher: LocalAiPanoramaStitcher?,
    private val geometricFallback: PanoramaStitcher,
) : PanoramaStitcher {

    override val backendKind: StitchBackendKind
        get() = if (localAiStitcher?.isAvailable == true) {
            localAiStitcher.backendKind
        } else {
            geometricFallback.backendKind
        }

    override val isAvailable: Boolean
        get() = (localAiStitcher?.isAvailable == true) || geometricFallback.isAvailable

    override suspend fun stitch(
        sequence: CapturedPanoramaSequence,
        onProgress: (stageLabel: String, fraction: Float) -> Unit,
    ): Result<PanoramaStitchResult> {
        if (localAiStitcher != null && localAiStitcher.isAvailable) {
            val aiResult = localAiStitcher.stitch(sequence, onProgress)
            if (aiResult.isSuccess) return aiResult
        }
        return geometricFallback.stitch(sequence, onProgress)
    }
}
