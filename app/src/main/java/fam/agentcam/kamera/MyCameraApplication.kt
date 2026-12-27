package fam.agentcam.kamera

import android.app.Application
import fam.agentcam.kamera.core.capture.CaptureRecoveryWorker
import fam.agentcam.kamera.core.settings.OfflineGate
import fam.agentcam.kamera.raw.RawColorCalibrationMode
import fam.agentcam.kamera.raw.RawColorCalibrationPolicy
import fam.agentcam.kamera.utils.StartupTrace

/**
 * Clean-room Application entry point for AgentKamera (fam.agentcam.kamera).
 *
 * - Guarantees 0-byte outbound telemetry on startup (OfflineGate hard-locked).
 * - Enqueues WorkManager crash-recovery check for any staged captures left behind by an OS kill.
 */
class MyCameraApplication : Application() {

    override fun onCreate() {
        super.onCreate()
        StartupTrace.mark("Application.onCreate start")
        instance = this
        OfflineGate.setByokEnabled(false)
        OfflineGate.setModelDownloadAllowed(false)
        RawColorCalibrationPolicy.mode = RawColorCalibrationMode.DEFAULT
        CaptureRecoveryWorker.enqueue(this)
        StartupTrace.mark("Application.onCreate end")
    }

    companion object {
        lateinit var instance: MyCameraApplication
            private set
    }
}
