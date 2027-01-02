package com.jarvis.os

import android.app.Application

class JarvisApp : Application() {
    override fun onCreate() {
        super.onCreate()
        val prev = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            JarvisState.logCrash(applicationContext, thread.name, throwable)
            prev?.uncaughtException(thread, throwable)
        }
        // Initialize SQLite schema early
        JarvisDb.getInstance(this)
        // Hydrate saved projector calibrations & restricted zones before first action
        AppCalibrationStore.init(this)
    }
}
