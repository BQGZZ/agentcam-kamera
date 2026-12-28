package fam.agentcam.kamera.core.settings

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

// Dedicated DataStore file, separate from legacy kamera_settings_v5, avoiding multi-instance conflicts.
private val Context.modeCaptureVaultDataStore by preferencesDataStore(name = "kamera_mode_capture_v1")

/**
 * Persistent DataStore repository for per-mode independent capture settings (AGENT_CHARTER §4).
 *
 * Pure migration/safety policy lives in [ModeCaptureSyncLogic]. This class is a thin transactional
 * DataStore shell: updates to SNAP never touch PRO and vice versa, and absent/corrupt JSON falls back
 * to charter defaults (S3A saveDng=false on Snap, S1B strategy, P3A on Pro).
 *
 * Wiring into KameraViewModel mode switching is intentionally left to a small separate patch so
 * this foundation lands without touching large files.
 */
class ModeCaptureSettingsRepository(private val context: Context) {

    private object Keys {
        val VAULT_JSON = stringPreferencesKey("vault_json")
    }

    val vault: Flow<ModeCaptureSettingsVault> = context.modeCaptureVaultDataStore.data.map { prefs ->
        ModeCaptureSyncLogic.decodeVaultOrDefault(prefs[Keys.VAULT_JSON])
    }

    suspend fun current(): ModeCaptureSettingsVault = vault.first()

    suspend fun updateVault(transform: (ModeCaptureSettingsVault) -> ModeCaptureSettingsVault) {
        context.modeCaptureVaultDataStore.edit { prefs ->
            val current = ModeCaptureSyncLogic.decodeVaultOrDefault(prefs[Keys.VAULT_JSON])
            val next = transform(current)
            prefs[Keys.VAULT_JSON] = ModeCaptureSyncLogic.encodeVault(next)
        }
    }

    suspend fun updateProfile(
        mode: KameraMode,
        transform: (ModeCaptureProfile) -> ModeCaptureProfile,
    ) {
        updateVault { current ->
            ModeCaptureSyncLogic.updateSingleMode(current, mode, transform)
        }
    }

    suspend fun resetModeToDefaults(mode: KameraMode) {
        updateVault { current ->
            ModeCaptureSyncLogic.resetSingleModeToDefaults(current, mode)
        }
    }

    /**
     * One-time helper for callers migrating from KameraSettingsRepository on first run:
     * writes migrated vault only when store has never been populated (existing JSON is kept).
     */
    suspend fun initializeFromLegacyIfAbsent(legacy: KameraSettings?) {
        context.modeCaptureVaultDataStore.edit { prefs ->
            if (prefs[Keys.VAULT_JSON].isNullOrBlank()) {
                val migrated = ModeCaptureSyncLogic.initialVaultFromLegacy(legacy)
                prefs[Keys.VAULT_JSON] = ModeCaptureSyncLogic.encodeVault(migrated)
            }
        }
    }
}
