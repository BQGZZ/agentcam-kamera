package fam.agentcam.kamera.core.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ModeCaptureSyncLogicTest {

    @Test
    fun firstMigrationNeverPollutesSnapSaveDngWithLegacyTrue() {
        val legacy = KameraSettings(
            saveDng = true,
            lastActiveLookId = "nc",
            lastActiveLookIntensity = 80,
            defaultMode = KameraMode.SNAP,
        )
        val vault = ModeCaptureSyncLogic.initialVaultFromLegacy(legacy)
        assertFalse("S3A: Snap saveDng must stay false after first migration", vault.snap.saveDng)
        assertTrue(vault.pro.saveDng)
        assertEquals("nc", vault.snap.lastActiveLookId)
        assertEquals("nc", vault.pro.lastActiveLookId)
        assertEquals(80, vault.snap.lastActiveLookIntensity)
        assertEquals(CaptureStrategyPreference.S1B_SINGLE_AUTO_LOWLIGHT, vault.snap.strategy)
        assertEquals(CaptureStrategyPreference.P3A_QUALITY_MULTI_FRAME, vault.pro.strategy)
    }

    @Test
    fun nullLegacyReturnsPureCharterDefaults() {
        val vault = ModeCaptureSyncLogic.initialVaultFromLegacy(null)
        assertEquals(ModeCaptureSettingsVault.defaults(), vault)
        assertFalse(vault.snap.saveDng)
    }

    @Test
    fun updateAndResetSingleModeNeverTouchOtherMode() {
        var vault = ModeCaptureSettingsVault.defaults()
        vault = ModeCaptureSyncLogic.updateSingleMode(vault, KameraMode.SNAP) {
            it.copy(saveDng = true, lastActiveLookId = "cc", strategy = CaptureStrategyPreference.SNAP_MANUAL_MULTI_FRAME)
        }
        vault = ModeCaptureSyncLogic.updateSingleMode(vault, KameraMode.PRO) {
            it.copy(lastActiveLookId = "monochrome", strategy = CaptureStrategyPreference.P3A_NIGHT)
        }
        val snapBefore = vault.snap

        val afterResetPro = ModeCaptureSyncLogic.resetSingleModeToDefaults(vault, KameraMode.PRO)
        assertEquals(snapBefore, afterResetPro.snap)
        assertEquals(ModeCaptureProfile.proDefault(), afterResetPro.pro)

        val afterResetSnap = ModeCaptureSyncLogic.resetSingleModeToDefaults(afterResetPro, KameraMode.SNAP)
        assertEquals(ModeCaptureProfile.snapDefault(), afterResetSnap.snap)
        assertEquals(ModeCaptureProfile.proDefault(), afterResetSnap.pro)
    }

    @Test
    fun encodeDecodeRoundTripAndCorruptFallback() {
        var vault = ModeCaptureSettingsVault.defaults()
        vault = ModeCaptureSyncLogic.updateSingleMode(vault, KameraMode.SNAP) {
            it.copy(lastActiveLookId = "ricoh_positive", lastActiveLookIntensity = 50)
        }
        val encoded = ModeCaptureSyncLogic.encodeVault(vault)
        assertEquals(vault, ModeCaptureSyncLogic.decodeVaultOrDefault(encoded))
        assertEquals(ModeCaptureSettingsVault.defaults(), ModeCaptureSyncLogic.decodeVaultOrDefault("{bad json"))
        assertEquals(ModeCaptureSettingsVault.defaults(), ModeCaptureSyncLogic.decodeVaultOrDefault(null))
    }

    @Test
    fun legacyIllegalIntensityIsClampedOnMigration() {
        val legacy = KameraSettings(lastActiveLookIntensity = 300, pinnedMainLookIds = listOf("a", "a", "", "b"))
        val vault = ModeCaptureSyncLogic.initialVaultFromLegacy(legacy)
        assertEquals(100, vault.snap.lastActiveLookIntensity)
        assertEquals(listOf("a", "b"), vault.snap.pinnedMainLookIds)
    }
}
