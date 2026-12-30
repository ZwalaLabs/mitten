package com.askmitten.app

import android.app.Application

// Set up once per process, whichever part of the app starts it: an activity, the accessibility service or an alarm.
class MittenApp : Application() {
    override fun onCreate() {
        super.onCreate()
        Gate.privateApps = Prefs.privateApps(this)
        Analytics.start(this)
        registerActivityLifecycleCallbacks(WorkingTab.screens)
    }
}
