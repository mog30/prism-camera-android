package com.mog30.prismcamera.core.gl.mesh

import com.mog30.prismcamera.core.camera.capability.CameraOpticalIntrinsics
import com.mog30.prismcamera.core.sensors.math.Quaternion
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class RollingShutterMeshBuilderTest {

    @Test
    fun `identity mesh maps corners accurately and indices stay within vertex bounds`() {
        val builder = RollingShutterMeshBuilder(cols = 4, rows = 16)
        val vertices = builder.buildIdentityMesh()
        val indices = builder.buildIndices()

        assertEquals((4 + 1) * (16 + 1) * 4, vertices.size)
        assertEquals(4 * 16 * 6, indices.size)

        for (index in indices) {
            val idx = index.toInt()
            assertTrue("Index out of range: $idx", idx in 0 until builder.vertexCount)
        }

        // Top-left vertex (r = 0, c = 0): xNdc = -1, yNdc = +1, u = 0, v = 1
        assertEquals(-1f, vertices[0], 1e-5f)
        assertEquals(1f, vertices[1], 1e-5f)
        assertEquals(0f, vertices[2], 1e-5f)
        assertEquals(1f, vertices[3], 1e-5f)

        // Bottom-right vertex (r = rows, c = cols): xNdc = +1, yNdc = -1, u = 1, v = 0
        val lastBase = (builder.vertexCount - 1) * RollingShutterMeshBuilder.FLOATS_PER_VERTEX
        assertEquals(1f, vertices[lastBase], 1e-5f)
        assertEquals(-1f, vertices[lastBase + 1], 1e-5f)
        assertEquals(1f, vertices[lastBase + 2], 1e-5f)
        assertEquals(0f, vertices[lastBase + 3], 1e-5f)
    }

    @Test
    fun `identity stabilization with crop margin produces exact inner UV window`() {
        val builder = RollingShutterMeshBuilder(cols = 4, rows = 8)
        val corrections = List(9) { Quaternion.IDENTITY }
        val vertices = builder.buildStabilizedMesh(
            rowCorrections = corrections,
            intrinsics = CameraOpticalIntrinsics.DEFAULT,
            cropMarginFraction = 0.14f,
            zoomRatio = 1f,
        )

        var minU = Float.POSITIVE_INFINITY
        var maxU = Float.NEGATIVE_INFINITY
        var minV = Float.POSITIVE_INFINITY
        var maxV = Float.NEGATIVE_INFINITY

        var ptr = 0
        while (ptr < vertices.size) {
            val u = vertices[ptr + 2]
            val v = vertices[ptr + 3]
            if (u < minU) minU = u
            if (u > maxU) maxU = u
            if (v < minV) minV = v
            if (v > maxV) maxV = v
            ptr += RollingShutterMeshBuilder.FLOATS_PER_VERTEX
        }

        assertEquals(0.14f, minU, 1e-4f)
        assertEquals(0.86f, maxU, 1e-4f)
        assertEquals(0.14f, minV, 1e-4f)
        assertEquals(0.86f, maxV, 1e-4f)
    }

    @Test
    fun `rolling shutter warp differentiates rows and never samples outside texture bounds`() {
        val builder = RollingShutterMeshBuilder(cols = 4, rows = 16)
        // Deliberately aggressive simultaneous pitch, yaw, roll + per-row shear to exercise
        // both rolling-shutter differentiation and border-safety shrinking.
        val rowCorrections = List(17) { row ->
            val t = row / 16f
            Quaternion.fromAngularVelocity(
                wx = 0.22f + 0.10f * t,
                wy = -0.25f + 0.18f * t,
                wz = 0.16f - 0.08f * t,
                dtSeconds = 1f,
            )
        }

        val vertices = builder.buildStabilizedMesh(
            rowCorrections = rowCorrections,
            intrinsics = CameraOpticalIntrinsics.DEFAULT,
            cropMarginFraction = 0.12f,
            zoomRatio = 1.5f,
        )

        var ptr = 0
        while (ptr < vertices.size) {
            val u = vertices[ptr + 2]
            val v = vertices[ptr + 3]
            assertTrue("U must be finite and within [0, 1], got $u", u.isFinite() && u in 0f..1f)
            assertTrue("V must be finite and within [0, 1], got $v", v.isFinite() && v in 0f..1f)
            ptr += RollingShutterMeshBuilder.FLOATS_PER_VERTEX
        }

        // Compare top row center vertex vs bottom row center vertex horizontal U shift (rolling-shutter shear)
        val stride = (builder.cols + 1) * RollingShutterMeshBuilder.FLOATS_PER_VERTEX
        val centerColOffset = (builder.cols / 2) * RollingShutterMeshBuilder.FLOATS_PER_VERTEX
        val topCenterU = vertices[centerColOffset + 2]
        val bottomCenterU = vertices[builder.rows * stride + centerColOffset + 2]

        assertTrue(
            "Rolling shutter per-row corrections must produce distinct horizontal U warp (top=$topCenterU, bottom=$bottomCenterU)",
            abs(topCenterU - bottomCenterU) > 0.01f,
        )
    }

    @Test
    fun `empty row corrections falls back cleanly to identity mesh`() {
        val builder = RollingShutterMeshBuilder(cols = 2, rows = 2)
        val identity = builder.buildIdentityMesh()
        val fallback = builder.buildStabilizedMesh(
            rowCorrections = emptyList(),
            intrinsics = CameraOpticalIntrinsics.DEFAULT,
            cropMarginFraction = 0.15f,
        )

        assertEquals(identity.size, fallback.size)
        for (i in identity.indices) {
            assertEquals(identity[i], fallback[i], 1e-6f)
        }
    }
}
