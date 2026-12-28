// SPDX-FileCopyrightText: 2026 AgentKamera Contributors
// SPDX-License-Identifier: Apache-2.0

package fam.agentcam.kamera.core.settings

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Pure-Kotlin mode-switch and single-mode reset orchestrator (AGENT_CHARTER §4, Task 2A).
 *
 * Responsibility order per switch:
 *  1. Write back the leaving mode's 7 flat overlap fields + 8 runtime fields into its own vault slot.
 *  2. Read the target mode's slot from the committed vault (inside the same serialized transaction path).
 *  3. Overwrite ONLY the 7 mode-owned fields on KameraSettings, preserving every mode-agnostic field
 *     (defaultMode, UI toggles, JPG quality, thermal guard, shared customRecipesJson, etc.).
 *  4. Return the target mode's 8 non-KameraSettings runtime fields separately so KameraViewModel can
 *     apply them to hardware / UiState with a 5~10 line glue call (no field mapping in ViewModel).
 *
 * Zero Android / DataStore imports: persistence goes through [Store.transact], and [mutex] serializes
 * concurrent rapid switch/reset calls from the same coordinator instance. Unwired on purpose until
 * Antigravity connects it to KameraViewModel with a tiny Store adapter around ModeCaptureSettingsRepository.
 */
class ModeSwitchCoordinator(private val store: Store) {

    /** Atomic read-modify-write port over a vault store (one DataStore transaction per transact call). */
    interface Store {
        suspend fun read(): ModeCaptureSettingsVault
        suspend fun transact(
            transform: (ModeCaptureSettingsVault) -> ModeCaptureSettingsVault,
        ): ModeCaptureSettingsVault
    }

    private val mutex = Mutex()

    suspend fun switchMode(
        fromMode: KameraMode,
        toMode: KameraMode,
        currentSettings: KameraSettings,
        currentRuntime: ModeCaptureRuntimeState,
    ): ModeSwitchResult = mutex.withLock {
        if (fromMode == toMode) {
            val vaultNow = store.read()
            return@withLock ModeSwitchResult(
                activeMode = fromMode,
                settings = currentSettings,
                runtime = currentRuntime,
                vault = vaultNow,
                modeChanged = false,
                activeModeReset = false,
            )
        }

        val leavingProfile = buildProfileFromActive(fromMode, currentSettings, currentRuntime)
        val committed = store.transact { vault ->
            vault.updateProfile(fromMode) { leavingProfile }
        }
        val targetProfile = committed.profileFor(toMode).sanitizedFor(toMode)
        ModeSwitchResult(
            activeMode = toMode,
            settings = applyProfileToSettings(currentSettings, targetProfile, toMode),
            runtime = runtimeFromProfile(targetProfile, toMode),
            vault = committed,
            modeChanged = true,
            activeModeReset = false,
        )
    }

    /**
     * Resets only [modeToReset] in the vault (other mode's slot is never touched).
     * If resetting the currently active mode, applies that mode's defaults immediately; otherwise the
     * active mode's in-memory settings and runtime remain completely unchanged.
     */
    suspend fun resetMode(
        currentMode: KameraMode,
        modeToReset: KameraMode,
        currentSettings: KameraSettings,
        currentRuntime: ModeCaptureRuntimeState,
    ): ModeSwitchResult = mutex.withLock {
        val committed = store.transact { vault ->
            ModeCaptureSyncLogic.resetSingleModeToDefaults(vault, modeToReset)
        }
        if (modeToReset != currentMode) {
            return@withLock ModeSwitchResult(
                activeMode = currentMode,
                settings = currentSettings,
                runtime = currentRuntime,
                vault = committed,
                modeChanged = false,
                activeModeReset = false,
            )
        }
        val defaultProfile = committed.profileFor(currentMode).sanitizedFor(currentMode)
        ModeSwitchResult(
            activeMode = currentMode,
            settings = applyProfileToSettings(currentSettings, defaultProfile, currentMode),
            runtime = runtimeFromProfile(defaultProfile, currentMode),
            vault = committed,
            modeChanged = false,
            activeModeReset = true,
        )
    }

    companion object {
        /** Exact 7 flat fields shared with ModeCaptureSettingsVault.syncOverlapFromKameraSettings. */
        fun buildProfileFromActive(
            mode: KameraMode,
            settings: KameraSettings,
            runtime: ModeCaptureRuntimeState,
        ): ModeCaptureProfile = ModeCaptureProfile(
            saveDng = settings.saveDng,
            saveLinearDng = runtime.saveLinearDng,
            strategy = runtime.strategy,
            lastActiveLookId = settings.lastActiveLookId,
            lastActiveLookIntensity = settings.lastActiveLookIntensity,
            pinnedMainLookIds = settings.pinnedMainLookIds,
            activeProfileId = settings.activeProfileId,
            customC1 = settings.customC1,
            customC2 = settings.customC2,
            preferredLensId = runtime.preferredLensId,
            targetUnifiedZoom = runtime.targetUnifiedZoom,
            manualIso = runtime.manualIso,
            manualShutterNs = runtime.manualShutterNs,
            manualWbKelvin = runtime.manualWbKelvin,
            exposureCompensationEv = runtime.exposureCompensationEv,
        ).sanitizedFor(mode)

        /** Overwrites ONLY the 7 mode-owned KameraSettings fields; every other field is preserved. */
        fun applyProfileToSettings(
            settings: KameraSettings,
            profile: ModeCaptureProfile,
            mode: KameraMode,
        ): KameraSettings {
            val clean = profile.sanitizedFor(mode)
            return settings.copy(
                saveDng = clean.saveDng,
                lastActiveLookId = clean.lastActiveLookId,
                lastActiveLookIntensity = clean.lastActiveLookIntensity,
                pinnedMainLookIds = clean.pinnedMainLookIds,
                activeProfileId = clean.activeProfileId,
                customC1 = clean.customC1,
                customC2 = clean.customC2,
            )
        }

        fun runtimeFromProfile(profile: ModeCaptureProfile, mode: KameraMode): ModeCaptureRuntimeState =
            ModeCaptureRuntimeState.fromProfile(profile.sanitizedFor(mode))
    }
}

/** The 8 ModeCaptureProfile fields that do not have a flat counterpart in KameraSettings. */
data class ModeCaptureRuntimeState(
    val saveLinearDng: Boolean = false,
    val strategy: CaptureStrategyPreference = CaptureStrategyPreference.S1B_SINGLE_AUTO_LOWLIGHT,
    val preferredLensId: String? = null,
    val targetUnifiedZoom: Float? = null,
    val manualIso: Int? = null,
    val manualShutterNs: Long? = null,
    val manualWbKelvin: Int? = null,
    val exposureCompensationEv: Float = 0f,
) {
    companion object {
        fun fromProfile(profile: ModeCaptureProfile): ModeCaptureRuntimeState = ModeCaptureRuntimeState(
            saveLinearDng = profile.saveLinearDng,
            strategy = profile.strategy,
            preferredLensId = profile.preferredLensId,
            targetUnifiedZoom = profile.targetUnifiedZoom,
            manualIso = profile.manualIso,
            manualShutterNs = profile.manualShutterNs,
            manualWbKelvin = profile.manualWbKelvin,
            exposureCompensationEv = profile.exposureCompensationEv,
        )
    }
}

data class ModeSwitchResult(
    val activeMode: KameraMode,
    val settings: KameraSettings,
    val runtime: ModeCaptureRuntimeState,
    val vault: ModeCaptureSettingsVault,
    val modeChanged: Boolean,
    val activeModeReset: Boolean,
)
