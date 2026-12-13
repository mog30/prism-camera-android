package com.mog30.prismcamera.core.processing.di

import com.mog30.prismcamera.core.processing.astro.AstroStackProcessor
import com.mog30.prismcamera.core.processing.night.NightStackProcessor
import org.koin.android.ext.koin.androidContext
import org.koin.dsl.module

val processingModule = module {
    single {
        NightStackProcessor(
            appContext = androidContext(),
            mediaStorePhotoSaver = get(),
            sensorEngine = get(),
        )
    }
    single {
        AstroStackProcessor(
            appContext = androidContext(),
            mediaStorePhotoSaver = get(),
        )
    }
}
