package com.docworkspace.app

import android.app.Application
import com.docworkspace.app.data.Diagnostics

class DocWorkspaceApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        val defaultHandler = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            // The standard crash handler still runs. This only preserves a
            // bounded local fact for a later user-initiated export.
            runCatching {
                Diagnostics.get(this).record(
                    "panic",
                    "uncaught exception on ${thread.name}: ${error.stackTraceToString()}",
                    level = "error",
                )
            }
            defaultHandler?.uncaughtException(thread, error)
        }
    }
}
