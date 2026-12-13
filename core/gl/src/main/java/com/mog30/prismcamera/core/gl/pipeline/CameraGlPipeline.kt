package com.mog30.prismcamera.core.gl.pipeline

import android.graphics.SurfaceTexture
import android.opengl.EGL14
import android.opengl.EGLSurface
import android.os.Handler
import android.os.HandlerThread
import android.os.Process
import android.view.Surface
import com.mog30.prismcamera.core.camera.capability.CameraOpticalIntrinsics
import com.mog30.prismcamera.core.camera.capability.CameraSize
import com.mog30.prismcamera.core.camera.capture.VideoRecordingSurfaceRouter
import com.mog30.prismcamera.core.camera.session.PrismCameraController
import com.mog30.prismcamera.core.gl.egl.EglCore
import com.mog30.prismcamera.core.gl.mesh.RollingShutterMeshBuilder
import com.mog30.prismcamera.core.gl.renderer.StabilizedOesRenderer
import com.mog30.prismcamera.core.sensors.engine.CameraMotionSensorEngine
import com.mog30.prismcamera.core.sensors.stabilization.StabilizationConfig
import kotlinx.coroutines.suspendCancellableCoroutine
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume

/**
 * Dedicated OpenGL ES 3.2 camera render pipeline powering custom Super-Steady stabilization.
 *
 * Receives raw Camera2 frames via a `SurfaceTexture` (`GL_TEXTURE_EXTERNAL_OES`), synchronizes
 * each frame timestamp with [PrismCameraController.frameTimingStore] and
 * [CameraMotionSensorEngine.motionFilter], warps a rolling-shutter mesh, and outputs to:
 * 1. The viewfinder display `Surface` (`SurfaceView`)
 * 2. The active `MediaRecorder` `Surface` (via [VideoRecordingSurfaceRouter]) with exact
 *    `eglPresentationTimeANDROID` timestamps.
 */
class CameraGlPipeline(
    private val cameraController: PrismCameraController,
    private val sensorEngine: CameraMotionSensorEngine,
    private val meshBuilder: RollingShutterMeshBuilder,
    private val stabilizationConfig: StabilizationConfig = StabilizationConfig(),
) : VideoRecordingSurfaceRouter {

    private val lock = Any()
    private var glThread: HandlerThread? = null
    private var glHandler: Handler? = null

    // GL-thread-confined state.
    private val eglCore = EglCore()
    private val renderer = StabilizedOesRenderer(meshBuilder)
    private var surfaceTexture: SurfaceTexture? = null
    private var cameraInputSurface: Surface? = null
    private var displayEglSurface: EGLSurface = EGL14.EGL_NO_SURFACE
    private var displayWidth: Int = 0
    private var displayHeight: Int = 0
    private var encoderEglSurface: EGLSurface = EGL14.EGL_NO_SURFACE
    private var encoderWidth: Int = 0
    private var encoderHeight: Int = 0
    private val stMatrix = FloatArray(16)

    @Volatile
    private var running: Boolean = false

    @Volatile
    private var stabilizationActive: Boolean = false

    @Volatile
    private var currentIntrinsics: CameraOpticalIntrinsics = CameraOpticalIntrinsics.DEFAULT

    @Volatile
    private var currentZoomRatio: Float = 1f

    override val isExternalPipelineActive: Boolean
        get() = running && stabilizationActive

    fun start(
        inputSize: CameraSize,
        onInputSurfaceReady: (Surface, CameraSize) -> Unit,
    ) {
        val handler = synchronized(lock) {
            if (running && glHandler != null) {
                glHandler!!
            } else {
                val thread = HandlerThread("PrismGlRenderThread", Process.THREAD_PRIORITY_DISPLAY).apply {
                    start()
                }
                val created = Handler(thread.looper)
                glThread = thread
                glHandler = created
                running = true
                created
            }
        }

        handler.post {
            if (!running) return@post
            if (!eglCore.isInitialized) {
                eglCore.initialize()
                renderer.initialize()
            }

            val existingSurface = cameraInputSurface
            if (existingSurface != null && existingSurface.isValid && surfaceTexture != null) {
                surfaceTexture?.setDefaultBufferSize(inputSize.width, inputSize.height)
                onInputSurfaceReady(existingSurface, inputSize)
                return@post
            }

            val st = SurfaceTexture(renderer.oesTextureId).apply {
                setDefaultBufferSize(inputSize.width, inputSize.height)
                setOnFrameAvailableListener(
                    { availableTexture -> onCameraFrameAvailableLocked(availableTexture) },
                    handler,
                )
            }
            val inputSurface = Surface(st)
            surfaceTexture = st
            cameraInputSurface = inputSurface
            onInputSurfaceReady(inputSurface, inputSize)
        }
    }

    fun updateInputBufferSize(inputSize: CameraSize) {
        postOnGlThread {
            surfaceTexture?.setDefaultBufferSize(inputSize.width, inputSize.height)
        }
    }

    fun setDisplaySurface(
        surface: Surface?,
        width: Int,
        height: Int,
    ) {
        postOnGlThread {
            if (displayEglSurface !== EGL14.EGL_NO_SURFACE) {
                eglCore.releaseSurface(displayEglSurface)
                displayEglSurface = EGL14.EGL_NO_SURFACE
            }
            displayWidth = width
            displayHeight = height
            if (surface != null && surface.isValid && eglCore.isInitialized) {
                displayEglSurface = runCatching {
                    eglCore.createWindowSurface(surface)
                }.getOrDefault(EGL14.EGL_NO_SURFACE)
            }
        }
    }

    fun updateOpticalContext(
        intrinsics: CameraOpticalIntrinsics,
        zoomRatio: Float,
        stabilizationActive: Boolean,
    ) {
        currentIntrinsics = intrinsics
        currentZoomRatio = zoomRatio
        this.stabilizationActive = stabilizationActive
    }

    override suspend fun attachRecordingSurface(
        surface: Surface,
        width: Int,
        height: Int,
    ): Boolean = suspendCancellableCoroutine { continuation ->
        val handler = synchronized(lock) { glHandler }
        if (handler == null || !running || !surface.isValid) {
            if (continuation.isActive) continuation.resume(false)
            return@suspendCancellableCoroutine
        }

        val posted = handler.post {
            if (!running || !eglCore.isInitialized || !surface.isValid) {
                if (continuation.isActive) continuation.resume(false)
                return@post
            }
            if (encoderEglSurface !== EGL14.EGL_NO_SURFACE) {
                eglCore.releaseSurface(encoderEglSurface)
                encoderEglSurface = EGL14.EGL_NO_SURFACE
            }
            val created = runCatching { eglCore.createWindowSurface(surface) }
                .getOrDefault(EGL14.EGL_NO_SURFACE)
            encoderEglSurface = created
            encoderWidth = width
            encoderHeight = height
            if (continuation.isActive) {
                continuation.resume(created !== EGL14.EGL_NO_SURFACE)
            }
        }
        if (!posted && continuation.isActive) {
            continuation.resume(false)
        }
    }

    override suspend fun detachRecordingSurface() = suspendCancellableCoroutine<Unit> { continuation ->
        val handler = synchronized(lock) { glHandler }
        if (handler == null || !running) {
            if (continuation.isActive) continuation.resume(Unit)
            return@suspendCancellableCoroutine
        }

        val posted = handler.post {
            if (encoderEglSurface !== EGL14.EGL_NO_SURFACE) {
                eglCore.releaseSurface(encoderEglSurface)
                encoderEglSurface = EGL14.EGL_NO_SURFACE
            }
            encoderWidth = 0
            encoderHeight = 0
            if (continuation.isActive) continuation.resume(Unit)
        }
        if (!posted && continuation.isActive) {
            continuation.resume(Unit)
        }
    }

    fun stopAndRelease() {
        val (thread, handler) = synchronized(lock) {
            running = false
            stabilizationActive = false
            val t = glThread
            val h = glHandler
            glThread = null
            glHandler = null
            t to h
        }

        if (handler == null || thread == null) return

        val latch = CountDownLatch(1)
        val posted = handler.post {
            try {
                surfaceTexture?.setOnFrameAvailableListener(null)
                if (encoderEglSurface !== EGL14.EGL_NO_SURFACE) {
                    eglCore.releaseSurface(encoderEglSurface)
                    encoderEglSurface = EGL14.EGL_NO_SURFACE
                }
                if (displayEglSurface !== EGL14.EGL_NO_SURFACE) {
                    eglCore.releaseSurface(displayEglSurface)
                    displayEglSurface = EGL14.EGL_NO_SURFACE
                }
                runCatching { cameraInputSurface?.release() }
                cameraInputSurface = null
                runCatching { surfaceTexture?.release() }
                surfaceTexture = null

                if (eglCore.isInitialized) {
                    eglCore.makeOffscreenCurrent()
                    renderer.release()
                    eglCore.release()
                }
            } finally {
                latch.countDown()
            }
        }

        if (posted && Thread.currentThread() !== thread) {
            runCatching { latch.await(RELEASE_TIMEOUT_MS, TimeUnit.MILLISECONDS) }
        }
        thread.quitSafely()
    }

    private fun onCameraFrameAvailableLocked(st: SurfaceTexture) {
        if (!running || !eglCore.isInitialized) return

        eglCore.makeOffscreenCurrent()
        runCatching { st.updateTexImage() }.onFailure { return }
        st.getTransformMatrix(stMatrix)
        val frameTimestampNs = st.timestamp

        val scratchVertices = renderer.getScratchVertexArray()
        if (stabilizationActive) {
            val timing = cameraController.frameTimingStore.findForSurfaceTimestamp(frameTimestampNs)
            val intrinsics = currentIntrinsics
            val zoom = timing?.zoomRatio ?: currentZoomRatio
            val maxAngleRad = intrinsics.maxSafeCorrectionAngleRad(
                cropMarginFraction = stabilizationConfig.cropMarginFraction,
                zoomRatio = zoom,
            )
            val alignedTs = timing?.alignedSensorTimestampNs ?: frameTimestampNs
            val exposureNs = timing?.exposureTimeNs ?: DEFAULT_EXPOSURE_NS
            val rollingSkewNs = timing?.rollingShutterSkewNs ?: DEFAULT_ROLLING_SKEW_NS

            val stabResult = sensorEngine.motionFilter.computeFrameStabilization(
                frameStartTimestampNs = alignedTs,
                exposureTimeNs = exposureNs,
                rollingShutterSkewNs = rollingSkewNs,
                maxCorrectionAngleRad = maxAngleRad,
            )

            if (stabResult != null) {
                meshBuilder.buildStabilizedMesh(
                    rowCorrections = stabResult.rowCorrections,
                    intrinsics = intrinsics,
                    cropMarginFraction = stabilizationConfig.cropMarginFraction,
                    zoomRatio = zoom,
                    outVertices = scratchVertices,
                )
            } else {
                meshBuilder.buildIdentityMesh(scratchVertices)
            }
        } else {
            meshBuilder.buildIdentityMesh(scratchVertices)
        }

        renderer.uploadMeshVertices()

        // Pass 1: Viewfinder preview surface.
        if (displayEglSurface !== EGL14.EGL_NO_SURFACE && displayWidth > 0 && displayHeight > 0) {
            if (eglCore.makeCurrent(displayEglSurface)) {
                renderer.draw(displayWidth, displayHeight, stMatrix)
                eglCore.swapBuffers(displayEglSurface)
            }
        }

        // Pass 2: Active MediaRecorder video encoder surface with hardware presentation timestamp.
        if (encoderEglSurface !== EGL14.EGL_NO_SURFACE && encoderWidth > 0 && encoderHeight > 0) {
            if (eglCore.makeCurrent(encoderEglSurface)) {
                renderer.draw(encoderWidth, encoderHeight, stMatrix)
                eglCore.setPresentationTime(encoderEglSurface, frameTimestampNs)
                eglCore.swapBuffers(encoderEglSurface)
            }
        }
    }

    private fun postOnGlThread(block: () -> Unit) {
        val handler = synchronized(lock) { glHandler } ?: return
        handler.post(block)
    }

    companion object {
        private const val RELEASE_TIMEOUT_MS = 500L
        private const val DEFAULT_EXPOSURE_NS = 8_000_000L
        private const val DEFAULT_ROLLING_SKEW_NS = 12_000_000L
    }
}
