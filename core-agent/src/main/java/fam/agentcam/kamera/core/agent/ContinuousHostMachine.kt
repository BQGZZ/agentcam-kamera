package fam.agentcam.kamera.core.agent

import fam.agentcam.kamera.core.color.ColorRecipe
import kotlin.math.abs

/** Immutable snapshot of hardware + color-pipeline settings used for baseline and application. */
data class HostHardwareSnapshot(
    val exposureCompSteps: Int = 0,
    val iso: Int = 100,
    val isIsoAuto: Boolean = true,
    val isoCeiling: Int = 6400,
    val shutterNs: Long = 10_000_000L,
    val isShutterAuto: Boolean = true,
    val maxShutterDurationNs: Long = 0L,
    val aperture: Float? = null,
    val isApertureAuto: Boolean = true,
    val focusX: Float? = null,
    val focusY: Float? = null,
    val wbKelvin: Int = 5200,
    val isAwbAuto: Boolean = true,
    val lookId: String? = null,
    val lutIntensity: Float = 1f,
    val recipe: ColorRecipe? = null,
    val preserveWeirdLight: Boolean = false,
    val strategy: HostCaptureStrategy = HostCaptureStrategy.SINGLE_FAST,
)

/** Immutable session state for continuous hosting (H2B: persists across captures until stopped). */
data class HostSessionState(
    val active: Boolean = false,
    val intent: IntentSpec = IntentSpec(),
    val baselineSnapshot: HostHardwareSnapshot? = null,
    val lastAppliedSnapshot: HostHardwareSnapshot? = null,
    val owners: Map<HostParam, HostParamOwner> = HostParam.entries.associateWith { HostParamOwner.AGENT },
    val summaryLines: List<String> = emptyList(),
    val lastLlmCallMs: Long = 0L,
    val lastSceneSignature: String = "",
    val startedAtMs: Long = 0L,
) {
    fun isOwnedByAgent(param: HostParam): Boolean =
        active && owners[param] == HostParamOwner.AGENT

    val userHeldParams: Set<HostParam>
        get() = HostParam.entries.filterTo(linkedSetOf()) { owners[it] == HostParamOwner.USER }

    val hasAgentControlledParams: Boolean
        get() = active && owners.values.any { it == HostParamOwner.AGENT }
}

/**
 * Continuous Host state machine (H2B + H3C):
 * - Keeps hosting across shots until explicitly stopped.
 * - User manual tweak on any parameter transfers ONLY that parameter to USER ownership permanently
 *   for this session; the Host never writes USER-owned channels again.
 * - Deadband hysteresis prevents small measurement noise from oscillating camera parameters.
 * - Full non-truncated rationale summary, no mid-session modal prompts.
 */
object ContinuousHostMachine {

    const val LLM_MIN_INTERVAL_MS: Long = 6_000L
    const val LLM_FORCE_COOLDOWN_MS: Long = 1_500L
    const val WB_DEADBAND_K: Int = 250
    const val LUT_DEADBAND: Float = 0.04f
    const val APERTURE_DEADBAND: Float = 0.05f
    const val SHUTTER_RELATIVE_DEADBAND: Double = 0.05

    private val PARAM_LABELS: Map<HostParam, String> = mapOf(
        HostParam.EXPOSURE_COMP to "曝光补偿",
        HostParam.ISO to "ISO",
        HostParam.SHUTTER to "快门",
        HostParam.APERTURE to "光圈",
        HostParam.FOCUS to "对焦",
        HostParam.WHITE_BALANCE to "白平衡",
        HostParam.FILTER_LOOK to "滤镜基底",
        HostParam.RECIPE_PARAMS to "配方参数",
        HostParam.LUT_INTENSITY to "滤镜强度",
        HostParam.WEIRD_LIGHT_GUARD to "怪光保护",
        HostParam.CAPTURE_STRATEGY to "多帧策略",
    )

    fun start(baseline: HostHardwareSnapshot, intent: IntentSpec, nowMs: Long): HostSessionState =
        HostSessionState(
            active = true,
            intent = intent,
            baselineSnapshot = baseline,
            lastAppliedSnapshot = baseline,
            owners = HostParam.entries.associateWith { HostParamOwner.AGENT },
            summaryLines = listOf("托管已开启：${intentSummary(intent)}，后续不再弹窗打断"),
            startedAtMs = nowMs,
        )

    /**
     * H2B: hand over specific manually-touched channels to USER; never spam duplicate notes.
     * H3C: the summary note always lists ALL USER-held channels (not only newly added ones).
     */
    fun onUserManualTouch(state: HostSessionState, params: Collection<HostParam>): HostSessionState {
        if (!state.active) return state
        val newlyHeld = params.filter { it in PARAM_LABELS && state.owners[it] != HostParamOwner.USER }
        if (newlyHeld.isEmpty()) return state
        val nextOwners = state.owners.toMutableMap().apply {
            newlyHeld.forEach { put(it, HostParamOwner.USER) }
        }
        val labels = HostParam.entries
            .filter { nextOwners[it] == HostParamOwner.USER }
            .map { PARAM_LABELS.getValue(it) }
            .joinToString("、")
        val updatedNotes = state.summaryLines.filterNot { it.startsWith(USER_HELD_NOTE_PREFIX) } +
            "${USER_HELD_NOTE_PREFIX}${labels}"
        return state.copy(owners = nextOwners, summaryLines = updatedNotes)
    }

    /**
     * Applies a proposed plan to current hardware snapshot honoring per-parameter ownership and
     * deadbands. USER-owned channels always output [current] values untouched.
     */
    fun onPlanReady(
        state: HostSessionState,
        proposed: HostPlan,
        current: HostHardwareSnapshot,
    ): Pair<HostSessionState, HostHardwareSnapshot> {
        if (!state.active) return state to current

        val nextExposure = if (state.isOwnedByAgent(HostParam.EXPOSURE_COMP)) {
            proposed.exposureCompSteps
        } else current.exposureCompSteps

        val nextIsoCeiling = if (state.isOwnedByAgent(HostParam.ISO)) {
            proposed.isoCeiling
        } else current.isoCeiling

        val nextMinShutter = if (state.isOwnedByAgent(HostParam.SHUTTER)) {
            applyRelativeDeadband(proposed.maxShutterDurationNs, current.maxShutterDurationNs)
        } else current.maxShutterDurationNs

        val nextAperturePair = if (state.isOwnedByAgent(HostParam.APERTURE)) {
            val target = proposed.targetAperture
            if (target == null) {
                Pair(current.aperture, true)
            } else {
                val curA = current.aperture
                if (!current.isApertureAuto && curA != null && abs(target - curA) < APERTURE_DEADBAND) {
                    Pair(curA, false)
                } else {
                    Pair(target, false)
                }
            }
        } else {
            Pair(current.aperture, current.isApertureAuto)
        }

        val nextFocusPair = if (state.isOwnedByAgent(HostParam.FOCUS)) {
            val fx = proposed.focusX
            val fy = proposed.focusY
            if (fx != null && fy != null) Pair(fx, fy) else Pair(current.focusX, current.focusY)
        } else {
            Pair(current.focusX, current.focusY)
        }

        val nextWbPair = if (state.isOwnedByAgent(HostParam.WHITE_BALANCE)) {
            val targetK = proposed.targetWbKelvin
            if (targetK == null) {
                Pair(current.wbKelvin, true)
            } else if (!current.isAwbAuto && abs(targetK - current.wbKelvin) < WB_DEADBAND_K) {
                Pair(current.wbKelvin, false)
            } else {
                Pair(targetK, false)
            }
        } else {
            Pair(current.wbKelvin, current.isAwbAuto)
        }

        val nextLook = if (state.isOwnedByAgent(HostParam.FILTER_LOOK)) {
            proposed.selectedLookId
        } else current.lookId

        val nextRecipe = if (state.isOwnedByAgent(HostParam.RECIPE_PARAMS)) {
            proposed.recipe
        } else current.recipe

        val nextLutIntensity = if (state.isOwnedByAgent(HostParam.LUT_INTENSITY)) {
            val raw = proposed.lutIntensity.coerceIn(0f, 1f)
            if (abs(raw - current.lutIntensity) < LUT_DEADBAND) current.lutIntensity else raw
        } else current.lutIntensity

        val nextWeirdLight = if (state.isOwnedByAgent(HostParam.WEIRD_LIGHT_GUARD)) {
            proposed.preserveWeirdLight
        } else current.preserveWeirdLight

        val nextStrategy = if (state.isOwnedByAgent(HostParam.CAPTURE_STRATEGY)) {
            proposed.strategy
        } else current.strategy

        val nextSnapshot = current.copy(
            exposureCompSteps = nextExposure,
            isoCeiling = nextIsoCeiling,
            maxShutterDurationNs = nextMinShutter,
            aperture = nextAperturePair.first,
            isApertureAuto = nextAperturePair.second,
            focusX = nextFocusPair.first,
            focusY = nextFocusPair.second,
            wbKelvin = nextWbPair.first,
            isAwbAuto = nextWbPair.second,
            lookId = nextLook,
            lutIntensity = nextLutIntensity,
            recipe = nextRecipe,
            preserveWeirdLight = nextWeirdLight,
            strategy = nextStrategy,
        )

        val baseNotes = proposed.rationale.filter { it.isNotBlank() }
        val held = state.userHeldParams
        val fullNotes = if (held.isNotEmpty()) {
            val labels = HostParam.entries.filter { it in held }.map { PARAM_LABELS.getValue(it) }.joinToString("、")
            baseNotes + "${USER_HELD_NOTE_PREFIX}$labels"
        } else {
            baseNotes
        }

        val nextState = state.copy(
            lastAppliedSnapshot = nextSnapshot,
            summaryLines = fullNotes.ifEmpty { listOf("托管持续观察中，当前无需调整") },
        )
        return nextState to nextSnapshot
    }

    /** H2B: capture completion NEVER exits hosting or resets hand-held parameter ownership. */
    fun onCaptureCompleted(state: HostSessionState): HostSessionState = state

    /** Stops hosting and keeps current camera parameters (no abrupt visual jump). */
    fun stopKeepingCurrent(state: HostSessionState): Pair<HostSessionState, HostHardwareSnapshot?> =
        Pair(HostSessionState(), state.lastAppliedSnapshot)

    /** Stops hosting and restores the exact S0 baseline captured at session start. */
    fun stopAndRevert(state: HostSessionState): Pair<HostSessionState, HostHardwareSnapshot?> =
        Pair(HostSessionState(), state.baselineSnapshot)

    /**
     * Fast/slow dual-brain gate: decides whether the slow LLM brain should run now.
     * Between LLM calls, local deterministic corrections keep adjusting agent-owned parameters.
     */
    fun shouldInvokeLlm(
        state: HostSessionState,
        sceneSignature: String,
        forceNewInstruction: Boolean = false,
        nowMs: Long,
        minIntervalMs: Long = LLM_MIN_INTERVAL_MS,
    ): Boolean {
        if (!state.active || state.intent.tier != HostTier.LLM_ASSISTED) return false
        if (!state.hasAgentControlledParams) return false
        if (state.lastLlmCallMs <= 0L) return true

        val elapsed = nowMs - state.lastLlmCallMs
        if (elapsed < 0L) return false
        if (forceNewInstruction) return elapsed >= LLM_FORCE_COOLDOWN_MS
        return elapsed >= minIntervalMs && sceneSignature != state.lastSceneSignature
    }

    fun onLlmInvoked(state: HostSessionState, sceneSignature: String, nowMs: Long): HostSessionState =
        state.copy(lastLlmCallMs = nowMs, lastSceneSignature = sceneSignature)

    private fun applyRelativeDeadband(candidate: Long, current: Long): Long {
        if (candidate <= 0L) return current
        if (current <= 0L) return candidate
        val rel = abs(candidate - current).toDouble() / current.toDouble()
        return if (rel < SHUTTER_RELATIVE_DEADBAND) current else candidate
    }

    private fun intentSummary(intent: IntentSpec): String = when (intent.tier) {
        HostTier.SIMPLE_LOCAL -> "本地简单分析纠正（意图 ${intent.intentTag}）"
        HostTier.LLM_ASSISTED -> {
            val cmd = intent.userInstruction?.trim().orEmpty()
            if (cmd.isEmpty()) "LLM 全方面托管（意图 ${intent.intentTag}）" else "LLM 托管：$cmd"
        }
    }

    private const val USER_HELD_NOTE_PREFIX = "手动保留项（托管不改动）："
}
