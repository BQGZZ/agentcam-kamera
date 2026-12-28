// SPDX-FileCopyrightText: 2026 AgentKamera Contributors
// SPDX-License-Identifier: Apache-2.0

package fam.agentcam.kamera.camera

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MacroSessionGuardTest {

    @Test
    fun engageRequiresForegroundRearCameraAndAvailableMacro() {
        val base = MacroCapturePolicy.initialMacroSessionState(foreground = true)
        assertFalse(
            MacroCapturePolicy.engageMacroSession(base, isFrontCamera = true, macroShortcutAvailable = true).active
        )
        assertFalse(
            MacroCapturePolicy.engageMacroSession(base, isFrontCamera = false, macroShortcutAvailable = false).active
        )
        val paused = MacroCapturePolicy.onMacroLifecycleSignal(base, MacroCapturePolicy.MacroLifecycleSignal.ON_PAUSE)
        assertFalse(
            MacroCapturePolicy.engageMacroSession(paused, isFrontCamera = false, macroShortcutAvailable = true).active
        )

        val engaged = MacroCapturePolicy.engageMacroSession(
            base, isFrontCamera = false, macroShortcutAvailable = true,
        )
        assertTrue(MacroCapturePolicy.isMacroSessionEngaged(engaged, false, true))
    }

    @Test
    fun pauseSuspendsUiAndPeakingTogetherAndResumeRestoresBothWithoutTouchingUserPreference() {
        val engaged = MacroCapturePolicy.engageMacroSession(
            MacroCapturePolicy.initialMacroSessionState(), isFrontCamera = false, macroShortcutAvailable = true,
        )
        val paused = MacroCapturePolicy.onMacroLifecycleSignal(
            engaged, MacroCapturePolicy.MacroLifecycleSignal.ON_PAUSE,
        )
        assertFalse(MacroCapturePolicy.isMacroSessionEngaged(paused, false, true))
        assertFalse(
            MacroCapturePolicy.effectivePeakingEnabled(
                macroActive = MacroCapturePolicy.isMacroSessionEngaged(paused, false, true),
                macroPeakingOn = paused.macroPeakingOn,
                userPeakingEnabled = false,
            )
        )
        assertEquals(paused, MacroCapturePolicy.toggleMacroPeaking(paused))

        val stopped = MacroCapturePolicy.onMacroLifecycleSignal(
            paused, MacroCapturePolicy.MacroLifecycleSignal.ON_STOP,
        )
        assertFalse(stopped.foreground)
        val resumed = MacroCapturePolicy.onMacroLifecycleSignal(
            stopped, MacroCapturePolicy.MacroLifecycleSignal.ON_RESUME,
        )
        assertTrue(MacroCapturePolicy.isMacroSessionEngaged(resumed, false, true))
        assertTrue(
            MacroCapturePolicy.effectivePeakingEnabled(true, resumed.macroPeakingOn, userPeakingEnabled = false)
        )
        assertEquals(true, resumed.active) // user global preference was never written
    }

    @Test
    fun modeSwitchCleanlyExitsMacroAndRestoresUserPeakingPreference() {
        val macroOffPeaking = MacroCapturePolicy.engageMacroSession(
            MacroCapturePolicy.initialMacroSessionState(), false, true,
        ).let { MacroCapturePolicy.toggleMacroPeaking(it) }
        assertFalse(macroOffPeaking.macroPeakingOn)

        val unchanged = MacroCapturePolicy.onMacroModeChanged(macroOffPeaking, modeChanged = false)
        assertEquals(macroOffPeaking, unchanged)

        val exited = MacroCapturePolicy.onMacroModeChanged(macroOffPeaking, modeChanged = true)
        assertFalse(MacroCapturePolicy.isMacroSessionEngaged(exited, isFrontCamera = false, macroShortcutAvailable = true))
        assertTrue(exited.macroPeakingOn) // next macro entry starts with deterministic default
        assertTrue(exited.foreground)
        assertTrue(MacroCapturePolicy.effectivePeakingEnabled(false, exited.macroPeakingOn, userPeakingEnabled = true))
        assertFalse(MacroCapturePolicy.effectivePeakingEnabled(false, exited.macroPeakingOn, userPeakingEnabled = false))
    }

    @Test
    fun frontCameraOrLostCapabilityClearsActiveIntentSoItCannotResurrectLater() {
        val engaged = MacroCapturePolicy.engageMacroSession(
            MacroCapturePolicy.initialMacroSessionState(), false, true,
        )
        val front = MacroCapturePolicy.reconcileMacroSession(
            engaged, isFrontCamera = true, macroShortcutAvailable = true,
        )
        assertFalse(front.active)
        assertFalse(MacroCapturePolicy.isMacroSessionEngaged(front, false, true))

        val lostLens = MacroCapturePolicy.reconcileMacroSession(
            engaged, isFrontCamera = false, macroShortcutAvailable = false,
        )
        assertFalse(lostLens.active)
        assertEquals(
            lostLens,
            MacroCapturePolicy.reconcileMacroSession(lostLens, isFrontCamera = false, macroShortcutAvailable = true),
        )
    }

    @Test
    fun peakingToggleAndExitAreDeterministic() {
        val idle = MacroCapturePolicy.initialMacroSessionState()
        assertEquals(idle, MacroCapturePolicy.toggleMacroPeaking(idle))
        val engaged = MacroCapturePolicy.engageMacroSession(idle, false, true)
        val toggled = MacroCapturePolicy.toggleMacroPeaking(engaged)
        assertFalse(toggled.macroPeakingOn)
        assertEquals(engaged, MacroCapturePolicy.toggleMacroPeaking(toggled))
        val exited = MacroCapturePolicy.exitMacroSession(toggled)
        assertEquals(MacroCapturePolicy.initialMacroSessionState(), exited)
    }
}
