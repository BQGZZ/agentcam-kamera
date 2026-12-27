package com.hinnka.mycamera.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsSchemaTest {

    @Test
    fun stableDefaultsMatchP0RedLines() {
        val defaults = KameraSettings.STABLE_DEFAULT
        assertEquals(KameraMode.SNAP, defaults.defaultMode)
        assertTrue("Default dual DNG+JPG must be enabled", defaults.saveDng)
        assertFalse("GPS must default to OFF", defaults.recordGpsLocation)
        assertFalse("BYOK cloud AI must default to OFF (0-byte offline)", defaults.cloudAiByokEnabled)
        assertTrue("Social sRGB guard must default to ON", defaults.socialSrgbGuard)
        assertTrue("Nubia hardware shutter must default to ON", defaults.hardwareShutterAndVolumeKeys)
        assertEquals(5, OfflineScenePreset.entries.size)
    }
}
