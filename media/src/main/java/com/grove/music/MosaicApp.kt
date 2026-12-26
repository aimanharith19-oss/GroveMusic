package com.grove.music

class MosaicApp : android.app.Application() {
    override fun onCreate() {
        super.onCreate()
        CrashReport.install(this)
        BW.init(this)
        Thread { Handover.dropVoices(this) }.start()
    }
}
