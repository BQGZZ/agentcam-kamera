package fam.agentcam.kamera.utils

/**
 * Pure JVM immutable data contracts for Kamera Flight Recorder v1.
 *
 * Zero Android imports so all aggregation, drift auditing, anomaly detection and NDJSON
 * formatting can be verified deterministically in JVM unit tests.
 * Never store GPS coordinates, IMEI, hardware serials, API keys, or raw image paths here.
 */
internal object FlightRecorderModels {
    const val SCHEMA_VERSION: Int = 1

    enum class AnomalySeverity { INFO, WARN, ERROR }

    data class SessionMeta(
        val sessionId: String,
        val appVersion: String,
        val versionCode: Int,
        val buildType: String,
        val deviceManufacturer: String,
        val deviceModel: String,
        val socModel: String?,
        val androidRelease: String,
        val sdkInt: Int,
        val cpuCores: Int,
        val totalMemMb: Long?,
        val hasBundledDepthModel: Boolean,
        val processStartElapsedMs: Long,
    )

    data class SystemVitalsSnapshot(
        val thermalStatus: Int? = null,
        val thermalStatusName: String? = null,
        val thermalHeadroom10s: Float? = null,
        val batteryTempC: Float? = null,
        val javaHeapUsedMb: Float? = null,
        val javaHeapMaxMb: Float? = null,
        val nativeHeapMb: Float? = null,
    )

    data class StartupSpan(
        val stage: String,
        val sinceProcessStartMs: Long,
        val durationMs: Long?,
        val detail: String?,
    )

    data class UiActionEvent(
        val tRelMs: Long,
        val action: String,
        val mode: String?,
        val cameraId: String?,
        val fromValue: String?,
        val toValue: String?,
        val detail: String?,
        val coalescedCount: Int = 1,
    )

    data class CameraSwitchEvent(
        val tRelMs: Long,
        val fromCameraId: String?,
        val toCameraId: String,
        val openCameraId: String,
        val trigger: String,
        val latencyToFirstFrameMs: Long,
        val succeeded: Boolean,
    )

    data class FocusCycleEvent(
        val tRelMs: Long,
        val cameraId: String?,
        val normX: Float?,
        val normY: Float?,
        val latencyMs: Long,
        val outcome: String,
        val focusDistanceDiopters: Float?,
    )

    /** Raw Camera2 request vs TotalCaptureResult inputs for pure drift evaluation. */
    data class HardwareDriftInput(
        val openCameraId: String?,
        val physicalCameraId: String?,
        val aeMode: Int?,
        val reqIso: Int?,
        val actIso: Int?,
        val reqShutterNs: Long?,
        val actShutterNs: Long?,
        val minShutterFloorNs: Long,
        val isApertureAuto: Boolean,
        val reqAperture: Float?,
        val actAperture: Float?,
        val reqEvSteps: Int?,
        val actEvSteps: Int?,
        val isAutoFocus: Boolean,
        val reqFocusDist: Float?,
        val actFocusDist: Float?,
        val reqZoom: Float?,
        val actZoom: Float?,
        val focalLengthMm: Float?,
        val afState: Int?,
        val aeState: Int?,
        val awbState: Int?,
        val flashState: Int?,
    )

    data class HardwareDriftAudit(
        val openCameraId: String?,
        val physicalCameraId: String?,
        val aeMode: Int?,
        val reqIso: Int?,
        val actIso: Int?,
        val isoRatio: Float?,
        val reqShutterNs: Long?,
        val actShutterNs: Long?,
        val shutterRatio: Float?,
        val shutterDriftMs: Float?,
        val minShutterFloorNs: Long,
        val exceededShutterFloor: Boolean,
        val isApertureAuto: Boolean,
        val reqAperture: Float?,
        val actAperture: Float?,
        val apertureDelta: Float?,
        val apertureNoOp: Boolean,
        val reqEvSteps: Int?,
        val actEvSteps: Int?,
        val isAutoFocus: Boolean,
        val reqFocusDist: Float?,
        val actFocusDist: Float?,
        val focusDelta: Float?,
        val reqZoom: Float?,
        val actZoom: Float?,
        val zoomDelta: Float?,
        val focalLengthMm: Float?,
        val afState: Int?,
        val aeState: Int?,
        val awbState: Int?,
        val flashState: Int?,
    )

    data class ShotWaterfallRecord(
        val shotId: Long,
        val tTapRelMs: Long,
        val mode: String,
        val saveDng: Boolean,
        val activeLookId: String?,
        val zoomRatio: Float?,
        val minShutterFloorNs: Long,
        val isZslHit: Boolean?,
        val frameCount: Int,
        val extraBurstFrames: Int,
        val tAcceptMs: Long?,
        val tHwStartMs: Long?,
        val tHwCompleteMs: Long?,
        val tDeliveredMs: Long?,
        val tStagingMs: Long?,
        val tDngPublishMs: Long?,
        val tDevelopMs: Long?,
        val tQualityScoreMs: Long?,
        val tBakeMs: Long?,
        val tJpgPublishMs: Long?,
        val tFinalizeMs: Long?,
        val tTotalMs: Long,
        val needsBake: Boolean?,
        val outputWidth: Int?,
        val outputHeight: Int?,
        val jpgBytes: Long?,
        val dngBytes: Long?,
        val outcome: String,
        val errorClass: String?,
        val thermalBefore: Int?,
        val thermalAfter: Int?,
        val nativeHeapBeforeMb: Float?,
        val nativeHeapAfterMb: Float?,
        val javaHeapBeforeMb: Float?,
        val javaHeapAfterMb: Float?,
        val hardwareDrift: HardwareDriftAudit?,
        /** Non-null when a watchdog timeout fired for this shot before its recorded outcome was merged. */
        val timedOutStage: String? = null,
    )

    data class PerfWindowRecord(
        val tStartRelMs: Long,
        val tEndRelMs: Long,
        val durationMs: Long,
        val activeCameraId: String?,
        val glFrames: Int,
        val glFps: Float?,
        val glIntervalP50Ms: Float?,
        val glIntervalP95Ms: Float?,
        val glIntervalP99Ms: Float?,
        val glIntervalMaxMs: Float?,
        val glDrawP50Ms: Float?,
        val glDrawP95Ms: Float?,
        val glDrawMaxMs: Float?,
        val glJank33Count: Int,
        val glJank50Count: Int,
        val glErrors: Int,
        val camHalFrames: Int,
        val camHalFps: Float?,
        val camHalIntervalP95Ms: Float?,
        val camHalIntervalMaxMs: Float?,
        val vitals: SystemVitalsSnapshot,
    )

    data class AnomalyEvent(
        val tRelMs: Long,
        val code: String,
        val severity: AnomalySeverity,
        val subject: String,
        val detail: String,
    )

    data class TimingSummary(
        val count: Int,
        val p50Ms: Float,
        val p95Ms: Float,
        val p99Ms: Float,
        val maxMs: Float,
        val jank33Count: Int,
        val jank50Count: Int,
    )
}
