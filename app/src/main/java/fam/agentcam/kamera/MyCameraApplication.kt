package fam.agentcam.kamera

import android.app.Application
import fam.agentcam.kamera.raw.RawColorCalibrationMode
import fam.agentcam.kamera.raw.RawColorCalibrationPolicy
import fam.agentcam.kamera.utils.OfflineGate
import fam.agentcam.kamera.utils.StartupTrace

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
