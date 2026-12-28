package fam.agentcam.kamera.camera

import android.content.Context
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.graphics.Rect
import android.util.Range
import android.util.Size
import android.util.SizeF
import fam.agentcam.kamera.utils.PLog
import java.util.Collections
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Strictly read-only Z70U hardware probe wiring (AGT-HW-01 DIAG).
 *
 * - Never calls CaptureRequest.Builder.set and never writes session parameters.
 * - Never uses reflection on non-SDK Key fields; types come from non-null value runtime classes only.
 * - Emits compact single-line JSON through PLog (one PLog queue entry per camera / session) so export
 *   is complete and never crowds out the 500-entry in-memory ring buffer.
 */
internal object ReadOnlyHardwareDiagnostics {
    private const val TAG_LENS = "LensProbe"
    private const val TAG_APERTURE = "ApertureProbe"

    private val loggedBuilderCameraIds: MutableSet<String> =
        Collections.synchronizedSet(mutableSetOf())
    private val lensProbeScheduled = AtomicBoolean(false)

    fun probeAllCameraMetadataAsync(context: Context) {
        try {
            if (!lensProbeScheduled.compareAndSet(false, true)) return
            val appContext = context.applicationContext ?: context
            val worker = Thread(
                {
                    try {
                        probeAllCameraMetadataBlocking(appContext)
                    } catch (_: Exception) {
                        // Diagnostics must never affect camera startup.
                    }
                },
                "readonly-lens-probe",
            )
            worker.isDaemon = true
            worker.start()
        } catch (_: Exception) {
            // Ignore diagnostic scheduling failures.
        }
    }

    fun onSessionRequestBuilderReady(
        openCameraId: String,
        characteristics: CameraCharacteristics?,
        logicalCharacteristics: CameraCharacteristics?,
        requestBuilder: CaptureRequest.Builder,
    ) {
        try {
            if (characteristics == null) return
            if (!loggedBuilderCameraIds.add(openCameraId)) return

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
            runCatching { PLog.i(TAG_APERTURE, json) }
        } catch (_: Exception) {
            // Read-only probe failure must never break lens aperture capability setup.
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
        val manager = runCatching { context.getSystemService(CameraManager::class.java) }.getOrNull() ?: return
        val publicIds = runCatching { manager.cameraIdList.toList() }.getOrNull().orEmpty()
        val candidateIds = (publicIds + (0..8).map { it.toString() }).distinct()

        for (id in candidateIds) {
            // Hidden physical IDs (such as ultra-wide / telephoto) are queryable without opening them;
            // nonexistent IDs throw IllegalArgumentException and are skipped silently.
            val characteristics = runCatching { manager.getCameraCharacteristics(id) }.getOrNull() ?: continue
            try {
                val meta = buildLensMetadata(id, characteristics)
                PLog.i(TAG_LENS, ReadOnlyProbeReportBuilder.buildLensMetadataJson(meta))
            } catch (_: Exception) {
                // Skip problematic metadata entry.
            }
        }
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
