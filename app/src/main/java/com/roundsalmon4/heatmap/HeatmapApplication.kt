package com.roundsalmon4.heatmap

import android.app.Application
import android.os.Build
import com.roundsalmon4.heatmap.logging.AppLog

class HeatmapApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        AppLog.initialize(this)
        AppLog.i(
            "HeatmapApplication",
            "App started device=${Build.MANUFACTURER} ${Build.MODEL} android=${Build.VERSION.RELEASE} sdk=${Build.VERSION.SDK_INT}"
        )
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            AppLog.e(
                "HeatmapApplication",
                "Uncaught exception on thread=${thread.name}",
                throwable
            )
            previous?.uncaughtException(thread, throwable)
        }
    }
}
