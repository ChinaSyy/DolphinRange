package com.dolphin.range

import android.app.Application
import com.dolphin.range.core.AppCore
import com.dolphin.range.core.TetherDebug

class DolphinApp : Application() {
    lateinit var core: AppCore
        private set

    override fun onCreate() {
        super.onCreate()
        TetherDebug.init(this)
        core = AppCore(this)
    }
}
