// SPDX-FileCopyrightText: 2026 AgentKamera Contributors
// SPDX-License-Identifier: Apache-2.0

package fam.agentcam.kamera.camera

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MacroMagnifierPolicyTest {

    @Test
    fun initialStateIsHiddenAndMagnificationMatchesFocusMagnifierGlAsset() {
        val s = MacroMagnifierPolicy.initialState()
        assertFalse(s.visible)
        assertEquals(MacroMagnifierPolicy.Phase.HIDDEN, s.phase)
        assertNull(s.hideDeadlineMs)
        assertEquals(4, MacroMagnifierPolicy.MAGNIFICATION)
    }

    @Test
    fun nonMacroModeNeverOpensMagnifier() {
        val idle = MacroMagnifierPolicy.initialState()
        assertEquals(idle, MacroMagnifierPolicy.onSliderValueChange(idle, macroActive = false, nowMs = 100L))
        assertEquals(idle, MacroMagnifierPolicy.onStepButtonClick(idle, macroActive = false, nowMs = 100L))
        assertEquals(
            idle,
            MacroMagnifierPolicy.onSliderValueChangeFinished(idle, macroActive = false, nowMs = 100L),
        )
        // Even if macro flag drops while visible, incoming MF events clean up to hidden.
        val visible = MacroMagnifierPolicy.onStepButtonClick(idle, macroActive = true, nowMs = 100L)
        assertEquals(idle, MacroMagnifierPolicy.onSliderValueChange(visible, macroActive = false, nowMs = 120L))
        assertEquals(idle, MacroMagnifierPolicy.onStepButtonClick(visible, macroActive = false, nowMs = 120L))
        assertEquals(idle, MacroMagnifierPolicy.onSliderValueChangeFinished(visible, macroActive = false, nowMs = 120L))
    }

    @Test
    fun sliderDragOpensAndNeverAutoHidesMidDragUntilFingerReleases() {
        var s = MacroMagnifierPolicy.onSliderValueChange(
            MacroMagnifierPolicy.initialState(), macroActive = true, nowMs = 1000L,
        )
        assertTrue(s.visible)
        assertEquals(MacroMagnifierPolicy.Phase.INTERACTING, s.phase)
        assertNull(s.hideDeadlineMs)

        // Far beyond default auto-hide delay, still dragging -> stays visible.
        s = MacroMagnifierPolicy.onTimeoutTick(s, nowMs = 999_999L)
        assertTrue(s.visible)
        s = MacroMagnifierPolicy.onSliderValueChange(s, macroActive = true, nowMs = 1_000_100L)
        assertTrue(s.visible)

        s = MacroMagnifierPolicy.onSliderValueChangeFinished(
            s, macroActive = true, nowMs = 1_000_200L,
        )
        assertEquals(MacroMagnifierPolicy.Phase.AWAITING_RELEASE_TIMEOUT, s.phase)
        assertEquals(1_000_200L + MacroMagnifierPolicy.DEFAULT_AUTO_HIDE_DELAY_MS, s.hideDeadlineMs)

        s = MacroMagnifierPolicy.onTimeoutTick(s, nowMs = 1_000_200L + MacroMagnifierPolicy.DEFAULT_AUTO_HIDE_DELAY_MS - 1)
        assertTrue(s.visible)
        s = MacroMagnifierPolicy.onTimeoutTick(s, nowMs = 1_000_200L + MacroMagnifierPolicy.DEFAULT_AUTO_HIDE_DELAY_MS)
        assertFalse(s.visible)
        assertEquals(MacroMagnifierPolicy.Phase.HIDDEN, s.phase)
        assertNull(s.hideDeadlineMs)
    }

    @Test
    fun sliderReleaseWithoutPriorDragDoesNotPhantomOpen() {
        val idle = MacroMagnifierPolicy.initialState()
        val out = MacroMagnifierPolicy.onSliderValueChangeFinished(idle, macroActive = true, nowMs = 500L)
        assertEquals(idle, out)
    }

    @Test
    fun stepButtonTapAutoHidesAndRepeatedTapsExtendDeadlineFromLatestTap() {
        val idle = MacroMagnifierPolicy.initialState()
        var s = MacroMagnifierPolicy.onStepButtonClick(idle, macroActive = true, nowMs = 2000L, autoHideDelayMs = 1000L)
        assertTrue(s.visible)
        assertEquals(3000L, s.hideDeadlineMs)

        // Second tap before first deadline debounces to new tap + delay.
        s = MacroMagnifierPolicy.onStepButtonClick(s, macroActive = true, nowMs = 2600L, autoHideDelayMs = 1000L)
        assertEquals(3600L, s.hideDeadlineMs)
        assertTrue(MacroMagnifierPolicy.onTimeoutTick(s, nowMs = 3100L).visible)
        assertFalse(MacroMagnifierPolicy.onTimeoutTick(s, nowMs = 3600L).visible)
    }

    @Test
    fun staleTickAfterReopenCannotCloseNewerSessionWindow() {
        val idle = MacroMagnifierPolicy.initialState()
        val first = MacroMagnifierPolicy.onStepButtonClick(idle, macroActive = true, nowMs = 0L, autoHideDelayMs = 500L)
        val reopened = MacroMagnifierPolicy.onSliderValueChange(first, macroActive = true, nowMs = 600L)
        // Old deadline 500 already passed; INTERACTING phase ignores ticks until new release.
        assertTrue(MacroMagnifierPolicy.onTimeoutTick(reopened, nowMs = 10_000L).visible)
    }

    @Test
    fun afResetClosesImmediatelyFromBothInteractingAndPendingPhases() {
        val interacting = MacroMagnifierPolicy.onSliderValueChange(
            MacroMagnifierPolicy.initialState(), macroActive = true, nowMs = 10L,
        )
        assertEquals(MacroMagnifierPolicy.initialState(), MacroMagnifierPolicy.onAutoFocusReset(interacting))

        val pending = MacroMagnifierPolicy.onStepButtonClick(
            interacting, macroActive = true, nowMs = 20L,
        )
        val closed = MacroMagnifierPolicy.onAutoFocusReset(pending)
        assertFalse(closed.visible)
        assertNull(closed.hideDeadlineMs)
        assertEquals(closed, MacroMagnifierPolicy.onTimeoutTick(closed, nowMs = Long.MAX_VALUE))
    }

    @Test
    fun exitMacroAndBackgroundCloseImmediatelyAndNeverReopenFromOldTimeout() {
        val pending = MacroMagnifierPolicy.onStepButtonClick(
            MacroMagnifierPolicy.initialState(), macroActive = true, nowMs = 100L, autoHideDelayMs = 50L,
        )
        val afterExit = MacroMagnifierPolicy.onExitMacro(pending)
        assertFalse(afterExit.visible)
        assertFalse(MacroMagnifierPolicy.onTimeoutTick(afterExit, nowMs = 10_000L).visible)

        val afterBg = MacroMagnifierPolicy.onBackground(pending)
        assertFalse(afterBg.visible)
        assertNull(afterBg.hideDeadlineMs)
    }

    @Test
    fun modeSwitchAndMacroInactiveFlagCloseWindowDeterministically() {
        val pending = MacroMagnifierPolicy.onStepButtonClick(
            MacroMagnifierPolicy.initialState(), macroActive = true, nowMs = 100L,
        )
        assertEquals(pending, MacroMagnifierPolicy.onModeSwitch(pending, modeChanged = false, macroActive = true))
        assertFalse(MacroMagnifierPolicy.onModeSwitch(pending, modeChanged = true, macroActive = true).visible)
        assertFalse(MacroMagnifierPolicy.onModeSwitch(pending, modeChanged = false, macroActive = false).visible)
    }

    @Test
    fun negativeClockAndDelayAndHugeDelayAreClampedWithoutOverflow() {
        val negativeClock = MacroMagnifierPolicy.onStepButtonClick(
            MacroMagnifierPolicy.initialState(), macroActive = true, nowMs = -50L, autoHideDelayMs = -100L,
        )
        assertEquals(0L, negativeClock.hideDeadlineMs)
        assertFalse(MacroMagnifierPolicy.onTimeoutTick(negativeClock, nowMs = 0L).visible)

        val clampedDelay = MacroMagnifierPolicy.onStepButtonClick(
            MacroMagnifierPolicy.initialState(), macroActive = true, nowMs = 1000L,
            autoHideDelayMs = Long.MAX_VALUE,
        )
        assertEquals(1000L + MacroMagnifierPolicy.MAX_AUTO_HIDE_DELAY_MS, clampedDelay.hideDeadlineMs)

        val nearOverflow = MacroMagnifierPolicy.onStepButtonClick(
            clampedDelay, macroActive = true, nowMs = Long.MAX_VALUE - 1L, autoHideDelayMs = 100L,
        )
        assertEquals(Long.MAX_VALUE, nearOverflow.hideDeadlineMs)
    }

    @Test
    fun backwardsClockSkewDoesNotScheduleDeadlineBeforeLastInteraction() {
        val first = MacroMagnifierPolicy.onStepButtonClick(
            MacroMagnifierPolicy.initialState(), macroActive = true, nowMs = 5000L, autoHideDelayMs = 1000L,
        )
        val skewed = MacroMagnifierPolicy.onStepButtonClick(first, macroActive = true, nowMs = 1000L, autoHideDelayMs = 1000L)
        assertEquals(6000L, skewed.hideDeadlineMs)
        assertTrue(MacroMagnifierPolicy.onTimeoutTick(skewed, nowMs = 5999L).visible)
        assertFalse(MacroMagnifierPolicy.onTimeoutTick(skewed, nowMs = 6000L).visible)
    }
}
