package com.mog30.prismcamera.core.gl.di

import com.mog30.prismcamera.core.camera.session.PrismCameraController
import com.mog30.prismcamera.core.gl.lut.LutPhotoPostProcessor
import com.mog30.prismcamera.core.gl.mesh.RollingShutterMeshBuilder
import com.mog30.prismcamera.core.gl.pipeline.CameraGlPipeline
import org.koin.android.ext.koin.androidContext
import org.koin.dsl.module

val glModule = module {
    single { RollingShutterMeshBuilder() }
    single {
        val controller: PrismCameraController = get()
        LutPhotoPostProcessor(
            appContext = androidContext(),
            focusMaskProvider = { controller.portraitFocusMask.value },
        )
    }
    single {
        CameraGlPipeline(
            cameraController = get(),
            sensorEngine = get(),
            meshBuilder = get(),
            stabilizationConfig = get(),
        )
    }
}
