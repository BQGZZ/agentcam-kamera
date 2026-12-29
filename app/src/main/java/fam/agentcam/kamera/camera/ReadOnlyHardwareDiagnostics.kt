package fam.agentcam.kamera.camera

import android.content.Context
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.graphics.Rect
import android.util.Range
import android.util.Size
import android.util.SizeF
import fam.agentcam.kamera.utils.DiagnosticProbeArchive
import fam.agentcam.kamera.utils.PLog
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Strictly read-only Z70U hardware probe wiring (AGT-HW-01 DIAG).
 *
 * - Never calls CaptureRequest.Builder.set and never writes session parameters.
 * - Never uses reflection on non-SDK Key fields; types come from non-null value runtime classes only.
 * - Emits compact single-line JSON through PLog and mirrors the latest snapshot into
 *   DiagnosticProbeArchive so PLog.clearLogs() / ring eviction cannot erase probe results from export.
 * - Failures are bounded-retried and reported (never silently swallowed) without breaking startup.
 */
internal object ReadOnlyHardwareDiagnostics {
    private const val TAG_LENS = "LensProbe"
    private const val TAG_APERTURE = "ApertureProbe"
    private const val TAG_VENDOR_KEYS = "VendorKeys"
    private const val MAX_APERTURE_ATTEMPTS = 3

    private val apertureAttemptTracker = ProbeAttemptTracker(maxAttemptsPerKey = MAX_APERTURE_ATTEMPTS)
    private val lensProbeScheduled = AtomicBoolean(false)

    fun probeAllCameraMetadataAsync(context: Context) {
        try {
            if (!lensProbeScheduled.compareAndSet(false, true)) return
            val appContext = context.applicationContext ?: context
            val worker = Thread(
                {
                    try {
                        probeAllCameraMetadataBlocking(appContext)
                    } catch (e: Exception) {
                        // Diagnostics must never affect camera startup, but failures stay visible.
                        reportFailure("lensWorker", e, TAG_LENS)
                    }
                },
                "readonly-lens-probe",
            )
            worker.isDaemon = true
            worker.start()
        } catch (e: Exception) {
            reportFailure("lensSchedule", e, TAG_LENS)
        }
    }

    fun onSessionRequestBuilderReady(
        openCameraId: String,
        characteristics: CameraCharacteristics?,
        logicalCharacteristics: CameraCharacteristics?,
        requestBuilder: CaptureRequest.Builder,
    ) {
        if (characteristics == null) return
        if (!apertureAttemptTracker.tryBegin(openCameraId)) return
        try {
            val entries = ArrayList<ReadOnlyProbeReportBuilder.RawKeyEntry>()
            collectCharacteristicsEntries(characteristics, entries)
            if (logicalCharacteristics != null && logicalCharacteristics !== characteristics) {
                collectCharacteristicsEntries(logicalCharacteristics, entries)
            }
            collectRequestKeys(characteristics, requestBuilder, entries)
            if (logicalCharacteristics != null && logicalCharacteristics !== characteristics) {
                collectRequestKeys(logicalCharacteristics, requestBuilder, entries)
            }

            val sessionReqKeys = runCatching { characteristics.getAvailableSessionKeys() }
                .getOrNull().orEmpty()
            val sessionCharKeys = runCatching { characteristics.getAvailableSessionCharacteristicsKeys() }
                .getOrNull().orEmpty()
            val logicalSessionReqKeys = if (logicalCharacteristics != null && logicalCharacteristics !== characteristics) {
                runCatching { logicalCharacteristics.getAvailableSessionKeys() }.getOrNull().orEmpty()
            } else {
                emptyList()
            }
            val logicalSessionCharKeys = if (logicalCharacteristics != null && logicalCharacteristics !== characteristics) {
                runCatching { logicalCharacteristics.getAvailableSessionCharacteristicsKeys() }.getOrNull().orEmpty()
            } else {
                emptyList()
            }

            (sessionReqKeys + logicalSessionReqKeys).forEach { key ->
                entries.add(
                    ReadOnlyProbeReportBuilder.RawKeyEntry(
                        name = key.name,
                        valueType = "unknown",
                        kind = ReadOnlyProbeReportBuilder.KeyKind.SESSION_REQUEST,
                        rawValue = null,
                    ),
                )
            }
            (sessionCharKeys + logicalSessionCharKeys).forEach { key ->
                entries.add(
                    ReadOnlyProbeReportBuilder.RawKeyEntry(
                        name = key.name,
                        valueType = "unknown",
                        kind = ReadOnlyProbeReportBuilder.KeyKind.SESSION_CHAR,
                        rawValue = null,
                    ),
                )
            }

            val json = ReadOnlyProbeReportBuilder.buildApertureProbeJson(
                openCameraId = openCameraId,
                entries = entries,
            )
            DiagnosticProbeArchive.recordApertureProbe(openCameraId, json)
            apertureAttemptTracker.markCompleted(openCameraId)
            runCatching { PLog.i(TAG_APERTURE, json) }
        } catch (e: Exception) {
            // Failed keys stay eligible for retry (up to budget) and remain visible in export.
            apertureAttemptTracker.markFailed(openCameraId)
            reportFailure("aperture:$openCameraId", e, TAG_APERTURE)
        }
    }

    private fun collectCharacteristicsEntries(
        characteristics: CameraCharacteristics,
        out: MutableList<ReadOnlyProbeReportBuilder.RawKeyEntry>,
    ) {
        val keys = runCatching { characteristics.keys }.getOrNull().orEmpty()
        for (key in keys) {
            val value = runCatching { characteristics.get(key) }.getOrNull()
            out.add(
                ReadOnlyProbeReportBuilder.RawKeyEntry(
                    name = key.name,
                    valueType = ReadOnlyProbeReportBuilder.valueTypeName(value),
                    kind = ReadOnlyProbeReportBuilder.KeyKind.CHAR,
                    rawValue = ReadOnlyProbeReportBuilder.valueToText(value),
                ),
            )
        }
    }

    private fun collectRequestKeys(
        characteristics: CameraCharacteristics,
        requestBuilder: CaptureRequest.Builder,
        out: MutableList<ReadOnlyProbeReportBuilder.RawKeyEntry>,
    ) {
        val keys = runCatching { characteristics.getAvailableCaptureRequestKeys() }.getOrNull().orEmpty()
        for (key in keys) {
            val value = readRequestValue(requestBuilder, key)
            out.add(
                ReadOnlyProbeReportBuilder.RawKeyEntry(
                    name = key.name,
                    valueType = ReadOnlyProbeReportBuilder.valueTypeName(value),
                    kind = ReadOnlyProbeReportBuilder.KeyKind.REQUEST,
                    rawValue = ReadOnlyProbeReportBuilder.valueToText(value),
                ),
            )
        }
    }

    @Suppress("UNCHECKED_CAST")
    private fun readRequestValue(
        requestBuilder: CaptureRequest.Builder,
        key: CaptureRequest.Key<*>,
    ): Any? = runCatching { requestBuilder.get(key as CaptureRequest.Key<Any?>) }.getOrNull()

    private fun probeAllCameraMetadataBlocking(context: Context) {
        val manager = runCatching { context.getSystemService(CameraManager::class.java) }.getOrNull()
        if (manager == null) {
            DiagnosticProbeArchive.recordLensSummary("recorded=0, error=cameraManagerUnavailable")
            reportFailure("lensManager", "CameraManager service unavailable", TAG_LENS)
            return
        }
        val publicIds = runCatching { manager.cameraIdList.toList() }.getOrNull().orEmpty()
        val candidateIds = (publicIds + (0..8).map { it.toString() }).distinct()
        var queriedCount = 0
        var recordedCount = 0
        var failedBuildCount = 0
        var lastBuildError = ""

        for (id in candidateIds) {
            // Hidden physical IDs (such as ultra-wide / telephoto) are queryable without opening them;
            // nonexistent IDs throw IllegalArgumentException and are skipped silently.
            val characteristics = runCatching { manager.getCameraCharacteristics(id) }.getOrNull() ?: continue
            queriedCount++
            try {
                val meta = buildLensMetadata(id, characteristics)
                val json = ReadOnlyProbeReportBuilder.buildLensMetadataJson(meta)
                DiagnosticProbeArchive.recordLensMetadata(id, json)
                recordedCount++
                runCatching { PLog.i(TAG_LENS, json) }
            } catch (e: Exception) {
                failedBuildCount++
                lastBuildError = "${e.javaClass.simpleName}: ${e.message.orEmpty()}"
            }
            recordVendorKeyNamesReadOnly(id, characteristics)
        }

        DiagnosticProbeArchive.recordLensSummary(
            "recorded=$recordedCount, queried=$queriedCount, candidates=${candidateIds.size}, " +
                "publicCount=${publicIds.size}, buildFailed=$failedBuildCount",
        )
        if (queriedCount == 0) {
            reportFailure(
                "lensQuery",
                "no camera characteristics queryable among ${candidateIds.size} candidates (publicIds=$publicIds)",
                TAG_LENS,
            )
        }
        if (failedBuildCount > 0) {
            reportFailure("lensBuild", "$failedBuildCount metadata build(s) failed, last=$lastBuildError", TAG_LENS)
        }
    }

    /**
     * Collects ONLY non-`android.*` key names (strictly zero values) from static CameraCharacteristics
     * for every discovered camera ID, including logical multi-cam IDs (e.g., Z70U cam=4).
     */
    private fun recordVendorKeyNamesReadOnly(id: String, characteristics: CameraCharacteristics) {
        try {
            val charNames = runCatching { characteristics.keys }.getOrNull().orEmpty().map { it.name }
            val reqNames = runCatching { characteristics.getAvailableCaptureRequestKeys() }
                .getOrNull().orEmpty().map { it.name }
            val sessionReqNames = runCatching { characteristics.getAvailableSessionKeys() }
                .getOrNull().orEmpty().map { it.name }
            val sessionCharNames = runCatching { characteristics.getAvailableSessionCharacteristicsKeys() }
                .getOrNull().orEmpty().map { it.name }
            val json = ReadOnlyProbeReportBuilder.buildVendorKeyNamesJson(
                cameraId = id,
                charKeyNames = charNames,
                requestKeyNames = reqNames,
                sessionKeyNames = sessionReqNames + sessionCharNames,
            )
            DiagnosticProbeArchive.recordVendorKeys(id, json)
            runCatching { PLog.i(TAG_VENDOR_KEYS, json) }
        } catch (e: Exception) {
            reportFailure("vendorKeys:$id", e, TAG_VENDOR_KEYS)
        }
    }

    private fun reportFailure(scope: String, e: Exception, logTag: String) {
        reportFailure(scope, "${e.javaClass.simpleName}: ${e.message.orEmpty()}", logTag)
    }

    private fun reportFailure(scope: String, message: String, logTag: String) {
        DiagnosticProbeArchive.recordFailure(scope, message)
        val singleLine = message
            .replace('\u0000', ' ')
            .replace('\r', ' ')
            .replace('\n', ' ')
            .take(200)
        runCatching { PLog.w(logTag, "diagnostic issue [$scope]: $singleLine") }
    }

    private fun buildLensMetadata(id: String, c: CameraCharacteristics): ReadOnlyProbeReportBuilder.LensMetadata {
        val level = runCatching { c.get(CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL) }.getOrNull()
        val focals = runCatching { c.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)?.toList() }
            .getOrNull().orEmpty()
        val physSize: SizeF? = runCatching { c.get(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE) }.getOrNull()
        val activeRect: Rect? = runCatching { c.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE) }.getOrNull()
        val preCorrRect: Rect? =
            runCatching { c.get(CameraCharacteristics.SENSOR_INFO_PRE_CORRECTION_ACTIVE_ARRAY_SIZE) }.getOrNull()
        val pixelSize: Size? = runCatching { c.get(CameraCharacteristics.SENSOR_INFO_PIXEL_ARRAY_SIZE) }.getOrNull()
        val zoomRange: Range<Float>? =
            runCatching { c.get(CameraCharacteristics.CONTROL_ZOOM_RATIO_RANGE) }.getOrNull()
        val minFocus = runCatching { c.get(CameraCharacteristics.LENS_INFO_MINIMUM_FOCUS_DISTANCE) }.getOrNull()
        val apertures = runCatching { c.get(CameraCharacteristics.LENS_INFO_AVAILABLE_APERTURES)?.toList() }
            .getOrNull().orEmpty()
        val oisModes = runCatching {
            c.get(CameraCharacteristics.LENS_INFO_AVAILABLE_OPTICAL_STABILIZATION)?.toList()
        }.getOrNull().orEmpty()
        val afModes = runCatching { c.get(CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES)?.toList() }
            .getOrNull().orEmpty()
        val physicalIds = runCatching { c.physicalCameraIds.sorted() }.getOrNull().orEmpty()

        return ReadOnlyProbeReportBuilder.LensMetadata(
            cameraId = id,
            hardwareLevel = level,
            focalLengthsMm = focals,
            physicalSizeMm = physSize?.let { listOf(it.width, it.height) },
            activeArray = activeRect?.let { listOf(it.left, it.top, it.right, it.bottom) },
            preCorrectionActiveArray = preCorrRect?.let { listOf(it.left, it.top, it.right, it.bottom) },
            pixelArray = pixelSize?.let { listOf(it.width, it.height) },
            zoomRatioRange = zoomRange?.let { listOf(it.lower, it.upper) },
            minFocusDiopters = minFocus,
            apertures = apertures,
            opticalStabilizationModes = oisModes,
            afModes = afModes,
            physicalCameraIds = physicalIds,
        )
    }
}
