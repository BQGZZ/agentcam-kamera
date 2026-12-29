package fam.agentcam.kamera.utils

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import fam.agentcam.kamera.utils.FlightRecorderModels.SystemVitalsSnapshot
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * Regression tests for cross-layer timing, duplicate hooks, lifecycle window reset and
 * crash-recovery integrity bugs found in audit of PR #76. Asserts corrected behavior.
 */
class FlightRecorderAuditRegressionTest {

    private val vitals = SystemVitalsSnapshot()

    private fun records(core: FlightRecorderCore, type: String): List<JsonObject> {
        val text = core.formatExportSection()
        if (text.isEmpty()) return emptyList()
        return text.lines()
            .filter { it.startsWith("{") && it.endsWith("}") }
            .map { JsonParser.parseString(it).asJsonObject }
            .filter { it["type"]?.asString == type }
    }

    private fun summary(core: FlightRecorderCore): JsonObject = records(core, "summary").first()

    private fun completeOk(core: FlightRecorderCore, shotId: Long, jpgBytes: Long = 1_000_000L, dngBytes: Long? = null) {
        core.onShotPipelineCompleted(
            shotId = shotId, outcome = "OK", extraBurstFrames = 0,
            tStagingMs = 50L, tDngPublishMs = dngBytes?.let { 60L }, tDevelopMs = null, tQualityScoreMs = 20L,
            tBakeMs = 30L, tJpgPublishMs = 40L, tFinalizeMs = 10L,
            needsBake = true, outputWidth = 4000, outputHeight = 3000,
            jpgBytes = jpgBytes, dngBytes = dngBytes, vitalsAfter = vitals, errorClass = null,
        )
    }

    @Test
    fun duplicateCaptureFailureHooksAreIdempotentAndNeverStealNextUnboundShot() {
        var now = 10_000L
        val core = FlightRecorderCore(elapsedMsClock = { now })

        core.onShutterTap("SNAP", false, null, 1f, 0L, vitals)
        now += 20L
        core.onCaptureAccepted(shotId = 101L)

        // Camera2 CaptureCallback.onCaptureFailed hook
        now += 50L
        core.onCaptureFailed(shotId = 101L, reason = "frame_12_reason_0_img_false", vitalsAfter = vitals)

        // Next shutter B pressed (pendingUnboundShot) before previous failure hook B arrives
        core.onShutterTap("PRO", true, "cc", 2f, 5_000_000L, vitals)

        // failPhotoCapture -> onPhotoCaptureFailed hook with same shotId 101
        now += 5L
        core.onCaptureFailed(shotId = 101L, reason = "controller_capture_failed", vitalsAfter = vitals)

        now += 30L
        core.onCaptureAccepted(shotId = 102L)
        now += 200L
        completeOk(core, shotId = 102L)

        val shots = records(core, "shot_waterfall")
        val for101 = shots.filter { it["shotId"].asLong == 101L }
        val for102 = shots.filter { it["shotId"].asLong == 102L }
        val failAnomalies = records(core, "anomaly").filter { it["code"].asString == "CAPTURE_FAILED" }
        val sum = summary(core)

        assertEquals(1, for101.size)
        assertEquals("frame_12_reason_0_img_false", for101.single()["err"].asString)
        assertEquals(1, failAnomalies.size)
        assertEquals(2, sum["shotsTotal"].asInt)
        assertEquals(1, sum["shotsFailed"].asInt)
        assertEquals(1, sum["shotsOk"].asInt)
        assertEquals(1, for102.size)
        assertEquals("PRO", for102.single()["mode"].asString)
        assertTrue(for102.single()["saveDng"].asBoolean)
    }

    @Test
    fun failureBeforeAcceptBindsUnboundOnceAndLaterDuplicateIgnored() {
        var now = 5_000L
        val core = FlightRecorderCore(elapsedMsClock = { now })
        core.onShutterTap("SNAP", true, null, 1f, 0L, vitals)
        now += 40L
        // Controller-side failure arrives before accept callback with positive shotId
        core.onCaptureFailed(shotId = 555L, reason = "hal_setup_failed", vitalsAfter = vitals)
        now += 10L
        core.onCaptureFailed(shotId = 555L, reason = "controller_capture_failed", vitalsAfter = vitals)

        val for555 = records(core, "shot_waterfall").filter { it["shotId"].asLong == 555L }
        assertEquals(1, for555.size)
        assertEquals("SNAP", for555.single()["mode"].asString)
        assertTrue(for555.single()["saveDng"].asBoolean)
        assertEquals(1, records(core, "anomaly").count { it["code"].asString == "CAPTURE_FAILED" })
    }

    @Test
    fun timeoutThenLateCompletionMergesIntoSingleRecordPreservingMetadata() {
        var now = 50_000L
        val core = FlightRecorderCore(elapsedMsClock = { now })

        core.onShutterTap("SNAP", true, "nc", 1f, 0L, vitals)
        now += 30L
        core.onCaptureAccepted(shotId = 201L)

        now += 8_000L
        core.onCaptureTimeout("COMPLETE", 8_000L, vitals)

        // Timeout snapshot visible while still pending
        val duringTimeout = records(core, "shot_waterfall").filter { it["shotId"].asLong == 201L }
        assertEquals(1, duringTimeout.size)
        assertEquals("TIMEOUT_COMPLETE", duringTimeout.single()["outcome"].asString)

        now += 2_500L
        completeOk(core, shotId = 201L, jpgBytes = 2_000_000L, dngBytes = 30_000_000L)

        val afterDone = records(core, "shot_waterfall").filter { it["shotId"].asLong == 201L }
        assertEquals("must merge into single waterfall entry, not append second orphan", 1, afterDone.size)
        val rec = afterDone.single()
        assertEquals("OK", rec["outcome"].asString)
        assertEquals("SNAP", rec["mode"].asString)
        assertTrue(rec["saveDng"].asBoolean)
        assertEquals("COMPLETE", rec["timedOutStage"].asString)
        assertEquals(10_530L, rec["tTotalMs"].asLong)

        val sum = summary(core)
        assertEquals(1, sum["shotsTotal"].asInt)
        assertEquals(1, sum["shotsOk"].asInt)
        assertEquals(0, sum["shotsFailed"].asInt)
        assertEquals(0, sum["shotsTimedOut"].asInt)
        assertEquals(10_530.0f, sum["shotTotalP50Ms"].asFloat, 0.1f)
        // Timeout anomaly is kept once to reflect that the watchdog did fire.
        assertEquals(1, records(core, "anomaly").count { it["code"].asString == "CAPTURE_TIMEOUT" })
        assertEquals(0, records(core, "anomaly").count { it["code"].asString == "CAPTURE_FAILED" })
    }

    @Test
    fun timeoutThenLateFailureMergesIntoSingleFailedRecord() {
        var now = 70_000L
        val core = FlightRecorderCore(elapsedMsClock = { now })
        core.onShutterTap("PRO", true, null, 1f, 0L, vitals)
        now += 20L
        core.onCaptureAccepted(shotId = 202L)
        now += 8_000L
        core.onCaptureTimeout("COMPLETE", 8_000L, vitals)
        now += 900L
        core.onCaptureFailed(shotId = 202L, reason = "late_hal_error", vitalsAfter = vitals)

        val for202 = records(core, "shot_waterfall").filter { it["shotId"].asLong == 202L }
        assertEquals(1, for202.size)
        assertEquals("FAILED", for202.single()["outcome"].asString)
        assertEquals("COMPLETE", for202.single()["timedOutStage"].asString)
        assertEquals("PRO", for202.single()["mode"].asString)
        assertEquals(8_920L, for202.single()["tTotalMs"].asLong)
        assertEquals(1, summary(core)["shotsFailed"].asInt)
        assertEquals(1, records(core, "anomaly").count { it["code"].asString == "CAPTURE_FAILED" })
        assertEquals(1, records(core, "anomaly").count { it["code"].asString == "CAPTURE_TIMEOUT" })
    }

    @Test
    fun repeatedTimeoutForSameTraceIsIdempotentAndUnresolvedTimeoutSurvives() {
        var now = 90_000L
        val core = FlightRecorderCore(elapsedMsClock = { now })
        core.onShutterTap("SNAP", false, null, 1f, 0L, vitals)
        now += 10L
        core.onCaptureAccepted(shotId = 203L)
        now += 8_000L
        core.onCaptureTimeout("COMPLETE", 8_000L, vitals)
        now += 5_000L
        core.onCaptureTimeout("COMPLETE", 8_000L, vitals) // repeated watchdog / duplicate call

        val for203 = records(core, "shot_waterfall").filter { it["shotId"].asLong == 203L }
        assertEquals(1, for203.size)
        assertEquals("TIMEOUT_COMPLETE", for203.single()["outcome"].asString)
        assertEquals(1, records(core, "anomaly").count { it["code"].asString == "CAPTURE_TIMEOUT" })
        assertEquals(1, summary(core)["shotsTimedOut"].asInt)
    }

    @Test
    fun acceptTimeoutThenLateAcceptAndCompletionMergesToRealShotId() {
        var now = 110_000L
        val core = FlightRecorderCore(elapsedMsClock = { now })
        core.onShutterTap("SNAP", false, null, 1f, 0L, vitals)
        now += 1_500L
        core.onCaptureTimeout("ACCEPT", 1_500L, vitals)
        now += 300L
        core.onCaptureAccepted(shotId = 204L)
        now += 1_200L
        completeOk(core, shotId = 204L)

        val shots = records(core, "shot_waterfall")
        assertEquals(1, shots.size)
        val rec = shots.single()
        assertEquals(204L, rec["shotId"].asLong)
        assertEquals("OK", rec["outcome"].asString)
        assertEquals("ACCEPT", rec["timedOutStage"].asString)
        assertEquals(1, summary(core)["shotsTotal"].asInt)
        assertEquals(1, summary(core)["shotsOk"].asInt)
    }

    @Test
    fun cancelledFocusTapClearedByLensOrModeSwitchAndStaleExpiryButNormalFocusKept() {
        // a) lens switch clears pending focus
        var now = 100_000L
        val core = FlightRecorderCore(elapsedMsClock = { now })
        core.onFocusTap("0", 0.4f, 0.6f)
        now += 500L
        core.onCameraOpenStarted("2", "2", "switch")
        now += 30_000L
        core.onFocusResult("FOCUSED_LOCKED", 2.5f)
        assertTrue(records(core, "focus_cycle").isEmpty())
        assertEquals(0, records(core, "anomaly").count { it["code"].asString == "AF_SLOW" })

        // b) UI mode_switch clears pending focus
        core.onFocusTap("2", 0.5f, 0.5f)
        now += 200L
        core.recordUiAction("mode_switch", "PRO", "2", "SNAP", "PRO")
        now += 2_000L
        core.onFocusResult("FOCUSED_LOCKED", 2.5f)
        assertTrue(records(core, "focus_cycle").isEmpty())

        // c) stale focus tap (>5s) without terminal callback is dropped on late AF result
        core.onFocusTap("2", 0.5f, 0.5f)
        now += 6_000L
        core.onFocusResult("FOCUSED_LOCKED", 2.5f)
        assertTrue(records(core, "focus_cycle").isEmpty())

        // d) normal point-focus within valid window is preserved
        core.onFocusTap("2", 0.3f, 0.7f)
        now += 800L
        core.onFocusResult("FOCUSED_LOCKED", 3.2f)
        val cycles = records(core, "focus_cycle")
        assertEquals(1, cycles.size)
        assertEquals(800L, cycles.single()["latencyMs"].asLong)
        assertEquals(3.2f, cycles.single()["focusDiopters"].asFloat, 0.01f)
    }

    @Test
    fun perfPauseResumeExcludesBackgroundTimeAndNeverFalseHalDropEvenWithLateBgFlush() {
        var nowMs = 1_000L
        val core = FlightRecorderCore(elapsedMsClock = { nowMs }, perfWindowIntervalMs = 5_000L)
        var ns = 1_000_000_000L

        repeat(60) {
            ns += 33_333_333L
            nowMs += 33L
            core.recordGlFrame(ns, 5_000_000L)
            core.recordCamHalFrame(ns, "0")
        }
        core.onPerfPause()
        // Simulate queued background flush arriving AFTER pause reset
        assertEquals(null, core.flushPerfWindow(vitals, resetInterFrameBaselines = false, minFramesToEmit = 1))

        nowMs += 30_000L
        var firstTriggered = false
        repeat(30) { i ->
            nowMs += 33L
            ns += 33_333_333L
            core.recordGlFrame(ns, 4_000_000L)
            val trig = core.recordCamHalFrame(ns, "0")
            if (i == 0 && trig) firstTriggered = true
        }
        val window = core.flushPerfWindow(vitals, resetInterFrameBaselines = false, minFramesToEmit = 1)
        assertNotNull(window)
        assertFalse("first resumed frame must not trigger immediate 5s flush", firstTriggered)
        assertTrue("window duration must be active ~1s, not include 30s pause, got ${window!!.durationMs}", window.durationMs in 900L..2_000L)
        assertTrue("glFps should be ~30, got ${window.glFps}", (window.glFps ?: 0f) in 25f..35f)
        assertTrue("halFps should be ~30, got ${window.camHalFps}", (window.camHalFps ?: 0f) in 25f..35f)
        assertEquals(0, records(core, "anomaly").count { it["code"].asString == "CAMERA_HAL_DROP" })
    }

    @Test
    fun halAccumulatorFiltersBurstyNonPreviewIntervalsAndOutOfOrderTimestamps() {
        var now = 1_000L
        val core = FlightRecorderCore(elapsedMsClock = { now })
        var baseNs = 1_000_000_000L
        core.recordCamHalFrame(baseNs, "0")
        repeat(30) {
            baseNs += 33_333_333L
            core.recordCamHalFrame(baseNs, "0")
            // Inject 2 bursty non-preview trigger results 1ms after each preview frame (no baseline advance)
            core.recordCamHalFrame(baseNs + 1_000_000L, "0")
            core.recordCamHalFrame(baseNs + 2_000_000L, "0")
        }
        // Out-of-order timestamp must not move baseline backwards
        core.recordCamHalFrame(baseNs - 10_000_000L, "0")
        baseNs += 33_333_333L
        core.recordCamHalFrame(baseNs, "0")

        val w = core.flushPerfWindow(vitals, resetInterFrameBaselines = false, minFramesToEmit = 1)!!
        assertEquals(33.33f, w.camHalIntervalP95Ms!!, 0.2f)
        assertEquals(32, w.camHalFrames) // 1 initial + 30 loop preview frames + 1 final preview frame; 62 burst callbacks excluded
    }

    @Test
    fun previousCrashDumpNeverEmitsTruncatedJsonAndReportsDroppedCount() {
        var now = 1_000L
        val core = FlightRecorderCore(elapsedMsClock = { now })
        core.recordUiAction("seed")
        val validLongJson = "{\"type\":\"shot_waterfall\",\"pad\":\"" + "x".repeat(1_500) + "\"}"
        val validHugeJson = "{\"type\":\"shot_waterfall\",\"pad\":\"" + "y".repeat(5_000) + "\"}"
        val brokenJson = "{\"type\":\"anomaly\",\"unclosed\":"

        core.attachPreviousCrashDump(listOf(validLongJson, validHugeJson, brokenJson, "not json at all"))
        val exported = core.formatExportSection()
        val objs = exported.lines().filter { it.startsWith("{") }.map { JsonParser.parseString(it).asJsonObject }
        val recoveredMeta = objs.first { it["type"].asString == "previous_crash_recovered" }
        assertEquals(1, recoveredMeta["lineCount"].asInt)
        assertEquals(3, recoveredMeta["droppedInvalidLines"].asInt)
        val lines = objs.filter { it["type"].asString == "previous_crash_line" }
        assertEquals(1, lines.size)
        val raw = lines.single()["raw"].asString
        assertEquals(validLongJson, raw)
        assertTrue(JsonParser.parseString(raw).isJsonObject)
        assertFalse(exported.contains("\"unclosed\""))
    }

    @Test
    fun duplicateCompletionCallbacksAreIdempotent() {
        var now = 1_000L
        val core = FlightRecorderCore(elapsedMsClock = { now })
        core.onShutterTap("SNAP", false, null, 1f, 0L, vitals)
        now += 20L
        core.onCaptureAccepted(shotId = 301L)
        now += 300L
        completeOk(core, 301L)
        now += 10L
        completeOk(core, 301L)
        assertEquals(1, records(core, "shot_waterfall").size)
        assertEquals(1, summary(core)["shotsTotal"].asInt)
    }

    @Test
    fun concurrentStressWithTimeoutsFailuresAndPausesProducesValidBoundedNdjson() {
        val core = FlightRecorderCore(elapsedMsClock = { System.currentTimeMillis() })
        val pool = Executors.newFixedThreadPool(8)
        val start = CountDownLatch(1)
        val errors = ConcurrentLinkedQueue<Throwable>()
        val tasks = (1..8).map { worker ->
            pool.submit {
                try {
                    start.await()
                    for (i in 0 until 1_500) {
                        val id = worker * 100_000L + i + 1_000L
                        when (worker % 4) {
                            0 -> {
                                core.recordGlFrame(System.nanoTime(), 4_000_000L)
                                core.recordCamHalFrame(System.nanoTime(), "0")
                            }
                            1 -> {
                                core.onShutterTap("PRO", true, "cc", 1f, 0L, vitals)
                                core.onCaptureAccepted(id)
                                core.onCaptureTimeout("COMPLETE", 8_000L, vitals)
                                completeOk(core, id)
                                core.onCaptureFailed(id, "late_dup", vitals)
                            }
                            2 -> {
                                if (i % 20 == 0) core.onPerfPause()
                                core.recordUiAction("manual_iso", "PRO", "0", toValue = i.toString(), coalesceWindowMs = 250L)
                                core.onFocusTap("0", 0.5f, 0.5f)
                                core.onFocusResult("FOCUSED_LOCKED", 3f)
                            }
                            3 -> core.formatExportSection()
                        }
                    }
                } catch (t: Throwable) {
                    errors.add(t)
                }
            }
        }
        start.countDown()
        tasks.forEach { it.get(20, TimeUnit.SECONDS) }
        pool.shutdownNow()
        if (errors.isNotEmpty()) fail("concurrency errors: $errors")
        val text = core.formatExportSection()
        val lines = text.lines().filter { it.startsWith("{") && it.endsWith("}") }
        lines.forEach { JsonParser.parseString(it).asJsonObject }
        assertTrue(text.toByteArray(Charsets.UTF_8).size <= FlightRecorderCore.MAX_EXPORT_BYTES + 256)
    }
}
