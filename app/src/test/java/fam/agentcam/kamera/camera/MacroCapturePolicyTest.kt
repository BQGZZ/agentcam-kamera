package fam.agentcam.kamera.camera

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MacroCapturePolicyTest {

    private fun z70uCandidates() = listOf(
        MacroCapturePolicy.LensCandidate(
            cameraId = "2",
            isBackFacing = true,
            isUltraWide = true,
            isMacroType = false,
            intrinsicZoomRatio = 0.7025332f,
            minimumFocusDistance = 40f,
        ),
        MacroCapturePolicy.LensCandidate(
            cameraId = "0",
            isBackFacing = true,
            isUltraWide = false,
            isMacroType = false,
            intrinsicZoomRatio = 1.0f,
            minimumFocusDistance = 8f,
        ),
        MacroCapturePolicy.LensCandidate(
            cameraId = "3",
            isBackFacing = true,
            isUltraWide = false,
            isMacroType = false,
            intrinsicZoomRatio = 2.0235865f,
            minimumFocusDistance = 5f,
        ),
        MacroCapturePolicy.LensCandidate(
            cameraId = "1",
            isBackFacing = false,
            isUltraWide = false,
            isMacroType = false,
            intrinsicZoomRatio = 1.0f,
            minimumFocusDistance = 35f,
        ),
    )

    @Test
    fun z70uSelectsUltraWideCameraTwoAsMacroTarget() {
        val candidates = z70uCandidates()
        val target = MacroCapturePolicy.selectMacroTarget(candidates)
        assertEquals("2", target?.cameraId)
        assertEquals(0.7025332f, target?.unifiedZoom ?: 0f, 0.0001f)
        assertTrue(target?.isUltraWideFallback == true)
        assertEquals(40f, target?.minFocusDiopters ?: 0f, 0.001f)
        assertTrue(MacroCapturePolicy.shouldShowMacroShortcut(candidates, isFrontCamera = false))
        assertFalse(MacroCapturePolicy.shouldShowMacroShortcut(candidates, isFrontCamera = true))
    }

    @Test
    fun dedicatedMacroLensIsPreferredOverUltraWide() {
        val withMacro = z70uCandidates() + MacroCapturePolicy.LensCandidate(
            cameraId = "9",
            isBackFacing = true,
            isUltraWide = false,
            isMacroType = true,
            intrinsicZoomRatio = 1.5f,
            minimumFocusDistance = 35f,
        )
        val target = MacroCapturePolicy.selectMacroTarget(withMacro)
        assertEquals("9", target?.cameraId)
        assertEquals(1.5f, target?.unifiedZoom ?: 0f, 0.0001f)
        assertFalse(target?.isUltraWideFallback ?: true)
    }

    @Test
    fun fixedFocusUltraWideDoesNotProduceFakeMacroShortcut() {
        val fixedFocusUw = listOf(
            MacroCapturePolicy.LensCandidate(
                cameraId = "0",
                isBackFacing = true,
                isUltraWide = false,
                isMacroType = false,
                intrinsicZoomRatio = 1.0f,
                minimumFocusDistance = 12f,
            ),
            MacroCapturePolicy.LensCandidate(
                cameraId = "2",
                isBackFacing = true,
                isUltraWide = true,
                isMacroType = false,
                intrinsicZoomRatio = 0.5f,
                minimumFocusDistance = 0f,
            ),
        )
        assertNull(MacroCapturePolicy.selectMacroTarget(fixedFocusUw))
        assertFalse(MacroCapturePolicy.shouldShowMacroShortcut(fixedFocusUw, isFrontCamera = false))
    }

    @Test
    fun peakingOverrideRestoresUserPreferenceOnExit() {
        assertTrue(MacroCapturePolicy.effectivePeakingEnabled(macroActive = true, macroPeakingOn = true, userPeakingEnabled = false))
        assertFalse(MacroCapturePolicy.effectivePeakingEnabled(macroActive = true, macroPeakingOn = false, userPeakingEnabled = true))
        assertFalse(MacroCapturePolicy.effectivePeakingEnabled(macroActive = false, macroPeakingOn = true, userPeakingEnabled = false))
        assertTrue(MacroCapturePolicy.effectivePeakingEnabled(macroActive = false, macroPeakingOn = false, userPeakingEnabled = true))
    }

    @Test
    fun exitZoomPrefersMainOpticalAnchorAndHandlesEmpty() {
        assertEquals(1.0f, MacroCapturePolicy.selectMacroExitZoom(listOf(0.7025f, 1.0f, 2.0236f)) ?: 0f, 0.0001f)
        assertEquals(1.02f, MacroCapturePolicy.selectMacroExitZoom(listOf(0.7025f, 1.02f, 2.0f)) ?: 0f, 0.0001f)
        assertEquals(0.7f, MacroCapturePolicy.selectMacroExitZoom(listOf(0.7f, 2.0f)) ?: 0f, 0.0001f)
        assertNull(MacroCapturePolicy.selectMacroExitZoom(emptyList()))
    }

    @Test
    fun stepFocusDistanceClampsAndFormatsText() {
        assertEquals(40f, MacroCapturePolicy.stepFocusDistance(39.8f, 0.5f, 40f), 0.0001f)
        assertEquals(0f, MacroCapturePolicy.stepFocusDistance(0.2f, -0.5f, 40f), 0.0001f)
        assertEquals(19.5f, MacroCapturePolicy.stepFocusDistance(20f, -0.5f, 40f), 0.0001f)
        assertEquals(0f, MacroCapturePolicy.stepFocusDistance(Float.NaN, -0.5f, 40f), 0.0001f)
        assertEquals(0f, MacroCapturePolicy.stepFocusDistance(20f, 0.5f, 0f), 0.0001f)
        assertEquals(20f, MacroCapturePolicy.stepFocusDistance(20f, Float.NaN, 40f), 0.0001f)

        assertEquals("2.5cm", MacroCapturePolicy.focusDistanceCmText(40f))
        assertEquals("5.0cm", MacroCapturePolicy.focusDistanceCmText(20f))
        assertEquals("1.0m", MacroCapturePolicy.focusDistanceCmText(1f))
        assertEquals("∞", MacroCapturePolicy.focusDistanceCmText(0f))
        assertEquals("∞", MacroCapturePolicy.focusDistanceCmText(Float.NaN))
    }
}
