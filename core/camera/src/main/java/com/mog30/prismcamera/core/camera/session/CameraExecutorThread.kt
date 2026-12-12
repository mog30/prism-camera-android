package com.mog30.prismcamera.core.camera.session

import android.os.Handler
import android.os.HandlerThread
import android.os.Process
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.android.asCoroutineDispatcher
import java.util.concurrent.Executor

/**
 * Dedicated serial background thread for all Camera2 API device/session callbacks and operations.
 */
class CameraExecutorThread(
    private val threadName: String = "PrismCamera2Thread",
) {
    private val lock = Any()
    private var thread: HandlerThread? = null
    private var handler: Handler? = null
    private var coroutineDispatcher: CoroutineDispatcher? = null

    val executor: Executor = Executor { command ->
        val currentHandler = ensureStarted()
        if (!currentHandler.post(command)) {
            // Handler thread is shutting down; drop stale work safely.
        }
    }

    fun getHandler(): Handler = ensureStarted()

    fun getDispatcher(): CoroutineDispatcher = synchronized(lock) {
        ensureStartedLocked()
        checkNotNull(coroutineDispatcher)
    }

    fun startIfNeeded() {
        ensureStarted()
    }

    fun quitSafely() {
        synchronized(lock) {
            thread?.quitSafely()
            thread = null
            handler = null
            coroutineDispatcher = null
        }
    }

    private fun ensureStarted(): Handler = synchronized(lock) {
        ensureStartedLocked()
    }

    private fun ensureStartedLocked(): Handler {
        val existingThread = thread
        val existingHandler = handler
        if (existingThread != null && existingThread.isAlive && existingHandler != null) {
            return existingHandler
        }
        val newThread = HandlerThread(threadName, Process.THREAD_PRIORITY_MORE_FAVORABLE).apply {
            start()
        }
        val newHandler = Handler(newThread.looper)
        thread = newThread
        handler = newHandler
        coroutineDispatcher = newHandler.asCoroutineDispatcher(threadName)
        return newHandler
    }
}
