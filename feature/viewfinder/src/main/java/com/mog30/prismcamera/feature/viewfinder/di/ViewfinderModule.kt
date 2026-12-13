package com.mog30.prismcamera.feature.viewfinder.di

import com.mog30.prismcamera.feature.viewfinder.ViewfinderViewModel
import org.koin.core.module.dsl.viewModel
import org.koin.dsl.module

val viewfinderModule = module {
    viewModel {
        ViewfinderViewModel(
            cameraController = get(),
            captureEngine = get(),
            multiFrameCaptureEngine = get(),
            panoramaCaptureEngine = get(),
            videoCaptureEngine = get(),
            sensorEngine = get(),
            panoramaMotionTracker = get(),
            glPipeline = get(),
            photoPostProcessor = get(),
            nightStackProcessor = get(),
            astroStackProcessor = get(),
            panoramaExportProcessor = get(),
        )
    }
}
