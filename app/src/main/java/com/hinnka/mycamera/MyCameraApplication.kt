package com.hinnka.mycamera

import android.app.Application
import com.hinnka.mycamera.raw.RawColorCalibrationMode
import com.hinnka.mycamera.raw.RawColorCalibrationPolicy
import com.hinnka.mycamera.utils.OfflineGate
import com.hinnka.mycamera.utils.StartupTrace

/**
 * Clean-room Application entry point for AgentKamera (fam.agentcam.kamera).
 *
 * Guarantees 0-byte outbound telemetry on startup: OfflineGate defaults to locked,
 * with zero crash-reporting SDKs, zero billing SDKs, and zero background screen capture.
 */
class MyCameraApplication : Application() {

    override fun onCreate() {
        super.onCreate()
        StartupTrace.mark("Application.onCreate start")
        instance = this
        OfflineGate.setByokEnabled(false)
        OfflineGate.setModelDownloadAllowed(false)
        RawColorCalibrationPolicy.mode = RawColorCalibrationMode.DEFAULT
        StartupTrace.mark("Application.onCreate end")
    }

    companion object {
        lateinit var instance: MyCameraApplication
            private set
    }
}
