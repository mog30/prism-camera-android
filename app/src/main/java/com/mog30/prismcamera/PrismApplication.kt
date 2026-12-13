package com.mog30.prismcamera

import android.app.Application
import com.mog30.prismcamera.core.camera.di.cameraModule
import com.mog30.prismcamera.core.gl.di.glModule
import com.mog30.prismcamera.core.processing.di.processingModule
import com.mog30.prismcamera.core.sensors.di.sensorsModule
import com.mog30.prismcamera.di.appModule
import com.mog30.prismcamera.feature.pro.di.proModule
import com.mog30.prismcamera.feature.viewfinder.di.viewfinderModule
import org.koin.android.ext.koin.androidContext
import org.koin.core.context.startKoin

class PrismApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        startKoin {
            androidContext(this@PrismApplication)
            modules(
                appModule,
                cameraModule,
                sensorsModule,
                glModule,
                processingModule,
                proModule,
                viewfinderModule,
            )
        }
    }
}
