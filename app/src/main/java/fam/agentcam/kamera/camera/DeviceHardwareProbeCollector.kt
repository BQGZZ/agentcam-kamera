package fam.agentcam.kamera.camera

import android.content.ContentValues
import android.content.Context
import android.graphics.ImageFormat
import android.graphics.Rect
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CameraMetadata
import android.hardware.camera2.params.StreamConfigurationMap
import android.os.Build
import android.os.Environment
import android.os.PowerManager
import android.provider.MediaStore
import android.util.Size
import fam.agentcam.kamera.BuildConfig
import fam.agentcam.kamera.raw.ForwardMatrixPolicy
import fam.agentcam.kamera.utils.PLog
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * Collects real on-device Camera2 + ADPF thermal hardware capabilities (ROADMAP GAP-06)
 * and atomically exports them as JSON to Downloads using zero-permission Scoped Storage.
 */
object DeviceHardwareProbeCollector {

    private const val TAG = "HwProbeCollector"
    private const val CONTROL_AE_MODE_LOW_LIGHT_BOOST = 6

    fun collect(context: Context): DeviceHardwareProbeReport {
        val now = Date()
        val isoFormatter = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("UTC")
        }
        val thermal = collectThermal(context)
        val cameras = collectCameras(context)
        val socModel = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            runCatching { Build.SOC_MODEL }.getOrNull()?.takeIf { it.isNotBlank() }
        } else {
            null
        }
        return DeviceHardwareProbeReport(
            generatedAtUtc = isoFormatter.format(now),
            appVersionName = BuildConfig.VERSION_NAME,
            appVersionCode = BuildConfig.VERSION_CODE,
            manufacturer = Build.MANUFACTURER.orEmpty(),
            model = Build.MODEL.orEmpty(),
            device = Build.DEVICE.orEmpty(),
            socModel = socModel,
            androidRelease = Build.VERSION.RELEASE.orEmpty(),
            sdkInt = Build.VERSION.SDK_INT,
            thermal = thermal,
            cameras = cameras,
        )
    }

    fun exportReportToDownloads(context: Context, report: DeviceHardwareProbeReport): Result<String> = runCatching {
        val fileName = "Kamera_hw_probe_${
            SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        }.json"
        val json = report.toPrettyJson()
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, fileName)
            put(MediaStore.Downloads.MIME_TYPE, "application/json")
            put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
            put(MediaStore.Downloads.IS_PENDING, 1)
        }
        val uri = checkNotNull(
            resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
        ) { "Unable to create hardware probe file in Downloads" }

        try {
            checkNotNull(resolver.openOutputStream(uri, "w")) {
                "Unable to open hardware probe file for writing"
            }.bufferedWriter(Charsets.UTF_8).use { writer ->
                writer.write(json)
            }
            values.clear()
            values.put(MediaStore.Downloads.IS_PENDING, 0)
            val updatedRows = resolver.update(uri, values, null, null)
            check(updatedRows > 0) { "Failed to finalize hardware probe file in Downloads (updatedRows=$updatedRows)" }
            fileName
        } catch (error: Throwable) {
            resolver.delete(uri, null, null)
            throw error
        }
    }

    private fun collectThermal(context: Context): ThermalProbeInfo {
        val pm = context.getSystemService(PowerManager::class.java)
        val statusCode = runCatching { pm?.currentThermalStatus ?: PowerManager.THERMAL_STATUS_NONE }
            .getOrDefault(PowerManager.THERMAL_STATUS_NONE)
        val headroom = runCatching {
            pm?.getThermalHeadroom(10)
        }.getOrNull().let(DeviceHardwareProbeReport::sanitizeFiniteFloat)

        val thresholds = LinkedHashMap<String, Float>()
        if (pm != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM) {
            runCatching {
                pm.thermalHeadroomThresholds.toSortedMap().forEach { (status, value) ->
                    val clean = DeviceHardwareProbeReport.sanitizeFiniteFloat(value)
                    if (clean != null) {
                        thresholds[DeviceHardwareProbeReport.formatThermalStatus(status)] = clean
                    }
                }
            }.onFailure { err ->
                PLog.w(TAG, "Failed to query thermalHeadroomThresholds", err)
            }
        }
        return ThermalProbeInfo(
            currentStatusCode = statusCode,
            currentStatusName = DeviceHardwareProbeReport.formatThermalStatus(statusCode),
            thermalHeadroom10s = headroom,
            headroomThresholds = thresholds,
        )
    }

    private fun collectCameras(context: Context): List<CameraHardwareProbeEntry> {
        val manager = context.getSystemService(CameraManager::class.java) ?: return emptyList()
        val logicalIds = runCatching { manager.cameraIdList.toList() }.getOrElse { err ->
            PLog.w(TAG, "Failed to enumerate cameraIdList", err)
            return emptyList()
        }
        val logicalIdSet = logicalIds.toSet()
        val orderedIds = LinkedHashSet<String>(logicalIds)

        for (id in logicalIds) {
            runCatching {
                val chars = manager.getCameraCharacteristics(id)
                orderedIds.addAll(chars.physicalCameraIds)
            }
        }

        return orderedIds.mapNotNull { id ->
            runCatching {
                val chars = manager.getCameraCharacteristics(id)
                buildCameraEntry(
                    cameraId = id,
                    isPhysicalSubCameraOnly = id !in logicalIdSet,
                    chars = chars,
                )
            }.onFailure { err ->
                PLog.w(TAG, "Skipping cameraId=$id during hardware probe", err)
            }.getOrNull()
        }
    }

    private fun buildCameraEntry(
        cameraId: String,
        isPhysicalSubCameraOnly: Boolean,
        chars: CameraCharacteristics,
    ): CameraHardwareProbeEntry {
        val caps = chars.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES)?.toSet().orEmpty()
        val aeModes = chars.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_MODES)?.toList().orEmpty()
        val shadingModes = chars.get(CameraCharacteristics.SHADING_AVAILABLE_MODES)?.toList().orEmpty()
        val lscMapModes = chars.get(CameraCharacteristics.STATISTICS_INFO_AVAILABLE_LENS_SHADING_MAP_MODES)
            ?.toList().orEmpty()
        val oisModes = chars.get(CameraCharacteristics.LENS_INFO_AVAILABLE_OPTICAL_STABILIZATION)
            ?.toList().orEmpty()

        val defaultMap = chars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
        val maxResMap = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            runCatching {
                chars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP_MAXIMUM_RESOLUTION)
            }.getOrNull()
        } else {
            null
        }

        val blackPattern = mutableListOf<Int>()
        chars.get(CameraCharacteristics.SENSOR_BLACK_LEVEL_PATTERN)?.let { pattern ->
            val values = IntArray(4)
            pattern.copyTo(values, 0)
            values.forEach { blackPattern.add(it) }
        }

        val physicalSize = chars.get(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE)?.let {
            String.format(Locale.US, "%.2fx%.2f", it.width, it.height)
        }
        val pixelArraySize = chars.get(CameraCharacteristics.SENSOR_INFO_PIXEL_ARRAY_SIZE)?.let(::formatSize)
        val activeArrayRect = chars.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE)?.let(::formatRect)
        val preCorrectionRect = chars.get(CameraCharacteristics.SENSOR_INFO_PRE_CORRECTION_ACTIVE_ARRAY_SIZE)
            ?.let(::formatRect)

        val fmPolicy = runCatching {
            ForwardMatrixPolicy.fromCharacteristics(chars, rejectPlaceholder = true)
        }.getOrNull()

        return CameraHardwareProbeEntry(
            cameraId = cameraId,
            isPhysicalSubCameraOnly = isPhysicalSubCameraOnly,
            lensFacing = DeviceHardwareProbeReport.formatLensFacing(
                chars.get(CameraCharacteristics.LENS_FACING)
            ),
            hardwareLevel = DeviceHardwareProbeReport.formatHardwareLevel(
                chars.get(CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL)
            ),
            isLogicalMultiCamera = CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_LOGICAL_MULTI_CAMERA in caps,
            physicalCameraIds = runCatching { chars.physicalCameraIds.sorted() }.getOrDefault(emptyList()),
            focalLengthsMm = chars.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)
                ?.filter { it.isFinite() }
                .orEmpty(),
            apertures = chars.get(CameraCharacteristics.LENS_INFO_AVAILABLE_APERTURES)
                ?.filter { it.isFinite() }
                .orEmpty(),
            sensorPhysicalSizeMm = physicalSize,
            pixelArraySize = pixelArraySize,
            activeArrayRect = activeArrayRect,
            preCorrectionActiveArrayRect = preCorrectionRect,
            cfaArrangement = DeviceHardwareProbeReport.formatCfaArrangement(
                chars.get(CameraCharacteristics.SENSOR_INFO_COLOR_FILTER_ARRANGEMENT)
            ),
            whiteLevel = chars.get(CameraCharacteristics.SENSOR_INFO_WHITE_LEVEL),
            blackLevelPattern = blackPattern,
            rawSensorSizes = formatOutputSizes(defaultMap, ImageFormat.RAW_SENSOR),
            rawSensorMaxResSizes = formatOutputSizes(maxResMap, ImageFormat.RAW_SENSOR),
            raw10Sizes = formatOutputSizes(defaultMap, ImageFormat.RAW10),
            raw12Sizes = formatOutputSizes(defaultMap, ImageFormat.RAW12),
            maxJpegSize = largestSize(defaultMap, ImageFormat.JPEG),
            maxYuvSize = largestSize(defaultMap, ImageFormat.YUV_420_888),
            supportsRaw = CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_RAW in caps,
            supportsYuvReprocessing = CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_YUV_REPROCESSING in caps,
            supportsPrivateReprocessing = CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_PRIVATE_REPROCESSING in caps,
            supportsUltraHighRes = CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_ULTRA_HIGH_RESOLUTION_SENSOR in caps,
            supportsLowLightBoostAe = CONTROL_AE_MODE_LOW_LIGHT_BOOST in aeModes,
            availableAeModes = aeModes,
            availableShadingModes = shadingModes,
            availableLensShadingMapModes = lscMapModes,
            availableOisModes = oisModes,
            maxNumOutputRaw = chars.get(CameraCharacteristics.REQUEST_MAX_NUM_OUTPUT_RAW),
            maxNumOutputProc = chars.get(CameraCharacteristics.REQUEST_MAX_NUM_OUTPUT_PROC),
            maxNumOutputProcStalling = chars.get(CameraCharacteristics.REQUEST_MAX_NUM_OUTPUT_PROC_STALLING),
            maxInputStreams = chars.get(CameraCharacteristics.REQUEST_MAX_NUM_INPUT_STREAMS),
            hasColorTransform1 = chars.get(CameraCharacteristics.SENSOR_COLOR_TRANSFORM1) != null,
            hasColorTransform2 = chars.get(CameraCharacteristics.SENSOR_COLOR_TRANSFORM2) != null,
            hasForwardMatrix1 = chars.get(CameraCharacteristics.SENSOR_FORWARD_MATRIX1) != null,
            hasForwardMatrix2 = chars.get(CameraCharacteristics.SENSOR_FORWARD_MATRIX2) != null,
            forwardMatrixIsSrgbPlaceholder = fmPolicy?.isPlaceholder == true,
            calibrationIlluminant1 = DeviceHardwareProbeReport.formatCalibrationIlluminant(
                chars.get(CameraCharacteristics.SENSOR_REFERENCE_ILLUMINANT1)
            ),
            calibrationIlluminant2 = DeviceHardwareProbeReport.formatCalibrationIlluminant(
                chars.get(CameraCharacteristics.SENSOR_REFERENCE_ILLUMINANT2)?.toInt()?.and(0xFF)
            ),
        )
    }

    private fun formatOutputSizes(map: StreamConfigurationMap?, format: Int): List<String> {
        val sizes = runCatching { map?.getOutputSizes(format) }.getOrNull() ?: return emptyList()
        return sizes
            .sortedByDescending { it.width.toLong() * it.height.toLong() }
            .map(::formatSize)
    }

    private fun largestSize(map: StreamConfigurationMap?, format: Int): String? {
        val sizes = runCatching { map?.getOutputSizes(format) }.getOrNull() ?: return null
        return sizes.maxByOrNull { it.width.toLong() * it.height.toLong() }?.let(::formatSize)
    }

    private fun formatSize(size: Size): String = "${size.width}x${size.height}"

    private fun formatRect(rect: Rect): String =
        "[${rect.left},${rect.top},${rect.right},${rect.bottom}](${rect.width()}x${rect.height()})"
}
