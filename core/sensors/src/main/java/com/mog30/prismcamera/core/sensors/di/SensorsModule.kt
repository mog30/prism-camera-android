package com.mog30.prismcamera.core.sensors.di

import android.content.Context
import android.hardware.SensorManager
import com.mog30.prismcamera.core.sensors.engine.CameraMotionSensorEngine
import com.mog30.prismcamera.core.sensors.panorama.PanoramaMotionTracker
import com.mog30.prismcamera.core.sensors.stabilization.StabilizationConfig
import org.koin.android.ext.koin.androidContext
import org.koin.dsl.module

val sensorsModule = module {
    single<SensorManager> {
        androidContext().getSystemService(Context.SENSOR_SERVICE) as SensorManager
    }
    single { StabilizationConfig() }
    single {
        CameraMotionSensorEngine(
            sensorManager = get(),
            config = get(),
        )
    }
    single {
        val engine: CameraMotionSensorEngine = get()
        PanoramaMotionTracker(gyroRingBuffer = engine.ringBuffer)
    }
}
