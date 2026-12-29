package fam.agentcam.kamera.utils

import com.google.gson.JsonParser
import fam.agentcam.kamera.utils.FlightRecorderModels.HardwareDriftInput
import fam.agentcam.kamera.utils.FlightRecorderModels.SessionMeta
import fam.agentcam.kamera.utils.FlightRecorderModels.SystemVitalsSnapshot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FlightRecorderCoreTest {

    private fun parseNdjsonRecords(exportText: String): List<com.google.gson.JsonObject> {
        val lines = exportText.lines()
        assertEquals(FlightRecorderCore.SECTION_BEGIN, lines.first())
        val endIdx = lines.indexOf(FlightRecorderCore.SECTION_END)
        assertTrue("Missing SECTION_END delimiter", endIdx > 0)
        return lines.subList(1, endIdx)
            .filter { it.isNotBlank() }
            .map { line ->
                assertFalse("Export must never emit NaN: $line", line.contains("NaN"))
                assertFalse("Export must never emit Infinity: $line", line.contains("Infinity"))
                JsonParser.parseString(line).asJsonObject
            }
    }

    @Test
    fun emptyCoreExportsEmptyString() {
        val core = FlightRecorderCore(elapsedMsClock = { 1_000L })
        assertFalse(core.hasAnyRecords())
        assertEquals("", core.formatExportSection())
    }

    @Test
    fun percentilesAndJankCountingAreExact() {
        // 100 samples: 95 frames at 16.6ms, 3 frames at 38.0ms (>33.34), 2 frames at 55.0ms (>50.0)
        val buf = FloatArray(100) { idx ->
            when {
                idx < 95 -> 16.6f
                idx < 98 -> 38.0f
                else -> 55.0f
            }
        }
        val summary = FlightRecorderCore.computePercentiles(buf, 100)
        assertNotNull(summary)
        assertEquals(100, summary!!.count)
        assertEquals(16.6f, summary.p50Ms, 0.01f)
        assertEquals(16.6f, summary.p95Ms, 0.01f)
        assertEquals(55.0f, summary.p99Ms, 0.01f)
        assertEquals(55.0f, summary.maxMs, 0.01f)
        assertEquals(5, summary.jank33Count)
        assertEquals(2, summary.jank50Count)
    }

    @Test
    fun sliderActionsCoalesceWithinWindowAndSeparateOutside() {
        var now = 10_000L
        val core = FlightRecorderCore(elapsedMsClock = { now })

        core.recordUiAction("mf_slider", mode = "PRO", cameraId = "2", fromValue = "1.0", toValue = "2.0", coalesceWindowMs = 250L)
        now += 80L
        core.recordUiAction("mf_slider", mode = "PRO", cameraId = "2", fromValue = "2.0", toValue = "3.5", coalesceWindowMs = 250L)
        now += 100L
        core.recordUiAction("mf_slider", mode = "PRO", cameraId = "2", fromValue = "3.5", toValue = "5.0", coalesceWindowMs = 250L)
        // Beyond 250ms window -> new event
        now += 400L
        core.recordUiAction("mf_slider", mode = "PRO", cameraId = "2", fromValue = "5.0", toValue = "6.0", coalesceWindowMs = 250L)

        val records = parseNdjsonRecords(core.formatExportSection())
        val uiEvents = records.filter { it["type"].asString == "ui_action" }
        assertEquals(2, uiEvents.size)
        assertEquals("1.0", uiEvents[0]["from"].asString)
        assertEquals("5.0", uiEvents[0]["to"].asString)
        assertEquals(3, uiEvents[0]["count"].asInt)
        assertEquals("5.0", uiEvents[1]["from"].asString)
        assertEquals("6.0", uiEvents[1]["to"].asString)
        assertEquals(1, uiEvents[1]["count"].asInt)
    }

    @Test
    fun hardwareDriftDetectsApertureNoOpShutterFloorBreachAndShutterDrift() {
        val audit = FlightRecorderCore.evaluateHardwareDrift(
            HardwareDriftInput(
                openCameraId = "0",
                physicalCameraId = "0",
                aeMode = 0,
                reqIso = 400,
                actIso = 400,
                reqShutterNs = 10_000_000L, // 10ms requested
                actShutterNs = 25_000_000L, // 25ms actual -> 2.5x drift & > 16.6ms floor
                minShutterFloorNs = 16_666_666L,
                isApertureAuto = false,
                reqAperture = 4.0f,
                actAperture = 1.59f, // fixed aperture -> no-op!
                reqEvSteps = 0,
                actEvSteps = 0,
                isAutoFocus = false,
                reqFocusDist = 5.0f,
                actFocusDist = 4.8f,
                reqZoom = 1.0f,
                actZoom = 1.0f,
                focalLengthMm = 6.23f,
                afState = 4,
                aeState = 2,
                awbState = 2,
                flashState = 2,
            ),
        )
        assertTrue(audit.exceededShutterFloor)
        assertTrue(audit.apertureNoOp)
        assertEquals(2.5f, audit.shutterRatio!!, 0.001f)
        assertEquals(15.0f, audit.shutterDriftMs!!, 0.001f)
        assertEquals(-2.41f, audit.apertureDelta!!, 0.01f)
        assertEquals(-0.2f, audit.focusDelta!!, 0.01f)
    }

    @Test
    fun autoApertureDoesNotFalseAlarmApertureNoOp() {
        val audit = FlightRecorderCore.evaluateHardwareDrift(
            HardwareDriftInput(
                openCameraId = "0",
                physicalCameraId = "0",
                aeMode = 1,
                reqIso = null,
                actIso = 125,
                reqShutterNs = null,
                actShutterNs = 8_000_000L,
                minShutterFloorNs = 16_666_666L,
                isApertureAuto = true,
                reqAperture = 2.8f,
                actAperture = 1.59f,
                reqEvSteps = 0,
                actEvSteps = 0,
                isAutoFocus = true,
                reqFocusDist = 0f,
                actFocusDist = 1.2f,
                reqZoom = 1.0f,
                actZoom = 1.0f,
                focalLengthMm = 6.23f,
                afState = 4,
                aeState = 2,
                awbState = 2,
                flashState = 2,
            ),
        )
        assertFalse(audit.apertureNoOp)
        assertFalse(audit.exceededShutterFloor)
        assertNull(audit.focusDelta)
    }

    @Test
    fun fullShotWaterfallCapturesPhasesDriftVitalsAndAnomalies() {
        var now = 5_000L
        val core = FlightRecorderCore(elapsedMsClock = { now })
        core.setSessionMeta(
            SessionMeta(
                sessionId = "ab12cd34",
                appVersion = "0.2.3-alpha",
                versionCode = 5,
                buildType = "debug",
                deviceManufacturer = "nubia",
                deviceModel = "NX733J",
                socModel = "SM8750",
                androidRelease = "15",
                sdkInt = 35,
                cpuCores = 8,
                totalMemMb = 16384L,
                hasBundledDepthModel = true,
                processStartElapsedMs = 4_000L,
            ),
        )

        core.onShutterTap(
            mode = "PRO",
            saveDng = true,
            activeLookId = "nc",
            zoomRatio = 1.0f,
            minShutterFloorNs = 16_666_666L,
            vitalsBefore = SystemVitalsSnapshot(thermalStatus = 1, nativeHeapMb = 120.5f, javaHeapUsedMb = 64.2f),
        )
        now += 15L
        core.onCaptureAccepted(42L)
        now += 35L
        core.onHwCaptureStarted(42L)
        now += 120L
        core.onStillCaptureResult(
            shotId = 42L,
            input = HardwareDriftInput(
                openCameraId = "0",
                physicalCameraId = "0",
                aeMode = 0,
                reqIso = 200,
                actIso = 200,
                reqShutterNs = 10_000_000L,
                actShutterNs = 20_000_000L,
                minShutterFloorNs = 16_666_666L,
                isApertureAuto = false,
                reqAperture = 4.0f,
                actAperture = 1.59f,
                reqEvSteps = 0,
                actEvSteps = 0,
                isAutoFocus = true,
                reqFocusDist = null,
                actFocusDist = 1.0f,
                reqZoom = 1.0f,
                actZoom = 1.0f,
                focalLengthMm = 6.23f,
                afState = 4,
                aeState = 2,
                awbState = 2,
                flashState = 0,
            ),
        )
        now += 80L
        core.onShotDelivered(42L, isZslHit = true, frameCount = 2)
        now += 2_600L // slow shot -> triggers SHOT_SLOW, BAKE_SLOW, DISK_SLOW
        core.onShotPipelineCompleted(
            shotId = 42L,
            outcome = "OK",
            extraBurstFrames = 1,
            tStagingMs = 600L,
            tDngPublishMs = 300L,
            tDevelopMs = 450L,
            tQualityScoreMs = 90L,
            tBakeMs = 920L,
            tJpgPublishMs = 200L,
            tFinalizeMs = 40L,
            needsBake = true,
            outputWidth = 4096,
            outputHeight = 3072,
            jpgBytes = 3_400_000L,
            dngBytes = 24_500_000L,
            vitalsAfter = SystemVitalsSnapshot(thermalStatus = 2, nativeHeapMb = 210.0f, javaHeapUsedMb = 88.0f),
        )

        val records = parseNdjsonRecords(core.formatExportSection())
        val summary = records.first { it["type"].asString == "summary" }
        assertEquals(1, summary["shotsTotal"].asInt)
        assertEquals(1, summary["shotsOk"].asInt)
        assertEquals(0, summary["shotsFailed"].asInt)

        val shot = records.first { it["type"].asString == "shot_waterfall" }
        assertEquals(42L, shot["shotId"].asLong)
        assertEquals(15L, shot["tAcceptMs"].asLong)
        assertEquals(50L, shot["tHwStartMs"].asLong)
        assertEquals(170L, shot["tHwCompleteMs"].asLong)
        assertEquals(250L, shot["tDeliveredMs"].asLong)
        assertEquals(2_850L, shot["tTotalMs"].asLong)
        assertEquals(true, shot["isZsl"].asBoolean)
        assertEquals(1, shot["extraBurstFrames"].asInt)
        val drift = shot["drift"].asJsonObject
        assertTrue(drift["apertureNoOp"].asBoolean)
        assertTrue(drift["exceededFloor"].asBoolean)

        val anomalyCodes = records.filter { it["type"].asString == "anomaly" }.map { it["code"].asString }.toSet()
        assertTrue(anomalyCodes.contains("APERTURE_NOOP"))
        assertTrue(anomalyCodes.contains("SHUTTER_FLOOR_BREACH"))
        assertTrue(anomalyCodes.contains("SHUTTER_DRIFT"))
        assertTrue(anomalyCodes.contains("SHOT_SLOW"))
        assertTrue(anomalyCodes.contains("BAKE_SLOW"))
        assertTrue(anomalyCodes.contains("DISK_SLOW"))
    }

    @Test
    fun perfWindowDetectsJankHalDropThermalAndResetsOnPause() {
        var nowMs = 1_000L
        val core = FlightRecorderCore(elapsedMsClock = { nowMs }, perfWindowIntervalMs = 5_000L)

        // Simulate 20 GL frames with 4 slow 55ms frames + 12 HAL frames over 5s (~2.4 fps -> HAL drop)
        var glNs = 1_000_000_000L
        var halNs = 1_000_000_000L
        for (i in 0 until 20) {
            val stepMs = if (i % 5 == 0) 55L else 16L
            glNs += stepMs * 1_000_000L
            nowMs += stepMs
            core.recordGlFrame(glNs, drawDurationNs = 4_500_000L)
        }
        for (i in 0 until 12) {
            halNs += 350_000_000L
            core.recordCamHalFrame(halNs, cameraId = "0")
        }
        nowMs = 6_200L
        val window = core.flushPerfWindow(
            vitals = SystemVitalsSnapshot(
                thermalStatus = 3,
                thermalStatusName = "SEVERE",
                thermalHeadroom10s = 0.92f,
                batteryTempC = 43.2f,
                javaHeapUsedMb = 110f,
                javaHeapMaxMb = 512f,
                nativeHeapMb = 260f,
            ),
            resetInterFrameBaselines = true,
        )
        assertNotNull(window)
        assertEquals(20, window!!.glFrames)
        assertEquals(12, window.camHalFrames)
        assertTrue("Expected jank50 >= 3", window.glJank50Count >= 3)

        // Simulate 30-second background pause; next frame must NOT count as a 30s jank spike!
        nowMs += 30_000L
        glNs += 30_000_000_000L
        core.recordGlFrame(glNs, drawDurationNs = 2_000_000L)
        glNs += 16_000_000L
        nowMs += 16L
        core.recordGlFrame(glNs, drawDurationNs = 2_000_000L)
        val postResume = core.flushPerfWindow(SystemVitalsSnapshot(thermalStatus = 0))
        assertNotNull(postResume)
        assertEquals(0, postResume!!.glJank50Count)
        assertEquals(16.0f, postResume.glIntervalMaxMs!!, 0.1f)

        val records = parseNdjsonRecords(core.formatExportSection())
        val anomalyCodes = records.filter { it["type"].asString == "anomaly" }.map { it["code"].asString }.toSet()
        assertTrue(anomalyCodes.contains("VIEWFINDER_JANK"))
        assertTrue(anomalyCodes.contains("CAMERA_HAL_DROP"))
        assertTrue(anomalyCodes.contains("THERMAL_THROTTLE"))
    }

    @Test
    fun cameraSwitchAndFocusLatencyGenerateEventsAndSlowAnomalies() {
        var nowMs = 100L
        val core = FlightRecorderCore(elapsedMsClock = { nowMs })

        core.onCameraOpenStarted(targetCameraId = "2", openCameraId = "2", trigger = "macro")
        nowMs += 750L
        core.onCameraFirstFrame("2")

        core.onFocusTap("2", 0.5f, 0.5f)
        nowMs += 1_350L
        core.onFocusResult("NOT_FOCUSED_LOCKED", 10.5f)

        val records = parseNdjsonRecords(core.formatExportSection())
        val sw = records.first { it["type"].asString == "camera_switch" }
        assertEquals(750L, sw["latencyMs"].asLong)
        assertTrue(sw["ok"].asBoolean)

        val fc = records.first { it["type"].asString == "focus_cycle" }
        assertEquals(1_350L, fc["latencyMs"].asLong)
        assertEquals("NOT_FOCUSED_LOCKED", fc["outcome"].asString)

        val anomalyCodes = records.filter { it["type"].asString == "anomaly" }.map { it["code"].asString }.toSet()
        assertTrue(anomalyCodes.contains("LENS_SWITCH_SLOW"))
        assertTrue(anomalyCodes.contains("AF_FAILED"))
    }

    @Test
    fun sanitizesNonFiniteNumbersControlCharsAndCrashBlackbox() {
        val core = FlightRecorderCore(elapsedMsClock = { 2_000L })
        core.recordStartupSpan("init\n\r\tstage", sinceProcessStartMs = 123L, durationMs = 45L, detail = "ok\u0000detail")
        core.recordUiAction("zoom", fromValue = "1\n0", toValue = "2\r0", detail = "a\u0007b")
        core.onShutterTap(
            mode = "SNAP",
            saveDng = false,
            activeLookId = null,
            zoomRatio = Float.NaN,
            minShutterFloorNs = 0L,
            vitalsBefore = SystemVitalsSnapshot(
                thermalHeadroom10s = Float.POSITIVE_INFINITY,
                batteryTempC = Float.NaN,
                nativeHeapMb = Float.NEGATIVE_INFINITY,
            ),
        )
        core.onCaptureTimeout("ACCEPT", 4_000L, SystemVitalsSnapshot())
        core.attachPreviousCrashDump(listOf("{\"type\":\"anomaly\",\"code\":\"UNCAUGHT_EXCEPTION\"}"))

        val exported = core.formatExportSection()
        val records = parseNdjsonRecords(exported)
        assertTrue(records.any { it["type"].asString == "previous_crash_recovered" })
        assertTrue(records.any { it["type"].asString == "anomaly" && it["code"].asString == "CAPTURE_TIMEOUT" })
        // Every single line inside BEGIN..END must be valid JSON (no raw embedded newlines)
        val innerLines = exported.lines().drop(1).dropLastWhile { it.isBlank() || it == FlightRecorderCore.SECTION_END }
        assertTrue(innerLines.all { it.startsWith("{") && it.endsWith("}") })
    }

    @Test
    fun exportRespectsMaxBytesCapAndEmitsTruncationMarker() {
        var now = 1_000L
        val core = FlightRecorderCore(elapsedMsClock = { now })
        for (i in 0 until 200) {
            now += 500L
            core.recordUiAction("tap_$i", mode = "PRO", cameraId = "0", detail = "payload_padding_for_size_test_$i")
        }
        val exported = core.formatExportSection(maxBytes = 4_096)
        assertTrue(exported.toByteArray(Charsets.UTF_8).size <= 4_300)
        val records = parseNdjsonRecords(exported)
        assertTrue(records.any { it["type"].asString == "export_truncated" })
        // Summary must always remain the very first record
        assertEquals("summary", records.first()["type"].asString)
    }

    @Test
    fun autoAeDoesNotEmitShutterDriftFalseAlarmWhileStillFlaggingFloorBreach() {
        var now = 2_000L
        val core = FlightRecorderCore(elapsedMsClock = { now })
        core.onShutterTap("SNAP", false, null, 1.0f, 16_666_666L, SystemVitalsSnapshot())
        now += 20L
        core.onCaptureAccepted(77L)
        now += 80L
        // Auto AE (aeMode = 1): HAL legitimately picks 40ms ignoring stale default builder 16.6ms.
        core.onStillCaptureResult(
            shotId = 77L,
            input = HardwareDriftInput(
                openCameraId = "2",
                physicalCameraId = "2",
                aeMode = 1,
                reqIso = 100,
                actIso = 576,
                reqShutterNs = 16_666_667L,
                actShutterNs = 40_000_000L,
                minShutterFloorNs = 16_666_666L,
                isApertureAuto = true,
                reqAperture = 2.05f,
                actAperture = 2.05f,
                reqEvSteps = 0,
                actEvSteps = 0,
                isAutoFocus = true,
                reqFocusDist = 0f,
                actFocusDist = 2.0f,
                reqZoom = 1.0f,
                actZoom = 1.0f,
                focalLengthMm = 1.82f,
                afState = 4,
                aeState = 2,
                awbState = 2,
                flashState = 2,
            ),
        )
        val records = parseNdjsonRecords(core.formatExportSection())
        val codes = records.filter { it["type"].asString == "anomaly" }.map { it["code"].asString }
        assertFalse("Auto AE must not emit SHUTTER_DRIFT", "SHUTTER_DRIFT" in codes)
        assertTrue("Shutter floor breach should still be flagged", "SHUTTER_FLOOR_BREACH" in codes)
    }

    @Test
    fun healthy30fpsPreviewDoesNotFalseAlarmViewfinderJankButSevere30fpsStutterDoes() {
        var nowMs = 1_000L
        val core = FlightRecorderCore(elapsedMsClock = { nowMs }, perfWindowIntervalMs = 5_000L)
        var glNs = 1_000_000_000L
        var halNs = 1_000_000_000L

        // Window 1: Healthy 30fps Z70U preview (mostly 33.3ms with mild 42ms p95 jitter & 1 52ms frame)
        for (i in 0 until 150) {
            val stepMs = when {
                i == 75 -> 52L
                i % 15 == 0 -> 42L
                else -> 33L
            }
            glNs += stepMs * 1_000_000L
            halNs += 33_333_333L
            nowMs += stepMs
            core.recordGlFrame(glNs, drawDurationNs = 500_000L)
            core.recordCamHalFrame(halNs, cameraId = "2")
        }
        val healthyWin = core.flushPerfWindow(SystemVitalsSnapshot(thermalStatus = 0))
        assertNotNull(healthyWin)
        assertEquals(0, parseNdjsonRecords(core.formatExportSection()).count {
            it["type"].asString == "anomaly" && it["code"].asString == "VIEWFINDER_JANK"
        })

        // Window 2: Genuine stutter on 30fps stream (p95 > 50ms & 8 frames > 50ms)
        for (i in 0 until 100) {
            val stepMs = if (i % 12 == 0) 62L else 33L
            glNs += stepMs * 1_000_000L
            halNs += 33_333_333L
            nowMs += stepMs
            core.recordGlFrame(glNs, drawDurationNs = 500_000L)
            core.recordCamHalFrame(halNs, cameraId = "2")
        }
        core.flushPerfWindow(SystemVitalsSnapshot(thermalStatus = 0))
        assertTrue(
            "Severe 30fps stutter must still emit VIEWFINDER_JANK",
            parseNdjsonRecords(core.formatExportSection()).any {
                it["type"].asString == "anomaly" && it["code"].asString == "VIEWFINDER_JANK"
            },
        )
    }
}
