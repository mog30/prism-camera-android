package com.mog30.prismcamera.core.camera.capture

import android.content.Context
import android.media.MediaRecorder
import android.net.Uri
import android.os.SystemClock
import com.mog30.prismcamera.core.camera.capability.CameraSize
import com.mog30.prismcamera.core.camera.request.CaptureSessionMode
import com.mog30.prismcamera.core.camera.session.ActiveSessionSnapshot
import com.mog30.prismcamera.core.camera.session.AuxiliarySurfaceSpec
import com.mog30.prismcamera.core.camera.session.PrismCameraController
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlin.coroutines.resume

sealed interface VideoRecordingState {
    data object Idle : VideoRecordingState
    data object Preparing : VideoRecordingState
    data class Recording(
        val elapsedMs: Long,
        val size: CameraSize,
        val targetFps: Int,
        val hasAudio: Boolean,
        val slowdownLabel: String? = null,
        val hyperlapseSpeedMultiplier: Int? = null,
    ) : VideoRecordingState {
        val outputElapsedMs: Long
            get() = hyperlapseSpeedMultiplier?.let { elapsedMs / it.toLong() } ?: elapsedMs
    }

    data object Finalizing : VideoRecordingState
}

/**
 * Coordinates Pro Video recording using [MediaRecorder], [MediaStoreVideoSaver], and
 * [PrismCameraController] (`TEMPLATE_RECORD`).
 *
 * Guarantees clean detachment of the recorder surface before stopping [MediaRecorder], safe
 * fallback when microphone permission is denied, and full resource cleanup on `ON_PAUSE`.
 */
class ProVideoCaptureEngine(
    private val appContext: Context,
    private val cameraController: PrismCameraController,
    private val mediaStoreVideoSaver: MediaStoreVideoSaver,
) {
    private val engineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val mutex = Mutex()

    private val _recordingState = MutableStateFlow<VideoRecordingState>(VideoRecordingState.Idle)
    val recordingState: StateFlow<VideoRecordingState> = _recordingState.asStateFlow()

    private val _lastRecordedVideo = MutableStateFlow<RecordedVideo?>(null)
    val lastRecordedVideo: StateFlow<RecordedVideo?> = _lastRecordedVideo.asStateFlow()

    private val _latestVideoUri = MutableStateFlow<Uri?>(null)
    val latestVideoUri: StateFlow<Uri?> = _latestVideoUri.asStateFlow()

    private var activeRecorder: MediaRecorder? = null
    private var activeEntry: PendingVideoEntry? = null
    private var activeSpec: VideoRecordingSpec? = null
    private var activeRoutedViaExternalPipeline: Boolean = false
    private var recordingStartUptimeMs: Long = 0L
    private var tickerJob: Job? = null

    @Volatile
    private var externalSurfaceRouter: VideoRecordingSurfaceRouter? = null

    fun setExternalSurfaceRouter(router: VideoRecordingSurfaceRouter?) {
        externalSurfaceRouter = router
    }

    val isRecordingOrBusy: Boolean
        get() = _recordingState.value !is VideoRecordingState.Idle

    suspend fun startRecording(
        deviceClockwiseDegrees: Int,
        recordAudio: Boolean,
    ): Result<Unit> = mutex.withLock {
        if (_recordingState.value !is VideoRecordingState.Idle) {
            return Result.failure(IllegalStateException("Video recording is already active"))
        }

        _recordingState.value = VideoRecordingState.Preparing
        var pendingEntry: PendingVideoEntry? = null
        var recorder: MediaRecorder? = null

        try {
            val snapshot = fetchActiveSessionSnapshot()
                ?: throw IllegalStateException("Camera session is not streaming")

            val spec = when (snapshot.sessionMode) {
                CaptureSessionMode.SLOW_MOTION -> VideoRecordingConfigCalculator.buildSlowMotionSpec(
                    logicalCamera = snapshot.logicalCamera,
                    slowMotionSettings = snapshot.slowMotionSettings,
                    deviceClockwiseDegrees = deviceClockwiseDegrees,
                    activeLens = snapshot.activeLens,
                ) ?: throw IllegalStateException("Slow-motion recording is not supported on this lens")

                CaptureSessionMode.HYPERLAPSE -> VideoRecordingConfigCalculator.buildHyperlapseSpec(
                    logicalCamera = snapshot.logicalCamera,
                    hyperlapseSettings = snapshot.hyperlapseSettings,
                    deviceClockwiseDegrees = deviceClockwiseDegrees,
                ) ?: throw IllegalStateException("No supported video profile for Hyperlapse")

                else -> VideoRecordingConfigCalculator.buildSpec(
                    logicalCamera = snapshot.logicalCamera,
                    proSettings = snapshot.proSettings,
                    deviceClockwiseDegrees = deviceClockwiseDegrees,
                    recordAudio = recordAudio,
                    activeLens = snapshot.activeLens,
                ) ?: throw IllegalStateException("No supported video profile reported by camera HAL")
            }

            pendingEntry = mediaStoreVideoSaver.createPendingVideo(isSlowMotion = spec.isSlowMotion)
            recorder = prepareMediaRecorder(spec, pendingEntry)

            val router = externalSurfaceRouter?.takeIf {
                it.isExternalPipelineActive && !spec.isSlowMotion
            }
            val sessionReady = if (router != null) {
                router.attachRecordingSurface(
                    surface = recorder.surface,
                    width = spec.size.width,
                    height = spec.size.height,
                )
            } else {
                cameraController.configureRecordingTargets(
                    surfaces = listOf(
                        AuxiliarySurfaceSpec(
                            surface = recorder.surface,
                            sensorPixelMode = spec.sensorPixelMode,
                        ),
                    ),
                    isRecording = true,
                    reconfigureSession = true,
                )
            }
            if (!sessionReady) {
                throw IllegalStateException("Failed to attach video recording surface")
            }

            withContext(Dispatchers.IO) {
                recorder.start()
            }

            activeRecorder = recorder
            activeEntry = pendingEntry
            activeSpec = spec
            activeRoutedViaExternalPipeline = router != null
            recordingStartUptimeMs = SystemClock.elapsedRealtime()

            _recordingState.value = VideoRecordingState.Recording(
                elapsedMs = 0L,
                size = spec.size,
                targetFps = spec.targetFps,
                hasAudio = spec.recordAudio,
                slowdownLabel = spec.slowdownLabel,
                hyperlapseSpeedMultiplier = spec.hyperlapseSpeedMultiplier,
            )
            startDurationTicker()
            Result.success(Unit)
        } catch (t: Throwable) {
            val router = externalSurfaceRouter
            if (router?.isExternalPipelineActive == true) {
                runCatching { router.detachRecordingSurface() }
            }
            runCatching {
                cameraController.configureRecordingTargets(
                    surfaces = emptyList(),
                    isRecording = false,
                    reconfigureSession = true,
                )
            }
            releaseRecorderSafely(recorder)
            pendingEntry?.let { mediaStoreVideoSaver.discardPendingVideo(it) }
            clearActiveFields()
            _recordingState.value = VideoRecordingState.Idle
            Result.failure(t)
        }
    }

    suspend fun stopRecording(): Result<RecordedVideo> = mutex.withLock {
        val recorder = activeRecorder
        val entry = activeEntry
        val spec = activeSpec
        if (recorder == null || entry == null || spec == null) {
            _recordingState.value = VideoRecordingState.Idle
            return Result.failure(IllegalStateException("No active video recording to stop"))
        }

        stopDurationTicker()
        _recordingState.value = VideoRecordingState.Finalizing

        val elapsedMs = (SystemClock.elapsedRealtime() - recordingStartUptimeMs).coerceAtLeast(0L)

        // Detach the recorder surface FIRST (either from GL pipeline or CameraCaptureSession)
        // so frames stop queuing before MediaRecorder.stop() finalizes the MP4 container.
        if (activeRoutedViaExternalPipeline) {
            runCatching { externalSurfaceRouter?.detachRecordingSurface() }
        } else {
            runCatching {
                cameraController.configureRecordingTargets(
                    surfaces = emptyList(),
                    isRecording = false,
                    reconfigureSession = true,
                )
            }
        }

        val stopResult = withContext(Dispatchers.IO) {
            try {
                recorder.stop()
                Result.success(Unit)
            } catch (runtime: RuntimeException) {
                // Occurs if stopped immediately (< ~300ms) before any encoded video frame arrived.
                Result.failure(runtime)
            } finally {
                releaseRecorderSafely(recorder)
            }
        }

        clearActiveFields()

        return try {
            if (stopResult.isSuccess) {
                val reportedDurationMs = spec.hyperlapseSpeedMultiplier?.let { speed ->
                    (elapsedMs / speed.toLong()).coerceAtLeast(100L)
                } ?: elapsedMs
                val published = mediaStoreVideoSaver.publishVideo(
                    entry = entry,
                    spec = spec,
                    durationMs = reportedDurationMs,
                )
                _lastRecordedVideo.value = published
                _latestVideoUri.value = published.uri
                Result.success(published)
            } else {
                mediaStoreVideoSaver.discardPendingVideo(entry)
                Result.failure(
                    stopResult.exceptionOrNull()
                        ?: IllegalStateException("Recording too short to save"),
                )
            }
        } finally {
            _recordingState.value = VideoRecordingState.Idle
        }
    }

    /**
     * Stops any active recording cleanly during `ON_PAUSE` without throwing.
     */
    suspend fun stopIfRecording() {
        if (_recordingState.value is VideoRecordingState.Recording ||
            _recordingState.value is VideoRecordingState.Preparing
        ) {
            stopRecording()
        }
    }

    private suspend fun prepareMediaRecorder(
        spec: VideoRecordingSpec,
        entry: PendingVideoEntry,
    ): MediaRecorder = withContext(Dispatchers.IO) {
        MediaRecorder(appContext).apply {
            setVideoSource(MediaRecorder.VideoSource.SURFACE)
            if (spec.recordAudio) {
                setAudioSource(MediaRecorder.AudioSource.CAMCORDER)
            }
            setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            setOutputFile(entry.pfd.fileDescriptor)

            val videoEncoder = when (spec.codec) {
                VideoCodec.H264 -> MediaRecorder.VideoEncoder.H264
                VideoCodec.HEVC -> MediaRecorder.VideoEncoder.HEVC
            }
            setVideoEncoder(videoEncoder)
            setVideoSize(spec.size.width, spec.size.height)
            setVideoFrameRate(spec.playbackFps)
            if (spec.isSlowMotion) {
                setCaptureRate(spec.targetFps.toDouble())
            } else if (spec.hyperlapseCaptureFps != null) {
                setCaptureRate(spec.hyperlapseCaptureFps)
            }
            setVideoEncodingBitRate(spec.videoBitrateBps)
            setOrientationHint(spec.orientationHintDegrees)

            if (spec.recordAudio) {
                setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
                setAudioEncodingBitRate(spec.audioBitrateBps)
                setAudioSamplingRate(spec.audioSampleRateHz)
                setAudioChannels(2)
            }

            prepare()
        }
    }

    private fun startDurationTicker() {
        stopDurationTicker()
        tickerJob = engineScope.launch {
            while (isActive) {
                delay(DURATION_TICK_MS)
                val elapsed = (SystemClock.elapsedRealtime() - recordingStartUptimeMs).coerceAtLeast(0L)
                val current = _recordingState.value
                if (current is VideoRecordingState.Recording) {
                    _recordingState.value = current.copy(elapsedMs = elapsed)
                }
            }
        }
    }

    private fun stopDurationTicker() {
        tickerJob?.cancel()
        tickerJob = null
    }

    private fun releaseRecorderSafely(recorder: MediaRecorder?) {
        if (recorder == null) return
        runCatching { recorder.reset() }
        runCatching { recorder.release() }
    }

    private fun clearActiveFields() {
        activeRecorder = null
        activeEntry = null
        activeSpec = null
        activeRoutedViaExternalPipeline = false
        recordingStartUptimeMs = 0L
    }

    private suspend fun fetchActiveSessionSnapshot(): ActiveSessionSnapshot? =
        suspendCancellableCoroutine { continuation ->
            cameraController.withActiveSession { snapshot ->
                if (continuation.isActive) {
                    continuation.resume(snapshot)
                }
            }
        }

    companion object {
        private const val DURATION_TICK_MS = 100L
    }
}
