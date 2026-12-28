package fam.agentcam.kamera.core.agent

import fam.agentcam.kamera.core.color.ColorRecipe

/**
 * Controllable channels managed by the top-level Host (智能托管).
 * Every channel has an explicit owner so user tweaks can locally exit host control
 * without cancelling the rest of the ongoing session.
 */
enum class HostParam {
    EXPOSURE_COMP,
    ISO,
    SHUTTER,
    APERTURE,
    FOCUS,
    WHITE_BALANCE,
    FILTER_LOOK,
    RECIPE_PARAMS,
    LUT_INTENSITY,
    WEIRD_LIGHT_GUARD,
    CAPTURE_STRATEGY,
}

enum class HostParamOwner { AGENT, USER }

/** Capture acquisition strategies available to the Host. */
enum class HostCaptureStrategy { SINGLE_FAST, MULTI_MERGE, BRACKET_HDR, NIGHT_LONG }

/**
 * Host tier follows the active camera mode:
 * - SIMPLE_LOCAL (Snap / 普通模式): deterministic lightweight local correction, offline & fast.
 * - LLM_ASSISTED (Pro / 专业模式): L3 BYOK LLM + user instruction, backed by local guardrails & continuous local loop.
 */
enum class HostTier { SIMPLE_LOCAL, LLM_ASSISTED }

/** Pre-selected intent supplied before/during hosting (H3C: no mid-session modal prompts). */
data class IntentSpec(
    val tier: HostTier = HostTier.SIMPLE_LOCAL,
    val intentTag: String = INTENT_BALANCED,
    val userInstruction: String? = null,
) {
    companion object {
        const val INTENT_BALANCED = "balanced"
        const val INTENT_MOTION_FREEZE = "motion_freeze"
        const val INTENT_CLEAN_LOW_NOISE = "clean_low_noise"
        const val INTENT_PORTRAIT_BOKEH = "portrait_bokeh"
        const val INTENT_PROTECT_HIGHLIGHTS = "protect_highlights"
        const val INTENT_AMBIENCE_KEEP = "ambience_keep"
        const val INTENT_NEUTRALIZE_LIGHT = "neutralize_light"
    }
}

/**
 * Layer 1 of the color stack: 滤镜提供均量.
 * LUT / base look provides a uniform base tone & color mean independent of scene content.
 */
data class FilterMean(
    val lookId: String? = null,
    val baseLutMix: Float = 1f,
)

/**
 * Layer 2 of the color stack: 预设提供修正量（色彩预设的固定调色参数组）.
 *
 * Per AGENT_CHARTER.md v2 §1.1, a color preset supplies one complete fixed parameter sheet on top
 * of its base filter: these 8 fields ARE the preset's full color parameter group (NOT extra deltas
 * to be stacked on a second baseRecipe). Color presets NEVER carry or write ISO / shutter /
 * aperture / EV; exposure is decided solely by Host re-judgement and [IntentSpec.intentTag].
 * lutMixBias is an intensity bias over FilterMean.baseLutMix (final intensity clamped to 0..1).
 */
data class PresetDelta(
    val lutMixBias: Float = 0f,
    val temperature: Float = 0f,
    val tint: Float = 0f,
    val contrast: Float = 0f,
    val highlights: Float = 0f,
    val shadows: Float = 0f,
    val saturation: Float = 0f,
    val fade: Float = 0f,
    val grain: Float = 0f,
)

/** Re-judgement inputs: scene color + subject/element perception (distinct from camera shake). */
data class SceneSignals(
    val meanLuma: Float = 0.5f,
    val subjectLuma: Float? = null,
    val highlightClippedFraction: Float = 0f,
    val shadowCrushedFraction: Float = 0f,
    val isWeirdLight: Boolean = false,
    val weirdLightDominance: Float = 0f,
    val ambientKelvinEstimate: Float? = null,
    val subjectDepthSeparation: Float = 0f,
    val subjectMotionScore: Float = 0f,
    val cameraShakeRadPerSec: Float = 0f,
    val faceCount: Int = 0,
    val equivalentFocalMm: Int = 35,
    val hasOis: Boolean = true,
    val sceneSignature: String = "generic",
)

/** Physical hardware envelope & current readout used to bound and reference the plan. */
data class HardwareEnvelope(
    val isoMin: Int = 50,
    val isoMax: Int = 6400,
    val exposureTimeLowerNs: Long = 100_000L,
    val exposureTimeUpperNs: Long = 2_000_000_000L,
    val apertureStops: List<Float> = emptyList(),
    val evMinSteps: Int = -12,
    val evMaxSteps: Int = 12,
    val evStep: Float = 1f / 3f,
    val currentExposureCompSteps: Int = 0,
    val currentIso: Int = 100,
    val currentShutterNs: Long = 10_000_000L,
    val currentAperture: Float? = null,
    val currentWbKelvin: Int = 5200,
    val currentLutIntensity: Float = 1f,
)

/**
 * Layer 3 output: 托管对画面色彩和元素的再判断与总量纠正结果.
 * rationale keeps every reason (never truncated to 2 like legacy one-shot).
 */
data class HostPlan(
    val strategy: HostCaptureStrategy,
    val exposureCompSteps: Int,
    val isoCeiling: Int,
    val maxShutterDurationNs: Long,
    val targetAperture: Float?,
    val targetWbKelvin: Int?,
    val preserveWeirdLight: Boolean,
    val selectedLookId: String?,
    val lutIntensity: Float,
    val recipe: ColorRecipe,
    val rationale: List<String>,
    val focusX: Float? = null,
    val focusY: Float? = null,
)

internal fun hostFinite(v: Float, fallback: Float): Float = if (v.isFinite()) v else fallback

/** ColorRecipe.clamped() clamps ranges but passes NaN through coerceIn; sanitize non-finite first. */
internal fun sanitizeHostRecipe(recipe: ColorRecipe): ColorRecipe = recipe.copy(
    temperature = hostFinite(recipe.temperature, 0f),
    tint = hostFinite(recipe.tint, 0f),
    contrast = hostFinite(recipe.contrast, 0f),
    highlights = hostFinite(recipe.highlights, 0f),
    shadows = hostFinite(recipe.shadows, 0f),
    saturation = hostFinite(recipe.saturation, 0f),
    fade = hostFinite(recipe.fade, 0f),
    grain = hostFinite(recipe.grain, 0f),
).clamped()
