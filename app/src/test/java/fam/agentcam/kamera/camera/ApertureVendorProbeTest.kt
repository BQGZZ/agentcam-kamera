package fam.agentcam.kamera.camera

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ApertureVendorProbeTest {

    @Test
    fun privacySensitiveKeysAreExcludedAndCounted() {
        val keys = listOf(
            ApertureVendorProbe.KeyDescriptor("com.nubia.camera.gps.aperture", "java.lang.Float", true, true, "1.8"),
            ApertureVendorProbe.KeyDescriptor("android.lens.info.serialNumber", "java.lang.String", false, true, "ABC"),
            ApertureVendorProbe.KeyDescriptor("com.nubia.camera.aperture", "java.lang.Float", true, true, "1.59"),
        )
        val report = ApertureVendorProbe.buildReport("NX736J", keys)
        assertEquals(3, report.scannedKeyCount)
        assertEquals(2, report.filteredPrivacyKeyCount)
        assertTrue(report.candidates.none { it.name.contains("gps", ignoreCase = true) })
        assertTrue(report.candidates.single().name == "com.nubia.camera.aperture")
        assertFalse(report.toJson().contains("ABC"))
    }

    @Test
    fun nubiaVendorRequestAndCharacteristicsKeyRanksAboveStandardAndroidKey() {
        val keys = listOf(
            ApertureVendorProbe.KeyDescriptor("android.lens.info.availableApertures", "float[]", false, true, "[1.59]"),
            ApertureVendorProbe.KeyDescriptor("com.nubia.camera.aperture.value", "java.lang.Float", true, true, "1.59"),
            ApertureVendorProbe.KeyDescriptor("com.nubia.camera.iris", "java.lang.Integer", true, false, null),
        )
        val report = ApertureVendorProbe.buildReport("NX736J", keys)
        assertEquals(3, report.candidates.size)
        val top = report.candidates.first()
        assertEquals("com.nubia.camera.aperture.value", top.name)
        assertTrue(top.score > report.candidates.last().score)
        // Deduplicated merged entries keep both request & characteristics flags
        assertTrue(top.isRequestKey && top.isCharacteristicsKey)
    }

    @Test
    fun arrayTypesUseArrayBonusWhileScalarsKeepHigherScalarBonus() {
        val keys = listOf(
            ApertureVendorProbe.KeyDescriptor("nubia.aperture.arr_f", "float[]", true, true, null),
            ApertureVendorProbe.KeyDescriptor("nubia.aperture.arr_i", "int[]", true, true, null),
            ApertureVendorProbe.KeyDescriptor("nubia.aperture.arr_obj", "java.lang.Integer[]", true, true, null),
            ApertureVendorProbe.KeyDescriptor("nubia.aperture.scalar", "java.lang.Float", true, true, null),
        )
        val report = ApertureVendorProbe.buildReport("NX736J", keys)
        val byType = report.candidates.associateBy { it.valueType }

        for (t in listOf("float[]", "int[]", "java.lang.Integer[]")) {
            val c = byType.getValue(t)
            assertTrue("$t must have array reason, got ${c.reasons}", c.reasons.any { it.startsWith("数组/列表类型") })
            assertFalse("$t must not be labeled scalar numeric", c.reasons.any { it.startsWith("数值类型") })
        }
        assertEquals(byType.getValue("float[]").score, byType.getValue("int[]").score)
        assertEquals(byType.getValue("float[]").score, byType.getValue("java.lang.Integer[]").score)

        val scalar = byType.getValue("java.lang.Float")
        assertTrue(scalar.reasons.any { it.startsWith("数值类型") })
        assertEquals(byType.getValue("float[]").score + 4, scalar.score)
        assertTrue(report.candidates.indexOfFirst { it.valueType == "java.lang.Float" } <
            report.candidates.indexOfFirst { it.valueType == "float[]" })
    }

    @Test
    fun parseStopsFromTextStrictlyRejectsLabelStrings() {
        assertEquals(listOf(1.59f, 2.0f, 2.8f, 4.0f), ApertureVendorProbe.parsePlausibleApertureStopsFromText("[1.59, 2.0, 2.8, 4.0]"))
        assertEquals(listOf(1.59f), ApertureVendorProbe.parsePlausibleApertureStopsFromText("1.59"))
        assertTrue(ApertureVendorProbe.parsePlausibleApertureStopsFromText("mode 1").isEmpty())
        assertTrue(ApertureVendorProbe.parsePlausibleApertureStopsFromText("").isEmpty())
        assertTrue(ApertureVendorProbe.parsePlausibleApertureStopsFromText(null).isEmpty())
        assertTrue(ApertureVendorProbe.parsePlausibleApertureStopsFromText("[]").isEmpty())
    }

    @Test
    fun normalizeStopsFiltersImplausibleNumbersAndDeduplicates() {
        val input = listOf(100.0, 35.0, 0.0, Float.NaN, Float.POSITIVE_INFINITY, 4.0, 2.8, 1.59, 2.8004, -1.0, 32.0, 0.7)
        val stops = ApertureVendorProbe.normalizeApertureStops(input)
        assertEquals(listOf(1.59f, 2.8f, 4.0f, 32.0f), stops)
    }

    @Test
    fun reportJsonRoundTripsAndModelDoesNotLeakSensitiveStrings() {
        val keys = listOf(
            ApertureVendorProbe.KeyDescriptor("com.zte.camera.aperture", "java.lang.Float", true, true, "2.05")
        )
        val report = ApertureVendorProbe.buildReport("location-bearing-model?", keys)
        // deviceModel is only dropped if it itself contains privacy keywords
        val json = report.toJson()
        assertTrue(json.contains("\"schemaVersion\":1"))
        assertTrue(json.contains("com.zte.camera.aperture"))
        val modelNormal = ApertureVendorProbe.buildReport("NX736J", keys)
        assertEquals("NX736J", modelNormal.deviceModel)
        val modelSensitive = ApertureVendorProbe.buildReport("gps_tagged_name", keys)
        assertEquals(null, modelSensitive.deviceModel)
    }

    @Test
    fun nonApertureNonPrivacyKeysAreScannedButNotCountedAsPrivacyFiltered() {
        val keys = listOf(
            ApertureVendorProbe.KeyDescriptor("android.sensor.exposureTime", "java.lang.Long", true, false, "10000000"),
            ApertureVendorProbe.KeyDescriptor("android.lens.focalLength", "java.lang.Float", false, true, "35.0")
        )
        val report = ApertureVendorProbe.buildReport("NX736J", keys)
        assertEquals(2, report.scannedKeyCount)
        assertEquals(0, report.filteredPrivacyKeyCount)
        assertTrue(report.candidates.isEmpty())
    }
}
