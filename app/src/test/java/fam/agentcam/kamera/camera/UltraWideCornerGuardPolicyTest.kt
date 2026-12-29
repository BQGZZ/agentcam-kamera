package fam.agentcam.kamera.camera

import org.junit.Assert.assertEquals
import org.junit.Test

class UltraWideCornerGuardPolicyTest {

    @Test
    fun z70uUltraWideWithoutDistortionModesAppliesSafeCropFloor() {
        // Nubia Z70 Ultra cam=2: BACK_ULTRA_WIDE, DistortionCorrection modes=[], zoom=[1.0, 8.0]
        val effective = UltraWideCornerGuardPolicy.resolveEffectiveHardwareZoom(
            requestedZoomRatio = 1.0f,
            lensType = LensType.BACK_ULTRA_WIDE,
            opticalFixEnabled = true,
            availableDistortionModes = intArrayOf(),
            minSupportedZoom = 1.0f,
            maxSupportedZoom = 8.0f,
        )
        assertEquals(UltraWideCornerGuardPolicy.DEFAULT_SAFE_ZOOM_FLOOR, effective, 0.001f)
    }

    @Test
    fun ultraWideWithOnlyOffDistortionModeStillAppliesSafeCropFloor() {
        val effective = UltraWideCornerGuardPolicy.resolveEffectiveHardwareZoom(
            requestedZoomRatio = 1.0f,
            lensType = LensType.BACK_ULTRA_WIDE,
            opticalFixEnabled = true,
            availableDistortionModes = intArrayOf(UltraWideCornerGuardPolicy.DISTORTION_MODE_OFF),
            minSupportedZoom = 1.0f,
            maxSupportedZoom = 8.0f,
        )
        assertEquals(UltraWideCornerGuardPolicy.DEFAULT_SAFE_ZOOM_FLOOR, effective, 0.001f)
    }

    @Test
    fun ultraWideWithHardwareDistortionCorrectionStaysUncropped() {
        // Devices where HAL supports FAST (1) or HIGH_QUALITY (2) distortion correction already crop dead corners.
        val effective = UltraWideCornerGuardPolicy.resolveEffectiveHardwareZoom(
            requestedZoomRatio = 1.0f,
            lensType = LensType.BACK_ULTRA_WIDE,
            opticalFixEnabled = true,
            availableDistortionModes = intArrayOf(0, 1, 2),
            minSupportedZoom = 1.0f,
            maxSupportedZoom = 8.0f,
        )
        assertEquals(1.0f, effective, 0.001f)
    }

    @Test
    fun disablingOpticalFixRestoresRawUnitZoom() {
        val effective = UltraWideCornerGuardPolicy.resolveEffectiveHardwareZoom(
            requestedZoomRatio = 1.0f,
            lensType = LensType.BACK_ULTRA_WIDE,
            opticalFixEnabled = false,
            availableDistortionModes = intArrayOf(),
            minSupportedZoom = 1.0f,
            maxSupportedZoom = 8.0f,
        )
        assertEquals(1.0f, effective, 0.001f)
    }

    @Test
    fun nonUltraWideLensesAreNeverCropped() {
        for (lens in listOf(LensType.BACK_MAIN, LensType.BACK_TELEPHOTO, LensType.FRONT, null)) {
            val effective = UltraWideCornerGuardPolicy.resolveEffectiveHardwareZoom(
                requestedZoomRatio = 1.0f,
                lensType = lens,
                opticalFixEnabled = true,
                availableDistortionModes = intArrayOf(),
                minSupportedZoom = 1.0f,
                maxSupportedZoom = 8.0f,
            )
            assertEquals("Lens $lens must stay at 1.0x", 1.0f, effective, 0.001f)
        }
    }

    @Test
    fun userZoomAboveFloorPassesThroughUnchangedAndRespectsMaxZoom() {
        val higher = UltraWideCornerGuardPolicy.resolveEffectiveHardwareZoom(
            requestedZoomRatio = 1.85f,
            lensType = LensType.BACK_ULTRA_WIDE,
            opticalFixEnabled = true,
            availableDistortionModes = intArrayOf(),
            minSupportedZoom = 1.0f,
            maxSupportedZoom = 8.0f,
        )
        assertEquals(1.85f, higher, 0.001f)

        val clampedToMax = UltraWideCornerGuardPolicy.resolveEffectiveHardwareZoom(
            requestedZoomRatio = 1.0f,
            lensType = LensType.BACK_ULTRA_WIDE,
            opticalFixEnabled = true,
            availableDistortionModes = intArrayOf(),
            minSupportedZoom = 1.0f,
            maxSupportedZoom = 1.15f,
        )
        assertEquals(1.15f, clampedToMax, 0.001f)
    }
}
