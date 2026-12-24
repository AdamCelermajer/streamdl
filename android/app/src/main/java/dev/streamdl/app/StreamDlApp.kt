package dev.streamdl.app

import android.app.Application
import dev.streamdl.app.data.AppStartup

class StreamDlApp : Application() {
    override fun onCreate() {
        super.onCreate()
        // Notification channel, connectivity -> core.setOnline(...),
        // background work for a download queue that was running.
        AppStartup.init(this)
    }
}
