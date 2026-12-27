package fam.agentcam.kamera.core.agent

/**
 * Snapshot of camera hardware parameters managed by One-Shot Agent Auto-Tune.
 * Color LUT/recipes are intentionally excluded — Agent tunes optical/exposure/AF/AWB capture fidelity only.
 */
data class AgentCameraSnapshot(
    val exposureCompensationSteps: Int = 0,
    val isIsoAuto: Boolean = true,
    val iso: Int = 100,
    val isShutterAuto: Boolean = true,
    val shutterSpeedNs: Long = 0L,
    val minShutterFloorNs: Long = 0L,
    val isApertureAuto: Boolean = true,
    val physicalAperture: Float? = null,
    val focusPointX: Float? = null,
    val focusPointY: Float? = null,
    val preserveWeirdLight: Boolean = false,
    val awbKelvin: Int? = null,
)

enum class AgentTunePhase {
    /** No active one-shot agent anchor. */
    IDLE,
    /** S1: Agent just applied one-shot tune; user has NOT manually tweaked yet. Button = "还原原始" (→ S0). */
    TUNED_CLEAN,
    /** S2: User manually tweaked after S1. Button = "还原智能处理" (→ S1). */
    USER_MODIFIED,
    /** S0 (A/B): User tapped "还原原始" from S1. Button = "恢复智能处理" (→ S1). */
    REVERTED_TO_RAW,
}

data class AgentTuneUiState(
    val phase: AgentTunePhase = AgentTunePhase.IDLE,
    val baselineS0: AgentCameraSnapshot? = null,
    val tunedS1: AgentCameraSnapshot? = null,
    val summaryCue: String? = null,
    val isCollapsedToBadge: Boolean = false,
    val lastInteractionMs: Long = 0L,
) {
    val isVisible: Boolean
        get() = phase != AgentTunePhase.IDLE && baselineS0 != null && tunedS1 != null

    val revertButtonLabelZh: String
        get() = when (phase) {
            AgentTunePhase.TUNED_CLEAN -> "还原原始"
            AgentTunePhase.USER_MODIFIED -> "还原智能处理"
            AgentTunePhase.REVERTED_TO_RAW -> "恢复智能处理"
            AgentTunePhase.IDLE -> ""
        }
}

sealed class AgentStateTransition {
    data class ApplySnapshot(
        val nextState: AgentTuneUiState,
        val snapshotToApply: AgentCameraSnapshot,
    ) : AgentStateTransition()

    data class UpdateUiOnly(
        val nextState: AgentTuneUiState,
    ) : AgentStateTransition()

    /**
     * Returned when a physical two-stage shutter half-press arrives while S1 or S2 is already active:
     * prevents pressing the physical shutter to capture from overwriting the user's manual tweaks!
     */
    data class NoOpGuard(
        val currentState: AgentTuneUiState,
    ) : AgentStateTransition()
}

/**
 * Pure Kotlin deterministic state machine for Kamera's signature
 * "One-Shot Full-Capability Auto-Tune + Dual-State Reversible Anchor" (S0 ↔ S1 ↔ S2).
 *
 * Rules:
 * 1. Manual trigger only (physical shutter half-press OR explicit Agent tune button) in both Snap & Pro.
 * 2. Two-stage physical shutter anti-overwrite: if phase is TUNED_CLEAN or USER_MODIFIED, another
 *    KEYCODE_FOCUS half-press is ignored by the Agent (only runs regular AF/capture) until capture
 *    completes or the user explicitly taps the Agent tune button.
 * 3. After S1 is applied:
 *    - Before manual tweak (TUNED_CLEAN): lower button shows "还原原始" -> restores S0 (REVERTED_TO_RAW).
 *    - From REVERTED_TO_RAW: button switches to "恢复智能处理" -> restores S1 (TUNED_CLEAN) for A/B compare.
 *    - After any manual tweak (USER_MODIFIED): button switches to "还原智能处理" -> restores S1 (TUNED_CLEAN).
 * 4. After 6 seconds of inactivity, the pill collapses into a subtle corner icon; tapping expands it.
 */
object AgentTuneStateMachine {

    const val COLLAPSE_TIMEOUT_MS: Long = 6_000L

    fun onManualTuneTriggered(
        current: AgentTuneUiState,
        liveBaseline: AgentCameraSnapshot,
        computedTuned: AgentCameraSnapshot,
        summaryCue: String,
        nowMs: Long,
        fromPhysicalHalfPress: Boolean,
    ): AgentStateTransition {
        // Hardware physics guard for Nubia Z70U two-stage physical shutter:
        // Pressing the shutter to take the photo ALWAYS emits KEYCODE_FOCUS before KEYCODE_CAMERA.
        // Never overwrite an active S1 or user-tweaked S2 on a follow-up half-press!
        if (fromPhysicalHalfPress &&
            (current.phase == AgentTunePhase.TUNED_CLEAN || current.phase == AgentTunePhase.USER_MODIFIED)
        ) {
            return AgentStateTransition.NoOpGuard(current)
        }

        val preservedS0 = if (current.phase == AgentTunePhase.IDLE) liveBaseline else (current.baselineS0 ?: liveBaseline)
        val next = AgentTuneUiState(
            phase = AgentTunePhase.TUNED_CLEAN,
            baselineS0 = preservedS0,
            tunedS1 = computedTuned,
            summaryCue = summaryCue,
            isCollapsedToBadge = false,
            lastInteractionMs = nowMs,
        )
        return AgentStateTransition.ApplySnapshot(next, computedTuned)
    }

    fun onUserManuallyTweaked(
        current: AgentTuneUiState,
        nowMs: Long,
    ): AgentStateTransition {
        if (current.phase == AgentTunePhase.IDLE || current.tunedS1 == null) {
            return AgentStateTransition.UpdateUiOnly(current)
        }
        val next = current.copy(
            phase = AgentTunePhase.USER_MODIFIED,
            isCollapsedToBadge = false,
            lastInteractionMs = nowMs,
        )
        return AgentStateTransition.UpdateUiOnly(next)
    }

    fun onRevertButtonTapped(
        current: AgentTuneUiState,
        nowMs: Long,
    ): AgentStateTransition {
        val s0 = current.baselineS0 ?: return AgentStateTransition.UpdateUiOnly(current)
        val s1 = current.tunedS1 ?: return AgentStateTransition.UpdateUiOnly(current)
        return when (current.phase) {
            AgentTunePhase.TUNED_CLEAN -> {
                val next = current.copy(
                    phase = AgentTunePhase.REVERTED_TO_RAW,
                    isCollapsedToBadge = false,
                    lastInteractionMs = nowMs,
                )
                AgentStateTransition.ApplySnapshot(next, s0)
            }
            AgentTunePhase.USER_MODIFIED,
            AgentTunePhase.REVERTED_TO_RAW -> {
                val next = current.copy(
                    phase = AgentTunePhase.TUNED_CLEAN,
                    isCollapsedToBadge = false,
                    lastInteractionMs = nowMs,
                )
                AgentStateTransition.ApplySnapshot(next, s1)
            }
            AgentTunePhase.IDLE -> AgentStateTransition.UpdateUiOnly(current)
        }
    }

    fun onInactivityTick(current: AgentTuneUiState, nowMs: Long): AgentTuneUiState {
        if (!current.isVisible || current.isCollapsedToBadge) return current
        return if (nowMs - current.lastInteractionMs >= COLLAPSE_TIMEOUT_MS) {
            current.copy(isCollapsedToBadge = true)
        } else {
            current
        }
    }

    fun onExpandFromCornerBadge(current: AgentTuneUiState, nowMs: Long): AgentTuneUiState {
        if (!current.isVisible) return current
        return current.copy(isCollapsedToBadge = false, lastInteractionMs = nowMs)
    }

    fun onCaptureCompleted(): AgentTuneUiState = AgentTuneUiState()

    fun onReset(): AgentTuneUiState = AgentTuneUiState()
}
