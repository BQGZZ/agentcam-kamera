package fam.agentcam.kamera

import android.app.Application
import android.content.ComponentCallbacks2
import android.content.Context
import fam.agentcam.kamera.camera.ReadOnlyHardwareDiagnostics
import fam.agentcam.kamera.core.capture.CaptureRecoveryWorker
import fam.agentcam.kamera.core.capture.ScopedMediaCaptureStore
import fam.agentcam.kamera.core.settings.OfflineGate
import fam.agentcam.kamera.ml.SharedDepthEstimator
import fam.agentcam.kamera.raw.NativeColorBaker
import fam.agentcam.kamera.raw.RawColorCalibrationMode
import fam.agentcam.kamera.raw.RawColorCalibrationPolicy
import fam.agentcam.kamera.utils.AppLocaleLock
import fam.agentcam.kamera.utils.DiagnosticProbeArchive
import fam.agentcam.kamera.utils.FlightRecorder
import fam.agentcam.kamera.utils.PLog
import fam.agentcam.kamera.utils.StartupTrace
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.util.Locale

/**
 * Clean-room Application entry point for AgentKamera (fam.agentcam.kamera).
 *
 * - Guarantees 0-byte outbound telemetry on startup (OfflineGate hard-locked).
 * - Enqueues WorkManager crash-recovery check for any staged captures left behind by an OS kill.
 * - Sweeps stale temporary DNG staging cache and frees large depth model weights on memory pressure.
 */
class MyCameraApplication : Application() {

    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun attachBaseContext(base: Context) {
        super.attachBaseContext(AppLocaleLock.wrap(base))
    }

    override fun onCreate() {
        super.onCreate()
        FlightRecorder.init(this)
        StartupTrace.mark("Application.onCreate start")
        instance = this
        OfflineGate.setByokEnabled(false)
        OfflineGate.setModelDownloadAllowed(false)
        RawColorCalibrationPolicy.mode = RawColorCalibrationMode.DEFAULT
        NativeColorBaker.install()
        CaptureRecoveryWorker.enqueue(this)
        ReadOnlyHardwareDiagnostics.probeAllCameraMetadataAsync(this)
        val appLocaleSummary =
            "lockedTag=${AppLocaleLock.LOCALE_TAG}, locales=${resources.configuration.locales}, defaultLocale=${Locale.getDefault().toLanguageTag()}"
        DiagnosticProbeArchive.recordAppLocale(appLocaleSummary)
        PLog.i("AppLocale", appLocaleSummary)
        appScope.launch {
            ScopedMediaCaptureStore.sweepStaleDngStageCache(this@MyCameraApplication)
        }
        StartupTrace.mark("Application.onCreate end")
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN) {
            appScope.launch {
                runCatching { SharedDepthEstimator.close() }
            }
        }
    }

    companion object {
        lateinit var instance: MyCameraApplication
            private set
    }
}
