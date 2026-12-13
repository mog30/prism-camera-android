package com.mog30.prismcamera.core.processing.di

import com.mog30.prismcamera.core.processing.astro.AstroStackProcessor
import com.mog30.prismcamera.core.processing.night.NightStackProcessor
import com.mog30.prismcamera.core.processing.panorama.DelegatingPanoramaStitcher
import com.mog30.prismcamera.core.processing.panorama.GeometricPanoramaStitcher
import com.mog30.prismcamera.core.processing.panorama.LocalAiPanoramaStitcher
import com.mog30.prismcamera.core.processing.panorama.LocalAiPanoramaStitcherStub
import com.mog30.prismcamera.core.processing.panorama.PanoramaExportProcessor
import com.mog30.prismcamera.core.processing.panorama.PanoramaStitcher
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
    single { GeometricPanoramaStitcher() }
    single<LocalAiPanoramaStitcher> { LocalAiPanoramaStitcherStub() }
    single<PanoramaStitcher> {
        DelegatingPanoramaStitcher(
            localAiStitcher = get(),
            geometricFallback = get<GeometricPanoramaStitcher>(),
        )
    }
    single {
        PanoramaExportProcessor(
            stitcher = get(),
            mediaStorePhotoSaver = get(),
        )
    }
}
