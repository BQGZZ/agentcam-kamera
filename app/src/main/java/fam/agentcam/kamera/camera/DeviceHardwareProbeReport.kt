package fam.agentcam.kamera.camera

import androidx.annotation.Keep
import com.google.gson.Gson
import com.google.gson.GsonBuilder
import com.google.gson.annotations.SerializedName

/**
 * R8-safe hardware capability & ADPF thermal probe report (ROADMAP GAP-06, 0.2.3-alpha).
 *
 * Designed for on-device diagnostics on Nubia Z70 Ultra (SM8750 / Adreno 830 / Hexagon NPU)
 * and any Android 11+ Camera2 device, exported as pretty-printed JSON to Downloads without
 * storage permissions.
 */
@Keep
data class DeviceHardwareProbeReport(
    @SerializedName("schemaVersion") val schemaVersion: Int = SCHEMA_VERSION,
    @SerializedName("generatedAtUtc") val generatedAtUtc: String,
    @SerializedName("appVersionName") val appVersionName: String,
    @SerializedName("appVersionCode") val appVersionCode: Int,
    @SerializedName("manufacturer") val manufacturer: String,
    @SerializedName("model") val model: String,
    @SerializedName("device") val device: String,
    @SerializedName("socModel") val socModel: String?,
    @SerializedName("androidRelease") val androidRelease: String,
    @SerializedName("sdkInt") val sdkInt: Int,
    @SerializedName("thermal") val thermal: ThermalProbeInfo,
    @SerializedName("cameras") val cameras: List<CameraHardwareProbeEntry>,
) {
    fun toPrettyJson(): String = PRETTY_GSON.toJson(this)

    companion object {
        const val SCHEMA_VERSION: Int = 1

        private val PRETTY_GSON: Gson = GsonBuilder()
            .setPrettyPrinting()
            .disableHtmlEscaping()
            .create()

        fun fromJson(json: String): DeviceHardwareProbeReport =
            PRETTY_GSON.fromJson(json, DeviceHardwareProbeReport::class.java)

        fun sanitizeFiniteFloat(value: Float?): Float? =
            if (value != null && value.isFinite()) value else null

        fun formatCfaArrangement(arrangement: Int?): String = when (arrangement) {
            0 -> "RGGB"
            1 -> "GRBG"
            2 -> "GBRG"
            3 -> "BGGR"
            4 -> "RGB"
            5 -> "MONO"
            6 -> "NIR"
            null -> "UNKNOWN"
            else -> "OTHER($arrangement)"
        }

        fun formatHardwareLevel(level: Int?): String = when (level) {
            0 -> "LIMITED"
            1 -> "FULL"
            2 -> "LEGACY"
            3 -> "LEVEL_3"
            4 -> "EXTERNAL"
            null -> "UNKNOWN"
            else -> "OTHER($level)"
        }

        fun formatLensFacing(facing: Int?): String = when (facing) {
            0 -> "FRONT"
            1 -> "BACK"
            2 -> "EXTERNAL"
            null -> "UNKNOWN"
            else -> "OTHER($facing)"
        }

        fun formatThermalStatus(status: Int): String = when (status) {
            0 -> "NONE"
            1 -> "LIGHT"
            2 -> "MODERATE"
            3 -> "SEVERE"
            4 -> "CRITICAL"
            5 -> "EMERGENCY"
            6 -> "SHUTDOWN"
            else -> "OTHER($status)"
        }

        fun formatCalibrationIlluminant(illuminant: Int?): String = when (illuminant) {
            null -> "NONE"
            1 -> "DAYLIGHT"
            2 -> "FLUORESCENT"
            3 -> "TUNGSTEN"
            4 -> "FLASH"
            9 -> "FINE_WEATHER"
            10 -> "CLOUDY_WEATHER"
            11 -> "SHADE"
            17 -> "STANDARD_A"
            18 -> "STANDARD_B"
            19 -> "STANDARD_C"
            20 -> "D55"
            21 -> "D65"
            22 -> "D75"
            23 -> "D50"
            24 -> "ISO_STUDIO_TUNGSTEN"
            else -> "CODE($illuminant)"
        }
    }
}

@Keep
data class ThermalProbeInfo(
    @SerializedName("currentStatusCode") val currentStatusCode: Int,
    @SerializedName("currentStatusName") val currentStatusName: String,
    @SerializedName("thermalHeadroom10s") val thermalHeadroom10s: Float?,
    @SerializedName("headroomThresholds") val headroomThresholds: Map<String, Float>,
)

@Keep
data class CameraHardwareProbeEntry(
    @SerializedName("cameraId") val cameraId: String,
    @SerializedName("isPhysicalSubCameraOnly") val isPhysicalSubCameraOnly: Boolean,
    @SerializedName("lensFacing") val lensFacing: String,
    @SerializedName("hardwareLevel") val hardwareLevel: String,
    @SerializedName("isLogicalMultiCamera") val isLogicalMultiCamera: Boolean,
    @SerializedName("physicalCameraIds") val physicalCameraIds: List<String>,
    @SerializedName("focalLengthsMm") val focalLengthsMm: List<Float>,
    @SerializedName("apertures") val apertures: List<Float>,
    @SerializedName("sensorPhysicalSizeMm") val sensorPhysicalSizeMm: String?,
    @SerializedName("pixelArraySize") val pixelArraySize: String?,
    @SerializedName("activeArrayRect") val activeArrayRect: String?,
    @SerializedName("preCorrectionActiveArrayRect") val preCorrectionActiveArrayRect: String?,
    @SerializedName("cfaArrangement") val cfaArrangement: String,
    @SerializedName("whiteLevel") val whiteLevel: Int?,
    @SerializedName("blackLevelPattern") val blackLevelPattern: List<Int>,
    @SerializedName("rawSensorSizes") val rawSensorSizes: List<String>,
    @SerializedName("rawSensorMaxResSizes") val rawSensorMaxResSizes: List<String>,
    @SerializedName("raw10Sizes") val raw10Sizes: List<String>,
    @SerializedName("raw12Sizes") val raw12Sizes: List<String>,
    @SerializedName("maxJpegSize") val maxJpegSize: String?,
    @SerializedName("maxYuvSize") val maxYuvSize: String?,
    @SerializedName("supportsRaw") val supportsRaw: Boolean,
    @SerializedName("supportsYuvReprocessing") val supportsYuvReprocessing: Boolean,
    @SerializedName("supportsPrivateReprocessing") val supportsPrivateReprocessing: Boolean,
    @SerializedName("supportsUltraHighRes") val supportsUltraHighRes: Boolean,
    @SerializedName("supportsLowLightBoostAe") val supportsLowLightBoostAe: Boolean,
    @SerializedName("availableAeModes") val availableAeModes: List<Int>,
    @SerializedName("availableShadingModes") val availableShadingModes: List<Int>,
    @SerializedName("availableLensShadingMapModes") val availableLensShadingMapModes: List<Int>,
    @SerializedName("availableOisModes") val availableOisModes: List<Int>,
    @SerializedName("maxNumOutputRaw") val maxNumOutputRaw: Int?,
    @SerializedName("maxNumOutputProc") val maxNumOutputProc: Int?,
    @SerializedName("maxNumOutputProcStalling") val maxNumOutputProcStalling: Int?,
    @SerializedName("maxInputStreams") val maxInputStreams: Int?,
    @SerializedName("hasColorTransform1") val hasColorTransform1: Boolean,
    @SerializedName("hasColorTransform2") val hasColorTransform2: Boolean,
    @SerializedName("hasForwardMatrix1") val hasForwardMatrix1: Boolean,
    @SerializedName("hasForwardMatrix2") val hasForwardMatrix2: Boolean,
    @SerializedName("forwardMatrixIsSrgbPlaceholder") val forwardMatrixIsSrgbPlaceholder: Boolean,
    @SerializedName("calibrationIlluminant1") val calibrationIlluminant1: String,
    @SerializedName("calibrationIlluminant2") val calibrationIlluminant2: String,
)
