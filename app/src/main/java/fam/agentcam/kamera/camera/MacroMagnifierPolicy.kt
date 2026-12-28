// SPDX-FileCopyrightText: 2026 AgentKamera Contributors
// SPDX-License-Identifier: Apache-2.0

package fam.agentcam.kamera.camera

/**
 * Pure-JVM state machine for the 4x macro manual-focus magnifier window (#61).
 *
 * Read-only inventory of the existing `fam.agentcam.kamera.lut.FocusMagnifierGl` asset (untouched):
 * - Internal GLES 3.0 helper that crops the composed center preview (so LUT + focus peaking are both
 *   visible inside the crop) from GL_BACK into an RGB8 texture and draws it with a 4x magnification,
 *   0.48 short-edge window fraction, 180dp max outer size, 12dp margin and 1px-scaled border.
 * - It owns a GL texture and exposes draw(width, height, topInsetPx, drawTexture), release() and
 *   resetAfterContextLoss(); it must run on the GL render thread after scene draw and before swap.
 *
 * This policy owns ONLY deterministic visibility/timing decisions. GL rendering is intentionally
 * deferred in this PR until render-pass placement on Z70U is confirmed. Future local wiring maps callbacks
 * as follows (using a monotonic clock such as SystemClock.uptimeMillis()):
 * - Slider onValueChange         -> onSliderValueChange
 * - Slider onValueChangeFinished -> onSliderValueChangeFinished
 * - Discrete +/- chip onClick    -> onStepButtonClick (plain chips have no release callback, so each
 *   tap immediately arms the auto-hide deadline and repeated taps extend it)
 * - AF chip / macro exit / ON_PAUSE / ON_STOP / mode switch -> immediate-close transitions below.
 * - Frame tick on GL thread      -> onTimeoutTick
 */
object MacroMagnifierPolicy {

    const val DEFAULT_AUTO_HIDE_DELAY_MS: Long = 1200L
    const val MAX_AUTO_HIDE_DELAY_MS: Long = 10_000L
    const val MAGNIFICATION: Int = 4

    enum class Phase {
        /** Window not drawn; no pending deadline. */
        HIDDEN,
        /** User finger is actively dragging the MF slider; never auto-hide mid-drag. */
        INTERACTING,
        /** User released slider or tapped a +/- chip; hide once clock reaches deadline. */
        AWAITING_RELEASE_TIMEOUT,
    }

    data class State(
        val phase: Phase = Phase.HIDDEN,
        val hideDeadlineMs: Long? = null,
        val lastEventMs: Long = 0L,
    ) {
        val visible: Boolean get() = phase != Phase.HIDDEN
    }

    fun initialState(): State = State()

    /** Slider onValueChange: open immediately and keep alive while finger is down. */
    fun onSliderValueChange(
        state: State,
        macroActive: Boolean,
        nowMs: Long,
    ): State {
        if (!macroActive) return State()
        val t = monotonicNow(nowMs, state)
        return State(phase = Phase.INTERACTING, hideDeadlineMs = null, lastEventMs = t)
    }

    /** Slider onValueChangeFinished: schedule delayed hide from release time. */
    fun onSliderValueChangeFinished(
        state: State,
        macroActive: Boolean,
        nowMs: Long,
        autoHideDelayMs: Long = DEFAULT_AUTO_HIDE_DELAY_MS,
    ): State {
        if (!macroActive) return State()
        if (!state.visible) return State()
        return scheduleHide(state, nowMs, autoHideDelayMs)
    }

    /**
     * Discrete +/- chip click: open immediately and arm auto-hide without needing a release event.
     * Repeated taps push the deadline out from the latest tap (debounce).
     */
    fun onStepButtonClick(
        state: State,
        macroActive: Boolean,
        nowMs: Long,
        autoHideDelayMs: Long = DEFAULT_AUTO_HIDE_DELAY_MS,
    ): State {
        if (!macroActive) return State()
        return scheduleHide(state, nowMs, autoHideDelayMs)
    }

    /** Deterministic clock tick; safe to call every rendered frame. Never wakes a hidden window. */
    fun onTimeoutTick(state: State, nowMs: Long): State {
        if (state.phase != Phase.AWAITING_RELEASE_TIMEOUT) return state
        val deadline = state.hideDeadlineMs ?: return State()
        return if (nowMs >= deadline) State() else state
    }

    /** AF reset closes immediately and cancels any pending deadline. */
    fun onAutoFocusReset(state: State): State = State()

    /** Leaving macro closes immediately and never reopens from stale timeouts. */
    fun onExitMacro(state: State): State = State()

    /** Backgrounding the screen closes immediately so no magnifier survives camera teardown. */
    fun onBackground(state: State): State = State()

    /** Mode switch closes magnifier when mode actually changed; non-macro mode always forces hidden. */
    fun onModeSwitch(state: State, modeChanged: Boolean, macroActive: Boolean): State =
        if (modeChanged || !macroActive) State() else state

    private fun scheduleHide(state: State, nowMs: Long, autoHideDelayMs: Long): State {
        val t = monotonicNow(nowMs, state)
        val delay = autoHideDelayMs.coerceIn(0L, MAX_AUTO_HIDE_DELAY_MS)
        val deadline = if (Long.MAX_VALUE - t < delay) Long.MAX_VALUE else t + delay
        return State(phase = Phase.AWAITING_RELEASE_TIMEOUT, hideDeadlineMs = deadline, lastEventMs = t)
    }

    private fun monotonicNow(nowMs: Long, state: State): Long {
        val nonNegative = if (nowMs >= 0L) nowMs else 0L
        return if (state.visible && nonNegative < state.lastEventMs) state.lastEventMs else nonNegative
    }
}
