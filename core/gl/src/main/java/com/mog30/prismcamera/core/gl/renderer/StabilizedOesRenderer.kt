package com.mog30.prismcamera.core.gl.renderer

import android.opengl.GLES11Ext
import android.opengl.GLES30
import com.mog30.prismcamera.core.camera.request.PortraitFocusMask
import com.mog30.prismcamera.core.gl.lut.Lut3dTable
import com.mog30.prismcamera.core.gl.mesh.RollingShutterMeshBuilder
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.nio.ShortBuffer

/**
 * OpenGL ES 3.x OES camera texture renderer drawing a dynamically warped rolling-shutter triangle
 * mesh via VAO + dynamic VBO + static IBO with zero per-frame allocations.
 */
class StabilizedOesRenderer(
    private val meshBuilder: RollingShutterMeshBuilder,
) {
    var oesTextureId: Int = 0
        private set

    private var programId: Int = 0
    private var vaoId: Int = 0
    private var vboId: Int = 0
    private var iboId: Int = 0
    private var lutTextureId: Int = 0
    private var uploadedLutSize: Float = 0f
    private var stMatrixLocation: Int = -1
    private var textureLocation: Int = -1
    private var lutTextureLocation: Int = -1
    private var lutIntensityLocation: Int = -1
    private var lutSizeLocation: Int = -1
    private var bokehStrengthLocation: Int = -1
    private var focusCenterLocation: Int = -1
    private var focusRadiusLocation: Int = -1
    private var aspectRatioLocation: Int = -1

    private val vertexFloatArray = FloatArray(meshBuilder.floatCount)
    private val vertexBuffer: FloatBuffer = ByteBuffer
        .allocateDirect(meshBuilder.floatCount * BYTES_PER_FLOAT)
        .order(ByteOrder.nativeOrder())
        .asFloatBuffer()

    private val indexBuffer: ShortBuffer

    init {
        val indices = meshBuilder.buildIndices()
        indexBuffer = ByteBuffer
            .allocateDirect(indices.size * BYTES_PER_SHORT)
            .order(ByteOrder.nativeOrder())
            .asShortBuffer()
            .apply {
                put(indices)
                position(0)
            }
    }

    fun initialize() {
        programId = linkProgram(VERTEX_SHADER_ES32, FRAGMENT_SHADER_ES32)
        stMatrixLocation = GLES30.glGetUniformLocation(programId, "uStMatrix")
        textureLocation = GLES30.glGetUniformLocation(programId, "uTexture")
        lutTextureLocation = GLES30.glGetUniformLocation(programId, "uLutTexture")
        lutIntensityLocation = GLES30.glGetUniformLocation(programId, "uLutIntensity")
        lutSizeLocation = GLES30.glGetUniformLocation(programId, "uLutSize")
        bokehStrengthLocation = GLES30.glGetUniformLocation(programId, "uBokehStrength")
        focusCenterLocation = GLES30.glGetUniformLocation(programId, "uFocusCenter")
        focusRadiusLocation = GLES30.glGetUniformLocation(programId, "uFocusRadius")
        aspectRatioLocation = GLES30.glGetUniformLocation(programId, "uAspectRatio")

        oesTextureId = createOesTexture()
        lutTextureId = createLut3dTexture()
        uploadLut3dTextureData(Lut3dTable.identity(size = 2))
        uploadedLutSize = 0f

        val vaos = IntArray(1)
        GLES30.glGenVertexArrays(1, vaos, 0)
        vaoId = vaos[0]

        val buffers = IntArray(2)
        GLES30.glGenBuffers(2, buffers, 0)
        vboId = buffers[0]
        iboId = buffers[1]

        meshBuilder.buildIdentityMesh(vertexFloatArray)
        vertexBuffer.clear()
        vertexBuffer.put(vertexFloatArray)
        vertexBuffer.position(0)

        GLES30.glBindVertexArray(vaoId)

        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, vboId)
        GLES30.glBufferData(
            GLES30.GL_ARRAY_BUFFER,
            meshBuilder.floatCount * BYTES_PER_FLOAT,
            vertexBuffer,
            GLES30.GL_DYNAMIC_DRAW,
        )

        GLES30.glBindBuffer(GLES30.GL_ELEMENT_ARRAY_BUFFER, iboId)
        GLES30.glBufferData(
            GLES30.GL_ELEMENT_ARRAY_BUFFER,
            meshBuilder.indexCount * BYTES_PER_SHORT,
            indexBuffer,
            GLES30.GL_STATIC_DRAW,
        )

        val strideBytes = RollingShutterMeshBuilder.FLOATS_PER_VERTEX * BYTES_PER_FLOAT
        GLES30.glEnableVertexAttribArray(0)
        GLES30.glVertexAttribPointer(0, 2, GLES30.GL_FLOAT, false, strideBytes, 0)

        GLES30.glEnableVertexAttribArray(1)
        GLES30.glVertexAttribPointer(
            1,
            2,
            GLES30.GL_FLOAT,
            false,
            strideBytes,
            2 * BYTES_PER_FLOAT,
        )

        GLES30.glBindVertexArray(0)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, 0)
        GLES30.glBindBuffer(GLES30.GL_ELEMENT_ARRAY_BUFFER, 0)
    }

    fun getScratchVertexArray(): FloatArray = vertexFloatArray

    fun uploadMeshVertices() {
        if (vboId == 0) return
        vertexBuffer.clear()
        vertexBuffer.put(vertexFloatArray)
        vertexBuffer.position(0)

        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, vboId)
        GLES30.glBufferSubData(
            GLES30.GL_ARRAY_BUFFER,
            0,
            meshBuilder.floatCount * BYTES_PER_FLOAT,
            vertexBuffer,
        )
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, 0)
    }

    fun uploadLut3d(table: Lut3dTable?) {
        if (lutTextureId == 0) return
        if (table == null) {
            uploadedLutSize = 0f
            return
        }
        uploadLut3dTextureData(table)
        uploadedLutSize = table.size.toFloat()
    }

    fun draw(
        viewportWidth: Int,
        viewportHeight: Int,
        stMatrix: FloatArray,
        lutIntensity: Float = 0f,
        bokehStrength: Float = 0f,
        focusMask: PortraitFocusMask = PortraitFocusMask.DEFAULT,
    ) {
        if (programId == 0 || oesTextureId == 0 || viewportWidth <= 0 || viewportHeight <= 0) return

        GLES30.glViewport(0, 0, viewportWidth, viewportHeight)
        GLES30.glClearColor(0f, 0f, 0f, 1f)
        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)

        GLES30.glUseProgram(programId)
        GLES30.glUniformMatrix4fv(stMatrixLocation, 1, false, stMatrix, 0)

        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, oesTextureId)
        GLES30.glUniform1i(textureLocation, 0)

        GLES30.glActiveTexture(GLES30.GL_TEXTURE1)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_3D, lutTextureId)
        GLES30.glUniform1i(lutTextureLocation, 1)

        val effectiveIntensity = if (uploadedLutSize > 1.5f) lutIntensity.coerceIn(0f, 1f) else 0f
        GLES30.glUniform1f(lutIntensityLocation, effectiveIntensity)
        GLES30.glUniform1f(lutSizeLocation, uploadedLutSize)

        GLES30.glUniform1f(bokehStrengthLocation, bokehStrength.coerceIn(0f, 1f))
        GLES30.glUniform2f(focusCenterLocation, focusMask.centerX, focusMask.centerY)
        GLES30.glUniform2f(
            focusRadiusLocation,
            focusMask.radiusX.coerceAtLeast(0.05f),
            focusMask.radiusY.coerceAtLeast(0.05f),
        )
        val aspectRatio = viewportWidth.toFloat() / viewportHeight.toFloat()
        GLES30.glUniform1f(aspectRatioLocation, aspectRatio)

        GLES30.glBindVertexArray(vaoId)
        GLES30.glDrawElements(
            GLES30.GL_TRIANGLES,
            meshBuilder.indexCount,
            GLES30.GL_UNSIGNED_SHORT,
            0,
        )
        GLES30.glBindVertexArray(0)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE1)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_3D, 0)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, 0)
        GLES30.glUseProgram(0)
    }

    fun release() {
        if (vaoId != 0) {
            GLES30.glDeleteVertexArrays(1, intArrayOf(vaoId), 0)
            vaoId = 0
        }
        if (vboId != 0 || iboId != 0) {
            GLES30.glDeleteBuffers(2, intArrayOf(vboId, iboId), 0)
            vboId = 0
            iboId = 0
        }
        if (oesTextureId != 0) {
            GLES30.glDeleteTextures(1, intArrayOf(oesTextureId), 0)
            oesTextureId = 0
        }
        if (lutTextureId != 0) {
            GLES30.glDeleteTextures(1, intArrayOf(lutTextureId), 0)
            lutTextureId = 0
        }
        uploadedLutSize = 0f
        if (programId != 0) {
            GLES30.glDeleteProgram(programId)
            programId = 0
        }
    }

    private fun createLut3dTexture(): Int {
        val textures = IntArray(1)
        GLES30.glGenTextures(1, textures, 0)
        val id = textures[0]
        GLES30.glBindTexture(GLES30.GL_TEXTURE_3D, id)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_3D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_3D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_3D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_3D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_3D, GLES30.GL_TEXTURE_WRAP_R, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_3D, 0)
        return id
    }

    private fun uploadLut3dTextureData(table: Lut3dTable) {
        val pixels = table.toRgb8ByteBuffer()
        GLES30.glBindTexture(GLES30.GL_TEXTURE_3D, lutTextureId)
        GLES30.glPixelStorei(GLES30.GL_UNPACK_ALIGNMENT, 1)
        GLES30.glTexImage3D(
            GLES30.GL_TEXTURE_3D,
            0,
            GLES30.GL_RGB8,
            table.size,
            table.size,
            table.size,
            0,
            GLES30.GL_RGB,
            GLES30.GL_UNSIGNED_BYTE,
            pixels,
        )
        GLES30.glPixelStorei(GLES30.GL_UNPACK_ALIGNMENT, 4)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_3D, 0)
    }

    private fun createOesTexture(): Int {
        val textures = IntArray(1)
        GLES30.glGenTextures(1, textures, 0)
        val id = textures[0]
        GLES30.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, id)
        GLES30.glTexParameteri(
            GLES11Ext.GL_TEXTURE_EXTERNAL_OES,
            GLES30.GL_TEXTURE_MIN_FILTER,
            GLES30.GL_LINEAR,
        )
        GLES30.glTexParameteri(
            GLES11Ext.GL_TEXTURE_EXTERNAL_OES,
            GLES30.GL_TEXTURE_MAG_FILTER,
            GLES30.GL_LINEAR,
        )
        GLES30.glTexParameteri(
            GLES11Ext.GL_TEXTURE_EXTERNAL_OES,
            GLES30.GL_TEXTURE_WRAP_S,
            GLES30.GL_CLAMP_TO_EDGE,
        )
        GLES30.glTexParameteri(
            GLES11Ext.GL_TEXTURE_EXTERNAL_OES,
            GLES30.GL_TEXTURE_WRAP_T,
            GLES30.GL_CLAMP_TO_EDGE,
        )
        GLES30.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, 0)
        return id
    }

    private fun linkProgram(vertexSrc: String, fragmentSrc: String): Int {
        val vs = compileShader(GLES30.GL_VERTEX_SHADER, vertexSrc)
        val fs = compileShader(GLES30.GL_FRAGMENT_SHADER, fragmentSrc)
        val program = GLES30.glCreateProgram()
        GLES30.glAttachShader(program, vs)
        GLES30.glAttachShader(program, fs)
        GLES30.glLinkProgram(program)

        val linkStatus = IntArray(1)
        GLES30.glGetProgramiv(program, GLES30.GL_LINK_STATUS, linkStatus, 0)
        GLES30.glDeleteShader(vs)
        GLES30.glDeleteShader(fs)

        if (linkStatus[0] == 0) {
            val log = GLES30.glGetProgramInfoLog(program)
            GLES30.glDeleteProgram(program)
            error("Failed to link OpenGL ES 3.2 shader program: $log")
        }
        return program
    }

    private fun compileShader(type: Int, source: String): Int {
        val shader = GLES30.glCreateShader(type)
        GLES30.glShaderSource(shader, source)
        GLES30.glCompileShader(shader)
        val compiled = IntArray(1)
        GLES30.glGetShaderiv(shader, GLES30.GL_COMPILE_STATUS, compiled, 0)
        if (compiled[0] == 0) {
            val log = GLES30.glGetShaderInfoLog(shader)
            GLES30.glDeleteShader(shader)
            error("Failed to compile OpenGL ES 3.2 shader (type=$type): $log")
        }
        return shader
    }

    companion object {
        private const val BYTES_PER_FLOAT = 4
        private const val BYTES_PER_SHORT = 2

        private const val VERTEX_SHADER_ES32 = """#version 320 es
layout(location = 0) in vec2 aPosition;
layout(location = 1) in vec2 aTexCoord;
uniform mat4 uStMatrix;
out vec2 vTexCoord;
out vec2 vDisplayUv;
void main() {
    gl_Position = vec4(aPosition, 0.0, 1.0);
    vTexCoord = (uStMatrix * vec4(aTexCoord, 0.0, 1.0)).xy;
    vDisplayUv = vec2(aTexCoord.x, 1.0 - aTexCoord.y);
}
"""

        private const val FRAGMENT_SHADER_ES32 = """#version 320 es
#extension GL_OES_EGL_image_external_essl3 : require
precision mediump float;
in vec2 vTexCoord;
in vec2 vDisplayUv;
uniform samplerExternalOES uTexture;
uniform mediump sampler3D uLutTexture;
uniform float uLutIntensity;
uniform float uLutSize;
uniform float uBokehStrength;
uniform vec2 uFocusCenter;
uniform vec2 uFocusRadius;
uniform float uAspectRatio;
out vec4 fragColor;

vec3 sampleBokeh(vec2 uv, float coc) {
    const int TAPS = 16;
    const float GOLDEN_ANGLE = 2.39996323;
    float maxRadius = 0.022 * coc;
    vec2 radiusScale = vec2(maxRadius / max(uAspectRatio, 0.5), maxRadius);
    vec3 acc = vec3(0.0);
    float weightSum = 0.0;
    for (int i = 0; i < TAPS; i++) {
        float fi = float(i);
        float r = sqrt((fi + 0.5) / float(TAPS));
        float theta = fi * GOLDEN_ANGLE;
        vec2 offset = vec2(cos(theta), sin(theta)) * r * radiusScale;
        vec2 sampleUv = clamp(uv + offset, vec2(0.002), vec2(0.998));
        vec3 col = texture(uTexture, sampleUv).rgb;
        float luma = dot(col, vec3(0.299, 0.587, 0.114));
        float w = 1.0 + 0.35 * luma * luma;
        acc += col * w;
        weightSum += w;
    }
    return acc / max(weightSum, 0.0001);
}

void main() {
    vec4 src = texture(uTexture, vTexCoord);
    vec3 rgb = src.rgb;

    if (uBokehStrength > 0.001) {
        vec2 delta = vDisplayUv - uFocusCenter;
        float shoulderBoost = delta.y > 0.0
            ? (1.0 + 0.35 * clamp(delta.y / uFocusRadius.y, 0.0, 1.5))
            : 1.0;
        vec2 normDelta = vec2(delta.x / (uFocusRadius.x * shoulderBoost), delta.y / uFocusRadius.y);
        float dist = length(normDelta);
        float coc = smoothstep(0.78, 1.85, dist) * uBokehStrength;
        if (coc > 0.01) {
            vec3 blurred = sampleBokeh(vTexCoord, coc);
            rgb = mix(rgb, blurred, smoothstep(0.01, 0.25, coc));
        }
    }

    if (uLutIntensity > 0.001 && uLutSize > 1.5) {
        vec3 clamped = clamp(rgb, 0.0, 1.0);
        vec3 lutCoord = (vec3(0.5) + clamped * (uLutSize - 1.0)) / uLutSize;
        vec3 graded = texture(uLutTexture, lutCoord).rgb;
        rgb = mix(rgb, graded, uLutIntensity);
    }

    fragColor = vec4(rgb, src.a);
}
"""
    }
}
