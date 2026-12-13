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
import com.mog30.prismcamera.core.gl.lut.BuiltInLutLibrary
import com.mog30.prismcamera.core.gl.lut.Lut3dTable
import com.mog30.prismcamera.core.gl.lut.LutFilterSpec
import com.mog30.prismcamera.core.gl.mesh.RollingShutterMeshBuilder
import com.mog30.prismcamera.core.gl.renderer.StabilizedOesRenderer
import com.mog30.prismcamera.core.sensors.engine.CameraMotionSensorEngine
import com.mog30.prismcamera.core.sensors.stabilization.StabilizationConfig
import com.mog30.prismcamera.core.sensors.stabilization.StabilizationMotionFilter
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
    private val lutLock = Any()
    private var glThread: HandlerThread? = null
    private var glHandler: Handler? = null
    private var pendingLutTable: Lut3dTable? = null
    private var lutUploadDirty: Boolean = false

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
    private var lastEncoderSubmittedNs: Long = 0L
    private val stMatrix = FloatArray(16)

    @Volatile
    private var running: Boolean = false

    @Volatile
    private var stabilizationActive: Boolean = false

    @Volatile
    private var currentIntrinsics: CameraOpticalIntrinsics = CameraOpticalIntrinsics.DEFAULT

    @Volatile
    private var currentZoomRatio: Float = 1f

    @Volatile
    private var currentLutFilter: LutFilterSpec = LutFilterSpec.NONE

    @Volatile
    private var portraitBokehEnabled: Boolean = false

    @Volatile
    private var portraitBokehStrength: Float = 0f

    @Volatile
    private var encoderMinFrameIntervalNs: Long = 0L

    override val isExternalPipelineActive: Boolean
        get() = running && (
            stabilizationActive ||
                currentLutFilter.isActive ||
                (portraitBokehEnabled && portraitBokehStrength > 0.001f)
            )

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
                synchronized(lutLock) {
                    if (pendingLutTable != null) {
                        lutUploadDirty = true
                    }
                }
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

    /**
     * Activates or clears a real-time 3D LUT filter on the GPU pipeline. Works both standalone
     * (identity mesh, zero crop) and combined in a single GPU pass with Super-Steady stabilization.
     */
    fun setLutFilter(
        filter: LutFilterSpec,
        customTable: Lut3dTable? = null,
    ) {
        val resolvedTable = if (filter.isActive) {
            customTable ?: BuiltInLutLibrary.getTable(filter.presetId)
        } else {
            null
        }
        currentLutFilter = filter
        synchronized(lutLock) {
            pendingLutTable = resolvedTable
            lutUploadDirty = true
        }
    }

    /**
     * Enables or disables real-time software Portrait Bokeh blur in the GPU shader (used for
     * Portrait Video and devices without hardware `EXTENSION_BOKEH`).
     */
    fun setPortraitBokeh(
        enabled: Boolean,
        strength: Float,
    ) {
        portraitBokehEnabled = enabled
        portraitBokehStrength = if (enabled) strength.coerceIn(0f, 1f) else 0f
    }

    /**
     * Configures Hyperlapse trajectory smoothing and GPU encoder frame cadence gating.
     * Passing `null` or `<= 1` restores normal real-time Super-Steady smoothing and full-rate
     * encoder submission.
     */
    fun setHyperlapseCaptureCadence(speedMultiplier: Int?) {
        if (speedMultiplier != null && speedMultiplier > 1) {
            val adaptiveTau = StabilizationMotionFilter.hyperlapseSmoothingTauSec(
                baseTauSec = stabilizationConfig.smoothingTimeConstantSec,
                speedMultiplier = speedMultiplier,
            )
            sensorEngine.motionFilter.setSmoothingTimeConstantOverride(adaptiveTau)
            // Gate encoder submissions slightly below nominal interval (90%) so MediaRecorder's
            // capture-rate scheduler never starves while skipping ~85-95% of redundant GPU passes.
            encoderMinFrameIntervalNs = ((1_000_000_000L * speedMultiplier.toLong()) / 30L) * 90L / 100L
        } else {
            sensorEngine.motionFilter.setSmoothingTimeConstantOverride(null)
            encoderMinFrameIntervalNs = 0L
        }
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
            lastEncoderSubmittedNs = 0L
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
            lastEncoderSubmittedNs = 0L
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

        var tableToUpload: Lut3dTable? = null
        var shouldUploadLut = false
        synchronized(lutLock) {
            if (lutUploadDirty) {
                tableToUpload = pendingLutTable
                lutUploadDirty = false
                shouldUploadLut = true
            }
        }
        if (shouldUploadLut) {
            renderer.uploadLut3d(tableToUpload)
        }
        val activeLutIntensity = if (currentLutFilter.isActive) currentLutFilter.clampedIntensity else 0f
        val activeBokehStrength = if (portraitBokehEnabled) portraitBokehStrength else 0f
        val focusMask = cameraController.portraitFocusMask.value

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
                renderer.draw(
                    viewportWidth = displayWidth,
                    viewportHeight = displayHeight,
                    stMatrix = stMatrix,
                    lutIntensity = activeLutIntensity,
                    bokehStrength = activeBokehStrength,
                    focusMask = focusMask,
                )
                eglCore.swapBuffers(displayEglSurface)
            }
        }

        // Pass 2: Active MediaRecorder video encoder surface with hardware presentation timestamp.
        if (encoderEglSurface !== EGL14.EGL_NO_SURFACE && encoderWidth > 0 && encoderHeight > 0) {
            val minInterval = encoderMinFrameIntervalNs
            val shouldSubmitEncoderFrame = minInterval <= 0L ||
                lastEncoderSubmittedNs == 0L ||
                (frameTimestampNs - lastEncoderSubmittedNs) >= minInterval
            if (shouldSubmitEncoderFrame && eglCore.makeCurrent(encoderEglSurface)) {
                renderer.draw(
                    viewportWidth = encoderWidth,
                    viewportHeight = encoderHeight,
                    stMatrix = stMatrix,
                    lutIntensity = activeLutIntensity,
                    bokehStrength = activeBokehStrength,
                    focusMask = focusMask,
                )
                eglCore.setPresentationTime(encoderEglSurface, frameTimestampNs)
                eglCore.swapBuffers(encoderEglSurface)
                lastEncoderSubmittedNs = frameTimestampNs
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
