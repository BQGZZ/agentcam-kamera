package fam.agentcam.kamera.core.agent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CoreAgentTest {

    @Test
    fun stateMachineCoversDualStateRevertAbToggleHalfPressGuardAndCollapse() {
        val s0 = AgentCameraSnapshot(exposureCompensationSteps = 0, physicalAperture = 2.0f)
        val s1 = AgentCameraSnapshot(exposureCompensationSteps = -1, physicalAperture = 1.59f, minShutterFloorNs = 16_666_666L)

        // 1. Trigger via half-press from IDLE -> TUNED_CLEAN (S1)
        val t1 = AgentTuneStateMachine.onManualTuneTriggered(
            current = AgentTuneUiState(),
            liveBaseline = s0,
            computedTuned = s1,
            summaryCue = "人像 f/1.59 · 1/60s+",
            nowMs = 1000L,
            fromPhysicalHalfPress = true,
        )
        assertTrue(t1 is AgentStateTransition.ApplySnapshot)
        val stateS1 = (t1 as AgentStateTransition.ApplySnapshot).nextState
        assertEquals(AgentTunePhase.TUNED_CLEAN, stateS1.phase)
        assertEquals("还原原始", stateS1.revertButtonLabelZh)
        assertEquals(s1, t1.snapshotToApply)

        // 2. Tap "还原原始" -> restores S0, flips button to "恢复智能处理" (A/B compare)
        val tAb = AgentTuneStateMachine.onRevertButtonTapped(stateS1, nowMs = 2000L)
        assertTrue(tAb is AgentStateTransition.ApplySnapshot)
        val stateReverted = (tAb as AgentStateTransition.ApplySnapshot).nextState
        assertEquals(AgentTunePhase.REVERTED_TO_RAW, stateReverted.phase)
        assertEquals("恢复智能处理", stateReverted.revertButtonLabelZh)
        assertEquals(s0, tAb.snapshotToApply)

        // 3. Tap "恢复智能处理" -> restores S1
        val tBackS1 = AgentTuneStateMachine.onRevertButtonTapped(stateReverted, nowMs = 3000L)
        val stateS1Again = (tBackS1 as AgentStateTransition.ApplySnapshot).nextState
        assertEquals(AgentTunePhase.TUNED_CLEAN, stateS1Again.phase)
        assertEquals(s1, tBackS1.snapshotToApply)

        // 4. User manually tweaks a dial -> USER_MODIFIED (S2), button flips to "还原智能处理"
        val tMod = AgentTuneStateMachine.onUserManuallyTweaked(stateS1Again, nowMs = 4000L)
        val stateS2 = (tMod as AgentStateTransition.UpdateUiOnly).nextState
        assertEquals(AgentTunePhase.USER_MODIFIED, stateS2.phase)
        assertEquals("还原智能处理", stateS2.revertButtonLabelZh)

        // 5. CRITICAL HARDWARE PHYSICS GUARD: pressing two-stage shutter to capture emits KEYCODE_FOCUS!
        // Must NOT overwrite user's manual S2 tweaks!
        val tGuard = AgentTuneStateMachine.onManualTuneTriggered(
            current = stateS2,
            liveBaseline = s0,
            computedTuned = s1.copy(exposureCompensationSteps = 2),
            summaryCue = "should not apply",
            nowMs = 4500L,
            fromPhysicalHalfPress = true,
        )
        assertTrue("Follow-up physical half-press must not overwrite manual S2 tweaks", tGuard is AgentStateTransition.NoOpGuard)

        // 6. Tapping "还原智能处理" from S2 restores S1
        val tRestoreS1 = AgentTuneStateMachine.onRevertButtonTapped(stateS2, nowMs = 5000L)
        assertEquals(s1, (tRestoreS1 as AgentStateTransition.ApplySnapshot).snapshotToApply)
        val restoredState = tRestoreS1.nextState

        // 7. 6-second inactivity collapses pill into subtle corner icon; tap expands back
        assertFalse(AgentTuneStateMachine.onInactivityTick(restoredState, nowMs = 10_500L).isCollapsedToBadge)
        val collapsed = AgentTuneStateMachine.onInactivityTick(restoredState, nowMs = 11_000L)
        assertTrue(collapsed.isCollapsedToBadge)
        val expanded = AgentTuneStateMachine.onExpandFromCornerBadge(collapsed, nowMs = 12_000L)
        assertFalse(expanded.isCollapsedToBadge)

        // 8. Capture completed clears state back to IDLE
        val cleared = AgentTuneStateMachine.onCaptureCompleted()
        assertEquals(AgentTunePhase.IDLE, cleared.phase)
        assertFalse(cleared.isVisible)
    }

    @Test
    fun motionSafeShutterRaisesSpeedForTelephotoAndHandShake() {
        val steady35 = MotionSafeShutterAdvisor.evaluate(0.02f, 0.01f, 0.01f, 35, 10_000_000L)
        val shaky85 = MotionSafeShutterAdvisor.evaluate(0.40f, 0.20f, 0.10f, 85, 33_000_000L)
        assertTrue(shaky85.safeMinShutterNs < steady35.safeMinShutterNs)
        assertTrue(shaky85.blurRiskDetected)
    }

    @Test
    fun depthAdvisorSelectsWideApertureForSinglePortraitAndStopsDownForMultiPlane() {
        val stops = listOf(1.59f, 2.0f, 2.8f, 4.0f)
        val w = 16
        val h = 16
        val depth = FloatArray(w * h) { idx ->
            val x = idx % w
            val y = idx / w
            // Center subject close (0.15), background far (0.85)
            if (x in 5..10 && y in 5..10) 0.15f else 0.85f
        }
        val singlePortrait = listOf(DetectedFaceBox(0.32f, 0.32f, 0.68f, 0.68f, 0.95f))
        val portraitAdvice = DepthApertureAdvisor.advise(depth, w, h, stops, singlePortrait, meanLuma = 0.5f)
        assertEquals(1.59f, portraitAdvice.recommendedAperture!!, 0.01f)

        // Two faces at different depth planes -> stop down to f/2.8
        val multiFace = listOf(
            DetectedFaceBox(0.35f, 0.35f, 0.55f, 0.55f, 0.95f), // depth 0.15
            DetectedFaceBox(0.05f, 0.05f, 0.25f, 0.25f, 0.90f), // depth 0.85
        )
        val multiAdvice = DepthApertureAdvisor.advise(depth, w, h, stops, multiFace, meanLuma = 0.5f)
        assertEquals(2.8f, multiAdvice.recommendedAperture!!, 0.01f)
    }

    @Test
    fun faceQualityScorerRanksSharpOpenEyeHigherThanBlurredFrame() {
        val w = 64
        val h = 64
        val face = DetectedFaceBox(0.25f, 0.25f, 0.75f, 0.75f, 0.96f, 0.40f, 0.42f, 0.60f, 0.42f)

        val flatLuma = ByteArray(w * h) { 128.toByte() }
        val sharpLuma = ByteArray(w * h) { idx ->
            val x = idx % w
            val y = idx / w
            if ((x + y) % 2 == 0) 220.toByte() else 40.toByte()
        }

        val blurMetrics = FaceFrameQualityScorer.scoreFrame(flatLuma, w, h, listOf(face))
        val sharpMetrics = FaceFrameQualityScorer.scoreFrame(sharpLuma, w, h, listOf(face))
        assertNotNull(sharpMetrics.primaryFace)
        assertTrue(sharpMetrics.overallRankScore > blurMetrics.overallRankScore + 0.4f)
    }
}
