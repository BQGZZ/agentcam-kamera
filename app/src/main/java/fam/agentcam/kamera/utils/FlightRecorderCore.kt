package fam.agentcam.kamera.utils

import com.google.gson.Gson
import com.google.gson.GsonBuilder
import com.google.gson.JsonParser
import fam.agentcam.kamera.utils.FlightRecorderModels.AnomalyEvent
import fam.agentcam.kamera.utils.FlightRecorderModels.AnomalySeverity
import fam.agentcam.kamera.utils.FlightRecorderModels.CameraSwitchEvent
import fam.agentcam.kamera.utils.FlightRecorderModels.FocusCycleEvent
import fam.agentcam.kamera.utils.FlightRecorderModels.HardwareDriftAudit
import fam.agentcam.kamera.utils.FlightRecorderModels.HardwareDriftInput
import fam.agentcam.kamera.utils.FlightRecorderModels.PerfWindowRecord
import fam.agentcam.kamera.utils.FlightRecorderModels.SCHEMA_VERSION
import fam.agentcam.kamera.utils.FlightRecorderModels.SessionMeta
import fam.agentcam.kamera.utils.FlightRecorderModels.ShotWaterfallRecord
import fam.agentcam.kamera.utils.FlightRecorderModels.StartupSpan
import fam.agentcam.kamera.utils.FlightRecorderModels.SystemVitalsSnapshot
import fam.agentcam.kamera.utils.FlightRecorderModels.TimingSummary
import fam.agentcam.kamera.utils.FlightRecorderModels.UiActionEvent
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.roundToLong

/**
 * Pure JVM zero-allocation-hot-path blackbox flight recorder for AI diagnostics.
 *
 * Design principles:
 * - Zero Android imports: deterministic unit testing of percentiles, drift auditing,
 *   coalescing, ring eviction, anomaly thresholds, and strict RFC 8259 NDJSON serialization.
 * - Zero per-frame object allocation in [recordGlFrame] and [recordCamHalFrame]: writes into
 *   fixed primitive FloatArray circular buffers and aggregates only at 5-second window edges
 *   or explicit flush/export.
 * - Strictly finite numbers & sanitized single-line strings (never emits NaN/Infinity or PII).
 * - Map-based Gson serialization so R8 field-name obfuscation cannot alter JSON schema keys.
 */
internal class FlightRecorderCore(
    private val elapsedMsClock: () -> Long,
    private val perfWindowIntervalMs: Long = DEFAULT_PERF_WINDOW_MS,
) {
    private val lock = Any()
    private val sessionStartMs: Long = elapsedMsClock()

    private var sessionMeta: SessionMeta? = null
    private var previousCrashLines: List<String> = emptyList()
    private var previousCrashDroppedLines: Int = 0

    private val startupSpans = ArrayDeque<StartupSpan>()
    private val uiActions = ArrayDeque<UiActionEvent>()
    private val cameraSwitches = ArrayDeque<CameraSwitchEvent>()
    private val focusCycles = ArrayDeque<FocusCycleEvent>()
    private val shots = ArrayDeque<ShotWaterfallRecord>()
    private val perfWindows = ArrayDeque<PerfWindowRecord>()
    private val anomalies = ArrayDeque<AnomalyEvent>()

    // Active pending operation states
    private var activeCameraId: String? = null
    private var pendingCameraOpen: PendingCameraOpen? = null
    private var pendingFocus: PendingFocus? = null
    private var pendingUnboundShot: MutableShotTrace? = null
    private val pendingShotsById = LinkedHashMap<Long, MutableShotTrace>()
    private val terminalShotIds = LinkedHashSet<Long>()
    private var syntheticShotIdCounter: Long = -1L
    private var lifecyclePaused: Boolean = false
    private var lastRawCamHalCameraId: String? = null

    // Zero-allocation primitive accumulators for GL & Camera HAL frame timings
    private val glIntervals = PrimitiveTimingAccumulator(SAMPLE_CAPACITY)
    private val glDraws = PrimitiveTimingAccumulator(SAMPLE_CAPACITY)
    private val camHalIntervals = PrimitiveTimingAccumulator(SAMPLE_CAPACITY)
    private var perfWindowStartMs: Long = sessionStartMs
    private var lastGlFrameNs: Long = 0L
    private var lastCamHalFrameNs: Long = 0L
    private var windowGlErrors: Int = 0
    private var windowGlFrameCount: Int = 0
    private var windowCamHalFrameCount: Int = 0

    // Throttled slider coalescing state
    private var lastActionKey: String? = null

    fun setSessionMeta(meta: SessionMeta) {
        synchronized(lock) {
            sessionMeta = meta
        }
    }

    fun attachPreviousCrashDump(lines: List<String>) {
        if (lines.isEmpty()) return
        val cleaned = ArrayList<String>()
        var dropped = 0
        for (raw in lines) {
            if (cleaned.size >= MAX_PREVIOUS_CRASH_LINES) {
                dropped++
                continue
            }
            // Never truncate a JSON line into a half-JSON fragment: keep whole valid objects only.
            if (raw.length > MAX_CRASH_LINE_CHARS || !raw.startsWith("{") || !raw.endsWith("}")) {
                dropped++
                continue
            }
            val validObject = runCatching { JsonParser.parseString(raw).isJsonObject }.getOrDefault(false)
            if (!validObject) {
                dropped++
                continue
            }
            cleaned.add(raw)
        }
        synchronized(lock) {
            previousCrashLines = cleaned
            previousCrashDroppedLines = dropped
        }
    }

    fun recordStartupSpan(stage: String, sinceProcessStartMs: Long, durationMs: Long?, detail: String?) {
        val span = StartupSpan(
            stage = sanitizeSingleLine(stage, 96).ifEmpty { "unknown" },
            sinceProcessStartMs = sinceProcessStartMs.coerceAtLeast(0L),
            durationMs = durationMs?.coerceAtLeast(0L),
            detail = detail?.let { sanitizeSingleLine(it, 160).ifEmpty { null } },
        )
        synchronized(lock) {
            appendBounded(startupSpans, span, MAX_STARTUP_SPANS)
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
        val nowMs = elapsedMsClock()
        val tRel = (nowMs - sessionStartMs).coerceAtLeast(0L)
        val cleanAction = sanitizeSingleLine(action, 48).ifEmpty { "action" }
        val cleanMode = mode?.let { sanitizeSingleLine(it, 16).ifEmpty { null } }
        val cleanCam = cameraId?.let { sanitizeSingleLine(it, 24).ifEmpty { null } }
        val cleanFrom = fromValue?.let { sanitizeSingleLine(it, 64).ifEmpty { null } }
        val cleanTo = toValue?.let { sanitizeSingleLine(it, 64).ifEmpty { null } }
        val cleanDetail = detail?.let { sanitizeSingleLine(it, 128).ifEmpty { null } }

        synchronized(lock) {
            if (cleanAction == "lens_handoff" || cleanAction == "mode_switch" || cleanAction == "switch_front_back") {
                pendingFocus = null
            }
            if (coalesceWindowMs > 0L && uiActions.isNotEmpty() && lastActionKey == cleanAction) {
                val prev = uiActions.last()
                if (tRel - prev.tRelMs <= coalesceWindowMs && prev.cameraId == cleanCam && prev.mode == cleanMode) {
                    uiActions.removeLast()
                    uiActions.addLast(
                        prev.copy(
                            tRelMs = tRel,
                            toValue = cleanTo ?: prev.toValue,
                            detail = cleanDetail ?: prev.detail,
                            coalescedCount = prev.coalescedCount + 1,
                        ),
                    )
                    return
                }
            }
            lastActionKey = cleanAction
            appendBounded(
                uiActions,
                UiActionEvent(
                    tRelMs = tRel,
                    action = cleanAction,
                    mode = cleanMode,
                    cameraId = cleanCam,
                    fromValue = cleanFrom,
                    toValue = cleanTo,
                    detail = cleanDetail,
                    coalescedCount = 1,
                ),
                MAX_UI_ACTIONS,
            )
        }
    }

    fun onCameraOpenStarted(
        targetCameraId: String,
        openCameraId: String,
        trigger: String = "open",
    ) {
        val nowMs = elapsedMsClock()
        val cleanTarget = sanitizeSingleLine(targetCameraId, 24)
        val cleanOpen = sanitizeSingleLine(openCameraId, 24)
        val cleanTrigger = sanitizeSingleLine(trigger, 32).ifEmpty { "open" }
        synchronized(lock) {
            val prevCam = activeCameraId
            activeCameraId = cleanTarget.ifEmpty { cleanOpen }
            pendingCameraOpen = PendingCameraOpen(
                startedAtMs = nowMs,
                fromCameraId = prevCam,
                toCameraId = cleanTarget.ifEmpty { cleanOpen },
                openCameraId = cleanOpen.ifEmpty { cleanTarget },
                trigger = cleanTrigger,
            )
            // Reset inter-frame baselines so camera reopen latency is tracked as CameraSwitchEvent, not false jank.
            lastCamHalFrameNs = 0L
            pendingFocus = null
        }
    }

    fun onCameraFirstFrame(cameraId: String?) {
        val nowMs = elapsedMsClock()
        synchronized(lock) {
            val pending = pendingCameraOpen ?: return
            pendingCameraOpen = null
            val latencyMs = (nowMs - pending.startedAtMs).coerceAtLeast(0L)
            val resolvedTo = cameraId?.let { sanitizeSingleLine(it, 24).ifEmpty { null } } ?: pending.toCameraId
            activeCameraId = resolvedTo
            val event = CameraSwitchEvent(
                tRelMs = (nowMs - sessionStartMs).coerceAtLeast(0L),
                fromCameraId = pending.fromCameraId,
                toCameraId = resolvedTo,
                openCameraId = pending.openCameraId,
                trigger = pending.trigger,
                latencyToFirstFrameMs = latencyMs,
                succeeded = true,
            )
            appendBounded(cameraSwitches, event, MAX_CAMERA_SWITCHES)
            if (latencyMs > SLOW_LENS_SWITCH_MS) {
                addAnomalyLocked(
                    nowMs = nowMs,
                    code = "LENS_SWITCH_SLOW",
                    severity = AnomalySeverity.WARN,
                    subject = "cam:$resolvedTo",
                    detail = "firstFrame=${latencyMs}ms (from=${pending.fromCameraId ?: "cold"} open=${pending.openCameraId})",
                )
            }
        }
    }

    fun onCameraOpenFailed(cameraId: String, errorCode: Int, message: String) {
        val nowMs = elapsedMsClock()
        synchronized(lock) {
            val pending = pendingCameraOpen
            pendingCameraOpen = null
            if (pending != null) {
                val latencyMs = (nowMs - pending.startedAtMs).coerceAtLeast(0L)
                appendBounded(
                    cameraSwitches,
                    CameraSwitchEvent(
                        tRelMs = (nowMs - sessionStartMs).coerceAtLeast(0L),
                        fromCameraId = pending.fromCameraId,
                        toCameraId = sanitizeSingleLine(cameraId, 24).ifEmpty { pending.toCameraId },
                        openCameraId = pending.openCameraId,
                        trigger = pending.trigger,
                        latencyToFirstFrameMs = latencyMs,
                        succeeded = false,
                    ),
                    MAX_CAMERA_SWITCHES,
                )
            }
            addAnomalyLocked(
                nowMs = nowMs,
                code = "CAMERA_ERROR",
                severity = AnomalySeverity.ERROR,
                subject = "cam:${sanitizeSingleLine(cameraId, 24)}",
                detail = "code=$errorCode msg=${sanitizeSingleLine(message, 120)}",
            )
        }
    }

    fun onFocusTap(cameraId: String?, normX: Float, normY: Float) {
        val nowMs = elapsedMsClock()
        synchronized(lock) {
            pendingFocus = PendingFocus(
                startedAtMs = nowMs,
                cameraId = cameraId?.let { sanitizeSingleLine(it, 24).ifEmpty { null } } ?: activeCameraId,
                normX = round3(normX),
                normY = round3(normY),
            )
        }
    }

    fun onFocusResult(outcome: String, focusDistanceDiopters: Float?) {
        val nowMs = elapsedMsClock()
        val cleanOutcome = sanitizeSingleLine(outcome, 32).ifEmpty { "UNKNOWN" }
        val cleanDist = round3(focusDistanceDiopters)
        synchronized(lock) {
            val pending = pendingFocus ?: return
            pendingFocus = null
            val focusAgeMs = nowMs - pending.startedAtMs
            // Cancelled focus taps never produce FOCUSED_LOCKED/NOT_FOCUSED_LOCKED; drop stale pairs.
            if (focusAgeMs < 0L || focusAgeMs > MAX_FOCUS_PAIR_VALID_MS) return
            val latencyMs = focusAgeMs.coerceAtLeast(0L)
            appendBounded(
                focusCycles,
                FocusCycleEvent(
                    tRelMs = (nowMs - sessionStartMs).coerceAtLeast(0L),
                    cameraId = pending.cameraId,
                    normX = pending.normX,
                    normY = pending.normY,
                    latencyMs = latencyMs,
                    outcome = cleanOutcome,
                    focusDistanceDiopters = cleanDist,
                ),
                MAX_FOCUS_CYCLES,
            )
            if (cleanOutcome == "NOT_FOCUSED_LOCKED") {
                addAnomalyLocked(
                    nowMs = nowMs,
                    code = "AF_FAILED",
                    severity = AnomalySeverity.WARN,
                    subject = "cam:${pending.cameraId ?: "unknown"}",
                    detail = "latency=${latencyMs}ms dist=$cleanDist",
                )
            } else if (latencyMs > SLOW_AF_MS) {
                addAnomalyLocked(
                    nowMs = nowMs,
                    code = "AF_SLOW",
                    severity = AnomalySeverity.WARN,
                    subject = "cam:${pending.cameraId ?: "unknown"}",
                    detail = "outcome=$cleanOutcome latency=${latencyMs}ms",
                )
            }
        }
    }

    fun onShutterTap(
        mode: String,
        saveDng: Boolean,
        activeLookId: String?,
        zoomRatio: Float?,
        minShutterFloorNs: Long,
        vitalsBefore: SystemVitalsSnapshot,
    ) {
        val nowMs = elapsedMsClock()
        synchronized(lock) {
            pendingUnboundShot = MutableShotTrace(
                shotId = 0L,
                tapAtMs = nowMs,
                tTapRelMs = (nowMs - sessionStartMs).coerceAtLeast(0L),
                mode = sanitizeSingleLine(mode, 16).ifEmpty { "UNKNOWN" },
                saveDng = saveDng,
                activeLookId = activeLookId?.let { sanitizeSingleLine(it, 48).ifEmpty { null } },
                zoomRatio = round3(zoomRatio),
                minShutterFloorNs = minShutterFloorNs.coerceAtLeast(0L),
                vitalsBefore = vitalsBefore,
            )
        }
    }

    fun onCaptureAccepted(shotId: Long) {
        val nowMs = elapsedMsClock()
        synchronized(lock) {
            val trace = pendingUnboundShot ?: MutableShotTrace(
                shotId = shotId,
                tapAtMs = nowMs,
                tTapRelMs = (nowMs - sessionStartMs).coerceAtLeast(0L),
                mode = "UNKNOWN",
                saveDng = false,
                activeLookId = null,
                zoomRatio = null,
                minShutterFloorNs = 0L,
                vitalsBefore = SystemVitalsSnapshot(),
            )
            pendingUnboundShot = null
            trace.shotId = shotId
            trace.tAcceptMs = (nowMs - trace.tapAtMs).coerceAtLeast(0L)
            pendingShotsById[shotId] = trace
            trimPendingShotsLocked()
        }
    }

    fun onHwCaptureStarted(shotId: Long) {
        val nowMs = elapsedMsClock()
        synchronized(lock) {
            val trace = pendingShotsById[shotId] ?: return
            if (trace.tHwStartMs == null) {
                trace.tHwStartMs = (nowMs - trace.tapAtMs).coerceAtLeast(0L)
            }
        }
    }

    fun onStillCaptureResult(shotId: Long, input: HardwareDriftInput) {
        val nowMs = elapsedMsClock()
        val audit = evaluateHardwareDrift(input)
        synchronized(lock) {
            val trace = pendingShotsById[shotId] ?: return
            if (trace.tHwCompleteMs == null) {
                trace.tHwCompleteMs = (nowMs - trace.tapAtMs).coerceAtLeast(0L)
            }
            if (trace.hardwareDrift == null) {
                trace.hardwareDrift = audit
                emitHardwareDriftAnomaliesLocked(nowMs, shotId, audit)
            }
        }
    }

    fun onShotDelivered(shotId: Long, isZslHit: Boolean, frameCount: Int) {
        val nowMs = elapsedMsClock()
        synchronized(lock) {
            val trace = pendingShotsById[shotId] ?: return
            trace.tDeliveredMs = (nowMs - trace.tapAtMs).coerceAtLeast(0L)
            trace.isZslHit = isZslHit
            trace.frameCount = frameCount.coerceAtLeast(0)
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
        vitalsAfter: SystemVitalsSnapshot,
        errorClass: String? = null,
    ) {
        val nowMs = elapsedMsClock()
        synchronized(lock) {
            if (shotId > 0L && shotId in terminalShotIds) return
            val existingTrace = pendingShotsById.remove(shotId)
            if (existingTrace != null && existingTrace.terminalRecorded) {
                markTerminalShotLocked(shotId)
                return
            }
            val trace = existingTrace ?: MutableShotTrace(
                shotId = shotId,
                tapAtMs = nowMs,
                tTapRelMs = (nowMs - sessionStartMs).coerceAtLeast(0L),
                mode = "UNKNOWN",
                saveDng = dngBytes != null,
                activeLookId = null,
                zoomRatio = null,
                minShutterFloorNs = 0L,
                vitalsBefore = SystemVitalsSnapshot(),
            )
            val totalMs = (nowMs - trace.tapAtMs).coerceAtLeast(0L)
            val cleanOutcome = sanitizeSingleLine(outcome, 24).ifEmpty { "OK" }
            val cleanErr = errorClass?.let { sanitizeSingleLine(it, 64).ifEmpty { null } }

            val record = ShotWaterfallRecord(
                shotId = trace.shotId,
                tTapRelMs = trace.tTapRelMs,
                mode = trace.mode,
                saveDng = trace.saveDng,
                activeLookId = trace.activeLookId,
                zoomRatio = trace.zoomRatio,
                minShutterFloorNs = trace.minShutterFloorNs,
                isZslHit = trace.isZslHit,
                frameCount = trace.frameCount,
                extraBurstFrames = extraBurstFrames.coerceAtLeast(0),
                tAcceptMs = trace.tAcceptMs,
                tHwStartMs = trace.tHwStartMs,
                tHwCompleteMs = trace.tHwCompleteMs,
                tDeliveredMs = trace.tDeliveredMs,
                tStagingMs = tStagingMs?.coerceAtLeast(0L),
                tDngPublishMs = tDngPublishMs?.coerceAtLeast(0L),
                tDevelopMs = tDevelopMs?.coerceAtLeast(0L),
                tQualityScoreMs = tQualityScoreMs?.coerceAtLeast(0L),
                tBakeMs = tBakeMs?.coerceAtLeast(0L),
                tJpgPublishMs = tJpgPublishMs?.coerceAtLeast(0L),
                tFinalizeMs = tFinalizeMs?.coerceAtLeast(0L),
                tTotalMs = totalMs,
                needsBake = needsBake,
                outputWidth = outputWidth?.takeIf { it > 0 },
                outputHeight = outputHeight?.takeIf { it > 0 },
                jpgBytes = jpgBytes?.takeIf { it >= 0L },
                dngBytes = dngBytes?.takeIf { it >= 0L },
                outcome = cleanOutcome,
                errorClass = cleanErr,
                thermalBefore = trace.vitalsBefore.thermalStatus,
                thermalAfter = vitalsAfter.thermalStatus,
                nativeHeapBeforeMb = round2(trace.vitalsBefore.nativeHeapMb),
                nativeHeapAfterMb = round2(vitalsAfter.nativeHeapMb),
                javaHeapBeforeMb = round2(trace.vitalsBefore.javaHeapUsedMb),
                javaHeapAfterMb = round2(vitalsAfter.javaHeapUsedMb),
                hardwareDrift = trace.hardwareDrift,
                timedOutStage = trace.timedOutStage,
            )
            upsertTraceRecordLocked(trace, record)
            trace.terminalRecorded = true
            markTerminalShotLocked(shotId)

            if (cleanOutcome != "OK") {
                addAnomalyLocked(
                    nowMs = nowMs,
                    code = "CAPTURE_FAILED",
                    severity = AnomalySeverity.ERROR,
                    subject = "shot:$shotId",
                    detail = "outcome=$cleanOutcome err=${cleanErr ?: "none"} total=${totalMs}ms",
                )
            }
            if (totalMs > SLOW_SHOT_TOTAL_MS) {
                addAnomalyLocked(
                    nowMs = nowMs,
                    code = "SHOT_SLOW",
                    severity = AnomalySeverity.WARN,
                    subject = "shot:$shotId",
                    detail = "total=${totalMs}ms stage=${tStagingMs ?: -1}ms dev=${tDevelopMs ?: -1}ms bake=${tBakeMs ?: -1}ms pub=${tJpgPublishMs ?: -1}ms",
                )
            }
            if ((tBakeMs ?: 0L) > SLOW_BAKE_MS) {
                addAnomalyLocked(
                    nowMs = nowMs,
                    code = "BAKE_SLOW",
                    severity = AnomalySeverity.WARN,
                    subject = "shot:$shotId",
                    detail = "bake=${tBakeMs}ms size=${outputWidth ?: 0}x${outputHeight ?: 0}",
                )
            }
            val diskTotal = (tStagingMs ?: 0L) + (tDngPublishMs ?: 0L) + (tJpgPublishMs ?: 0L)
            if (diskTotal > SLOW_DISK_MS) {
                addAnomalyLocked(
                    nowMs = nowMs,
                    code = "DISK_SLOW",
                    severity = AnomalySeverity.WARN,
                    subject = "shot:$shotId",
                    detail = "disk=${diskTotal}ms (stage=${tStagingMs ?: 0} dngPub=${tDngPublishMs ?: 0} jpgPub=${tJpgPublishMs ?: 0})",
                )
            }
        }
    }

    fun onCaptureFailed(shotId: Long, reason: String, vitalsAfter: SystemVitalsSnapshot) {
        val nowMs = elapsedMsClock()
        val cleanReason = sanitizeSingleLine(reason, 96).ifEmpty { "capture_failed" }
        synchronized(lock) {
            // Idempotency: a shot with a non-timeout terminal record must never emit a second failure
            // waterfall or anomaly, and must never touch an unrelated pendingUnboundShot.
            if (shotId > 0L && shotId in terminalShotIds) return

            var trace = if (shotId > 0L) pendingShotsById[shotId] else null
            if (trace != null && trace.terminalRecorded) {
                pendingShotsById.remove(shotId)
                markTerminalShotLocked(shotId)
                return
            }

            if (trace == null) {
                val unbound = pendingUnboundShot
                // Only claim unbound trace for a failure of that same not-yet-accepted shutter.
                if (unbound != null && !unbound.terminalRecorded &&
                    (shotId <= 0L || unbound.shotId == 0L || unbound.shotId == shotId)
                ) {
                    if (unbound.shotId == 0L && shotId > 0L) unbound.shotId = shotId
                    trace = unbound
                    pendingUnboundShot = null
                }
            }

            val resolvedId = when {
                shotId > 0L -> shotId
                trace != null && trace.shotId != 0L -> trace.shotId
                else -> syntheticShotIdCounter--
            }
            if (trace != null) pendingShotsById.remove(resolvedId)
            val effectiveTrace = trace ?: MutableShotTrace(
                shotId = resolvedId,
                tapAtMs = nowMs,
                tTapRelMs = (nowMs - sessionStartMs).coerceAtLeast(0L),
                mode = "UNKNOWN",
                saveDng = false,
                activeLookId = null,
                zoomRatio = null,
                minShutterFloorNs = 0L,
                vitalsBefore = SystemVitalsSnapshot(),
            )
            val totalMs = (nowMs - effectiveTrace.tapAtMs).coerceAtLeast(0L)
            val record = ShotWaterfallRecord(
                shotId = resolvedId,
                tTapRelMs = effectiveTrace.tTapRelMs,
                mode = effectiveTrace.mode,
                saveDng = effectiveTrace.saveDng,
                activeLookId = effectiveTrace.activeLookId,
                zoomRatio = effectiveTrace.zoomRatio,
                minShutterFloorNs = effectiveTrace.minShutterFloorNs,
                isZslHit = effectiveTrace.isZslHit,
                frameCount = effectiveTrace.frameCount,
                extraBurstFrames = 0,
                tAcceptMs = effectiveTrace.tAcceptMs,
                tHwStartMs = effectiveTrace.tHwStartMs,
                tHwCompleteMs = effectiveTrace.tHwCompleteMs,
                tDeliveredMs = effectiveTrace.tDeliveredMs,
                tStagingMs = null,
                tDngPublishMs = null,
                tDevelopMs = null,
                tQualityScoreMs = null,
                tBakeMs = null,
                tJpgPublishMs = null,
                tFinalizeMs = null,
                tTotalMs = totalMs,
                needsBake = null,
                outputWidth = null,
                outputHeight = null,
                jpgBytes = null,
                dngBytes = null,
                outcome = "FAILED",
                errorClass = cleanReason,
                thermalBefore = effectiveTrace.vitalsBefore.thermalStatus,
                thermalAfter = vitalsAfter.thermalStatus,
                nativeHeapBeforeMb = round2(effectiveTrace.vitalsBefore.nativeHeapMb),
                nativeHeapAfterMb = round2(vitalsAfter.nativeHeapMb),
                javaHeapBeforeMb = round2(effectiveTrace.vitalsBefore.javaHeapUsedMb),
                javaHeapAfterMb = round2(vitalsAfter.javaHeapUsedMb),
                hardwareDrift = effectiveTrace.hardwareDrift,
                timedOutStage = effectiveTrace.timedOutStage,
            )
            upsertTraceRecordLocked(effectiveTrace, record)
            effectiveTrace.terminalRecorded = true
            if (resolvedId > 0L) markTerminalShotLocked(resolvedId)
            addAnomalyLocked(
                nowMs = nowMs,
                code = "CAPTURE_FAILED",
                severity = AnomalySeverity.ERROR,
                subject = "shot:$resolvedId",
                detail = "$cleanReason total=${totalMs}ms",
            )
        }
    }

    fun onCaptureTimeout(stage: String, timeoutMs: Long, vitalsAfter: SystemVitalsSnapshot) {
        val nowMs = elapsedMsClock()
        val cleanStage = sanitizeSingleLine(stage, 32).ifEmpty { "timeout" }
        synchronized(lock) {
            val unbound = pendingUnboundShot?.takeIf { !it.terminalRecorded && it.timedOutStage == null }
            // Mark and snapshot, but KEEP the trace in pendingShotsById/pendingUnboundShot so a late
            // completion or failure merges into this exact record instead of creating a second orphan.
            val trace: MutableShotTrace = (if (cleanStage == "ACCEPT" && unbound != null) {
                unbound
            } else {
                pendingShotsById.values.lastOrNull { !it.terminalRecorded && it.timedOutStage == null } ?: unbound
            }) ?: return

            trace.timedOutStage = cleanStage
            val resolvedId = trace.shotId.takeIf { it != 0L } ?: syntheticShotIdCounter--
            val totalMs = (nowMs - trace.tapAtMs).coerceAtLeast(0L)
            val record = ShotWaterfallRecord(
                shotId = resolvedId,
                tTapRelMs = trace.tTapRelMs,
                mode = trace.mode,
                saveDng = trace.saveDng,
                activeLookId = trace.activeLookId,
                zoomRatio = trace.zoomRatio,
                minShutterFloorNs = trace.minShutterFloorNs,
                isZslHit = trace.isZslHit,
                frameCount = trace.frameCount,
                extraBurstFrames = 0,
                tAcceptMs = trace.tAcceptMs,
                tHwStartMs = trace.tHwStartMs,
                tHwCompleteMs = trace.tHwCompleteMs,
                tDeliveredMs = trace.tDeliveredMs,
                tStagingMs = null,
                tDngPublishMs = null,
                tDevelopMs = null,
                tQualityScoreMs = null,
                tBakeMs = null,
                tJpgPublishMs = null,
                tFinalizeMs = null,
                tTotalMs = totalMs,
                needsBake = null,
                outputWidth = null,
                outputHeight = null,
                jpgBytes = null,
                dngBytes = null,
                outcome = "TIMEOUT_$cleanStage",
                errorClass = "timeout_${timeoutMs}ms",
                thermalBefore = trace.vitalsBefore.thermalStatus,
                thermalAfter = vitalsAfter.thermalStatus,
                nativeHeapBeforeMb = round2(trace.vitalsBefore.nativeHeapMb),
                nativeHeapAfterMb = round2(vitalsAfter.nativeHeapMb),
                javaHeapBeforeMb = round2(trace.vitalsBefore.javaHeapUsedMb),
                javaHeapAfterMb = round2(vitalsAfter.javaHeapUsedMb),
                hardwareDrift = trace.hardwareDrift,
                timedOutStage = cleanStage,
            )
            upsertTraceRecordLocked(trace, record)
            addAnomalyLocked(
                nowMs = nowMs,
                code = "CAPTURE_TIMEOUT",
                severity = AnomalySeverity.ERROR,
                subject = "shot:$resolvedId",
                detail = "stage=$cleanStage timeout=${timeoutMs}ms",
            )
        }
    }

    /**
     * Zero-allocation GL hot-path recorder. Returns true when the current perf window has
     * reached [perfWindowIntervalMs] and caller should flush vitals off-GL-thread.
     */
    fun recordGlFrame(frameStartNs: Long, drawDurationNs: Long): Boolean {
        val nowMs = elapsedMsClock()
        synchronized(lock) {
            if (lifecyclePaused) {
                lifecyclePaused = false
                resetWindowAccumulatorsLocked()
                perfWindowStartMs = nowMs
            }
            val prev = lastGlFrameNs
            lastGlFrameNs = frameStartNs
            if (prev > 0L && frameStartNs > prev) {
                val intervalMs = (frameStartNs - prev) / 1_000_000f
                if (intervalMs in 0.1f..MAX_VALID_FRAME_INTERVAL_MS) {
                    glIntervals.add(intervalMs)
                }
            }
            if (drawDurationNs >= 0L) {
                val drawMs = drawDurationNs / 1_000_000f
                if (drawMs <= MAX_VALID_FRAME_INTERVAL_MS) {
                    glDraws.add(drawMs)
                }
            }
            windowGlFrameCount++
            return nowMs - perfWindowStartMs >= perfWindowIntervalMs
        }
    }

    /** Zero-allocation Camera2 preview HAL delivery hot-path recorder. */
    fun recordCamHalFrame(frameTimestampNs: Long, cameraId: String?): Boolean {
        val nowMs = elapsedMsClock()
        synchronized(lock) {
            if (lifecyclePaused) {
                lifecyclePaused = false
                resetWindowAccumulatorsLocked()
                perfWindowStartMs = nowMs
            }
            if (!cameraId.isNullOrBlank() && cameraId != lastRawCamHalCameraId) {
                lastRawCamHalCameraId = cameraId
                activeCameraId = sanitizeSingleLine(cameraId, 24)
            }
            val prev = lastCamHalFrameNs
            var countFrameInWindow = true
            if (prev <= 0L) {
                lastCamHalFrameNs = frameTimestampNs
            } else if (frameTimestampNs > prev) {
                val intervalMs = (frameTimestampNs - prev) / 1_000_000f
                if (intervalMs < MIN_PLAUSIBLE_PREVIEW_INTERVAL_MS) {
                    // Bursty non-preview capture results / batched dispatch: ignore without moving baseline.
                    countFrameInWindow = false
                } else {
                    lastCamHalFrameNs = frameTimestampNs
                    if (intervalMs <= MAX_VALID_FRAME_INTERVAL_MS) {
                        camHalIntervals.add(intervalMs)
                    }
                }
            } else {
                // Out-of-order timestamp from batched callbacks: never move baseline backwards.
                countFrameInWindow = false
            }
            if (countFrameInWindow) windowCamHalFrameCount++
            return nowMs - perfWindowStartMs >= perfWindowIntervalMs
        }
    }

    /**
     * Synchronous lifecycle pause hook (pure in-memory, microsecond lock section, zero Binder IPC).
     * Drops partial pre-pause window samples and marks the next post-resume frame to start a fresh
     * perf window at its own timestamp, so background duration never inflates window durationMs/FPS.
     */
    fun onPerfPause() {
        synchronized(lock) {
            lifecyclePaused = true
            resetWindowAccumulatorsLocked()
            perfWindowStartMs = elapsedMsClock()
        }
    }

    fun recordGlError(glErrorCode: Int) {
        val nowMs = elapsedMsClock()
        synchronized(lock) {
            windowGlErrors++
            addAnomalyLocked(
                nowMs = nowMs,
                code = "GL_ERROR",
                severity = AnomalySeverity.ERROR,
                subject = "gl",
                detail = "err=0x${glErrorCode.toString(16)}",
            )
        }
    }

    fun recordUncaughtException(threadName: String, throwableClass: String, message: String?) {
        val nowMs = elapsedMsClock()
        synchronized(lock) {
            addAnomalyLocked(
                nowMs = nowMs,
                code = "UNCAUGHT_EXCEPTION",
                severity = AnomalySeverity.ERROR,
                subject = sanitizeSingleLine(threadName, 40).ifEmpty { "thread" },
                detail = "${sanitizeSingleLine(throwableClass, 64)}: ${sanitizeSingleLine(message.orEmpty(), 120)}",
            )
        }
    }

    /**
     * Flushes accumulated primitive GL/CameraHAL samples into a [PerfWindowRecord].
     * When [resetInterFrameBaselines] is true (e.g. onPause), clears inter-frame baselines so
     * background pause time is never counted as a jank frame upon resume.
     */
    fun flushPerfWindow(
        vitals: SystemVitalsSnapshot,
        resetInterFrameBaselines: Boolean = false,
        minFramesToEmit: Int = 1,
    ): PerfWindowRecord? {
        val nowMs = elapsedMsClock()
        synchronized(lock) {
            if (resetInterFrameBaselines) {
                lastGlFrameNs = 0L
                lastCamHalFrameNs = 0L
            }
            val totalFrames = windowGlFrameCount + windowCamHalFrameCount
            if (totalFrames < minFramesToEmit && windowGlErrors == 0) {
                if (resetInterFrameBaselines) {
                    perfWindowStartMs = nowMs
                }
                return null
            }

            val durationMs = (nowMs - perfWindowStartMs).coerceAtLeast(1L)
            val glSummary = glIntervals.summarizeAndReset()
            val glDrawSummary = glDraws.summarizeAndReset()
            val halSummary = camHalIntervals.summarizeAndReset()
            val glFrames = windowGlFrameCount
            val halFrames = windowCamHalFrameCount
            val glErrs = windowGlErrors
            val tStartRel = (perfWindowStartMs - sessionStartMs).coerceAtLeast(0L)
            val tEndRel = (nowMs - sessionStartMs).coerceAtLeast(0L)

            perfWindowStartMs = nowMs
            windowGlFrameCount = 0
            windowCamHalFrameCount = 0
            windowGlErrors = 0

            val durationSec = durationMs / 1000f
            val glFps = if (glFrames > 0 && durationSec > 0.05f) round2(glFrames / durationSec) else null
            val halFps = if (halFrames > 0 && durationSec > 0.05f) round2(halFrames / durationSec) else null

            val cleanVitals = SystemVitalsSnapshot(
                thermalStatus = vitals.thermalStatus,
                thermalStatusName = vitals.thermalStatusName?.let { sanitizeSingleLine(it, 24).ifEmpty { null } },
                thermalHeadroom10s = round3(vitals.thermalHeadroom10s),
                batteryTempC = round2(vitals.batteryTempC),
                javaHeapUsedMb = round2(vitals.javaHeapUsedMb),
                javaHeapMaxMb = round2(vitals.javaHeapMaxMb),
                nativeHeapMb = round2(vitals.nativeHeapMb),
            )

            val record = PerfWindowRecord(
                tStartRelMs = tStartRel,
                tEndRelMs = tEndRel,
                durationMs = durationMs,
                activeCameraId = activeCameraId,
                glFrames = glFrames,
                glFps = glFps,
                glIntervalP50Ms = glSummary?.p50Ms,
                glIntervalP95Ms = glSummary?.p95Ms,
                glIntervalP99Ms = glSummary?.p99Ms,
                glIntervalMaxMs = glSummary?.maxMs,
                glDrawP50Ms = glDrawSummary?.p50Ms,
                glDrawP95Ms = glDrawSummary?.p95Ms,
                glDrawMaxMs = glDrawSummary?.maxMs,
                glJank33Count = glSummary?.jank33Count ?: 0,
                glJank50Count = glSummary?.jank50Count ?: 0,
                glErrors = glErrs,
                camHalFrames = halFrames,
                camHalFps = halFps,
                camHalIntervalP95Ms = halSummary?.p95Ms,
                camHalIntervalMaxMs = halSummary?.maxMs,
                vitals = cleanVitals,
            )
            appendBounded(perfWindows, record, MAX_PERF_WINDOWS)

            if (glSummary != null && glSummary.count >= 10) {
                val is30fpsStream = (halFps != null && halFps in 20.0f..36.0f) ||
                    (glFps != null && glFps in 20.0f..36.0f && glSummary.p50Ms >= 28.0f)
                val p95Threshold = if (is30fpsStream) JANK_P95_30FPS_THRESHOLD_MS else JANK_P95_THRESHOLD_MS
                val jank50Threshold = if (is30fpsStream) JANK_50_30FPS_COUNT_THRESHOLD else JANK_50_COUNT_THRESHOLD
                if (glSummary.p95Ms > p95Threshold || glSummary.jank50Count >= jank50Threshold) {
                    addAnomalyLocked(
                        nowMs = nowMs,
                        code = "VIEWFINDER_JANK",
                        severity = AnomalySeverity.WARN,
                        subject = "gl:${activeCameraId ?: "unknown"}",
                        detail = "fps=${glFps ?: -1f} halFps=${halFps ?: -1f} p95=${glSummary.p95Ms}ms max=${glSummary.maxMs}ms jank50=${glSummary.jank50Count}",
                    )
                }
            }
            if (halFrames >= 10 && durationMs >= 2000L && (halFps ?: 99f) < LOW_HAL_FPS_THRESHOLD) {
                addAnomalyLocked(
                    nowMs = nowMs,
                    code = "CAMERA_HAL_DROP",
                    severity = AnomalySeverity.WARN,
                    subject = "hal:${activeCameraId ?: "unknown"}",
                    detail = "halFps=${halFps ?: -1f} halP95=${halSummary?.p95Ms ?: -1f}ms glFps=${glFps ?: -1f}",
                )
            }
            val thermal = cleanVitals.thermalStatus ?: 0
            val headroom = cleanVitals.thermalHeadroom10s ?: 0f
            if (thermal >= 2 || headroom >= THERMAL_HEADROOM_WARN) {
                addAnomalyLocked(
                    nowMs = nowMs,
                    code = "THERMAL_THROTTLE",
                    severity = if (thermal >= 4) AnomalySeverity.ERROR else AnomalySeverity.WARN,
                    subject = "thermal",
                    detail = "status=$thermal(${cleanVitals.thermalStatusName ?: "?"}) headroom10s=${cleanVitals.thermalHeadroom10s ?: -1f} battC=${cleanVitals.batteryTempC ?: -1f}",
                )
            }
            return record
        }
    }

    fun hasAnyRecords(): Boolean = synchronized(lock) {
        sessionMeta != null ||
            startupSpans.isNotEmpty() ||
            uiActions.isNotEmpty() ||
            cameraSwitches.isNotEmpty() ||
            focusCycles.isNotEmpty() ||
            shots.isNotEmpty() ||
            perfWindows.isNotEmpty() ||
            anomalies.isNotEmpty() ||
            previousCrashLines.isNotEmpty()
    }

    /**
     * Renders a machine-parseable NDJSON/JSONL Flight Recorder section for AI analysis.
     * Returns "" when no data was recorded so Release / idle exports remain byte-identical.
     */
    fun formatExportSection(
        latestVitals: SystemVitalsSnapshot? = null,
        maxBytes: Int = MAX_EXPORT_BYTES,
    ): String {
        if (latestVitals != null) {
            flushPerfWindow(latestVitals, resetInterFrameBaselines = false, minFramesToEmit = 1)
        }
        val lines = buildNdjsonLines()
        if (lines.isEmpty()) return ""

        val sb = StringBuilder(minOf(maxBytes, 32 * 1024))
        sb.appendLine(SECTION_BEGIN)
        var bytesUsed = SECTION_BEGIN.length + SECTION_END.length + 4
        var omitted = 0
        for (line in lines) {
            val lineBytes = line.toByteArray(Charsets.UTF_8).size + 1
            if (bytesUsed + lineBytes + 128 > maxBytes) {
                omitted++
                continue
            }
            sb.appendLine(line)
            bytesUsed += lineBytes
        }
        if (omitted > 0) {
            val truncLine = GSON.toJson(
                linkedMapOf(
                    "type" to "export_truncated",
                    "omittedLines" to omitted,
                    "maxBytes" to maxBytes,
                ),
            )
            sb.appendLine(truncLine)
        }
        sb.appendLine(SECTION_END)
        return sb.toString()
    }

    fun clearForTests() {
        synchronized(lock) {
            sessionMeta = null
            previousCrashLines = emptyList()
            previousCrashDroppedLines = 0
            startupSpans.clear()
            uiActions.clear()
            cameraSwitches.clear()
            focusCycles.clear()
            shots.clear()
            perfWindows.clear()
            anomalies.clear()
            activeCameraId = null
            pendingCameraOpen = null
            pendingFocus = null
            pendingUnboundShot = null
            pendingShotsById.clear()
            terminalShotIds.clear()
            lifecyclePaused = false
            lastRawCamHalCameraId = null
            glIntervals.reset()
            glDraws.reset()
            camHalIntervals.reset()
            perfWindowStartMs = elapsedMsClock()
            lastGlFrameNs = 0L
            lastCamHalFrameNs = 0L
            windowGlErrors = 0
            windowGlFrameCount = 0
            windowCamHalFrameCount = 0
            lastActionKey = null
        }
    }

    private fun buildNdjsonLines(): List<String> {
        val nowMs = elapsedMsClock()
        val metaSnap: SessionMeta?
        val startupSnap: List<StartupSpan>
        val actionsSnap: List<UiActionEvent>
        val switchesSnap: List<CameraSwitchEvent>
        val focusSnap: List<FocusCycleEvent>
        val shotsSnap: List<ShotWaterfallRecord>
        val perfSnap: List<PerfWindowRecord>
        val anomalySnap: List<AnomalyEvent>
        val prevCrashSnap: List<String>
        val prevCrashDroppedSnap: Int

        synchronized(lock) {
            if (!hasAnyRecords()) return emptyList()
            metaSnap = sessionMeta
            startupSnap = startupSpans.toList()
            actionsSnap = uiActions.toList()
            switchesSnap = cameraSwitches.toList()
            focusSnap = focusCycles.toList()
            shotsSnap = shots.toList()
            perfSnap = perfWindows.toList()
            anomalySnap = anomalies.toList()
            prevCrashSnap = previousCrashLines
            prevCrashDroppedSnap = previousCrashDroppedLines
        }

        val out = ArrayList<String>(
            2 + startupSnap.size + actionsSnap.size + switchesSnap.size +
                focusSnap.size + shotsSnap.size + perfSnap.size + anomalySnap.size + prevCrashSnap.size,
        )

        // 1. Executive summary line first so AI immediately sees KPIs & anomalies.
        out.add(
            GSON.toJson(
                buildSummaryMap(
                    sessionDurationMs = (nowMs - sessionStartMs).coerceAtLeast(0L),
                    actions = actionsSnap,
                    switches = switchesSnap,
                    focus = focusSnap,
                    shots = shotsSnap,
                    perfWindows = perfSnap,
                    anomalies = anomalySnap,
                    hasPreviousCrash = prevCrashSnap.isNotEmpty(),
                ),
            ),
        )

        // 2. Session metadata
        metaSnap?.let { m ->
            out.add(
                GSON.toJson(
                    linkedMapOf<String, Any?>(
                        "type" to "session_meta",
                        "schemaVersion" to SCHEMA_VERSION,
                        "sessionId" to m.sessionId,
                        "appVersion" to m.appVersion,
                        "versionCode" to m.versionCode,
                        "buildType" to m.buildType,
                        "manufacturer" to m.deviceManufacturer,
                        "model" to m.deviceModel,
                        "socModel" to m.socModel,
                        "androidRelease" to m.androidRelease,
                        "sdkInt" to m.sdkInt,
                        "cpuCores" to m.cpuCores,
                        "totalMemMb" to m.totalMemMb,
                        "hasBundledDepthModel" to m.hasBundledDepthModel,
                        "processStartElapsedMs" to m.processStartElapsedMs,
                    ),
                ),
            )
        }

        // 3. Startup spans
        for (s in startupSnap) {
            out.add(
                GSON.toJson(
                    linkedMapOf<String, Any?>(
                        "type" to "startup_span",
                        "stage" to s.stage,
                        "sinceStartMs" to s.sinceProcessStartMs,
                        "durationMs" to s.durationMs,
                        "detail" to s.detail,
                    ),
                ),
            )
        }

        // 4. Anomalies prioritized near top so AI never misses failures even if truncated.
        for (a in anomalySnap) {
            out.add(
                GSON.toJson(
                    linkedMapOf<String, Any?>(
                        "type" to "anomaly",
                        "tRelMs" to a.tRelMs,
                        "code" to a.code,
                        "severity" to a.severity.name,
                        "subject" to a.subject,
                        "detail" to a.detail,
                    ),
                ),
            )
        }

        // 5. Shot waterfalls (highest value per-photo diagnostics)
        for (sh in shotsSnap) {
            out.add(GSON.toJson(shotToMap(sh)))
        }

        // 6. Camera switches & focus convergence cycles
        for (sw in switchesSnap) {
            out.add(
                GSON.toJson(
                    linkedMapOf<String, Any?>(
                        "type" to "camera_switch",
                        "tRelMs" to sw.tRelMs,
                        "fromCam" to sw.fromCameraId,
                        "toCam" to sw.toCameraId,
                        "openCam" to sw.openCameraId,
                        "trigger" to sw.trigger,
                        "latencyMs" to sw.latencyToFirstFrameMs,
                        "ok" to sw.succeeded,
                    ),
                ),
            )
        }
        for (fc in focusSnap) {
            out.add(
                GSON.toJson(
                    linkedMapOf<String, Any?>(
                        "type" to "focus_cycle",
                        "tRelMs" to fc.tRelMs,
                        "cam" to fc.cameraId,
                        "nx" to fc.normX,
                        "ny" to fc.normY,
                        "latencyMs" to fc.latencyMs,
                        "outcome" to fc.outcome,
                        "focusDiopters" to fc.focusDistanceDiopters,
                    ),
                ),
            )
        }

        // 7. Perf windows
        for (pw in perfSnap) {
            out.add(
                GSON.toJson(
                    linkedMapOf<String, Any?>(
                        "type" to "perf_window",
                        "tStartRelMs" to pw.tStartRelMs,
                        "tEndRelMs" to pw.tEndRelMs,
                        "durationMs" to pw.durationMs,
                        "cam" to pw.activeCameraId,
                        "glFrames" to pw.glFrames,
                        "glFps" to pw.glFps,
                        "glP50Ms" to pw.glIntervalP50Ms,
                        "glP95Ms" to pw.glIntervalP95Ms,
                        "glP99Ms" to pw.glIntervalP99Ms,
                        "glMaxMs" to pw.glIntervalMaxMs,
                        "glDrawP50Ms" to pw.glDrawP50Ms,
                        "glDrawP95Ms" to pw.glDrawP95Ms,
                        "glDrawMaxMs" to pw.glDrawMaxMs,
                        "glJank33" to pw.glJank33Count,
                        "glJank50" to pw.glJank50Count,
                        "glErrs" to pw.glErrors,
                        "halFrames" to pw.camHalFrames,
                        "halFps" to pw.camHalFps,
                        "halP95Ms" to pw.camHalIntervalP95Ms,
                        "halMaxMs" to pw.camHalIntervalMaxMs,
                        "thermal" to pw.vitals.thermalStatus,
                        "thermalName" to pw.vitals.thermalStatusName,
                        "headroom10s" to pw.vitals.thermalHeadroom10s,
                        "battC" to pw.vitals.batteryTempC,
                        "javaHeapMb" to pw.vitals.javaHeapUsedMb,
                        "javaMaxMb" to pw.vitals.javaHeapMaxMb,
                        "nativeHeapMb" to pw.vitals.nativeHeapMb,
                    ),
                ),
            )
        }

        // 8. UI interaction breadcrumbs
        for (ua in actionsSnap) {
            out.add(
                GSON.toJson(
                    linkedMapOf<String, Any?>(
                        "type" to "ui_action",
                        "tRelMs" to ua.tRelMs,
                        "action" to ua.action,
                        "mode" to ua.mode,
                        "cam" to ua.cameraId,
                        "from" to ua.fromValue,
                        "to" to ua.toValue,
                        "detail" to ua.detail,
                        "count" to ua.coalescedCount,
                    ),
                ),
            )
        }

        // 9. Previous uncaught-crash blackbox (if recovered on startup)
        if (prevCrashSnap.isNotEmpty() || prevCrashDroppedSnap > 0) {
            out.add(
                GSON.toJson(
                    linkedMapOf(
                        "type" to "previous_crash_recovered",
                        "lineCount" to prevCrashSnap.size,
                        "droppedInvalidLines" to prevCrashDroppedSnap,
                    ),
                ),
            )
            for (crashLine in prevCrashSnap) {
                out.add(
                    GSON.toJson(
                        linkedMapOf(
                            "type" to "previous_crash_line",
                            "raw" to crashLine,
                        ),
                    ),
                )
            }
        }

        return out
    }

    private fun buildSummaryMap(
        sessionDurationMs: Long,
        actions: List<UiActionEvent>,
        switches: List<CameraSwitchEvent>,
        focus: List<FocusCycleEvent>,
        shots: List<ShotWaterfallRecord>,
        perfWindows: List<PerfWindowRecord>,
        anomalies: List<AnomalyEvent>,
        hasPreviousCrash: Boolean,
    ): Map<String, Any?> {
        val okShots = shots.filter { it.outcome == "OK" }
        val shotTotals = okShots.map { it.tTotalMs.toFloat() }.toFloatArray()
        val shotTotalStats = computePercentiles(shotTotals, shotTotals.size)
        val shotBakeTimes = okShots.mapNotNull { it.tBakeMs?.toFloat() }.toFloatArray()
        val shotBakeStats = computePercentiles(shotBakeTimes, shotBakeTimes.size)
        val avgGlFps = perfWindows.mapNotNull { it.glFps }.takeIf { it.isNotEmpty() }?.average()?.toFloat()
        val worstGlP95 = perfWindows.mapNotNull { it.glIntervalP95Ms }.maxOrNull()
        val totalJank33 = perfWindows.sumOf { it.glJank33Count }
        val totalJank50 = perfWindows.sumOf { it.glJank50Count }
        val peakThermal = perfWindows.mapNotNull { it.vitals.thermalStatus }.maxOrNull()
        val peakNativeMb = perfWindows.mapNotNull { it.vitals.nativeHeapMb }.maxOrNull()
        val anomalyCounts = LinkedHashMap<String, Int>()
        for (a in anomalies) {
            anomalyCounts[a.code] = (anomalyCounts[a.code] ?: 0) + 1
        }
        return linkedMapOf(
            "type" to "summary",
            "schemaVersion" to SCHEMA_VERSION,
            "sessionDurationMs" to sessionDurationMs,
            "uiActionCount" to actions.size,
            "cameraSwitchCount" to switches.size,
            "focusCycleCount" to focus.size,
            "shotsTotal" to shots.size,
            "shotsOk" to okShots.size,
            "shotsFailed" to (shots.size - okShots.size),
            "shotsTimedOut" to shots.count { it.outcome.startsWith("TIMEOUT") },
            "shotTotalP50Ms" to shotTotalStats?.p50Ms,
            "shotTotalP95Ms" to shotTotalStats?.p95Ms,
            "shotTotalMaxMs" to shotTotalStats?.maxMs,
            "shotBakeP95Ms" to shotBakeStats?.p95Ms,
            "perfWindowCount" to perfWindows.size,
            "avgGlFps" to round2(avgGlFps),
            "worstGlP95Ms" to round2(worstGlP95),
            "totalGlJank33" to totalJank33,
            "totalGlJank50" to totalJank50,
            "peakThermalStatus" to peakThermal,
            "peakNativeHeapMb" to round2(peakNativeMb),
            "anomalyCount" to anomalies.size,
            "anomalyCounts" to anomalyCounts,
            "hasPreviousCrash" to hasPreviousCrash,
        )
    }

    private fun shotToMap(sh: ShotWaterfallRecord): Map<String, Any?> {
        val driftMap = sh.hardwareDrift?.let { d ->
            linkedMapOf<String, Any?>(
                "openCam" to d.openCameraId,
                "physCam" to d.physicalCameraId,
                "aeMode" to d.aeMode,
                "reqIso" to d.reqIso,
                "actIso" to d.actIso,
                "isoRatio" to d.isoRatio,
                "reqShutterNs" to d.reqShutterNs,
                "actShutterNs" to d.actShutterNs,
                "shutterRatio" to d.shutterRatio,
                "shutterDriftMs" to d.shutterDriftMs,
                "minShutterFloorNs" to d.minShutterFloorNs,
                "exceededFloor" to d.exceededShutterFloor,
                "apertureAuto" to d.isApertureAuto,
                "reqAperture" to d.reqAperture,
                "actAperture" to d.actAperture,
                "apertureDelta" to d.apertureDelta,
                "apertureNoOp" to d.apertureNoOp,
                "reqEv" to d.reqEvSteps,
                "actEv" to d.actEvSteps,
                "afAuto" to d.isAutoFocus,
                "reqFocus" to d.reqFocusDist,
                "actFocus" to d.actFocusDist,
                "focusDelta" to d.focusDelta,
                "reqZoom" to d.reqZoom,
                "actZoom" to d.actZoom,
                "zoomDelta" to d.zoomDelta,
                "focalMm" to d.focalLengthMm,
                "afState" to d.afState,
                "aeState" to d.aeState,
                "awbState" to d.awbState,
                "flashState" to d.flashState,
            )
        }
        return linkedMapOf(
            "type" to "shot_waterfall",
            "shotId" to sh.shotId,
            "tTapRelMs" to sh.tTapRelMs,
            "mode" to sh.mode,
            "saveDng" to sh.saveDng,
            "lookId" to sh.activeLookId,
            "zoom" to sh.zoomRatio,
            "minShutterFloorNs" to sh.minShutterFloorNs,
            "isZsl" to sh.isZslHit,
            "frames" to sh.frameCount,
            "extraBurstFrames" to sh.extraBurstFrames,
            "tAcceptMs" to sh.tAcceptMs,
            "tHwStartMs" to sh.tHwStartMs,
            "tHwCompleteMs" to sh.tHwCompleteMs,
            "tDeliveredMs" to sh.tDeliveredMs,
            "tStagingMs" to sh.tStagingMs,
            "tDngPubMs" to sh.tDngPublishMs,
            "tDevMs" to sh.tDevelopMs,
            "tQualityMs" to sh.tQualityScoreMs,
            "tBakeMs" to sh.tBakeMs,
            "tJpgPubMs" to sh.tJpgPublishMs,
            "tFinalizeMs" to sh.tFinalizeMs,
            "tTotalMs" to sh.tTotalMs,
            "needsBake" to sh.needsBake,
            "w" to sh.outputWidth,
            "h" to sh.outputHeight,
            "jpgBytes" to sh.jpgBytes,
            "dngBytes" to sh.dngBytes,
            "outcome" to sh.outcome,
            "err" to sh.errorClass,
            "thermalBefore" to sh.thermalBefore,
            "thermalAfter" to sh.thermalAfter,
            "nativeMbBefore" to sh.nativeHeapBeforeMb,
            "nativeMbAfter" to sh.nativeHeapAfterMb,
            "javaMbBefore" to sh.javaHeapBeforeMb,
            "javaMbAfter" to sh.javaHeapAfterMb,
            "timedOutStage" to sh.timedOutStage,
            "drift" to driftMap,
        )
    }

    private fun emitHardwareDriftAnomaliesLocked(nowMs: Long, shotId: Long, audit: HardwareDriftAudit) {
        if (audit.exceededShutterFloor) {
            addAnomalyLocked(
                nowMs = nowMs,
                code = "SHUTTER_FLOOR_BREACH",
                severity = AnomalySeverity.WARN,
                subject = "shot:$shotId",
                detail = "act=${audit.actShutterNs}ns > floor=${audit.minShutterFloorNs}ns (req=${audit.reqShutterNs}ns)",
            )
        }
        val ratio = audit.shutterRatio
        // Camera2 HAL honors SENSOR_EXPOSURE_TIME only under CONTROL_AE_MODE_OFF (0);
        // under Auto AE (aeMode != 0) the builder carries stale default exposure time ignored by HAL.
        if (audit.aeMode == AE_MODE_OFF && ratio != null && abs(ratio - 1f) > SHUTTER_DRIFT_TOLERANCE_RATIO) {
            addAnomalyLocked(
                nowMs = nowMs,
                code = "SHUTTER_DRIFT",
                severity = AnomalySeverity.WARN,
                subject = "shot:$shotId",
                detail = "aeMode=0 req=${audit.reqShutterNs}ns act=${audit.actShutterNs}ns ratio=$ratio driftMs=${audit.shutterDriftMs}",
            )
        }
        if (audit.apertureNoOp) {
            addAnomalyLocked(
                nowMs = nowMs,
                code = "APERTURE_NOOP",
                severity = AnomalySeverity.WARN,
                subject = "shot:$shotId",
                detail = "reqF=${audit.reqAperture} actF=${audit.actAperture} delta=${audit.apertureDelta} cam=${audit.openCameraId}",
            )
        }
    }

    private fun addAnomalyLocked(
        nowMs: Long,
        code: String,
        severity: AnomalySeverity,
        subject: String,
        detail: String,
    ) {
        appendBounded(
            anomalies,
            AnomalyEvent(
                tRelMs = (nowMs - sessionStartMs).coerceAtLeast(0L),
                code = sanitizeSingleLine(code, 40),
                severity = severity,
                subject = sanitizeSingleLine(subject, 48),
                detail = sanitizeSingleLine(detail, 180),
            ),
            MAX_ANOMALIES,
        )
    }

    private fun trimPendingShotsLocked() {
        while (pendingShotsById.size > MAX_INFLIGHT_SHOTS) {
            val eldest = pendingShotsById.keys.firstOrNull() ?: break
            pendingShotsById.remove(eldest)
        }
    }

    private fun <T> appendBounded(queue: ArrayDeque<T>, item: T, maxSize: Int) {
        while (queue.size >= maxSize) {
            queue.removeFirst()
        }
        queue.addLast(item)
    }

    /** In-place replaces a previously emitted timeout snapshot (by reference identity) or appends. */
    private fun upsertTraceRecordLocked(trace: MutableShotTrace, record: ShotWaterfallRecord) {
        val existing = trace.emittedRecord
        if (existing != null) {
            val idx = shots.indexOfFirst { it === existing }
            if (idx >= 0) {
                shots.removeAt(idx)
                shots.add(idx, record)
                trace.emittedRecord = record
                return
            }
        }
        appendBounded(shots, record, MAX_SHOTS)
        trace.emittedRecord = record
    }

    private fun markTerminalShotLocked(shotId: Long) {
        if (shotId <= 0L || shotId in terminalShotIds) return
        while (terminalShotIds.size >= MAX_TERMINAL_SHOT_IDS) {
            val eldest = terminalShotIds.iterator().next()
            terminalShotIds.remove(eldest)
        }
        terminalShotIds.add(shotId)
    }

    private fun resetWindowAccumulatorsLocked() {
        glIntervals.reset()
        glDraws.reset()
        camHalIntervals.reset()
        windowGlFrameCount = 0
        windowCamHalFrameCount = 0
        windowGlErrors = 0
        lastGlFrameNs = 0L
        lastCamHalFrameNs = 0L
    }

    private data class PendingCameraOpen(
        val startedAtMs: Long,
        val fromCameraId: String?,
        val toCameraId: String,
        val openCameraId: String,
        val trigger: String,
    )

    private data class PendingFocus(
        val startedAtMs: Long,
        val cameraId: String?,
        val normX: Float?,
        val normY: Float?,
    )

    private data class MutableShotTrace(
        var shotId: Long,
        val tapAtMs: Long,
        val tTapRelMs: Long,
        val mode: String,
        val saveDng: Boolean,
        val activeLookId: String?,
        val zoomRatio: Float?,
        val minShutterFloorNs: Long,
        val vitalsBefore: SystemVitalsSnapshot,
        var tAcceptMs: Long? = null,
        var tHwStartMs: Long? = null,
        var tHwCompleteMs: Long? = null,
        var tDeliveredMs: Long? = null,
        var isZslHit: Boolean? = null,
        var frameCount: Int = 0,
        var hardwareDrift: HardwareDriftAudit? = null,
        var timedOutStage: String? = null,
        var emittedRecord: ShotWaterfallRecord? = null,
        var terminalRecorded: Boolean = false,
    )

    private class PrimitiveTimingAccumulator(capacity: Int) {
        private val samples = FloatArray(capacity)
        private var writeIndex = 0
        private var count = 0

        fun add(valueMs: Float) {
            if (!valueMs.isFinite() || valueMs < 0f) return
            samples[writeIndex] = valueMs
            writeIndex = (writeIndex + 1) % samples.size
            if (count < samples.size) count++
        }

        fun reset() {
            writeIndex = 0
            count = 0
        }

        fun summarizeAndReset(): TimingSummary? {
            if (count == 0) return null
            val summary = computePercentiles(samples, count)
            reset()
            return summary
        }
    }

    companion object {
        const val SECTION_BEGIN: String = "=== KAMERA_FLIGHT_RECORDER_V1_BEGIN ==="
        const val SECTION_END: String = "=== KAMERA_FLIGHT_RECORDER_V1_END ==="

        const val DEFAULT_PERF_WINDOW_MS: Long = 5_000L
        const val SLIDER_COALESCE_WINDOW_MS: Long = 250L
        const val MAX_EXPORT_BYTES: Int = 320 * 1024

        private const val SAMPLE_CAPACITY: Int = 512
        private const val MAX_VALID_FRAME_INTERVAL_MS: Float = 5_000f
        private const val MAX_STARTUP_SPANS: Int = 64
        private const val MAX_UI_ACTIONS: Int = 256
        private const val MAX_CAMERA_SWITCHES: Int = 64
        private const val MAX_FOCUS_CYCLES: Int = 64
        private const val MAX_SHOTS: Int = 64
        private const val MAX_INFLIGHT_SHOTS: Int = 16
        private const val MAX_TERMINAL_SHOT_IDS: Int = 128
        private const val MAX_PERF_WINDOWS: Int = 120
        private const val MAX_ANOMALIES: Int = 128
        private const val MAX_PREVIOUS_CRASH_LINES: Int = 80
        private const val MAX_CRASH_LINE_CHARS: Int = 4096
        private const val MAX_FOCUS_PAIR_VALID_MS: Long = 5_000L
        private const val MIN_PLAUSIBLE_PREVIEW_INTERVAL_MS: Float = 5f

        private const val AE_MODE_OFF: Int = 0
        private const val JANK_33_MS: Float = 33.34f
        private const val JANK_50_MS: Float = 50.0f
        private const val JANK_P95_THRESHOLD_MS: Float = 40.0f
        private const val JANK_50_COUNT_THRESHOLD: Int = 3
        private const val JANK_P95_30FPS_THRESHOLD_MS: Float = 50.0f
        private const val JANK_50_30FPS_COUNT_THRESHOLD: Int = 5
        private const val LOW_HAL_FPS_THRESHOLD: Float = 20.0f
        private const val THERMAL_HEADROOM_WARN: Float = 0.85f
        private const val SLOW_LENS_SWITCH_MS: Long = 600L
        private const val SLOW_AF_MS: Long = 1_200L
        private const val SLOW_SHOT_TOTAL_MS: Long = 2_500L
        private const val SLOW_BAKE_MS: Long = 800L
        private const val SLOW_DISK_MS: Long = 1_000L
        private const val SHUTTER_FLOOR_TOLERANCE: Double = 1.05
        private const val SHUTTER_DRIFT_TOLERANCE_RATIO: Float = 0.15f
        private const val APERTURE_NOOP_EPSILON: Float = 0.05f

        private val GSON: Gson = GsonBuilder().disableHtmlEscaping().create()

        fun evaluateHardwareDrift(input: HardwareDriftInput): HardwareDriftAudit {
            val reqIso = input.reqIso?.takeIf { it > 0 }
            val actIso = input.actIso?.takeIf { it > 0 }
            val isoRatio = if (reqIso != null && actIso != null) round3(actIso.toFloat() / reqIso.toFloat()) else null

            val reqShutter = input.reqShutterNs?.takeIf { it > 0L }
            val actShutter = input.actShutterNs?.takeIf { it > 0L }
            val shutterRatio = if (reqShutter != null && actShutter != null) {
                round3((actShutter.toDouble() / reqShutter.toDouble()).toFloat())
            } else null
            val shutterDriftMs = if (reqShutter != null && actShutter != null) {
                round3(((actShutter - reqShutter).toDouble() / 1_000_000.0).toFloat())
            } else null

            val floorNs = input.minShutterFloorNs.coerceAtLeast(0L)
            val exceededFloor = floorNs > 0L && actShutter != null &&
                actShutter.toDouble() > floorNs.toDouble() * SHUTTER_FLOOR_TOLERANCE

            val reqAp = round3(input.reqAperture?.takeIf { it > 0f })
            val actAp = round3(input.actAperture?.takeIf { it > 0f })
            val apDelta = if (reqAp != null && actAp != null) round3(actAp - reqAp) else null
            val apNoOp = !input.isApertureAuto && apDelta != null && abs(apDelta) > APERTURE_NOOP_EPSILON

            val reqFocus = round3(input.reqFocusDist?.takeIf { it >= 0f })
            val actFocus = round3(input.actFocusDist?.takeIf { it >= 0f })
            val focusDelta = if (!input.isAutoFocus && reqFocus != null && actFocus != null) {
                round3(actFocus - reqFocus)
            } else null

            val reqZoom = round3(input.reqZoom?.takeIf { it > 0f })
            val actZoom = round3(input.actZoom?.takeIf { it > 0f })
            val zoomDelta = if (reqZoom != null && actZoom != null) round3(actZoom - reqZoom) else null

            return HardwareDriftAudit(
                openCameraId = input.openCameraId?.let { sanitizeSingleLine(it, 24).ifEmpty { null } },
                physicalCameraId = input.physicalCameraId?.let { sanitizeSingleLine(it, 24).ifEmpty { null } },
                aeMode = input.aeMode,
                reqIso = reqIso,
                actIso = actIso,
                isoRatio = isoRatio,
                reqShutterNs = reqShutter,
                actShutterNs = actShutter,
                shutterRatio = shutterRatio,
                shutterDriftMs = shutterDriftMs,
                minShutterFloorNs = floorNs,
                exceededShutterFloor = exceededFloor,
                isApertureAuto = input.isApertureAuto,
                reqAperture = reqAp,
                actAperture = actAp,
                apertureDelta = apDelta,
                apertureNoOp = apNoOp,
                reqEvSteps = input.reqEvSteps,
                actEvSteps = input.actEvSteps,
                isAutoFocus = input.isAutoFocus,
                reqFocusDist = reqFocus,
                actFocusDist = actFocus,
                focusDelta = focusDelta,
                reqZoom = reqZoom,
                actZoom = actZoom,
                zoomDelta = zoomDelta,
                focalLengthMm = round3(input.focalLengthMm?.takeIf { it > 0f }),
                afState = input.afState,
                aeState = input.aeState,
                awbState = input.awbState,
                flashState = input.flashState,
            )
        }

        fun computePercentiles(buffer: FloatArray, count: Int): TimingSummary? {
            if (count <= 0) return null
            val n = minOf(count, buffer.size)
            val sorted = FloatArray(n)
            var jank33 = 0
            var jank50 = 0
            for (i in 0 until n) {
                val v = buffer[i]
                sorted[i] = v
                if (v > JANK_33_MS) jank33++
                if (v > JANK_50_MS) jank50++
            }
            sorted.sort()
            fun pct(p: Double): Float {
                val idx = (ceil(p * n).toInt() - 1).coerceIn(0, n - 1)
                return round2(sorted[idx]) ?: 0f
            }
            return TimingSummary(
                count = n,
                p50Ms = pct(0.50),
                p95Ms = pct(0.95),
                p99Ms = pct(0.99),
                maxMs = round2(sorted[n - 1]) ?: 0f,
                jank33Count = jank33,
                jank50Count = jank50,
            )
        }

        fun round2(value: Float?): Float? {
            if (value == null || !value.isFinite()) return null
            return ((value.toDouble() * 100.0).roundToLong() / 100.0).toFloat()
        }

        fun round3(value: Float?): Float? {
            if (value == null || !value.isFinite()) return null
            return ((value.toDouble() * 1000.0).roundToLong() / 1000.0).toFloat()
        }

        fun sanitizeSingleLine(raw: String, maxChars: Int): String {
            if (raw.isEmpty() || maxChars <= 0) return ""
            val sb = StringBuilder(minOf(raw.length, maxChars))
            for (ch in raw) {
                if (Character.isISOControl(ch)) {
                    if (sb.isNotEmpty() && sb.last() != ' ') sb.append(' ')
                } else {
                    sb.append(ch)
                }
                if (sb.length >= maxChars) break
            }
            val cleaned = sb.toString().trim()
            return if (cleaned.isNotEmpty() && Character.isHighSurrogate(cleaned.last())) {
                cleaned.dropLast(1)
            } else {
                cleaned
            }
        }
    }
}
