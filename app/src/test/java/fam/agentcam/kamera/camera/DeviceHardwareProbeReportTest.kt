package fam.agentcam.kamera.camera

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DeviceHardwareProbeReportTest {

    @Test
    fun roundTripJsonPreservesAllSchemaFields() {
        val sample = DeviceHardwareProbeReport(
            generatedAtUtc = "2026-12-28T03:50:00Z",
            appVersionName = "0.2.3-alpha",
            appVersionCode = 5,
            manufacturer = "nubia",
            model = "NX733J",
            device = "NX733J",
            socModel = "SM8750",
            androidRelease = "15",
            sdkInt = 35,
            thermal = ThermalProbeInfo(
                currentStatusCode = 0,
                currentStatusName = "NONE",
                thermalHeadroom10s = 0.42f,
                headroomThresholds = mapOf("LIGHT" to 0.7f, "MODERATE" to 0.85f, "SEVERE" to 1.0f),
            ),
            cameras = listOf(
                CameraHardwareProbeEntry(
                    cameraId = "0",
                    isPhysicalSubCameraOnly = false,
                    lensFacing = "BACK",
                    hardwareLevel = "LEVEL_3",
                    isLogicalMultiCamera = true,
                    physicalCameraIds = listOf("2", "3", "4"),
                    focalLengthsMm = listOf(6.9f),
                    apertures = listOf(1.59f, 2.0f, 2.8f, 4.0f),
                    sensorPhysicalSizeMm = "9.60x7.20",
                    pixelArraySize = "8192x6144",
                    activeArrayRect = "[0,0,8192,6144](8192x6144)",
                    preCorrectionActiveArrayRect = "[0,0,8192,6144](8192x6144)",
                    cfaArrangement = "RGGB",
                    whiteLevel = 1023,
                    blackLevelPattern = listOf(64, 64, 64, 64),
                    rawSensorSizes = listOf("4096x3072"),
                    rawSensorMaxResSizes = listOf("8192x6144"),
                    raw10Sizes = emptyList(),
                    raw12Sizes = emptyList(),
                    maxJpegSize = "4096x3072",
                    maxYuvSize = "4096x3072",
                    supportsRaw = true,
                    supportsYuvReprocessing = true,
                    supportsPrivateReprocessing = false,
                    supportsUltraHighRes = true,
                    supportsLowLightBoostAe = true,
                    availableAeModes = listOf(0, 1, 2, 6),
                    availableShadingModes = listOf(0, 1, 2),
                    availableLensShadingMapModes = listOf(0, 1),
                    availableOisModes = listOf(0, 1),
                    maxNumOutputRaw = 1,
                    maxNumOutputProc = 3,
                    maxNumOutputProcStalling = 2,
                    maxInputStreams = 1,
                    hasColorTransform1 = true,
                    hasColorTransform2 = true,
                    hasForwardMatrix1 = true,
                    hasForwardMatrix2 = true,
                    forwardMatrixIsSrgbPlaceholder = false,
                    calibrationIlluminant1 = "STANDARD_A",
                    calibrationIlluminant2 = "D65",
                )
            ),
        )

        val json = sample.toPrettyJson()
        assertTrue(json.contains("\"socModel\": \"SM8750\""))
        assertTrue(json.contains("\"rawSensorMaxResSizes\""))
        assertTrue(json.contains("\"supportsLowLightBoostAe\": true"))

        val restored = DeviceHardwareProbeReport.fromJson(json)
        assertEquals(sample, restored)
        assertEquals(DeviceHardwareProbeReport.SCHEMA_VERSION, restored.schemaVersion)
        assertFalse(restored.cameras.single().forwardMatrixIsSrgbPlaceholder)
    }

    @Test
    fun sanitizeFiniteFloatDropsNaNAndInfinities() {
        assertNull(DeviceHardwareProbeReport.sanitizeFiniteFloat(null))
        assertNull(DeviceHardwareProbeReport.sanitizeFiniteFloat(Float.NaN))
        assertNull(DeviceHardwareProbeReport.sanitizeFiniteFloat(Float.POSITIVE_INFINITY))
        assertNull(DeviceHardwareProbeReport.sanitizeFiniteFloat(Float.NEGATIVE_INFINITY))
        assertEquals(0.75f, DeviceHardwareProbeReport.sanitizeFiniteFloat(0.75f))
    }

    @Test
    fun formattersMapStandardCamera2AndThermalCodes() {
        assertEquals("RGGB", DeviceHardwareProbeReport.formatCfaArrangement(0))
        assertEquals("BGGR", DeviceHardwareProbeReport.formatCfaArrangement(3))
        assertEquals("UNKNOWN", DeviceHardwareProbeReport.formatCfaArrangement(null))
        assertEquals("LEVEL_3", DeviceHardwareProbeReport.formatHardwareLevel(3))
        assertEquals("BACK", DeviceHardwareProbeReport.formatLensFacing(1))
        assertEquals("MODERATE", DeviceHardwareProbeReport.formatThermalStatus(2))
        assertEquals("D65", DeviceHardwareProbeReport.formatCalibrationIlluminant(21))
        assertEquals("STANDARD_A", DeviceHardwareProbeReport.formatCalibrationIlluminant(17))
    }
}
