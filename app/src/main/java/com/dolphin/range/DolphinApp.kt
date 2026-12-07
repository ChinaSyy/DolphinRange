package com.dolphin.range

import android.app.Application
import com.dolphin.range.core.AppCore
import com.dolphin.range.core.NavDebug
import com.dolphin.range.core.TetherDebug
import com.dolphin.range.hud.AmapNaviReceiver

class DolphinApp : Application() {
    lateinit var core: AppCore
        private set

    override fun onCreate() {
        super.onCreate()
        TetherDebug.init(this)
        NavDebug.init(this)
        AmapNaviReceiver.register(this)
        core = AppCore(this)
    }
}
