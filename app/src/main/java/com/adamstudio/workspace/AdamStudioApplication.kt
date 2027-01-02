package com.adamstudio.workspace

import android.app.Application
import com.adamstudio.workspace.data.local.UniversalTracker

/**
 * Custom Application entry point so UniversalTracker (persistent JSONL store +
 * uncaught crash handler) is installed before any Service, Worker, or Activity runs.
 */
class AdamStudioApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        UniversalTracker.install(this)
    }
}
