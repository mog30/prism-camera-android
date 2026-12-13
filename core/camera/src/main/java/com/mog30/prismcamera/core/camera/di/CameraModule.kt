package com.mog30.prismcamera.core.camera.di

import android.content.Context
import android.hardware.camera2.CameraManager
import com.mog30.prismcamera.core.camera.capability.CameraCapabilityInspector
import com.mog30.prismcamera.core.camera.capture.AutoPhotoCaptureEngine
import com.mog30.prismcamera.core.camera.capture.MediaStorePhotoSaver
import com.mog30.prismcamera.core.camera.capture.MediaStoreVideoSaver
import com.mog30.prismcamera.core.camera.capture.MultiFrameCaptureEngine
import com.mog30.prismcamera.core.camera.capture.PanoramaCaptureEngine
import com.mog30.prismcamera.core.camera.capture.ProVideoCaptureEngine
import com.mog30.prismcamera.core.camera.request.PreviewRequestFactory
import com.mog30.prismcamera.core.camera.session.CameraExecutorThread
import com.mog30.prismcamera.core.camera.session.PrismCameraController
import org.koin.android.ext.koin.androidContext
import org.koin.dsl.module

val cameraModule = module {
    single<CameraManager> {
        androidContext().getSystemService(Context.CAMERA_SERVICE) as CameraManager
    }
    single { CameraCapabilityInspector(cameraManager = get()) }
    single { CameraExecutorThread() }
    single { PreviewRequestFactory() }
    single {
        PrismCameraController(
            cameraManager = get(),
            capabilityInspector = get(),
            cameraThread = get(),
            previewRequestFactory = get(),
        )
    }
    single {
        MediaStorePhotoSaver(
            contentResolver = androidContext().contentResolver,
        )
    }
    single {
        AutoPhotoCaptureEngine(
            cameraController = get(),
            cameraThread = get(),
            previewRequestFactory = get(),
            mediaStorePhotoSaver = get(),
        )
    }
    single {
        MultiFrameCaptureEngine(
            cameraController = get(),
            cameraThread = get(),
            mediaStorePhotoSaver = get(),
        )
    }
    single {
        PanoramaCaptureEngine(
            cameraController = get(),
            cameraThread = get(),
        )
    }
    single {
        MediaStoreVideoSaver(
            contentResolver = androidContext().contentResolver,
        )
    }
    single {
        ProVideoCaptureEngine(
            appContext = androidContext(),
            cameraController = get(),
            mediaStoreVideoSaver = get(),
        )
    }
}
