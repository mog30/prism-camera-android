package com.mog30.prismcamera.core.gl.lut

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.roundToInt

/**
 * Immutable 3D color lookup table stored in standard `.cube` / OpenGL `GL_TEXTURE_3D` memory order:
 * Red varies fastest (`x`), Green middle (`y`), Blue slowest (`z`):
 * `index = ((b * size + g) * size + r) * 3`.
 */
class Lut3dTable(
    val size: Int,
    val rgbData: FloatArray,
    val domainMin: FloatArray = floatArrayOf(0f, 0f, 0f),
    val domainMax: FloatArray = floatArrayOf(1f, 1f, 1f),
    val title: String = "",
) {
    init {
        require(size in MIN_LUT_SIZE..MAX_LUT_SIZE) {
            "LUT 3D size must be in $MIN_LUT_SIZE..$MAX_LUT_SIZE, got $size"
        }
        val expectedLength = size * size * size * CHANNELS
        require(rgbData.size == expectedLength) {
            "LUT 3D float count mismatch: expected $expectedLength, got ${rgbData.size}"
        }
        require(domainMin.size == CHANNELS && domainMax.size == CHANNELS) {
            "LUT domain bounds must have 3 channels"
        }
        for (c in 0 until CHANNELS) {
            require(domainMax[c] > domainMin[c]) {
                "LUT domainMax[$c] (${domainMax[c]}) must exceed domainMin[$c] (${domainMin[c]})"
            }
        }
    }

    private val invSpanR: Float = 1f / (domainMax[0] - domainMin[0])
    private val invSpanG: Float = 1f / (domainMax[1] - domainMin[1])
    private val invSpanB: Float = 1f / (domainMax[2] - domainMin[2])
    private val maxCoord: Float = (size - 1).toFloat()
    private val planeStride: Int = size * size * CHANNELS
    private val rowStride: Int = size * CHANNELS

    /**
     * Converts the 3D LUT into a tightly packed direct [ByteBuffer] (`GL_RGB`, `GL_UNSIGNED_BYTE`)
     * suitable for `GLES30.glTexImage3D` with `GL_UNPACK_ALIGNMENT = 1`.
     */
    fun toRgb8ByteBuffer(): ByteBuffer {
        val buffer = ByteBuffer.allocateDirect(rgbData.size).order(ByteOrder.nativeOrder())
        for (i in rgbData.indices) {
            val byteVal = (rgbData[i].coerceIn(0f, 1f) * 255f).roundToInt().coerceIn(0, 255)
            buffer.put(byteVal.toByte())
        }
        buffer.position(0)
        return buffer
    }

    /**
     * Performs exact trilinear interpolation in the 3D LUT lattice for normalized input RGB in `[0, 1]`
     * and blends with the original color according to [intensity] (`0f..1f`).
     */
    fun sampleTrilinear(
        r: Float,
        g: Float,
        b: Float,
        intensity: Float = 1f,
        outRgb: FloatArray,
    ) {
        val nr = ((r - domainMin[0]) * invSpanR).coerceIn(0f, 1f)
        val ng = ((g - domainMin[1]) * invSpanG).coerceIn(0f, 1f)
        val nb = ((b - domainMin[2]) * invSpanB).coerceIn(0f, 1f)

        val fx = nr * maxCoord
        val fy = ng * maxCoord
        val fz = nb * maxCoord

        val x0 = fx.toInt().coerceIn(0, size - 1)
        val y0 = fy.toInt().coerceIn(0, size - 1)
        val z0 = fz.toInt().coerceIn(0, size - 1)
        val x1 = (x0 + 1).coerceAtMost(size - 1)
        val y1 = (y0 + 1).coerceAtMost(size - 1)
        val z1 = (z0 + 1).coerceAtMost(size - 1)

        val tx = fx - x0
        val ty = fy - y0
        val tz = fz - z0

        val z0Base = z0 * planeStride
        val z1Base = z1 * planeStride
        val y0Off = y0 * rowStride
        val y1Off = y1 * rowStride
        val x0Off = x0 * CHANNELS
        val x1Off = x1 * CHANNELS

        val idx000 = z0Base + y0Off + x0Off
        val idx100 = z0Base + y0Off + x1Off
        val idx010 = z0Base + y1Off + x0Off
        val idx110 = z0Base + y1Off + x1Off
        val idx001 = z1Base + y0Off + x0Off
        val idx101 = z1Base + y0Off + x1Off
        val idx011 = z1Base + y1Off + x0Off
        val idx111 = z1Base + y1Off + x1Off

        val w = intensity.coerceIn(0f, 1f)
        val invW = 1f - w

        val c00r = rgbData[idx000] + (rgbData[idx100] - rgbData[idx000]) * tx
        val c10r = rgbData[idx010] + (rgbData[idx110] - rgbData[idx010]) * tx
        val c01r = rgbData[idx001] + (rgbData[idx101] - rgbData[idx001]) * tx
        val c11r = rgbData[idx011] + (rgbData[idx111] - rgbData[idx011]) * tx
        val c0r = c00r + (c10r - c00r) * ty
        val c1r = c01r + (c11r - c01r) * ty
        val gradedR = c0r + (c1r - c0r) * tz

        val c00g = rgbData[idx000 + 1] + (rgbData[idx100 + 1] - rgbData[idx000 + 1]) * tx
        val c10g = rgbData[idx010 + 1] + (rgbData[idx110 + 1] - rgbData[idx010 + 1]) * tx
        val c01g = rgbData[idx001 + 1] + (rgbData[idx101 + 1] - rgbData[idx001 + 1]) * tx
        val c11g = rgbData[idx011 + 1] + (rgbData[idx111 + 1] - rgbData[idx011 + 1]) * tx
        val c0g = c00g + (c10g - c00g) * ty
        val c1g = c01g + (c11g - c01g) * ty
        val gradedG = c0g + (c1g - c0g) * tz

        val c00b = rgbData[idx000 + 2] + (rgbData[idx100 + 2] - rgbData[idx000 + 2]) * tx
        val c10b = rgbData[idx010 + 2] + (rgbData[idx110 + 2] - rgbData[idx010 + 2]) * tx
        val c01b = rgbData[idx001 + 2] + (rgbData[idx101 + 2] - rgbData[idx001 + 2]) * tx
        val c11b = rgbData[idx011 + 2] + (rgbData[idx111 + 2] - rgbData[idx011 + 2]) * tx
        val c0b = c00b + (c10b - c00b) * ty
        val c1b = c01b + (c11b - c01b) * ty
        val gradedB = c0b + (c1b - c0b) * tz

        outRgb[0] = (r * invW + gradedR * w).coerceIn(0f, 1f)
        outRgb[1] = (g * invW + gradedG * w).coerceIn(0f, 1f)
        outRgb[2] = (b * invW + gradedB * w).coerceIn(0f, 1f)
    }

    companion object {
        const val CHANNELS = 3
        const val MIN_LUT_SIZE = 2
        const val MAX_LUT_SIZE = 65

        fun identity(size: Int = 2): Lut3dTable {
            require(size in MIN_LUT_SIZE..MAX_LUT_SIZE)
            val data = FloatArray(size * size * size * CHANNELS)
            val denom = (size - 1).toFloat()
            var ptr = 0
            for (b in 0 until size) {
                val fb = b / denom
                for (g in 0 until size) {
                    val fg = g / denom
                    for (r in 0 until size) {
                        data[ptr++] = r / denom
                        data[ptr++] = fg
                        data[ptr++] = fb
                    }
                }
            }
            return Lut3dTable(size = size, rgbData = data, title = "Identity")
        }
    }
}
