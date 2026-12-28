package fam.agentcam.kamera.core.agent

import fam.agentcam.kamera.core.color.ColorRecipe
import java.util.Locale
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.roundToInt

/**
 * Layer 3 local solver: re-judges scene color & elements on top of [FilterMean] (滤镜均量) and
 * [PresetDelta] (预设修正量，即预设完整 8 项调色参数组) to produce a total-amount correction ([HostPlan]).
 *
 * Charter v2 §1.1: PresetDelta is the single source of preset color parameters (no extra baseRecipe
 * stacking) and never writes EV/ISO/shutter/aperture. Exposure EV comes only from scene re-judgement
 * and IntentSpec.intentTag.
 *
 * Used directly as the SIMPLE_LOCAL (Snap) deterministic corrector, and as the mandatory local
 * safety clamp for LLM-proposed plans in LLM_ASSISTED (Pro) mode.
 */
object HostTotalCorrector {

    private const val SEC_NS: Long = 1_000_000_000L
    private val LN2: Float = ln(2.0).toFloat()

    fun computeLocalPlan(
        filter: FilterMean,
        preset: PresetDelta,
        scene: SceneSignals,
        intent: IntentSpec,
        hw: HardwareEnvelope,
    ): HostPlan {
        val rationales = mutableListOf<String>()
        val tag = intent.intentTag

        val isoMin = minOf(hw.isoMin, hw.isoMax).coerceAtLeast(1)
        val isoMax = maxOf(hw.isoMin, hw.isoMax).coerceAtLeast(isoMin)
        val shMin = minOf(hw.exposureTimeLowerNs, hw.exposureTimeUpperNs).coerceAtLeast(1L)
        val shMax = maxOf(hw.exposureTimeLowerNs, hw.exposureTimeUpperNs).coerceAtLeast(shMin)
        val evMin = minOf(hw.evMinSteps, hw.evMaxSteps)
        val evMax = maxOf(hw.evMinSteps, hw.evMaxSteps)
        val evStep = if (hw.evStep.isFinite() && hw.evStep >= 0.05f) hw.evStep else (1f / 3f)

        val meanLuma = hostFinite(scene.meanLuma, 0.5f).coerceIn(0f, 1f)
        val subjectLuma = scene.subjectLuma?.takeIf { it.isFinite() && it > 0f }?.coerceIn(0.02f, 1f)
        val highFrac = hostFinite(scene.highlightClippedFraction, 0f).coerceIn(0f, 1f)
        val lowFrac = hostFinite(scene.shadowCrushedFraction, 0f).coerceIn(0f, 1f)
        val motionScore = hostFinite(scene.subjectMotionScore, 0f).coerceIn(0f, 1f)
        val shakeRad = hostFinite(scene.cameraShakeRadPerSec, 0f).coerceAtLeast(0f)

        // ---- 1. Exposure re-judgement: subject brightness first (never darken faces for sky) ----
        val deltaEv: Float
        if (subjectLuma != null) {
            val targetLuma = when (tag) {
                IntentSpec.INTENT_PROTECT_HIGHLIGHTS -> 0.44f
                IntentSpec.INTENT_PORTRAIT_BOKEH -> 0.50f
                else -> 0.48f
            }
            deltaEv = (ln(targetLuma / subjectLuma) / LN2).coerceIn(-1.5f, 2.0f)
            if (highFrac > 0.07f && subjectLuma < targetLuma) {
                rationales += "逆光/大光比：放弃全图压高光负补偿，优先保主体亮度"
            }
        } else {
            val baseEv = when {
                highFrac > 0.14f && meanLuma > 0.52f -> -0.67f
                highFrac > 0.07f && meanLuma > 0.45f -> -0.33f
                meanLuma < 0.22f && highFrac < 0.01f && lowFrac > 0.35f -> 0.33f
                else -> 0f
            }
            deltaEv = if (tag == IntentSpec.INTENT_PROTECT_HIGHLIGHTS && baseEv < 0f) baseEv * 1.3f else baseEv
            if (deltaEv != 0f) {
                rationales += if (deltaEv < 0f) "无明显主体，全局高光保护测光" else "无明显主体，暗部补偿测光"
            }
        }
        // Charter v2 §1.1: color presets never write EV; EV comes only from scene re-judgement + intent.
        val targetEvSteps = (hw.currentExposureCompSteps + (deltaEv / evStep).roundToInt())
            .coerceIn(evMin, evMax)
        val actualEv = (targetEvSteps - hw.currentExposureCompSteps) * evStep
        if (kotlin.math.abs(actualEv) >= 0.05f) {
            rationales += String.format(Locale.US, "曝光补偿总量调整 %+.2fEV", actualEv)
        }

        // ---- 2. Shutter & ISO envelope (subject motion separate from hand shake) ----
        val focal = scene.equivalentFocalMm.coerceIn(14, 400).toFloat()
        val oisFactor = if (scene.hasOis) 0.55f else 1.0f
        val shakeMultiplier = when {
            shakeRad < 0.08f -> 1.0f
            shakeRad < 0.25f -> 1.5f
            shakeRad < 0.60f -> 2.4f
            else -> 3.5f
        }
        val shakeDenom = (focal * oisFactor * shakeMultiplier).coerceIn(15f, 1000f)
        val shakeNs = (SEC_NS.toDouble() / shakeDenom).toLong()
        val subjectNs = when {
            motionScore < 0.15f -> 0L
            motionScore < 0.35f -> SEC_NS / 125L
            motionScore < 0.65f -> SEC_NS / 250L
            else -> SEC_NS / 500L
        }

        var isoCeiling = isoMax
        // maxShutterDurationNs is a maximum exposure-time ceiling: tighter constraints -> SMALLER ns value.
        var intentMaxDurationNs = shMax
        if (tag == IntentSpec.INTENT_MOTION_FREEZE) {
            intentMaxDurationNs = SEC_NS / 500L
            isoCeiling = isoMax
            rationales += "定格运动意图：曝光时间不超过 1/500s，允许提高 ISO 换快门"
        } else if (tag == IntentSpec.INTENT_CLEAN_LOW_NOISE && motionScore < 0.15f) {
            isoCeiling = minOf(isoMax, 800)
            rationales += "低噪静物意图：收紧 ISO 上限至 ≤$isoCeiling 优先纯净画质"
        }
        if (subjectNs in 1 until shakeNs && motionScore >= 0.35f) {
            val denom = (SEC_NS / subjectNs).coerceAtLeast(1L)
            rationales += "识别到被摄体运动（非手抖）：安全曝光时间收紧至 1/${denom}s"
        }
        val maxShutterDurationNs = minOf(shakeNs, subjectNs.takeIf { it > 0L } ?: shMax, intentMaxDurationNs)
            .coerceIn(shMin, shMax)

        // ---- 3. Capture strategy: default single-fast, auto multi-frame only in very dark still scenes ----
        val strategy = when {
            tag == IntentSpec.INTENT_MOTION_FREEZE -> HostCaptureStrategy.SINGLE_FAST
            meanLuma < 0.20f && motionScore < 0.35f -> HostCaptureStrategy.MULTI_MERGE
            else -> HostCaptureStrategy.SINGLE_FAST
        }
        if (strategy == HostCaptureStrategy.MULTI_MERGE) {
            rationales += "环境极暗且主体较静：自动切入多帧合并降噪（日常默认保持单帧极速）"
        }

        // ---- 4. Aperture (optical feel) ----
        val stops = hw.apertureStops.filter { it.isFinite() && it > 0f }.distinct().sorted()
        var aperture: Float? = null
        if (stops.size > 1) {
            aperture = when {
                meanLuma < 0.24f -> stops.first() // widest f-number
                tag == IntentSpec.INTENT_PORTRAIT_BOKEH -> nearestStop(stops, 1.59f)
                scene.faceCount == 1 && hostFinite(scene.subjectDepthSeparation, 0f) >= 0.15f ->
                    nearestStop(stops, 1.59f)
                scene.faceCount >= 2 -> nearestStop(stops, 2.8f)
                scene.faceCount == 0 && meanLuma > 0.35f -> stops.last() // narrowest f-number
                else -> null
            }
            if (aperture != null) {
                rationales += "光圈目标调整至 f/${formatF(aperture)}（光学景深适配）"
            }
        }

        // ---- 5. White balance & weird-light handling ----
        var preserveWeirdLight = false
        var targetWbKelvin: Int? = null
        var lutIntensity = hostFinite(filter.baseLutMix + preset.lutMixBias, 1f).coerceIn(0f, 1f)

        // Single source of truth for the 8 preset color parameters (no baseRecipe double-add).
        var temperature = preset.temperature
        var tint = preset.tint
        var contrast = preset.contrast
        var highlights = preset.highlights
        var shadows = preset.shadows
        var saturation = preset.saturation
        var fade = preset.fade
        var grain = preset.grain

        val dominance = hostFinite(scene.weirdLightDominance, 0f).coerceIn(0f, 1f)
        if (tag == IntentSpec.INTENT_NEUTRALIZE_LIGHT) {
            preserveWeirdLight = false
            val estK = scene.ambientKelvinEstimate?.takeIf { it.isFinite() && it > 0f }?.toInt()
            targetWbKelvin = (estK ?: 4800).coerceIn(2500, 10000)
            rationales += "还原正常白平衡意图：按现场光源估算设为 ${targetWbKelvin}K，关闭怪光软衰减"
        } else if (scene.isWeirdLight) {
            preserveWeirdLight = true
            targetWbKelvin = null
            val keepFactor = (if (tag == IntentSpec.INTENT_AMBIENCE_KEEP) 1f - 0.25f * dominance else 1f - 0.5f * dominance)
                .coerceIn(0.35f, 1f)
            lutIntensity *= keepFactor
            // Renderers compute satFactor = max(0, 1 + saturation); scale satFactor itself so negative
            // (desaturated) saturation also loses chroma instead of moving back toward color.
            saturation = ((1f + saturation) * (1f - 0.4f * dominance)).coerceAtLeast(0f) - 1f
            rationales += "保留现场灯光氛围：开启怪光保护，软衰减 LUT 与饱和度防止彩色高光溢出变脏"
        }

        // ---- 6. Recipe total-amount guards on top of mean + preset delta ----
        if (highFrac > 0.10f) {
            highlights -= (highFrac * 0.8f).coerceIn(0f, 0.3f)
            rationales += "高光溢出明显：配方高光负向压回以保留亮部过渡"
        }
        if (meanLuma < 0.25f) {
            if (contrast > 0f) contrast *= 0.6f
            grain *= 0.5f
            if (lowFrac > 0.20f) shadows += 0.08f
            rationales += "暗光防脏保护：收敛正对比与颗粒，避免风格化放大暗部噪点"
        }

        val finalRecipe = sanitizeHostRecipe(
            ColorRecipe.IDENTITY.copy(
                temperature = temperature,
                tint = tint,
                contrast = contrast,
                highlights = highlights,
                shadows = shadows,
                saturation = saturation,
                fade = fade,
                grain = grain,
                baseLutId = filter.lookId,
            )
        )

        return clampPlanToEnvelope(
            HostPlan(
                strategy = strategy,
                exposureCompSteps = targetEvSteps,
                isoCeiling = isoCeiling,
                maxShutterDurationNs = maxShutterDurationNs,
                targetAperture = aperture,
                targetWbKelvin = targetWbKelvin,
                preserveWeirdLight = preserveWeirdLight,
                selectedLookId = filter.lookId,
                lutIntensity = lutIntensity.coerceIn(0f, 1f),
                recipe = finalRecipe,
                rationale = rationales,
            ),
            hw,
        )
    }

    /** Mandatory guardrail for any external/LLM-proposed HostPlan before touching hardware. */
    fun clampPlanToEnvelope(plan: HostPlan, hw: HardwareEnvelope): HostPlan {
        val isoMin = minOf(hw.isoMin, hw.isoMax).coerceAtLeast(1)
        val isoMax = maxOf(hw.isoMin, hw.isoMax).coerceAtLeast(isoMin)
        val shMin = minOf(hw.exposureTimeLowerNs, hw.exposureTimeUpperNs).coerceAtLeast(1L)
        val shMax = maxOf(hw.exposureTimeLowerNs, hw.exposureTimeUpperNs).coerceAtLeast(shMin)
        val evMin = minOf(hw.evMinSteps, hw.evMaxSteps)
        val evMax = maxOf(hw.evMinSteps, hw.evMaxSteps)
        val stops = hw.apertureStops.filter { it.isFinite() && it > 0f }.distinct().sorted()

        val safeAperture = plan.targetAperture
            ?.takeIf { it.isFinite() && it > 0f }
            ?.let { raw -> if (stops.isNotEmpty()) stops.minByOrNull { abs(it - raw) } else null }

        val fx = plan.focusX
        val fy = plan.focusY
        val hasFocus = fx != null && fy != null && fx.isFinite() && fy.isFinite()

        val cleanReasons = plan.rationale
            .filter { it.isNotBlank() }
            .map { it.trim().take(120) }

        return plan.copy(
            exposureCompSteps = plan.exposureCompSteps.coerceIn(evMin, evMax),
            isoCeiling = plan.isoCeiling.coerceIn(isoMin, isoMax),
            maxShutterDurationNs = plan.maxShutterDurationNs.coerceIn(shMin, shMax),
            targetAperture = safeAperture,
            targetWbKelvin = plan.targetWbKelvin?.coerceIn(2000, 12000),
            lutIntensity = hostFinite(plan.lutIntensity, 1f).coerceIn(0f, 1f),
            recipe = sanitizeHostRecipe(plan.recipe),
            rationale = cleanReasons.ifEmpty { listOf("已完成托管参数安全校验") },
            focusX = if (hasFocus) fx.coerceIn(0f, 1f) else null,
            focusY = if (hasFocus) fy.coerceIn(0f, 1f) else null,
        )
    }

    private fun nearestStop(stops: List<Float>, target: Float): Float =
        stops.minByOrNull { abs(it - target) } ?: stops.first()

    private fun formatF(f: Float): String =
        if (abs(f - f.toInt()) < 0.05f) "${f.toInt()}.0"
        else String.format(Locale.US, "%.2f", f).trimEnd('0').trimEnd('.')
}
