package fam.agentcam.kamera.core.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ModeCaptureProfilesTest {

    @Test
    fun charterDefaultsMatchS3aAndS1bAndP3a() {
        val snap = ModeCaptureProfile.snapDefault()
        assertFalse("S3A: Snap saveDng must default to false", snap.saveDng)
        assertEquals(CaptureStrategyPreference.S1B_SINGLE_AUTO_LOWLIGHT, snap.strategy)
        assertNull(snap.lastActiveLookId)
        assertEquals(KameraSettings.DEFAULT_PINNED_MAIN_LOOK_IDS, snap.pinnedMainLookIds)

        val pro = ModeCaptureProfile.proDefault()
        assertEquals(CaptureStrategyPreference.P3A_QUALITY_MULTI_FRAME, pro.strategy)
        assertFalse(pro.saveLinearDng)
    }

    @Test
    fun updatingSnapNeverTouchesProAndViceVersa() {
        val base = ModeCaptureSettingsVault.defaults()
        val updated = base.updateProfile(KameraMode.SNAP) {
            it.copy(saveDng = true, lastActiveLookId = "nc", strategy = CaptureStrategyPreference.SNAP_MANUAL_MULTI_FRAME)
        }
        assertEquals("nc", updated.snap.lastActiveLookId)
        assertEquals(CaptureStrategyPreference.SNAP_MANUAL_MULTI_FRAME, updated.snap.strategy)
        assertTrue(updated.snap.saveDng)
        assertEquals("Snap update must not touch Pro profile", base.pro, updated.pro)

        val updated2 = updated.updateProfile(KameraMode.PRO) {
            it.copy(strategy = CaptureStrategyPreference.P3A_NIGHT, lastActiveLookId = "cc")
        }
        assertEquals("PRO update must not touch Snap profile", updated.snap, updated2.snap)
        assertEquals(CaptureStrategyPreference.P3A_NIGHT, updated2.pro.strategy)
    }

    @Test
    fun strategyFromOtherModeIsResetToTargetDefault() {
        val snapWithProStrategy = ModeCaptureProfile.snapDefault().copy(
            strategy = CaptureStrategyPreference.P3A_NIGHT
        )
        val vault = ModeCaptureSettingsVault(snap = snapWithProStrategy, pro = ModeCaptureProfile.proDefault())
        // sanitizedFor runs on update; verify direct constructor helper too
        val clean = snapWithProStrategy.sanitizedFor(KameraMode.SNAP)
        assertEquals(CaptureStrategyPreference.S1B_SINGLE_AUTO_LOWLIGHT, clean.strategy)
        assertEquals(CaptureStrategyPreference.S1B_SINGLE_AUTO_LOWLIGHT, vault.updateProfile(KameraMode.SNAP) { it }.snap.strategy)
    }

    @Test
    fun jsonRoundTripPreservesBothModesIndependently() {
        val c1 = HardwareProfile(
            id = HardwareProfileSlot.C1.id,
            labelZh = "C1",
            subtitleZh = "35mm",
            isUserSlot = true,
            manualIso = 400,
            manualShutterNs = 8_000_000L,
        )
        var vault = ModeCaptureSettingsVault.defaults()
        vault = vault.updateProfile(KameraMode.SNAP) {
            it.copy(saveDng = true, lastActiveLookId = "ricoh_positive", lastActiveLookIntensity = 65, customC1 = c1, targetUnifiedZoom = 2.0f)
        }
        vault = vault.updateProfile(KameraMode.PRO) {
            it.copy(saveDng = false, strategy = CaptureStrategyPreference.P3A_BACKLIGHT_BRACKET, lastActiveLookId = "monochrome", manualWbKelvin = 5600)
        }

        val restored = ModeCaptureSettingsVault.fromJson(vault.toJson())
        assertEquals(vault.snap, restored.snap)
        assertEquals(vault.pro, restored.pro)
        assertEquals(400, restored.snap.customC1?.manualIso)
        assertEquals(8_000_000L, restored.snap.customC1?.manualShutterNs)
        assertNotEquals(restored.snap.lastActiveLookId, restored.pro.lastActiveLookId)
    }

    @Test
    fun malformedAndPartialJsonFallBackSafelyWithSanitization() {
        assertEquals(ModeCaptureSettingsVault.defaults(), ModeCaptureSettingsVault.fromJson(null))
        assertEquals(ModeCaptureSettingsVault.defaults(), ModeCaptureSettingsVault.fromJson(""))
        assertEquals(ModeCaptureSettingsVault.defaults(), ModeCaptureSettingsVault.fromJson("not json{{{"))
        assertEquals(ModeCaptureSettingsVault.defaults(), ModeCaptureSettingsVault.fromJson("[1,2]"))

        val partial = """
            {"snap":{"saveDng":true,"lastActiveLookIntensity":250,"strategy":"p3a_night","manualWbKelvin":99,"pinnedMainLookIds":[" a ","","a","b","c","d","e","f"],"targetUnifiedZoom":-1.0}}
        """.trimIndent()
        val vault = ModeCaptureSettingsVault.fromJson(partial)
        assertTrue(vault.snap.saveDng)
        assertEquals(100, vault.snap.lastActiveLookIntensity)
        assertEquals(CaptureStrategyPreference.S1B_SINGLE_AUTO_LOWLIGHT, vault.snap.strategy)
        assertNull(vault.snap.manualWbKelvin)
        assertEquals(listOf("a", "b", "c", "d", "e"), vault.snap.pinnedMainLookIds)
        assertNull(vault.snap.targetUnifiedZoom)
        // Pro missing from partial JSON -> pro defaults preserved
        assertEquals(ModeCaptureProfile.proDefault(), vault.pro)
    }

    @Test
    fun jsonNullVsMissingFieldsDoNotCrashKotlinNonNullFields() {
        val crafted = """{"snap":{"saveDng":null,"strategy":null,"lastActiveLookIntensity":"oops","activeProfileId":"   "}}"""
        val vault = ModeCaptureSettingsVault.fromJson(crafted)
        assertFalse(vault.snap.saveDng)
        assertEquals(CaptureStrategyPreference.S1B_SINGLE_AUTO_LOWLIGHT, vault.snap.strategy)
        assertEquals(100, vault.snap.lastActiveLookIntensity)
        assertEquals(HardwareProfileSlot.DEFAULT.id, vault.snap.activeProfileId)
    }

    @Test
    fun syncOverlapFromFlatSettingsOnlyAffectsRequestedMode() {
        val base = ModeCaptureSettingsVault.defaults()
        val flat = KameraSettings(
            saveDng = true,
            lastActiveLookId = "nc",
            lastActiveLookIntensity = 42,
            activeProfileId = "c2",
            defaultMode = KameraMode.SNAP,
        )
        val synced = base.syncOverlapFromKameraSettings(flat, KameraMode.SNAP)
        assertEquals(42, synced.snap.lastActiveLookIntensity)
        assertEquals("c2", synced.snap.activeProfileId)
        assertEquals(base.pro, synced.pro)
    }
}
