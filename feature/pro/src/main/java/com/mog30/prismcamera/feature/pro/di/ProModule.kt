package com.mog30.prismcamera.feature.pro.di

import com.mog30.prismcamera.feature.pro.ProControlsViewModel
import org.koin.core.module.dsl.viewModel
import org.koin.dsl.module

val proModule = module {
    viewModel {
        ProControlsViewModel(
            cameraController = get(),
            videoCaptureEngine = get(),
        )
    }
}
