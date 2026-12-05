package com.dolphin.range

import android.app.Application
import com.dolphin.range.core.AppCore

class DolphinApp : Application() {
    lateinit var core: AppCore
        private set

    override fun onCreate() {
        super.onCreate()
        core = AppCore(this)
    }
}
