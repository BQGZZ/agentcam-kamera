package fam.agentcam.kamera.core.agent

import fam.agentcam.kamera.core.color.ColorRecipe
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ContinuousHostMachineTest {

    private val baseline = HostHardwareSnapshot(
        exposureCompSteps = -2,
        iso = 100,
        isIsoAuto = true,
        isoCeiling = 6400,
        shutterNs = 20_000_000L,
        maxShutterDurationNs = 0L,
        aperture = 2.8f,
        isApertureAuto = false,
        wbKelvin = 4300,
        isAwbAuto = false,
        lookId = "nc",
        lutIntensity = 1f,
        recipe = ColorRecipe.IDENTITY,
    )

    private fun samplePlan(
        evSteps: Int = 3,
        aperture: Float? = 4.0f,
        wbK: Int? = 5400,
        lut: Float = 0.8f,
        minShutter: Long = 10_000_000L,
        reasons: List<String> = listOf("reason_1"),
    ) = HostPlan(
        strategy = HostCaptureStrategy.SINGLE_FAST,
        exposureCompSteps = evSteps,
        isoCeiling = 3200,
        maxShutterDurationNs = minShutter,
        targetAperture = aperture,
        targetWbKelvin = wbK,
        preserveWeirdLight = true,
        selectedLookId = "cc",
        lutIntensity = lut,
        recipe = ColorRecipe.IDENTITY.copy(contrast = 0.2f),
        rationale = reasons,
        focusX = 0.4f,
        focusY = 0.6f,
    )

    @Test
    fun hostPersistsAcrossCapturesUntilExplicitlyStopped() {
        var state = ContinuousHostMachine.start(baseline, IntentSpec(), nowMs = 1000L)
        val (s1, applied) = ContinuousHostMachine.onPlanReady(state, samplePlan(), baseline)
        state = s1
        assertTrue(state.active)
        assertEquals(3, applied.exposureCompSteps)

        state = ContinuousHostMachine.onCaptureCompleted(state)
        assertTrue("capture completion must NOT end hosting (H2B)", state.active)
        assertEquals(applied, state.lastAppliedSnapshot)

        val (stopped, kept) = ContinuousHostMachine.stopKeepingCurrent(state)
        assertFalse(stopped.active)
        assertEquals(applied, kept)
    }

    @Test
    fun userManualTouchExitsOnlyThatParamAndSurvivesCapture() {
        var state = ContinuousHostMachine.start(baseline, IntentSpec(), nowMs = 0L)
        state = ContinuousHostMachine.onUserManualTouch(state, setOf(HostParam.APERTURE))
        assertTrue(state.isOwnedByAgent(HostParam.EXPOSURE_COMP))
        assertFalse(state.isOwnedByAgent(HostParam.APERTURE))

        // User manually sets aperture to 2.0 while host still controls EV
        val userCurrent = baseline.copy(aperture = 2.0f, isApertureAuto = false)
        val (s1, next1) = ContinuousHostMachine.onPlanReady(
            state, samplePlan(evSteps = 5, aperture = 4.0f), userCurrent,
        )
        assertEquals("user's manual f/2.0 must never be overwritten", 2.0f, next1.aperture ?: 0f, 0f)
        assertFalse(next1.isApertureAuto)
        assertEquals(5, next1.exposureCompSteps)

        // Capture must not clear the user's parameter ownership
        state = ContinuousHostMachine.onCaptureCompleted(s1)
        assertTrue(state.active)
        assertEquals(userCurrent.aperture, next1.aperture)

        val (s2, next2) = ContinuousHostMachine.onPlanReady(
            state, samplePlan(evSteps = 6, aperture = 1.59f), next1,
        )
        assertEquals(2.0f, next2.aperture ?: 0f, 0f)
        assertEquals(6, next2.exposureCompSteps)

        // Now user also takes over ISO -> both aperture and ISO stay user-owned, shutter stays agent-owned
        val s3 = ContinuousHostMachine.onUserManualTouch(s2, setOf(HostParam.ISO))
        val currentIsoHeld = next2.copy(iso = 200, isoCeiling = 200)
        val (_, next3) = ContinuousHostMachine.onPlanReady(
            s3, samplePlan(minShutter = 2_000_000L), currentIsoHeld,
        )
        assertEquals(200, next3.isoCeiling)
        assertEquals(2_000_000L, next3.maxShutterDurationNs)
        assertTrue(s3.summaryLines.any { it.contains("手动保留项") })
    }

    @Test
    fun manualTouchSummaryKeepsAllUserHeldParamsBeforeAnyNewPlan() {
        val s0 = ContinuousHostMachine.start(baseline, IntentSpec(), nowMs = 0L)
        val s1 = ContinuousHostMachine.onUserManualTouch(s0, setOf(HostParam.ISO))
        val s2 = ContinuousHostMachine.onUserManualTouch(s1, setOf(HostParam.SHUTTER))

        // Without calling onPlanReady in between, ISO must still appear in summary notes
        assertEquals(setOf(HostParam.ISO, HostParam.SHUTTER), s2.userHeldParams)
        val heldLines2 = s2.summaryLines.filter { it.startsWith("手动保留项") }
        assertEquals(1, heldLines2.size)
        assertEquals("手动保留项（托管不改动）：ISO、快门", heldLines2.single())

        val s3 = ContinuousHostMachine.onUserManualTouch(s2, setOf(HostParam.APERTURE, HostParam.EXPOSURE_COMP))
        val heldLines3 = s3.summaryLines.filter { it.startsWith("手动保留项") }
        assertEquals(listOf("手动保留项（托管不改动）：曝光补偿、ISO、快门、光圈"), heldLines3)
        // Non-held startup note preserved, never truncated
        assertTrue(s3.summaryLines.first().startsWith("托管已开启"))

        // Repeated touch on already-held params remains a no-op
        assertEquals(s3, ContinuousHostMachine.onUserManualTouch(s3, setOf(HostParam.ISO)))
    }

    @Test
    fun repeatedTouchOnSameParamDoesNotDuplicateNotes() {
        val s0 = ContinuousHostMachine.start(baseline, IntentSpec(), nowMs = 0L)
        val s1 = ContinuousHostMachine.onUserManualTouch(s0, setOf(HostParam.ISO))
        val s2 = ContinuousHostMachine.onUserManualTouch(s1, setOf(HostParam.ISO))
        assertEquals(s1, s2)
    }

    @Test
    fun deadbandsPreventMicroOscillation() {
        val state = ContinuousHostMachine.start(baseline, IntentSpec(), nowMs = 0L)
        val current = baseline.copy(
            lutIntensity = 1.0f,
            maxShutterDurationNs = 10_000_000L,
            aperture = 2.0f,
            isApertureAuto = false,
            wbKelvin = 5000,
            isAwbAuto = false,
        )
        // Small changes below deadband -> unchanged
        val (_, small) = ContinuousHostMachine.onPlanReady(
            state,
            samplePlan(aperture = 2.03f, wbK = 5120, lut = 0.98f, minShutter = 10_200_000L),
            current,
        )
        assertEquals(1.0f, small.lutIntensity, 0f)
        assertEquals(10_000_000L, small.maxShutterDurationNs)
        assertEquals(2.0f, small.aperture ?: 0f, 0f)
        assertEquals(5000, small.wbKelvin)

        // Large changes above deadband -> applied
        val (_, big) = ContinuousHostMachine.onPlanReady(
            state,
            samplePlan(aperture = 4.0f, wbK = 5400, lut = 0.7f, minShutter = 20_000_000L),
            current,
        )
        assertEquals(0.7f, big.lutIntensity, 0f)
        assertEquals(20_000_000L, big.maxShutterDurationNs)
        assertEquals(4.0f, big.aperture ?: 0f, 0f)
        assertEquals(5400, big.wbKelvin)
    }

    @Test
    fun inactiveHostNeverTouchesHardware() {
        val idle = HostSessionState()
        val (nextState, nextSnap) = ContinuousHostMachine.onPlanReady(idle, samplePlan(), baseline)
        assertEquals(baseline, nextSnap)
        assertEquals(idle, nextState)
    }

    @Test
    fun fullRationaleKeptWithoutTruncation() {
        val state = ContinuousHostMachine.start(baseline, IntentSpec(), nowMs = 0L)
        val many = (1..8).map { "完整理由_$it" }
        val (nextState, _) = ContinuousHostMachine.onPlanReady(state, samplePlan(reasons = many), baseline)
        assertEquals(8, nextState.summaryLines.size)
        assertEquals(many, nextState.summaryLines)
    }

    @Test
    fun stopAndRevertRestoresExactS0Baseline() {
        val state = ContinuousHostMachine.start(baseline, IntentSpec(), nowMs = 0L)
        val (s1, _) = ContinuousHostMachine.onPlanReady(state, samplePlan(evSteps = 9, aperture = 1.59f), baseline)
        val (stopped, reverted) = ContinuousHostMachine.stopAndRevert(s1)
        assertFalse(stopped.active)
        assertEquals(baseline, reverted)
    }

    @Test
    fun llmThrottleRespectsTierIntervalSceneChangeAndUserIntent() {
        // Simple local tier never invokes LLM
        val localState = ContinuousHostMachine.start(baseline, IntentSpec(HostTier.SIMPLE_LOCAL), 0L)
        assertFalse(ContinuousHostMachine.shouldInvokeLlm(localState, "a", false, 0L))

        var llmState = ContinuousHostMachine.start(
            baseline, IntentSpec(HostTier.LLM_ASSISTED, userInstruction = "冷调电影感"), 0L,
        )
        assertTrue("first LLM call should run immediately", ContinuousHostMachine.shouldInvokeLlm(llmState, "scene_a", false, 0L))
        llmState = ContinuousHostMachine.onLlmInvoked(llmState, "scene_a", nowMs = 2000L)

        // Too soon even if scene changed
        assertFalse(ContinuousHostMachine.shouldInvokeLlm(llmState, "scene_b", false, nowMs = 3000L))
        // Enough time elapsed but scene unchanged
        assertFalse(ContinuousHostMachine.shouldInvokeLlm(llmState, "scene_a", false, nowMs = 9000L))
        // Enough time + scene changed
        assertTrue(ContinuousHostMachine.shouldInvokeLlm(llmState, "scene_b", false, nowMs = 9000L))
        // New explicit user instruction has shorter cooldown (1.5s)
        assertFalse(ContinuousHostMachine.shouldInvokeLlm(llmState, "scene_a", true, nowMs = 2500L))
        assertTrue(ContinuousHostMachine.shouldInvokeLlm(llmState, "scene_a", true, nowMs = 3600L))

        // Once user takes all parameters, LLM must not keep calling or writing
        val allUser = ContinuousHostMachine.onUserManualTouch(llmState, HostParam.entries)
        assertFalse(ContinuousHostMachine.shouldInvokeLlm(allUser, "scene_c", true, nowMs = 20_000L))
        val (_, untouched) = ContinuousHostMachine.onPlanReady(allUser, samplePlan(evSteps = 10), baseline)
        assertEquals("when all params are USER-owned, hardware output must equal current exactly", baseline, untouched)
    }
}
