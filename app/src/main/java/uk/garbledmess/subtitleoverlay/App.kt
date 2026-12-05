package uk.garbledmess.subtitleoverlay

import android.app.Application

/** Loads settings and the subtitle library once per process. */
class App : Application() {
    override fun onCreate() {
        super.onCreate()
        Settings.init(this)
        Library.init(this)
    }
}
