package com.mog30.prismcamera.core.gl.egl

import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLExt
import android.opengl.EGLSurface
import android.view.Surface

/**
 * Manages an EGL 1.4/1.5 display, OpenGL ES 3.2 (with 3.0 fallback) context, a 1x1 offscreen
 * pbuffer surface, and recordable window surfaces for dual display + MediaRecorder output.
 *
 * All methods MUST be invoked strictly on the dedicated GL render thread.
 */
class EglCore {

    private var eglDisplay: EGLDisplay = EGL14.EGL_NO_DISPLAY
    private var eglContext: EGLContext = EGL14.EGL_NO_CONTEXT
    private var eglConfig: EGLConfig? = null
    private var pbufferSurface: EGLSurface = EGL14.EGL_NO_SURFACE

    val isInitialized: Boolean
        get() = eglDisplay !== EGL14.EGL_NO_DISPLAY && eglContext !== EGL14.EGL_NO_CONTEXT

    fun initialize() {
        if (isInitialized) return

        val display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        check(display !== EGL14.EGL_NO_DISPLAY) { "Unable to acquire EGL14 display" }

        val version = IntArray(2)
        check(EGL14.eglInitialize(display, version, 0, version, 1)) {
            "Unable to initialize EGL14"
        }

        val config = chooseConfig(display, preferEs3 = true)
            ?: chooseConfig(display, preferEs3 = false)
            ?: error("Unable to find a recordable RGBA8888 EGLConfig")

        // Prefer OpenGL ES 3.2; fall back cleanly to OpenGL ES 3.0 if driver exposes 3.0/3.1.
        var context = createContext(display, config, major = 3, minor = 2)
        if (context === EGL14.EGL_NO_CONTEXT) {
            context = createContext(display, config, major = 3, minor = 0)
        }
        check(context !== EGL14.EGL_NO_CONTEXT) {
            "Failed to create OpenGL ES 3.x EGLContext (err=0x${Integer.toHexString(EGL14.eglGetError())})"
        }

        val pbufferAttribs = intArrayOf(
            EGL14.EGL_WIDTH, 1,
            EGL14.EGL_HEIGHT, 1,
            EGL14.EGL_NONE,
        )
        val pbuffer = EGL14.eglCreatePbufferSurface(display, config, pbufferAttribs, 0)
        check(pbuffer !== EGL14.EGL_NO_SURFACE) { "Failed to create offscreen EGL pbuffer surface" }

        eglDisplay = display
        eglConfig = config
        eglContext = context
        pbufferSurface = pbuffer

        makeOffscreenCurrent()
    }

    fun createWindowSurface(surface: Surface): EGLSurface {
        check(isInitialized) { "EglCore is not initialized" }
        val config = checkNotNull(eglConfig)
        val attribs = intArrayOf(EGL14.EGL_NONE)
        val eglSurface = EGL14.eglCreateWindowSurface(eglDisplay, config, surface, attribs, 0)
        check(eglSurface !== EGL14.EGL_NO_SURFACE) {
            "eglCreateWindowSurface failed (err=0x${Integer.toHexString(EGL14.eglGetError())})"
        }
        return eglSurface
    }

    fun makeOffscreenCurrent() {
        if (!isInitialized || pbufferSurface === EGL14.EGL_NO_SURFACE) return
        EGL14.eglMakeCurrent(eglDisplay, pbufferSurface, pbufferSurface, eglContext)
    }

    fun makeCurrent(eglSurface: EGLSurface): Boolean {
        if (!isInitialized || eglSurface === EGL14.EGL_NO_SURFACE) return false
        return EGL14.eglMakeCurrent(eglDisplay, eglSurface, eglSurface, eglContext)
    }

    fun setPresentationTime(eglSurface: EGLSurface, timestampNs: Long) {
        if (!isInitialized || eglSurface === EGL14.EGL_NO_SURFACE) return
        EGLExt.eglPresentationTimeANDROID(eglDisplay, eglSurface, timestampNs)
    }

    fun swapBuffers(eglSurface: EGLSurface): Boolean {
        if (!isInitialized || eglSurface === EGL14.EGL_NO_SURFACE) return false
        return EGL14.eglSwapBuffers(eglDisplay, eglSurface)
    }

    fun releaseSurface(eglSurface: EGLSurface) {
        if (eglDisplay === EGL14.EGL_NO_DISPLAY || eglSurface === EGL14.EGL_NO_SURFACE) return
        makeOffscreenCurrent()
        EGL14.eglDestroySurface(eglDisplay, eglSurface)
    }

    fun release() {
        if (eglDisplay !== EGL14.EGL_NO_DISPLAY) {
            EGL14.eglMakeCurrent(
                eglDisplay,
                EGL14.EGL_NO_SURFACE,
                EGL14.EGL_NO_SURFACE,
                EGL14.EGL_NO_CONTEXT,
            )
            if (pbufferSurface !== EGL14.EGL_NO_SURFACE) {
                EGL14.eglDestroySurface(eglDisplay, pbufferSurface)
                pbufferSurface = EGL14.EGL_NO_SURFACE
            }
            if (eglContext !== EGL14.EGL_NO_CONTEXT) {
                EGL14.eglDestroyContext(eglDisplay, eglContext)
                eglContext = EGL14.EGL_NO_CONTEXT
            }
            EGL14.eglReleaseThread()
            EGL14.eglTerminate(eglDisplay)
            eglDisplay = EGL14.EGL_NO_DISPLAY
        }
        eglConfig = null
    }

    private fun chooseConfig(display: EGLDisplay, preferEs3: Boolean): EGLConfig? {
        val renderableType = if (preferEs3) {
            EGL_OPENGL_ES3_BIT_KHR
        } else {
            EGL14.EGL_OPENGL_ES2_BIT
        }
        val attribList = intArrayOf(
            EGL14.EGL_RED_SIZE, 8,
            EGL14.EGL_GREEN_SIZE, 8,
            EGL14.EGL_BLUE_SIZE, 8,
            EGL14.EGL_ALPHA_SIZE, 8,
            EGL14.EGL_RENDERABLE_TYPE, renderableType,
            EGL_RECORDABLE_ANDROID, 1,
            EGL14.EGL_SURFACE_TYPE, EGL14.EGL_WINDOW_BIT or EGL14.EGL_PBUFFER_BIT,
            EGL14.EGL_NONE,
        )
        val configs = arrayOfNulls<EGLConfig>(1)
        val numConfigs = IntArray(1)
        if (!EGL14.eglChooseConfig(display, attribList, 0, configs, 0, configs.size, numConfigs, 0)) {
            return null
        }
        return if (numConfigs[0] > 0) configs[0] else null
    }

    private fun createContext(
        display: EGLDisplay,
        config: EGLConfig,
        major: Int,
        minor: Int,
    ): EGLContext {
        val attribs = if (minor > 0) {
            intArrayOf(
                EGL_CONTEXT_MAJOR_VERSION_KHR, major,
                EGL_CONTEXT_MINOR_VERSION_KHR, minor,
                EGL14.EGL_NONE,
            )
        } else {
            intArrayOf(
                EGL14.EGL_CONTEXT_CLIENT_VERSION, major,
                EGL14.EGL_NONE,
            )
        }
        return EGL14.eglCreateContext(display, config, EGL14.EGL_NO_CONTEXT, attribs, 0)
    }

    companion object {
        private const val EGL_OPENGL_ES3_BIT_KHR = 0x0040
        private const val EGL_RECORDABLE_ANDROID = 0x3142
        private const val EGL_CONTEXT_MAJOR_VERSION_KHR = 0x3098
        private const val EGL_CONTEXT_MINOR_VERSION_KHR = 0x30FB
    }
}
