package com.askmitten.app

import android.app.Application

// Set up once per process, whichever part of the app starts it: an activity, the accessibility service or an alarm.
class MittenApp : Application() {
    override fun onCreate() {
        super.onCreate()
        instance = this
        Analytics.start(this)
        Shell.boot(this)
    }

    companion object {
        @Volatile
        var instance: MittenApp? = null
            private set
    }
}
