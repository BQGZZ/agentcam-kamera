package fam.agentcam.kamera.camera

import com.google.gson.JsonParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReadOnlyProbeReportBuilderTest {

    @Test
    fun sanitizerKeepsNumericLiteralsAndNeverLeaksStringCharacters() {
        assertEquals("1.59", ReadOnlyProbeReportBuilder.sanitizeNumericValueText("1.59"))
        assertEquals("[1.59, 2.0, 4.0]", ReadOnlyProbeReportBuilder.sanitizeNumericValueText("[1.59, 2.0, 4.0]"))
        assertEquals("0", ReadOnlyProbeReportBuilder.sanitizeNumericValueText(" 0 "))
        assertEquals("-0.5", ReadOnlyProbeReportBuilder.sanitizeNumericValueText("-0.5"))

        val secret = ReadOnlyProbeReportBuilder.sanitizeNumericValueText("ABC123-secret-998877")
        assertEquals(ReadOnlyProbeReportBuilder.NON_NUMERIC_PLACEHOLDER, secret)
        assertFalse(secret!!.contains("ABC"))
        assertFalse(secret.contains("998877"))

        assertEquals(
            ReadOnlyProbeReportBuilder.NON_NUMERIC_PLACEHOLDER,
            ReadOnlyProbeReportBuilder.sanitizeNumericValueText("[1.59, abc]"),
        )
        assertEquals(
            ReadOnlyProbeReportBuilder.NON_NUMERIC_PLACEHOLDER,
            ReadOnlyProbeReportBuilder.sanitizeNumericValueText("..."),
        )
        assertNull(ReadOnlyProbeReportBuilder.sanitizeNumericValueText(""))
        assertNull(ReadOnlyProbeReportBuilder.sanitizeNumericValueText("   "))
        assertNull(ReadOnlyProbeReportBuilder.sanitizeNumericValueText(null))

        val longNumbers = (1..60).joinToString(", ") { "1" }
        val truncated = ReadOnlyProbeReportBuilder.sanitizeNumericValueText(longNumbers)!!
        assertTrue(truncated.length <= ReadOnlyProbeReportBuilder.MAX_VALUE_TEXT_LENGTH)
    }

    @Test
    fun arrayValuesAndTypesAreFormattedWithoutIdentityHashes() {
        assertEquals("[1.59, 4.0]", ReadOnlyProbeReportBuilder.valueToText(floatArrayOf(1.59f, 4.0f)))
        assertEquals("[2.8, 4.0]", ReadOnlyProbeReportBuilder.valueToText(arrayOf(2.8f, 4.0f)))
        assertEquals("[0, 1, 4]", ReadOnlyProbeReportBuilder.valueToText(intArrayOf(0, 1, 4)))
        assertEquals("float[]", ReadOnlyProbeReportBuilder.friendlyTypeName(FloatArray::class.java))
        assertEquals("Integer[]", ReadOnlyProbeReportBuilder.friendlyTypeName(Array<Int>::class.java))
        assertEquals("Float", ReadOnlyProbeReportBuilder.friendlyTypeName(Float::class.javaObjectType))
        assertEquals("Float", ReadOnlyProbeReportBuilder.valueTypeName(1.59f))
        assertEquals("float[]", ReadOnlyProbeReportBuilder.valueTypeName(floatArrayOf(1f)))
        assertEquals("unknown", ReadOnlyProbeReportBuilder.valueTypeName(null))
    }

    @Test
    fun apertureReportSeparatesKindsFiltersPrivacyAndSanitizesValues() {
        val entries = listOf(
            ReadOnlyProbeReportBuilder.RawKeyEntry(
                name = "com.nubia.camera.aperture",
                valueType = "Float",
                kind = ReadOnlyProbeReportBuilder.KeyKind.CHAR,
                rawValue = "1.59",
            ),
            ReadOnlyProbeReportBuilder.RawKeyEntry(
                name = "com.nubia.camera.aperture",
                valueType = "Float",
                kind = ReadOnlyProbeReportBuilder.KeyKind.REQUEST,
                rawValue = "1.59",
            ),
            ReadOnlyProbeReportBuilder.RawKeyEntry(
                name = "com.nubia.camera.iris.mode",
                valueType = "Integer",
                kind = ReadOnlyProbeReportBuilder.KeyKind.REQUEST,
                rawValue = "1",
            ),
            ReadOnlyProbeReportBuilder.RawKeyEntry(
                name = "com.zte.vendor.aperture.label",
                valueType = "String",
                kind = ReadOnlyProbeReportBuilder.KeyKind.REQUEST,
                rawValue = "CONFIDENTIAL-SERIAL-998877",
            ),
            ReadOnlyProbeReportBuilder.RawKeyEntry(
                name = "com.nubia.camera.gps.aperture",
                valueType = "Float",
                kind = ReadOnlyProbeReportBuilder.KeyKind.REQUEST,
                rawValue = "1.8",
            ),
            ReadOnlyProbeReportBuilder.RawKeyEntry(
                name = "vendor.serial.aperture",
                valueType = "Float",
                kind = ReadOnlyProbeReportBuilder.KeyKind.REQUEST,
                rawValue = "1.8",
            ),
            ReadOnlyProbeReportBuilder.RawKeyEntry(
                name = "com.nubia.session.params.apertureMode",
                valueType = "unknown",
                kind = ReadOnlyProbeReportBuilder.KeyKind.SESSION_REQUEST,
                rawValue = null,
            ),
        )

        val json = ReadOnlyProbeReportBuilder.buildApertureProbeJson("0", entries)
        assertFalse(json.contains('\n'))
        assertFalse(json.contains("gps"))
        assertFalse(json.contains("serial"))
        assertFalse(json.contains("CONFIDENTIAL"))
        assertFalse(json.contains("998877"))

        val root = JsonParser.parseString(json).asJsonObject
        assertEquals(1, root.get("schema").asInt)
        assertEquals("0", root.get("openCameraId").asString)
        assertEquals(2, root.get("privacyFilteredKeys").asInt)

        val requestCandidates = root.getAsJsonArray("requestCandidates")
        val names = requestCandidates.map { it.asJsonObject.get("name").asString }
        assertEquals(names.distinct().size, names.size)
        assertTrue("com.nubia.camera.aperture" in names)
        assertTrue("com.nubia.camera.iris.mode" in names)
        assertFalse("com.nubia.session.params.apertureMode" in names)

        val mergedMain = requestCandidates.first { it.asJsonObject.get("name").asString == "com.nubia.camera.aperture" }
            .asJsonObject
        assertEquals("req+char", mergedMain.get("kind").asString)
        assertEquals("1.59", mergedMain.get("value").asString)

        val stringCandidate = requestCandidates.first { it.asJsonObject.get("name").asString == "com.zte.vendor.aperture.label" }
            .asJsonObject
        assertEquals(ReadOnlyProbeReportBuilder.NON_NUMERIC_PLACEHOLDER, stringCandidate.get("value").asString)

        val sessionCandidates = root.getAsJsonArray("sessionCandidates")
        assertEquals(1, sessionCandidates.size())
        val sessionObj = sessionCandidates.get(0).asJsonObject
        assertEquals("com.nubia.session.params.apertureMode", sessionObj.get("name").asString)
        assertEquals("sessionReq", sessionObj.get("kind").asString)
        assertFalse(sessionObj.has("value"))
    }

    @Test
    fun candidateCapsRespectLimitsWhileKeepingTotals() {
        val entries = (0 until 40).map { i ->
            ReadOnlyProbeReportBuilder.RawKeyEntry(
                name = "vendor.aperture.key$i",
                valueType = "Float",
                kind = ReadOnlyProbeReportBuilder.KeyKind.REQUEST,
                rawValue = "1.8",
            )
        }
        val root = JsonParser.parseString(
            ReadOnlyProbeReportBuilder.buildApertureProbeJson("0", entries, maxRequestCandidates = 10),
        ).asJsonObject
        assertEquals(10, root.getAsJsonArray("requestCandidates").size())
        assertEquals(40, root.get("requestCandidateTotal").asInt)
    }

    @Test
    fun lensMetadataIncludesEveryFocalEquivalentAndFocusDistanceInCm() {
        val meta = ReadOnlyProbeReportBuilder.LensMetadata(
            cameraId = "2",
            hardwareLevel = 3,
            focalLengthsMm = listOf(3.55f, 1.88f),
            physicalSizeMm = listOf(5.0f, 3.75f),
            activeArray = listOf(0, 0, 8192, 6144),
            preCorrectionActiveArray = listOf(0, 0, 8192, 6144),
            pixelArray = listOf(8192, 6144),
            zoomRatioRange = listOf(1.0f, 10.0f),
            minFocusDiopters = 40f,
            apertures = listOf(2.0f),
            opticalStabilizationModes = listOf(0),
            afModes = listOf(0, 1, 2, 3, 4),
            physicalCameraIds = emptyList(),
        )
        val json = ReadOnlyProbeReportBuilder.buildLensMetadataJson(meta)
        assertFalse(json.contains('\n'))
        val root = JsonParser.parseString(json).asJsonObject
        assertEquals("2", root.get("cameraId").asString)
        assertEquals(2.5, root.get("minFocusCm").asDouble, 0.0001)
        assertEquals(2, root.getAsJsonArray("focalLengthsMm").size())
        val eq35 = root.getAsJsonArray("eq35mmFromEachFocal")
        assertEquals(2, eq35.size())
        val diag = kotlin.math.sqrt(5.0 * 5.0 + 3.75 * 3.75)
        assertEquals(kotlin.math.round(3.55 * 43.2666 / diag * 100.0) / 100.0, eq35.get(0).asDouble, 0.0001)
        assertEquals(kotlin.math.round(1.88 * 43.2666 / diag * 100.0) / 100.0, eq35.get(1).asDouble, 0.0001)

        val missing = JsonParser.parseString(
            ReadOnlyProbeReportBuilder.buildLensMetadataJson(
                ReadOnlyProbeReportBuilder.LensMetadata(cameraId = "0"),
            ),
        ).asJsonObject
        assertTrue(missing.get("eq35mmFromEachFocal").isJsonNull)
        assertTrue(missing.get("minFocusCm").isJsonNull)
        assertNotNull(missing.get("apertures"))
    }

    @Test
    fun vendorKeyNamesReportFiltersStandardAndPrivacyKeysAndEmitsNamesOnly() {
        val json = ReadOnlyProbeReportBuilder.buildVendorKeyNamesJson(
            cameraId = "4",
            charKeyNames = listOf(
                "android.lens.info.availableApertures",
                "org.codeaurora.qcamera3.sensor.mode",
                "com.nubia.camera.lens.var_f",
                "com.nubia.camera.gps.location",
                "com.nubia.camera.lens.var_f",
            ),
            requestKeyNames = listOf(
                "android.control.aeMode",
                "com.zte.camera.iris.step",
                "vendor.device.serial.number",
            ),
            sessionKeyNames = listOf(
                "android.control.zoomRatio",
                "com.nubia.session.dualLensMode",
            ),
            maxKeysPerBucket = 10,
        )
        assertFalse(json.contains('\n'))
        assertFalse(json.contains("android."))
        assertFalse(json.contains("gps"))
        assertFalse(json.contains("serial"))

        val root = JsonParser.parseString(json).asJsonObject
        assertEquals(1, root.get("schema").asInt)
        assertEquals("4", root.get("cameraId").asString)
        assertEquals(2, root.get("privacyFilteredKeys").asInt)
        assertEquals(4, root.get("totalVendorKeys").asInt)
        assertEquals(2, root.get("charTotal").asInt)
        assertEquals(1, root.get("reqTotal").asInt)
        assertEquals(1, root.get("sessionTotal").asInt)

        val charKeys = root.getAsJsonArray("charKeys").map { it.asString }
        assertEquals(listOf("com.nubia.camera.lens.var_f", "org.codeaurora.qcamera3.sensor.mode"), charKeys)
        assertEquals(listOf("com.zte.camera.iris.step"), root.getAsJsonArray("reqKeys").map { it.asString })
        assertEquals(listOf("com.nubia.session.dualLensMode"), root.getAsJsonArray("sessionKeys").map { it.asString })
    }
}
