package com.mog30.prismcamera.core.gl.di

import com.mog30.prismcamera.core.gl.mesh.RollingShutterMeshBuilder
import com.mog30.prismcamera.core.gl.pipeline.CameraGlPipeline
import org.koin.dsl.module

val glModule = module {
    single { RollingShutterMeshBuilder() }
    single {
        CameraGlPipeline(
            cameraController = get(),
            sensorEngine = get(),
            meshBuilder = get(),
            stabilizationConfig = get(),
        )
    }
}
