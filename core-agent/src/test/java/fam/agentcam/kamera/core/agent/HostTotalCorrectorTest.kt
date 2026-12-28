package fam.agentcam.kamera.core.agent

import fam.agentcam.kamera.core.color.ColorRecipe
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HostTotalCorrectorTest {

    private val defaultHw = HardwareEnvelope(
        isoMin = 50,
        isoMax = 6400,
        apertureStops = listOf(1.59f, 2.0f, 2.8f, 4.0f),
        currentExposureCompSteps = 0,
    )

    @Test
    fun backlitDarkSubjectLiftsEvInsteadOfDarkeningFace() {
        val scene = SceneSignals(
            meanLuma = 0.62f,
            subjectLuma = 0.20f,
            highlightClippedFraction = 0.20f,
            faceCount = 1,
            subjectDepthSeparation = 0.3f,
        )
        val plan = HostTotalCorrector.computeLocalPlan(
            FilterMean(), PresetDelta(), scene, IntentSpec(), defaultHw,
        )
        assertTrue("dark face must receive positive EV compensation, got ${plan.exposureCompSteps}", plan.exposureCompSteps > 0)
        assertEquals(HostCaptureStrategy.SINGLE_FAST, plan.strategy)
        assertTrue(plan.rationale.any { it.contains("逆光") || it.contains("优先保主体") || it.contains("曝光补偿") })
        // Aperture reason must not be truncated away (legacy take(2) dropped it)
        assertTrue(plan.rationale.any { it.contains("光圈目标") })
        assertTrue(plan.rationale.size >= 3)
    }

    @Test
    fun extremeLowLightAutoMultiFrameButDailyAndMovingSubjectsStaySingle() {
        val darkStill = HostTotalCorrector.computeLocalPlan(
            FilterMean(), PresetDelta(),
            SceneSignals(meanLuma = 0.12f, subjectMotionScore = 0.0f),
            IntentSpec(), defaultHw,
        )
        assertEquals(HostCaptureStrategy.MULTI_MERGE, darkStill.strategy)

        val daylight = HostTotalCorrector.computeLocalPlan(
            FilterMean(), PresetDelta(),
            SceneSignals(meanLuma = 0.50f, subjectMotionScore = 0.0f),
            IntentSpec(), defaultHw,
        )
        assertEquals(HostCaptureStrategy.SINGLE_FAST, daylight.strategy)

        val darkMoving = HostTotalCorrector.computeLocalPlan(
            FilterMean(), PresetDelta(),
            SceneSignals(meanLuma = 0.12f, subjectMotionScore = 0.80f),
            IntentSpec(), defaultHw,
        )
        assertEquals(HostCaptureStrategy.SINGLE_FAST, darkMoving.strategy)
    }

    @Test
    fun subjectMotionAndFreezeIntentRaiseShutterAndAllowIso() {
        val motionScene = SceneSignals(meanLuma = 0.45f, subjectMotionScore = 0.80f, cameraShakeRadPerSec = 0.0f)
        val autoPlan = HostTotalCorrector.computeLocalPlan(
            FilterMean(), PresetDelta(), motionScene, IntentSpec(), defaultHw,
        )
        assertTrue(autoPlan.maxShutterDurationNs <= 1_000_000_000L / 500L)
        assertTrue(autoPlan.rationale.any { it.contains("被摄体运动") })

        val freezePlan = HostTotalCorrector.computeLocalPlan(
            FilterMean(), PresetDelta(),
            SceneSignals(meanLuma = 0.25f, subjectMotionScore = 0f, cameraShakeRadPerSec = 0f),
            IntentSpec(tier = HostTier.SIMPLE_LOCAL, intentTag = IntentSpec.INTENT_MOTION_FREEZE),
            defaultHw,
        )
        assertTrue(freezePlan.maxShutterDurationNs <= 1_000_000_000L / 500L)
        assertEquals(defaultHw.isoMax, freezePlan.isoCeiling)
        assertEquals(HostCaptureStrategy.SINGLE_FAST, freezePlan.strategy)
    }

    @Test
    fun meanPlusPresetDeltaGetsTotalAmountCorrectionUnderWeirdLight() {
        val preset = PresetDelta(saturation = 0.6f, contrast = 0.2f)
        val filter = FilterMean(lookId = "cc", baseLutMix = 1f)
        val clean = HostTotalCorrector.computeLocalPlan(
            filter, preset, SceneSignals(meanLuma = 0.6f), IntentSpec(), defaultHw,
        )
        assertEquals(0.6f, clean.recipe.saturation, 1e-4f)
        assertEquals(1f, clean.lutIntensity, 1e-4f)

        val weirdScene = SceneSignals(
            meanLuma = 0.6f, isWeirdLight = true, weirdLightDominance = 0.8f,
        )
        val defaultWeird = HostTotalCorrector.computeLocalPlan(filter, preset, weirdScene, IntentSpec(), defaultHw)
        assertTrue(defaultWeird.preserveWeirdLight)
        assertTrue(defaultWeird.lutIntensity < 1f)
        assertTrue(defaultWeird.recipe.saturation < clean.recipe.saturation)

        val ambience = HostTotalCorrector.computeLocalPlan(
            filter, preset, weirdScene,
            IntentSpec(intentTag = IntentSpec.INTENT_AMBIENCE_KEEP), defaultHw,
        )
        assertTrue(ambience.lutIntensity > defaultWeird.lutIntensity)
        assertTrue(ambience.lutIntensity < 1f)
    }

    @Test
    fun presetDeltaNeverCarriesEvBiasOrShiftsExposureEv() {
        assertTrue(PresetDelta::class.java.declaredFields.none { it.name == "evBias" })
        val scene = SceneSignals(meanLuma = 0.55f, subjectLuma = 0.3f, highlightClippedFraction = 0.05f)
        val plain = HostTotalCorrector.computeLocalPlan(FilterMean(), PresetDelta(), scene, IntentSpec(), defaultHw)
        val colored = HostTotalCorrector.computeLocalPlan(
            FilterMean(),
            PresetDelta(temperature = 0.8f, tint = -0.5f, contrast = 0.9f, highlights = -0.7f, shadows = 0.6f, saturation = 0.9f, fade = 0.4f, grain = 0.5f),
            scene, IntentSpec(), defaultHw,
        )
        assertEquals(plain.exposureCompSteps, colored.exposureCompSteps)
        assertEquals(plain.strategy, colored.strategy)
        assertEquals(plain.isoCeiling, colored.isoCeiling)
    }

    @Test
    fun presetIsSingleSourceOfColorParamsAndBaseLut() {
        val filter = FilterMean(lookId = "cc", baseLutMix = 0.8f)
        val preset = PresetDelta(saturation = -0.5f, temperature = 0.2f, lutMixBias = 0.1f)
        val plan = HostTotalCorrector.computeLocalPlan(filter, preset, SceneSignals(meanLuma = 0.5f), IntentSpec(), defaultHw)
        assertEquals("cc", plan.selectedLookId)
        assertEquals("cc", plan.recipe.baseLutId)
        assertEquals(-0.5f, plan.recipe.saturation, 1e-4f)
        assertEquals(0.2f, plan.recipe.temperature, 1e-4f)
        assertEquals(0.9f, plan.lutIntensity, 1e-4f)
    }

    @Test
    fun weirdLightScalesSaturationFactorWithoutLiftingNegativeSaturation() {
        val weird = SceneSignals(meanLuma = 0.5f, isWeirdLight = true, weirdLightDominance = 1.0f)

        // saturation = -1.0 is pure B&W (satFactor=0); must remain pure B&W instead of gaining 0.4 chroma
        val mono = HostTotalCorrector.computeLocalPlan(FilterMean(), PresetDelta(saturation = -1.0f), weird, IntentSpec(), defaultHw)
        assertEquals(-1.0f, mono.recipe.saturation, 1e-4f)

        // saturation = -0.5 (satFactor=0.5) must move to LESS chroma: satFactor=0.5*0.6=0.3 -> saturation=-0.7
        val muted = HostTotalCorrector.computeLocalPlan(FilterMean(), PresetDelta(saturation = -0.5f), weird, IntentSpec(), defaultHw)
        assertEquals(-0.7f, muted.recipe.saturation, 1e-4f)
        assertTrue(muted.recipe.saturation < -0.5f)

        // Positive saturation also decreases
        val boosted = HostTotalCorrector.computeLocalPlan(FilterMean(), PresetDelta(saturation = 0.6f), weird, IntentSpec(), defaultHw)
        assertTrue(boosted.recipe.saturation < 0.6f)
    }

    @Test
    fun neutralizeLightSetsSceneKelvinAndDisablesWeirdGuard() {
        val plan = HostTotalCorrector.computeLocalPlan(
            FilterMean(), PresetDelta(),
            SceneSignals(isWeirdLight = true, weirdLightDominance = 0.7f, ambientKelvinEstimate = 3200f),
            IntentSpec(intentTag = IntentSpec.INTENT_NEUTRALIZE_LIGHT),
            defaultHw,
        )
        assertFalse(plan.preserveWeirdLight)
        assertEquals(3200, plan.targetWbKelvin)
    }

    @Test
    fun darkNoiseGuardKeepsRecipeInsideLegalBounds() {
        val plan = HostTotalCorrector.computeLocalPlan(
            FilterMean(), PresetDelta(contrast = 0.5f, grain = 0.6f),
            SceneSignals(meanLuma = 0.15f, subjectMotionScore = 0f),
            IntentSpec(intentTag = IntentSpec.INTENT_CLEAN_LOW_NOISE),
            defaultHw,
        )
        assertTrue(plan.recipe.contrast < 0.5f)
        assertTrue(plan.recipe.grain < 0.6f)
        assertTrue(plan.isoCeiling <= 800)
        assertTrue(plan.recipe.contrast in -1f..1f)
        assertTrue(plan.recipe.grain in 0f..1f)
    }

    @Test
    fun apertureFollowsHardwareStopsAndIntent() {
        val portrait = HostTotalCorrector.computeLocalPlan(
            FilterMean(), PresetDelta(),
            SceneSignals(meanLuma = 0.5f, faceCount = 1, subjectDepthSeparation = 0.3f),
            IntentSpec(), defaultHw,
        )
        assertEquals(1.59f, portrait.targetAperture ?: 0f, 1e-4f)

        val group = HostTotalCorrector.computeLocalPlan(
            FilterMean(), PresetDelta(),
            SceneSignals(meanLuma = 0.5f, faceCount = 3, subjectDepthSeparation = 0.2f),
            IntentSpec(), defaultHw,
        )
        assertEquals(2.8f, group.targetAperture ?: 0f, 1e-4f)

        val landscape = HostTotalCorrector.computeLocalPlan(
            FilterMean(), PresetDelta(),
            SceneSignals(meanLuma = 0.55f, faceCount = 0, subjectDepthSeparation = 0.02f),
            IntentSpec(), defaultHw,
        )
        assertEquals(4.0f, landscape.targetAperture ?: 0f, 1e-4f)

        val noStops = HostTotalCorrector.computeLocalPlan(
            FilterMean(), PresetDelta(),
            SceneSignals(meanLuma = 0.55f, faceCount = 1),
            IntentSpec(), defaultHw.copy(apertureStops = emptyList()),
        )
        assertNull(noStops.targetAperture)
    }

    @Test
    fun clampLlmPlanBlocksNaNInfinityAndOutOfRangeValues() {
        val badPlan = HostPlan(
            strategy = HostCaptureStrategy.BRACKET_HDR,
            exposureCompSteps = 999,
            isoCeiling = -50,
            maxShutterDurationNs = -100L,
            targetAperture = 1.7f,
            targetWbKelvin = 99999,
            preserveWeirdLight = true,
            selectedLookId = "any_look",
            lutIntensity = Float.NaN,
            recipe = ColorRecipe.IDENTITY.copy(
                temperature = Float.NaN,
                contrast = -9f,
                grain = 5f,
            ),
            rationale = (1..10).map { "reason_$it" } + listOf("   ", ""),
            focusX = Float.POSITIVE_INFINITY,
            focusY = 0.5f,
        )
        val safe = HostTotalCorrector.clampPlanToEnvelope(badPlan, defaultHw)
        assertEquals(defaultHw.evMaxSteps, safe.exposureCompSteps)
        assertEquals(defaultHw.isoMin, safe.isoCeiling)
        assertEquals(defaultHw.exposureTimeLowerNs, safe.maxShutterDurationNs)
        assertEquals(1.59f, safe.targetAperture ?: 0f, 1e-4f)
        assertEquals(12000, safe.targetWbKelvin)
        assertEquals(1f, safe.lutIntensity, 0f)
        assertEquals(0f, safe.recipe.temperature, 0f)
        assertEquals(-1f, safe.recipe.contrast, 0f)
        assertEquals(1f, safe.recipe.grain, 0f)
        assertNull(safe.focusX)
        assertNull(safe.focusY)
        assertEquals("all 10 non-blank reasons must be kept", 10, safe.rationale.size)
    }

    @Test
    fun closedLoopConvergesWithoutEvWindupOrOscillation() {
        var steps = 0
        val stepSize = 1f / 3f
        val initialLuma = 0.20f
        val history = mutableListOf<Int>()
        repeat(10) {
            val luma = (initialLuma * Math.pow(2.0, (steps * stepSize).toDouble())).toFloat().coerceIn(0.02f, 1f)
            val hw = defaultHw.copy(currentExposureCompSteps = steps)
            val plan = HostTotalCorrector.computeLocalPlan(
                FilterMean(), PresetDelta(),
                SceneSignals(meanLuma = luma, subjectLuma = luma, faceCount = 1),
                IntentSpec(), hw,
            )
            steps = plan.exposureCompSteps
            history.add(steps)
        }
        val tail = history.takeLast(3).distinct()
        assertEquals("steady-state scene must settle to a stable EV, history=$history", 1, tail.size)
        val settledLuma = (initialLuma * Math.pow(2.0, (steps * stepSize).toDouble())).toFloat()
        assertTrue("settled subject luma should approach 0.48 target, got $settledLuma", kotlin.math.abs(settledLuma - 0.48f) < 0.06f)
    }

    @Test
    fun apertureReasonNeverDroppedEvenWithManyOtherReasons() {
        val scene = SceneSignals(
            meanLuma = 0.3f, subjectLuma = 0.25f, highlightClippedFraction = 0.15f,
            isWeirdLight = true, weirdLightDominance = 0.5f, faceCount = 1, subjectDepthSeparation = 0.3f,
        )
        val plan = HostTotalCorrector.computeLocalPlan(FilterMean(), PresetDelta(), scene, IntentSpec(), defaultHw)
        assertTrue(plan.rationale.size > 2)
        assertTrue(plan.rationale.last().contains("光圈目标") || plan.rationale.any { it.contains("光圈目标") })
    }
}
