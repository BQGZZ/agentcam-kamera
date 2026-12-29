package fam.agentcam.kamera.utils

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.CaptureResult
import android.hardware.camera2.TotalCaptureResult
import android.os.BatteryManager
import android.os.Build
import android.os.Debug
import android.os.PowerManager
import android.os.Process
import android.os.SystemClock
import fam.agentcam.kamera.BuildConfig
import fam.agentcam.kamera.camera.CameraState
import fam.agentcam.kamera.camera.DeviceHardwareProbeReport
import fam.agentcam.kamera.utils.FlightRecorderModels.HardwareDriftInput
import fam.agentcam.kamera.utils.FlightRecorderModels.SessionMeta
import fam.agentcam.kamera.utils.FlightRecorderModels.SystemVitalsSnapshot
import java.io.File
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Thin Android facade over [FlightRecorderCore] for zero-user-impact Debug blackbox telemetry.
 *
 * - Strictly gated by [BuildConfig.DEBUG]: Release builds take an immediate no-op fast path.
 * - Zero new UI chrome, zero permissions, zero network calls, zero PII/GPS/keys.
 * - GL / Camera2 hot paths never allocate objects or perform Binder IPC; vitals sampling runs
 *   on a single background daemon thread at 5-second perf-window boundaries or shot boundaries.
 * - Installs a chaining UncaughtExceptionHandler in Debug to persist a bounded crash blackbox
 *   to private app storage (`filesDir/diag/last_crash_flight_recorder.jsonl`), automatically
 *   surfaced in the next session's log export.
 */
internal object FlightRecorder {
    private const val CRASH_DIR = "diag"
    private const val CRASH_FILE_NAME = "last_crash_flight_recorder.jsonl"
    private const val MAX_CRASH_FILE_BYTES = 256 * 1024

    @Volatile
    private var appContext: Context? = null

    private val initialized = AtomicBoolean(false)
    private val perfFlushPending = AtomicBoolean(false)
    private val core = FlightRecorderCore(elapsedMsClock = { SystemClock.elapsedRealtime() })

    private val bgExecutor by lazy {
        Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "kamera-flight-recorder").apply {
                isDaemon = true
                priority = Thread.NORM_PRIORITY - 1
            }
        }
    }

    val isEnabled: Boolean
        get() = BuildConfig.DEBUG

    /** Inline Throwable guard: zero lambda allocation and never lets telemetry escape into app flows. */
    private inline fun guardTelemetry(block: () -> Unit) {
        try {
            block()
        } catch (_: Throwable) {
            // Telemetry must never disrupt app execution.
        }
    }

    fun init(context: Context) {
        if (!isEnabled) return
        guardTelemetry {
            if (!initialized.compareAndSet(false, true)) return
            val app = context.applicationContext ?: context
            appContext = app

            bgExecutor.execute {
                runCatching {
                    val hasBundledDepth = runCatching {
                        app.assets.list("ml_models/depth")?.any { it.endsWith(".tflite") } == true
                    }.getOrDefault(false)
                    val totalMemMb = runCatching {
                        val am = app.getSystemService(ActivityManager::class.java)
                        if (am != null) {
                            val mi = ActivityManager.MemoryInfo()
                            am.getMemoryInfo(mi)
                            mi.totalMem / (1024L * 1024L)
                        } else null
                    }.getOrNull()
                    val soc = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                        Build.SOC_MODEL.takeIf { it.isNotBlank() && it != Build.UNKNOWN }
                    } else null

                    core.setSessionMeta(
                        SessionMeta(
                            sessionId = UUID.randomUUID().toString().take(8),
                            appVersion = BuildConfig.VERSION_NAME,
                            versionCode = BuildConfig.VERSION_CODE,
                            buildType = BuildConfig.BUILD_TYPE,
                            deviceManufacturer = Build.MANUFACTURER.orEmpty(),
                            deviceModel = Build.MODEL.orEmpty(),
                            socModel = soc,
                            androidRelease = Build.VERSION.RELEASE.orEmpty(),
                            sdkInt = Build.VERSION.SDK_INT,
                            cpuCores = Runtime.getRuntime().availableProcessors(),
                            totalMemMb = totalMemMb,
                            hasBundledDepthModel = hasBundledDepth,
                            processStartElapsedMs = Process.getStartElapsedRealtime(),
                        ),
                    )
                    loadPreviousCrashBlackbox(app)
                }
            }

            installCrashHandler(app)
        }
    }

    fun recordStartupSpan(stage: String, sinceProcessStartMs: Long, durationMs: Long? = null, detail: String? = null) {
        if (!isEnabled) return
        guardTelemetry {
            core.recordStartupSpan(stage, sinceProcessStartMs, durationMs, detail)
        }
    }

    fun recordUiAction(
        action: String,
        mode: String? = null,
        cameraId: String? = null,
        fromValue: String? = null,
        toValue: String? = null,
        detail: String? = null,
        coalesceWindowMs: Long = 0L,
    ) {
        if (!isEnabled) return
        guardTelemetry {
            core.recordUiAction(
                action = action,
                mode = mode,
                cameraId = cameraId,
                fromValue = fromValue,
                toValue = toValue,
                detail = detail,
                coalesceWindowMs = coalesceWindowMs,
            )
        }
    }

    fun onCameraOpenStarted(targetCameraId: String, openCameraId: String, trigger: String = "open") {
        if (!isEnabled) return
        guardTelemetry {
            core.onCameraOpenStarted(targetCameraId, openCameraId, trigger)
        }
    }

    fun onCameraFirstFrame(cameraId: String?) {
        if (!isEnabled) return
        guardTelemetry {
            core.onCameraFirstFrame(cameraId)
        }
    }

    fun onCameraError(cameraId: String, errorCode: Int, message: String) {
        if (!isEnabled) return
        guardTelemetry {
            core.onCameraOpenFailed(cameraId, errorCode, message)
        }
    }

    fun onFocusTap(cameraId: String?, normX: Float, normY: Float) {
        if (!isEnabled) return
        guardTelemetry {
            core.onFocusTap(cameraId, normX, normY)
        }
    }

    fun onFocusResult(outcome: String, focusDistanceDiopters: Float?) {
        if (!isEnabled) return
        guardTelemetry {
            core.onFocusResult(outcome, focusDistanceDiopters)
        }
    }

    fun onShutterTap(
        mode: String,
        saveDng: Boolean,
        activeLookId: String?,
        zoomRatio: Float?,
        minShutterFloorNs: Long,
    ) {
        if (!isEnabled) return
        guardTelemetry {
            core.onShutterTap(
                mode = mode,
                saveDng = saveDng,
                activeLookId = activeLookId,
                zoomRatio = zoomRatio,
                minShutterFloorNs = minShutterFloorNs,
                vitalsBefore = sampleVitalsQuick(),
            )
        }
    }

    fun onCaptureAccepted(shotId: Long) {
        if (!isEnabled) return
        guardTelemetry {
            core.onCaptureAccepted(shotId)
        }
    }

    fun onHwCaptureStarted(shotId: Long) {
        if (!isEnabled) return
        guardTelemetry {
            core.onHwCaptureStarted(shotId)
        }
    }

    fun onStillCaptureResult(
        shotId: Long,
        request: CaptureRequest,
        result: TotalCaptureResult,
        openCameraId: String?,
        shotState: CameraState,
    ) {
        if (!isEnabled) return
        guardTelemetry {
            val physId = runCatching {
                result.get(CaptureResult.LOGICAL_MULTI_CAMERA_ACTIVE_PHYSICAL_ID)
            }.getOrNull()
            val reqAperture = if (shotState.isApertureAuto) {
                runCatching { request.get(CaptureRequest.LENS_APERTURE) }.getOrNull()
            } else {
                shotState.physicalAperture ?: runCatching { request.get(CaptureRequest.LENS_APERTURE) }.getOrNull()
            }
            val input = HardwareDriftInput(
                openCameraId = openCameraId,
                physicalCameraId = physId,
                aeMode = runCatching { request.get(CaptureRequest.CONTROL_AE_MODE) }.getOrNull(),
                reqIso = runCatching { request.get(CaptureRequest.SENSOR_SENSITIVITY) }.getOrNull(),
                actIso = runCatching { result.get(CaptureResult.SENSOR_SENSITIVITY) }.getOrNull(),
                reqShutterNs = runCatching { request.get(CaptureRequest.SENSOR_EXPOSURE_TIME) }.getOrNull(),
                actShutterNs = runCatching { result.get(CaptureResult.SENSOR_EXPOSURE_TIME) }.getOrNull(),
                minShutterFloorNs = shotState.rawMinShutterSpeedNs,
                isApertureAuto = shotState.isApertureAuto,
                reqAperture = reqAperture,
                actAperture = runCatching { result.get(CaptureResult.LENS_APERTURE) }.getOrNull(),
                reqEvSteps = runCatching { request.get(CaptureRequest.CONTROL_AE_EXPOSURE_COMPENSATION) }.getOrNull(),
                actEvSteps = runCatching { result.get(CaptureResult.CONTROL_AE_EXPOSURE_COMPENSATION) }.getOrNull(),
                isAutoFocus = shotState.isAutoFocus,
                reqFocusDist = runCatching { request.get(CaptureRequest.LENS_FOCUS_DISTANCE) }.getOrNull(),
                actFocusDist = runCatching { result.get(CaptureResult.LENS_FOCUS_DISTANCE) }.getOrNull(),
                reqZoom = runCatching { request.get(CaptureRequest.CONTROL_ZOOM_RATIO) }.getOrNull(),
                actZoom = runCatching { result.get(CaptureResult.CONTROL_ZOOM_RATIO) }.getOrNull(),
                focalLengthMm = runCatching { result.get(CaptureResult.LENS_FOCAL_LENGTH) }.getOrNull(),
                afState = runCatching { result.get(CaptureResult.CONTROL_AF_STATE) }.getOrNull(),
                aeState = runCatching { result.get(CaptureResult.CONTROL_AE_STATE) }.getOrNull(),
                awbState = runCatching { result.get(CaptureResult.CONTROL_AWB_STATE) }.getOrNull(),
                flashState = runCatching { result.get(CaptureResult.FLASH_STATE) }.getOrNull(),
            )
            core.onStillCaptureResult(shotId, input)
        }
    }

    fun onShotDelivered(shotId: Long, isZslHit: Boolean, frameCount: Int) {
        if (!isEnabled) return
        guardTelemetry {
            core.onShotDelivered(shotId, isZslHit, frameCount)
        }
    }

    fun onShotPipelineCompleted(
        shotId: Long,
        outcome: String,
        extraBurstFrames: Int,
        tStagingMs: Long?,
        tDngPublishMs: Long?,
        tDevelopMs: Long?,
        tQualityScoreMs: Long?,
        tBakeMs: Long?,
        tJpgPublishMs: Long?,
        tFinalizeMs: Long?,
        needsBake: Boolean?,
        outputWidth: Int?,
        outputHeight: Int?,
        jpgBytes: Long?,
        dngBytes: Long?,
        errorClass: String? = null,
    ) {
        if (!isEnabled) return
        guardTelemetry {
            core.onShotPipelineCompleted(
                shotId = shotId,
                outcome = outcome,
                extraBurstFrames = extraBurstFrames,
                tStagingMs = tStagingMs,
                tDngPublishMs = tDngPublishMs,
                tDevelopMs = tDevelopMs,
                tQualityScoreMs = tQualityScoreMs,
                tBakeMs = tBakeMs,
                tJpgPublishMs = tJpgPublishMs,
                tFinalizeMs = tFinalizeMs,
                needsBake = needsBake,
                outputWidth = outputWidth,
                outputHeight = outputHeight,
                jpgBytes = jpgBytes,
                dngBytes = dngBytes,
                vitalsAfter = sampleVitalsFull(),
                errorClass = errorClass,
            )
        }
    }

    fun onCaptureFailed(shotId: Long, reason: String) {
        if (!isEnabled) return
        guardTelemetry {
            core.onCaptureFailed(shotId, reason, sampleVitalsQuick())
        }
    }

    fun onCaptureTimeout(stage: String, timeoutMs: Long) {
        if (!isEnabled) return
        guardTelemetry {
            core.onCaptureTimeout(stage, timeoutMs, sampleVitalsQuick())
        }
    }

    /** Called on GL thread — zero lambda allocation, zero Binder IPC, Throwable-isolated. */
    fun recordGlFrame(frameStartNs: Long, drawDurationNs: Long) {
        if (!isEnabled) return
        guardTelemetry {
            if (core.recordGlFrame(frameStartNs, drawDurationNs)) {
                scheduleAsyncPerfFlush()
            }
        }
    }

    /** Called on Camera2 callback thread — zero lambda allocation, zero Binder IPC, Throwable-isolated. */
    fun recordCamHalFrame(frameTimestampNs: Long, cameraId: String?) {
        if (!isEnabled) return
        guardTelemetry {
            if (core.recordCamHalFrame(frameTimestampNs, cameraId)) {
                scheduleAsyncPerfFlush()
            }
        }
    }

    fun recordGlError(glErrorCode: Int) {
        if (!isEnabled) return
        guardTelemetry {
            core.recordGlError(glErrorCode)
        }
    }

    /**
     * Called on lifecycle pause (main thread, before GLSurfaceView.onPause).
     * Synchronous pure-memory reset: no async executor race with resumed frames and no cross-pause
     * duration window on resume. Throws nothing.
     */
    fun onViewfinderPaused() {
        if (!isEnabled) return
        guardTelemetry {
            core.onPerfPause()
        }
    }

    /** Called from PLog.getFormattedLogs on Dispatchers.IO. Returns "" in Release or when empty. */
    fun formatExportSection(): String {
        if (!isEnabled) return ""
        return runCatching {
            core.formatExportSection(latestVitals = sampleVitalsFull())
        }.getOrDefault("")
    }

    private fun scheduleAsyncPerfFlush() {
        if (!perfFlushPending.compareAndSet(false, true)) return
        bgExecutor.execute {
            try {
                core.flushPerfWindow(
                    vitals = sampleVitalsFull(),
                    resetInterFrameBaselines = false,
                    minFramesToEmit = 1,
                )
            } catch (_: Exception) {
                // Telemetry must never disrupt app execution.
            } finally {
                perfFlushPending.set(false)
            }
        }
    }

    /** Lightweight memory-only snapshot safe for main/callback threads (zero Binder IPC). */
    private fun sampleVitalsQuick(): SystemVitalsSnapshot {
        val rt = Runtime.getRuntime()
        val usedMb = (rt.totalMemory() - rt.freeMemory()) / (1024f * 1024f)
        val maxMb = rt.maxMemory() / (1024f * 1024f)
        val nativeMb = Debug.getNativeHeapAllocatedSize() / (1024f * 1024f)
        return SystemVitalsSnapshot(
            javaHeapUsedMb = usedMb,
            javaHeapMaxMb = maxMb,
            nativeHeapMb = nativeMb,
        )
    }

    /** Full thermal + battery + memory snapshot for background IO thread only. */
    private fun sampleVitalsFull(): SystemVitalsSnapshot {
        val quick = sampleVitalsQuick()
        val ctx = appContext ?: return quick
        var thermalStatus: Int? = null
        var thermalName: String? = null
        var headroom: Float? = null
        var battTempC: Float? = null

        runCatching {
            val pm = ctx.getSystemService(PowerManager::class.java)
            if (pm != null) {
                val status = pm.currentThermalStatus
                thermalStatus = status
                thermalName = DeviceHardwareProbeReport.formatThermalStatus(status)
                val hr = pm.getThermalHeadroom(10)
                if (hr.isFinite() && hr >= 0f) {
                    headroom = hr
                }
            }
        }
        runCatching {
            val intent = ctx.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            val rawTemp = intent?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Int.MIN_VALUE)
            if (rawTemp != null && rawTemp != Int.MIN_VALUE && rawTemp > -500 && rawTemp < 1500) {
                battTempC = rawTemp / 10f
            }
        }

        return quick.copy(
            thermalStatus = thermalStatus,
            thermalStatusName = thermalName,
            thermalHeadroom10s = headroom,
            batteryTempC = battTempC,
        )
    }

    private fun installCrashHandler(app: Context) {
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            runCatching {
                core.recordUncaughtException(
                    threadName = thread.name,
                    throwableClass = throwable.javaClass.simpleName,
                    message = throwable.message,
                )
                val dump = core.formatExportSection(
                    latestVitals = sampleVitalsQuick(),
                    maxBytes = MAX_CRASH_FILE_BYTES,
                )
                if (dump.isNotEmpty()) {
                    val dir = File(app.filesDir, CRASH_DIR)
                    if (!dir.exists()) dir.mkdirs()
                    val tmp = File(dir, "$CRASH_FILE_NAME.tmp")
                    val target = File(dir, CRASH_FILE_NAME)
                    tmp.writeText(dump, Charsets.UTF_8)
                    if (!tmp.renameTo(target)) {
                        target.writeText(dump, Charsets.UTF_8)
                        tmp.delete()
                    }
                }
            }
            previous?.uncaughtException(thread, throwable)
        }
    }

    private fun loadPreviousCrashBlackbox(app: Context) {
        val file = File(File(app.filesDir, CRASH_DIR), CRASH_FILE_NAME)
        if (!file.exists() || !file.isFile) return
        runCatching {
            val lines = file.readLines(Charsets.UTF_8)
                .filter { it.startsWith("{") && it.endsWith("}") }
            if (lines.isNotEmpty()) {
                core.attachPreviousCrashDump(lines)
            }
            // Clear once loaded into current session archive so stale crashes don't repeat forever.
            file.delete()
        }
    }
}
