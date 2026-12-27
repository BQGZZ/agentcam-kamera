package fam.agentcam.kamera.core.settings

import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsAndOfflineGateTest {

    @After
    fun tearDown() {
        OfflineGate.setByokEnabled(false)
        OfflineGate.setModelDownloadAllowed(false)
    }

    @Test
    fun offlineGateBlocksByDefault() {
        OfflineGate.setByokEnabled(false)
        OfflineGate.setModelDownloadAllowed(false)
        assertFalse(OfflineGate.isRequestAllowed(OfflineGate.Purpose.BYOK))
        assertFalse(OfflineGate.isRequestAllowed(OfflineGate.Purpose.MODEL_DOWNLOAD))

        val client = OkHttpClient.Builder()
            .addInterceptor(OfflineGateInterceptor(OfflineGate.Purpose.BYOK))
            .build()
        val req = Request.Builder().url("https://example.com").build()
        var blocked = false
        try {
            client.newCall(req).execute()
        } catch (_: OfflineGateException) {
            blocked = true
        }
        assertTrue("OfflineGateInterceptor must block outbound traffic by default", blocked)
    }

    @Test
    fun stableDefaultsMatchV4Spec() {
        val defaults = KameraSettings.STABLE_DEFAULT
        assertTrue(defaults.saveDng)
        assertFalse(defaults.recordGpsLocation)
        assertTrue(defaults.autoResetFilterOnIdle)
        assertEquals(KameraMode.SNAP, defaults.defaultMode)
        assertEquals(30L * 60L * 1000L, KameraSettings.IDLE_RESET_THRESHOLD_MS)
        assertEquals(5, defaults.pinnedMainLookIds.size)
        assertEquals(HardwareProfileSlot.DEFAULT.id, defaults.activeProfileId)
        assertEquals(RawDenoiseLevel.STANDARD, defaults.rawDenoiseLevel)
        assertTrue(defaults.ultraWideOpticalFixEnabled)
    }

    @Test
    fun hardwareProfileRoundTripsWithoutColorBinding() {
        val c1 = HardwareProfile(
            id = HardwareProfileSlot.C1.id,
            labelZh = "C1",
            subtitleZh = "自定义街拍",
            isUserSlot = true,
            isPopulated = true,
            targetUnifiedZoom = 1.0f,
            targetAperture = 2.0f,
            shutterFloorNs = 8_000_000L,
            exposureBiasEv = -0.3f,
            manualIso = 200,
            manualShutterNs = 4_000_000L,
            manualWbKelvin = 5400,
            meteringHint = MeteringHint.HIGHLIGHT_PROTECT,
        )
        val json = HardwareProfile.toJson(c1)
        val restored = HardwareProfile.fromJson(json, HardwareProfileSlot.C1)
        assertNotNull(restored)
        assertEquals(HardwareProfileSlot.C1.id, restored!!.id)
        assertEquals(2.0f, restored.targetAperture!!, 0.001f)
        assertEquals(5400, restored.manualWbKelvin)
        assertTrue(restored.isPopulated)
        assertNull(HardwareProfile.fromJson("", HardwareProfileSlot.C2))
    }
}
