package com.androidworkspace

import android.app.Application
import android.util.Log

class AgyConsoleApp : Application() {

    companion object {
        private const val TAG = "AgyConsoleApp"
    }

    override fun onCreate() {
        super.onCreate()
        com.androidworkspace.widget.WidgetSyncManager.start(this)
        Log.i(TAG, "Agy Console application initialized.")
    }
}
