package com.mog30.prismcamera.core.gl.mesh

import com.mog30.prismcamera.core.camera.capability.CameraOpticalIntrinsics
import com.mog30.prismcamera.core.sensors.math.Quaternion

/**
 * Generates an OpenGL ES interleaved triangle mesh (`[xNdc, yNdc, uIn, vIn]`) applying per-row
 * pinhole homographies `K * R_row^-1 * K^-1` for real-time Super-Steady angular stabilization and
 * rolling-shutter skew compensation, with guaranteed UV-in-bounds safety clamping.
 */
class RollingShutterMeshBuilder(
    val cols: Int = DEFAULT_COLS,
    val rows: Int = DEFAULT_ROWS,
) {
    init {
        require(cols >= 1 && rows >= 1) { "Mesh dimensions must be >= 1" }
    }

    val vertexCount: Int = (cols + 1) * (rows + 1)
    val floatCount: Int = vertexCount * FLOATS_PER_VERTEX
    val indexCount: Int = cols * rows * 6

    /**
     * Builds the static indexed triangle connectivity (`GL_TRIANGLES`) once for IBO upload.
     */
    fun buildIndices(): ShortArray {
        val indices = ShortArray(indexCount)
        var ptr = 0
        val stride = cols + 1
        for (r in 0 until rows) {
            for (c in 0 until cols) {
                val topLeft = (r * stride + c).toShort()
                val topRight = (topLeft + 1).toShort()
                val bottomLeft = ((r + 1) * stride + c).toShort()
                val bottomRight = (bottomLeft + 1).toShort()

                indices[ptr++] = topLeft
                indices[ptr++] = bottomLeft
                indices[ptr++] = topRight

                indices[ptr++] = topRight
                indices[ptr++] = bottomLeft
                indices[ptr++] = bottomRight
            }
        }
        return indices
    }

    /**
     * Populates [outVertices] with an identity pass-through mesh (zero crop, zero warp).
     */
    fun buildIdentityMesh(outVertices: FloatArray = FloatArray(floatCount)): FloatArray {
        require(outVertices.size >= floatCount) { "Vertex buffer too small: ${outVertices.size} < $floatCount" }
        var ptr = 0
        for (r in 0..rows) {
            val vOut = 1f - (r.toFloat() / rows.toFloat())
            val yNdc = vOut * 2f - 1f
            for (c in 0..cols) {
                val uOut = c.toFloat() / cols.toFloat()
                val xNdc = uOut * 2f - 1f
                outVertices[ptr++] = xNdc
                outVertices[ptr++] = yNdc
                outVertices[ptr++] = uOut
                outVertices[ptr++] = vOut
            }
        }
        return outVertices
    }

    /**
     * Populates [outVertices] with a stabilized, rolling-shutter-compensated inverse-warp mesh.
     *
     * [rowCorrections] maps actual sensor orientation -> smoothed virtual orientation per vertical
     * row (`row = 0` at top of sensor, `row = rows` at bottom). If [rowCorrections] has a different
     * size than `rows + 1`, rows are sampled proportionally.
     */
    fun buildStabilizedMesh(
        rowCorrections: List<Quaternion>,
        intrinsics: CameraOpticalIntrinsics,
        cropMarginFraction: Float,
        zoomRatio: Float = 1f,
        outVertices: FloatArray = FloatArray(floatCount),
    ): FloatArray {
        require(outVertices.size >= floatCount) { "Vertex buffer too small: ${outVertices.size} < $floatCount" }
        if (rowCorrections.isEmpty()) {
            return buildIdentityMesh(outVertices)
        }

        val margin = cropMarginFraction.coerceIn(0f, 0.30f)
        val innerScale = 1f - 2f * margin
        val (effFx, effFy) = intrinsics.effectiveFocalNorm(zoomRatio)
        val safeFx = effFx.coerceAtLeast(0.2f)
        val safeFy = effFy.coerceAtLeast(0.2f)
        val cx = intrinsics.cxNorm.coerceIn(0.3f, 0.7f)
        val cy = intrinsics.cyNorm.coerceIn(0.3f, 0.7f)

        var minU = Float.POSITIVE_INFINITY
        var maxU = Float.NEGATIVE_INFINITY
        var minV = Float.POSITIVE_INFINITY
        var maxV = Float.NEGATIVE_INFINITY

        var ptr = 0
        for (r in 0..rows) {
            val rowFraction = r.toFloat() / rows.toFloat()
            val vOut = 1f - rowFraction
            val yNdc = vOut * 2f - 1f
            val qCorr = sampleRowQuaternion(rowCorrections, rowFraction)
            // Inverse warp: virtual stabilized ray -> actual captured sensor frame.
            val qInv = qCorr.conjugate()

            val vCropped = cy + (vOut - cy) * innerScale
            val rayY = (vCropped - cy) / safeFy

            for (c in 0..cols) {
                val uOut = c.toFloat() / cols.toFloat()
                val xNdc = uOut * 2f - 1f

                val uCropped = cx + (uOut - cx) * innerScale
                val rayX = (uCropped - cx) / safeFx

                val (rx, ry, rz) = qInv.rotateVector(rayX, rayY, 1f)
                val safeZ = rz.coerceAtLeast(MIN_RAY_Z)

                val uIn = cx + (rx / safeZ) * safeFx
                val vIn = cy + (ry / safeZ) * safeFy

                if (uIn < minU) minU = uIn
                if (uIn > maxU) maxU = uIn
                if (vIn < minV) minV = vIn
                if (vIn > maxV) maxV = vIn

                outVertices[ptr++] = xNdc
                outVertices[ptr++] = yNdc
                outVertices[ptr++] = uIn
                outVertices[ptr++] = vIn
            }
        }

        // Dynamic UV border-safety pass: if extreme simultaneous pitch+yaw+roll pushed any corner
        // past [0, 1], shrink uniformly around (cx, cy) so zero black edges can ever appear.
        val lowBound = UV_BORDER_EPS
        val highBound = 1f - UV_BORDER_EPS
        if (minU < lowBound || maxU > highBound || minV < lowBound || maxV > highBound) {
            var scale = 1f
            if (minU < lowBound && cx > minU) {
                scale = minOf(scale, (cx - lowBound) / (cx - minU))
            }
            if (maxU > highBound && maxU > cx) {
                scale = minOf(scale, (highBound - cx) / (maxU - cx))
            }
            if (minV < lowBound && cy > minV) {
                scale = minOf(scale, (cy - lowBound) / (cy - minV))
            }
            if (maxV > highBound && maxV > cy) {
                scale = minOf(scale, (highBound - cy) / (maxV - cy))
            }
            val safeScale = scale.coerceIn(0.1f, 1f)
            var vPtr = 0
            while (vPtr < floatCount) {
                val u = outVertices[vPtr + 2]
                val v = outVertices[vPtr + 3]
                outVertices[vPtr + 2] = (cx + (u - cx) * safeScale).coerceIn(lowBound, highBound)
                outVertices[vPtr + 3] = (cy + (v - cy) * safeScale).coerceIn(lowBound, highBound)
                vPtr += FLOATS_PER_VERTEX
            }
        }

        return outVertices
    }

    private fun sampleRowQuaternion(
        rowCorrections: List<Quaternion>,
        rowFraction: Float,
    ): Quaternion {
        if (rowCorrections.size == 1) return rowCorrections[0]
        val scaled = rowFraction.coerceIn(0f, 1f) * (rowCorrections.size - 1)
        val idx0 = scaled.toInt().coerceIn(0, rowCorrections.lastIndex)
        val idx1 = (idx0 + 1).coerceAtMost(rowCorrections.lastIndex)
        val frac = scaled - idx0
        return if (idx0 == idx1 || frac < 1e-4f) {
            rowCorrections[idx0]
        } else {
            Quaternion.slerp(rowCorrections[idx0], rowCorrections[idx1], frac)
        }
    }

    companion object {
        const val DEFAULT_COLS = 4
        const val DEFAULT_ROWS = 16
        const val FLOATS_PER_VERTEX = 4
        private const val MIN_RAY_Z = 0.1f
        private const val UV_BORDER_EPS = 0.002f
    }
}
