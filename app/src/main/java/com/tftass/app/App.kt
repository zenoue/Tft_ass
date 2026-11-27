package com.tftass.app

import android.app.Application
import com.tftass.app.bridge.BridgeManager

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        BridgeManager.init(this)
    }
}
