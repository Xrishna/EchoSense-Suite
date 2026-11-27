package com.echosense.suite

import android.app.Application
import com.echosense.suite.nativebridge.AcousticCoreBridge

class EchoSenseApp : Application() {
    override fun onCreate() {
        super.onCreate()
        AcousticCoreBridge.ensureInitialized(this)
    }
}
