package fam.agentcam.kamera.core.settings

/**
 * Pure-Kotlin migration and update policy for ModeCaptureSettingsRepository.
 * Zero Android imports so migration rules are fully unit-testable on the JVM.
 */
object ModeCaptureSyncLogic {

    /**
     * First-time migration from legacy flat KameraSettings (or null when no prior settings exist).
     *
     * Crucial S3A guarantee: legacy global saveDng (historically default true) is NEVER copied into
     * the Snap profile — Snap keeps its charter default saveDng = false. Pro keeps legacy saveDng
     * (Pro default is true for compatibility). Look / intensity / pinned list / C1 / C2 overlap
     * settings are carried over into each mode's own starting baseline.
     */
    fun initialVaultFromLegacy(settings: KameraSettings?): ModeCaptureSettingsVault {
        if (settings == null) return ModeCaptureSettingsVault.defaults()
        val base = ModeCaptureSettingsVault.defaults()
        val snap = base.snap.copy(
            saveDng = base.snap.saveDng, // S3A stays false
            lastActiveLookId = settings.lastActiveLookId,
            lastActiveLookIntensity = settings.lastActiveLookIntensity,
            pinnedMainLookIds = settings.pinnedMainLookIds,
            activeProfileId = settings.activeProfileId,
            customC1 = settings.customC1,
            customC2 = settings.customC2,
        ).sanitizedFor(KameraMode.SNAP)
        val pro = base.pro.copy(
            saveDng = settings.saveDng,
            lastActiveLookId = settings.lastActiveLookId,
            lastActiveLookIntensity = settings.lastActiveLookIntensity,
            pinnedMainLookIds = settings.pinnedMainLookIds,
            activeProfileId = settings.activeProfileId,
            customC1 = settings.customC1,
            customC2 = settings.customC2,
        ).sanitizedFor(KameraMode.PRO)
        return ModeCaptureSettingsVault(snap = snap, pro = pro)
    }

    fun encodeVault(vault: ModeCaptureSettingsVault): String = vault.toJson()

    fun decodeVaultOrDefault(raw: String?): ModeCaptureSettingsVault = ModeCaptureSettingsVault.fromJson(raw)

    fun updateSingleMode(
        vault: ModeCaptureSettingsVault,
        mode: KameraMode,
        transform: (ModeCaptureProfile) -> ModeCaptureProfile,
    ): ModeCaptureSettingsVault = vault.updateProfile(mode, transform)

    fun resetSingleModeToDefaults(
        vault: ModeCaptureSettingsVault,
        mode: KameraMode,
    ): ModeCaptureSettingsVault = when (mode) {
        KameraMode.SNAP -> vault.copy(snap = ModeCaptureProfile.snapDefault())
        KameraMode.PRO -> vault.copy(pro = ModeCaptureProfile.proDefault())
    }
}
