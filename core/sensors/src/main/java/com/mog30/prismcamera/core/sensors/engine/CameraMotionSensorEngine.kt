package com.mog30.prismcamera.core.sensors.engine

import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Handler
import android.os.HandlerThread
import android.os.Process
import com.mog30.prismcamera.core.sensors.gyro.GyroRingBuffer
import com.mog30.prismcamera.core.sensors.math.SensorAxisMapper
import com.mog30.prismcamera.core.sensors.stabilization.StabilizationConfig
import com.mog30.prismcamera.core.sensors.stabilization.StabilizationMotionFilter
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * Hardware sensor collector feeding calibrated high-rate gyroscope samples into [GyroRingBuffer]
 * on a dedicated low-latency [HandlerThread].
 *
 * Uses [Sensor.TYPE_GYROSCOPE] (calibrated) plus [Sensor.TYPE_ACCELEROMETER] for stationary
 * residual bias refinement, and strictly unregisters listeners on [stop] (`ON_PAUSE`).
 */
class CameraMotionSensorEngine(
    private val sensorManager: SensorManager,
    config: StabilizationConfig = StabilizationConfig(),
) {
    val ringBuffer = GyroRingBuffer()
    val motionFilter = StabilizationMotionFilter(ringBuffer, config)

    private val lock = Any()
    private var sensorThread: HandlerThread? = null
    private var sensorHandler: Handler? = null
    private var isRunning = false

    @Volatile
    private var sensorOrientationDegrees: Int = 90

    @Volatile
    private var isFrontFacing: Boolean = false

    // Stationary bias estimation state (confined to sensorThread).
    private var lastAccelMagnitude: Float = GRAVITY_M_S2
    private var biasX = 0f
    private var biasY = 0f
    private var biasZ = 0f

    val isGyroscopeAvailable: Boolean
        get() = sensorManager.getDefaultSensor(Sensor.TYPE_GYROSCOPE) != null

    private val sensorListener = object : SensorEventListener {
        override fun onSensorChanged(event: SensorEvent) {
            when (event.sensor.type) {
                Sensor.TYPE_ACCELEROMETER -> {
                    val ax = event.values[0]
                    val ay = event.values[1]
                    val az = event.values[2]
                    lastAccelMagnitude = sqrt(ax * ax + ay * ay + az * az)
                }

                Sensor.TYPE_GYROSCOPE -> {
                    val rawWx = event.values[0]
                    val rawWy = event.values[1]
                    val rawWz = event.values[2]

                    // Slowly refine residual zero-rate offset only when device is demonstrably stationary.
                    val gyroMag = sqrt(rawWx * rawWx + rawWy * rawWy + rawWz * rawWz)
                    if (
                        gyroMag < STATIONARY_GYRO_THRESHOLD_RAD_S &&
                        abs(lastAccelMagnitude - GRAVITY_M_S2) < STATIONARY_ACCEL_TOLERANCE_M_S2
                    ) {
                        biasX += BIAS_ALPHA * (rawWx - biasX)
                        biasY += BIAS_ALPHA * (rawWy - biasY)
                        biasZ += BIAS_ALPHA * (rawWz - biasZ)
                    }

                    val (mappedWx, mappedWy, mappedWz) = SensorAxisMapper.mapDeviceGyroToSensorFrame(
                        wx = rawWx - biasX,
                        wy = rawWy - biasY,
                        wz = rawWz - biasZ,
                        sensorOrientationDegrees = sensorOrientationDegrees,
                        isFrontFacing = isFrontFacing,
                    )

                    ringBuffer.pushGyroSample(
                        timestampNs = event.timestamp,
                        wx = mappedWx,
                        wy = mappedWy,
                        wz = mappedWz,
                    )
                }
            }
        }

        override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
    }

    fun start(
        sensorOrientationDegrees: Int,
        isFrontFacing: Boolean,
    ): Boolean = synchronized(lock) {
        this.sensorOrientationDegrees = sensorOrientationDegrees
        this.isFrontFacing = isFrontFacing

        val gyro = sensorManager.getDefaultSensor(Sensor.TYPE_GYROSCOPE) ?: return false
        if (isRunning) {
            motionFilter.reset()
            return true
        }

        val thread = HandlerThread("PrismSensorThread", Process.THREAD_PRIORITY_URGENT_AUDIO).apply {
            start()
        }
        val handler = Handler(thread.looper)
        sensorThread = thread
        sensorHandler = handler

        ringBuffer.clear()
        motionFilter.reset()
        biasX = 0f
        biasY = 0f
        biasZ = 0f

        val gyroRegistered = sensorManager.registerListener(
            sensorListener,
            gyro,
            SensorManager.SENSOR_DELAY_FASTEST,
            handler,
        )
        sensorManager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)?.let { accel ->
            sensorManager.registerListener(
                sensorListener,
                accel,
                SensorManager.SENSOR_DELAY_GAME,
                handler,
            )
        }

        isRunning = gyroRegistered
        if (!gyroRegistered) {
            thread.quitSafely()
            sensorThread = null
            sensorHandler = null
        }
        gyroRegistered
    }

    fun updateCameraGeometry(
        sensorOrientationDegrees: Int,
        isFrontFacing: Boolean,
    ) {
        if (this.sensorOrientationDegrees == sensorOrientationDegrees && this.isFrontFacing == isFrontFacing) {
            return
        }
        this.sensorOrientationDegrees = sensorOrientationDegrees
        this.isFrontFacing = isFrontFacing
        ringBuffer.clear()
        motionFilter.reset()
    }

    fun stop() {
        synchronized(lock) {
            if (isRunning) {
                runCatching { sensorManager.unregisterListener(sensorListener) }
                isRunning = false
            }
            sensorThread?.quitSafely()
            sensorThread = null
            sensorHandler = null
            ringBuffer.clear()
            motionFilter.reset()
        }
    }

    companion object {
        private const val GRAVITY_M_S2 = 9.80665f
        private const val STATIONARY_GYRO_THRESHOLD_RAD_S = 0.025f
        private const val STATIONARY_ACCEL_TOLERANCE_M_S2 = 0.35f
        private const val BIAS_ALPHA = 0.005f
    }
}
