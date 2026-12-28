// SPDX-FileCopyrightText: 2026 AgentKamera Contributors
// SPDX-License-Identifier: Apache-2.0

package fam.agentcam.kamera.core.settings

import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ModeSwitchCoordinatorTest {

    private class FakeStore(initial: ModeCaptureSettingsVault) : ModeSwitchCoordinator.Store {
        var vault: ModeCaptureSettingsVault = initial
        var readCount = 0
        var transactCount = 0
        var externalHook: (() -> Unit)? = null

        override suspend fun read(): ModeCaptureSettingsVault {
            readCount++
            return vault
        }

        override suspend fun transact(
            transform: (ModeCaptureSettingsVault) -> ModeCaptureSettingsVault,
        ): ModeCaptureSettingsVault {
            transactCount++
            externalHook?.invoke()
            val next = transform(vault)
            yield() // widen interleaving window if callers are not serialized
            vault = next
            return vault
        }
    }

    private fun nonDefaultGlobalSettings() = KameraSettings(
        saveDng = true,
        shutterSoundAndHaptics = false,
        recordGpsLocation = true,
        hardwareShutterAndVolumeKeys = false,
        showRuleOfThirdsGrid = false,
        showLevelIndicator = false,
        showLiveParameterBar = false,
        showProHistogram = false,
        defaultMode = KameraMode.PRO,
        autoResetFilterOnIdle = false,
        jpgQuality = 88,
        socialSrgbGuard = false,
        rawDenoiseLevel = RawDenoiseLevel.OFF,
        ultraWideOpticalFixEnabled = false,
        positiveCueOnly = false,
        depthAssistEnabled = false,
        halfPressAgentTuneEnabled = false,
        thermalThrottleGuard = false,
        activeProfileId = "custom_slot",
        customC1 = HardwareProfile(
            id = "c1",
            labelZh = "C1",
            subtitleZh = "test",
            isUserSlot = true,
            targetUnifiedZoom = 2.0f,
        ),
        customC2 = null,
        pinnedMainLookIds = listOf("a", "b", "c"),
        customRecipesJson = "[{\"id\":\"user_keep_me\"}]",
        lastSessionPauseMs = 987654321L,
        lastActiveLookId = "snap_look",
        lastActiveLookIntensity = 42,
    )

    @Test
    fun overlapMappingMatchesPr48SyncOverlapExactly() {
        val settings = nonDefaultGlobalSettings()
        val runtime = ModeCaptureRuntimeState(
            saveLinearDng = true,
            strategy = CaptureStrategyPreference.S1B_SINGLE_AUTO_LOWLIGHT,
            targetUnifiedZoom = 1.7f,
            manualIso = 400,
        )
        val built = ModeSwitchCoordinator.buildProfileFromActive(KameraMode.SNAP, settings, runtime)
        val fromPr48 = ModeCaptureSettingsVault.defaults()
            .syncOverlapFromKameraSettings(settings, KameraMode.SNAP)
            .profileFor(KameraMode.SNAP)

        assertEquals(fromPr48.saveDng, built.saveDng)
        assertEquals(fromPr48.lastActiveLookId, built.lastActiveLookId)
        assertEquals(fromPr48.lastActiveLookIntensity, built.lastActiveLookIntensity)
        assertEquals(fromPr48.pinnedMainLookIds, built.pinnedMainLookIds)
        assertEquals(fromPr48.activeProfileId, built.activeProfileId)
        assertEquals(fromPr48.customC1, built.customC1)
        assertEquals(fromPr48.customC2, built.customC2)
        assertEquals(1.7f, built.targetUnifiedZoom ?: 0f, 0.0001f)
        assertEquals(400, built.manualIso)
    }

    @Test
    fun switchWritesBackLeavingSlotAndAppliesTargetOverlapWithoutBleeding() = runBlocking {
        val initialVault = ModeCaptureSettingsVault(
            snap = ModeCaptureProfile.snapDefault().copy(
                lastActiveLookId = "old_snap_saved",
                saveDng = false,
                targetUnifiedZoom = 0.7f,
            ),
            pro = ModeCaptureProfile.proDefault().copy(
                lastActiveLookId = "pro_saved_look",
                lastActiveLookIntensity = 77,
                saveDng = true,
                saveLinearDng = true,
                strategy = CaptureStrategyPreference.P3A_NIGHT,
                pinnedMainLookIds = listOf("p1", "p2"),
                activeProfileId = "pro_profile",
                manualIso = 800,
                targetUnifiedZoom = 2.0f,
            ),
        )
        val store = FakeStore(initialVault)
        val coordinator = ModeSwitchCoordinator(store)
        val currentSnapSettings = nonDefaultGlobalSettings().copy(
            lastActiveLookId = "live_unsaved_snap_look",
            saveDng = false,
        )
        val currentSnapRuntime = ModeCaptureRuntimeState(
            targetUnifiedZoom = 0.75f,
            manualIso = 200,
        )

        val res = coordinator.switchMode(
            fromMode = KameraMode.SNAP,
            toMode = KameraMode.PRO,
            currentSettings = currentSnapSettings,
            currentRuntime = currentSnapRuntime,
        )

        assertTrue(res.modeChanged)
        assertEquals(KameraMode.PRO, res.activeMode)
        // Leaving SNAP slot persisted live unsaved values (sanitized).
        assertEquals("live_unsaved_snap_look", res.vault.snap.lastActiveLookId)
        assertEquals(42, res.vault.snap.lastActiveLookIntensity)
        assertEquals(0.75f, res.vault.snap.targetUnifiedZoom ?: 0f, 0.0001f)
        assertEquals(200, res.vault.snap.manualIso)
        // Target PRO slot not mutated by leaving write-back.
        assertEquals(initialVault.pro, res.vault.pro)

        // Applying target PRO fields to KameraSettings.
        assertEquals("pro_saved_look", res.settings.lastActiveLookId)
        assertEquals(77, res.settings.lastActiveLookIntensity)
        assertTrue(res.settings.saveDng)
        assertEquals(listOf("p1", "p2"), res.settings.pinnedMainLookIds)
        assertEquals("pro_profile", res.settings.activeProfileId)
        assertEquals(res.runtime, ModeCaptureRuntimeState.fromProfile(initialVault.pro))
        assertEquals(800, res.runtime.manualIso)
    }

    @Test
    fun switchPreservesEveryModeAgnosticKameraSettingsFieldEvenDefaultMode() = runBlocking {
        val original = nonDefaultGlobalSettings() // defaultMode = PRO here, switching to SNAP must keep defaultMode = PRO!
        val store = FakeStore(ModeCaptureSettingsVault.defaults())
        val coordinator = ModeSwitchCoordinator(store)

        val res = coordinator.switchMode(
            fromMode = KameraMode.PRO,
            toMode = KameraMode.SNAP,
            currentSettings = original,
            currentRuntime = ModeCaptureRuntimeState(strategy = CaptureStrategyPreference.P3A_QUALITY_MULTI_FRAME),
        )
        val snapDefault = ModeCaptureProfile.snapDefault()
        val expected = original.copy(
            saveDng = snapDefault.saveDng,
            lastActiveLookId = snapDefault.lastActiveLookId,
            lastActiveLookIntensity = snapDefault.lastActiveLookIntensity,
            pinnedMainLookIds = snapDefault.pinnedMainLookIds,
            activeProfileId = snapDefault.activeProfileId,
            customC1 = snapDefault.customC1,
            customC2 = snapDefault.customC2,
        )
        assertEquals(expected, res.settings)
        assertEquals(KameraMode.PRO, res.settings.defaultMode)
        assertEquals(original.customRecipesJson, res.settings.customRecipesJson)
    }

    @Test
    fun sameModeSwitchIsReadOnlyNoOpAndKeepsUnsavedInMemoryTweaks() = runBlocking {
        val stored = ModeCaptureSettingsVault.defaults()
        val store = FakeStore(stored)
        val coordinator = ModeSwitchCoordinator(store)
        val dirtySettings = KameraSettings(lastActiveLookId = "unsaved_draft", lastActiveLookIntensity = 15)
        val dirtyRuntime = ModeCaptureRuntimeState(targetUnifiedZoom = 1.4f)

        val res = coordinator.switchMode(
            fromMode = KameraMode.SNAP,
            toMode = KameraMode.SNAP,
            currentSettings = dirtySettings,
            currentRuntime = dirtyRuntime,
        )
        assertFalse(res.modeChanged)
        assertEquals(dirtySettings, res.settings)
        assertEquals(dirtyRuntime, res.runtime)
        assertEquals(stored, store.vault)
        assertEquals(0, store.transactCount)
        assertEquals(1, store.readCount)
    }

    @Test
    fun switchSanitizesCorruptPersistedTargetFieldsBeforeReturningThem() = runBlocking {
        val corruptPro = ModeCaptureProfile(
            saveDng = true,
            saveLinearDng = false,
            strategy = CaptureStrategyPreference.S1B_SINGLE_AUTO_LOWLIGHT, // wrong mode for PRO
            lastActiveLookId = "   ",
            lastActiveLookIntensity = 999,
            pinnedMainLookIds = listOf("a", "a", " ", "b"),
            activeProfileId = "  ",
            customC1 = null,
            customC2 = null,
            preferredLensId = "cam_2",
            targetUnifiedZoom = Float.NaN,
            manualIso = -5,
            manualShutterNs = -10L,
            manualWbKelvin = 99_999,
            exposureCompensationEv = Float.POSITIVE_INFINITY,
        )
        val store = FakeStore(ModeCaptureSettingsVault(snap = ModeCaptureProfile.snapDefault(), pro = corruptPro))
        val res = ModeSwitchCoordinator(store).switchMode(
            fromMode = KameraMode.SNAP,
            toMode = KameraMode.PRO,
            currentSettings = KameraSettings(),
            currentRuntime = ModeCaptureRuntimeState(),
        )
        assertEquals(CaptureStrategyPreference.P3A_QUALITY_MULTI_FRAME, res.runtime.strategy)
        assertNull(res.settings.lastActiveLookId)
        assertEquals(100, res.settings.lastActiveLookIntensity)
        assertEquals(listOf("a", "b"), res.settings.pinnedMainLookIds)
        assertEquals(HardwareProfileSlot.DEFAULT.id, res.settings.activeProfileId)
        assertNull(res.runtime.targetUnifiedZoom)
        assertNull(res.runtime.manualIso)
        assertNull(res.runtime.manualShutterNs)
        assertNull(res.runtime.manualWbKelvin)
        assertEquals(0f, res.runtime.exposureCompensationEv, 0.0001f)
    }

    @Test
    fun resetBackgroundModeOnlyTouchesItsOwnSlotAndLeavesActiveStateUntouched() = runBlocking {
        val dirtySnap = ModeCaptureProfile.snapDefault().copy(saveDng = true, lastActiveLookId = "my_snap")
        val dirtyPro = ModeCaptureProfile.proDefault().copy(lastActiveLookId = "my_pro", manualIso = 1600)
        val store = FakeStore(ModeCaptureSettingsVault(snap = dirtySnap, pro = dirtyPro))
        val activeSettings = KameraSettings(saveDng = true, lastActiveLookId = "my_snap")
        val activeRuntime = ModeCaptureRuntimeState()

        val res = ModeSwitchCoordinator(store).resetMode(
            currentMode = KameraMode.SNAP,
            modeToReset = KameraMode.PRO,
            currentSettings = activeSettings,
            currentRuntime = activeRuntime,
        )
        assertFalse(res.activeModeReset)
        assertFalse(res.modeChanged)
        assertEquals(KameraMode.SNAP, res.activeMode)
        assertEquals(activeSettings, res.settings)
        assertEquals(activeRuntime, res.runtime)
        assertEquals(dirtySnap, res.vault.snap)
        assertEquals(ModeCaptureProfile.proDefault(), res.vault.pro)
    }

    @Test
    fun resetActiveModeAppliesDefaultsImmediatelyWithoutWritingDirtyValuesBack() = runBlocking {
        val dirtySnap = ModeCaptureProfile.snapDefault().copy(saveDng = true, lastActiveLookId = "old")
        val customPro = ModeCaptureProfile.proDefault().copy(lastActiveLookId = "keep_pro")
        val store = FakeStore(ModeCaptureSettingsVault(snap = dirtySnap, pro = customPro))
        val liveDirtySettings = nonDefaultGlobalSettings().copy(
            defaultMode = KameraMode.SNAP,
            saveDng = true,
            lastActiveLookId = "dirty_live",
            lastActiveLookIntensity = 5,
        )
        val liveDirtyRuntime = ModeCaptureRuntimeState(exposureCompensationEv = -4f, targetUnifiedZoom = 3.3f)

        val res = ModeSwitchCoordinator(store).resetMode(
            currentMode = KameraMode.SNAP,
            modeToReset = KameraMode.SNAP,
            currentSettings = liveDirtySettings,
            currentRuntime = liveDirtyRuntime,
        )
        assertTrue(res.activeModeReset)
        assertEquals(ModeCaptureProfile.snapDefault(), res.vault.snap)
        assertEquals(customPro, res.vault.pro)
        assertFalse(res.settings.saveDng)
        assertNull(res.settings.lastActiveLookId)
        assertEquals(100, res.settings.lastActiveLookIntensity)
        assertEquals(0f, res.runtime.exposureCompensationEv, 0.0001f)
        assertNull(res.runtime.targetUnifiedZoom)
        // Mode-agnostic preserved:
        assertEquals(liveDirtySettings.defaultMode, res.settings.defaultMode)
        assertEquals(liveDirtySettings.customRecipesJson, res.settings.customRecipesJson)
        assertEquals(liveDirtySettings.jpgQuality, res.settings.jpgQuality)
    }

    @Test
    fun concurrentSwitchesAreSerializedSoLeavingSlotMatchesItsCallerSnapshot() = runBlocking {
        val store = FakeStore(ModeCaptureSettingsVault.defaults())
        val coordinator = ModeSwitchCoordinator(store)
        // Launch 8 concurrent switches from different caller modes; with external hook mutating the
        // untouched mode, transact transform must remain pure per-slot.
        store.externalHook = {
            // Simulate an independent writer touching PRO inside each transaction start.
            store.vault = store.vault.copy(pro = store.vault.pro.copy(lastActiveLookId = "external_writer"))
        }
        val jobs = (1..8).map { i ->
            async {
                coordinator.switchMode(
                    fromMode = KameraMode.SNAP,
                    toMode = KameraMode.PRO,
                    currentSettings = KameraSettings(lastActiveLookId = "snap_$i"),
                    currentRuntime = ModeCaptureRuntimeState(),
                )
            }
        }
        jobs.forEach { it.await() }
        // Last serialized writer's snap slot must be one of the coherent snapshots, never a torn mix,
        // and external writer's PRO slot edits survive every SNAP write-back.
        assertTrue(store.vault.snap.lastActiveLookId in (1..8).map { "snap_$it" })
        assertEquals("external_writer", store.vault.pro.lastActiveLookId)
    }
}
