package fam.agentcam.kamera.core.settings

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser

/**
 * Capture strategy defaults aligned with AGENT_CHARTER v2 (S1B for Snap, P3A for Pro).
 * Hardware execution is performed by the caller/host; this enum is persisted intent only.
 */
enum class CaptureStrategyPreference(val wireName: String, val labelZh: String, val mode: KameraMode) {
    S1B_SINGLE_AUTO_LOWLIGHT("s1b_single_auto_lowlight", "单帧极速·极暗自动多帧", KameraMode.SNAP),
    SNAP_MANUAL_MULTI_FRAME("snap_manual_multi_frame", "手动多帧", KameraMode.SNAP),
    P3A_QUALITY_MULTI_FRAME("p3a_quality_multi_frame", "质感多帧", KameraMode.PRO),
    P3A_BACKLIGHT_BRACKET("p3a_backlight_bracket", "逆光包围", KameraMode.PRO),
    P3A_NIGHT("p3a_night", "夜景", KameraMode.PRO),
    PRO_MANUAL_SINGLE("pro_manual_single", "专业手动单帧", KameraMode.PRO),
    ;

    companion object {
        fun fromWireName(raw: String?): CaptureStrategyPreference? =
            entries.firstOrNull { it.wireName == raw }
    }
}

/**
 * Per-mode independently persisted capture settings (AGENT_CHARTER §4).
 *
 * Unmanaged or exited-host baselines for SNAP and PRO never bleed into each other.
 * Preset library itself (customRecipesJson) stays global/shared; each mode remembers its own
 * selected preset ID, intensity, look strip pins, shooting strategy, hardware profile slots
 * and optical/exposure baseline parameters.
 */
data class ModeCaptureProfile(
    val saveDng: Boolean,
    /** P4A optional merged linear DNG (Pro feature; default false). */
    val saveLinearDng: Boolean,
    val strategy: CaptureStrategyPreference,
    val lastActiveLookId: String?,
    val lastActiveLookIntensity: Int,
    val pinnedMainLookIds: List<String>,
    val activeProfileId: String,
    val customC1: HardwareProfile?,
    val customC2: HardwareProfile?,
    val preferredLensId: String?,
    val targetUnifiedZoom: Float?,
    val manualIso: Int?,
    val manualShutterNs: Long?,
    val manualWbKelvin: Int?,
    val exposureCompensationEv: Float,
) {
    fun sanitizedFor(mode: KameraMode): ModeCaptureProfile {
        val defaultProfile = if (mode == KameraMode.SNAP) snapDefault() else proDefault()
        val cleanPinned = pinnedMainLookIds
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinct()
            .take(5)
            .ifEmpty { KameraSettings.DEFAULT_PINNED_MAIN_LOOK_IDS }

        return copy(
            strategy = if (strategy.mode == mode) strategy else defaultProfile.strategy,
            lastActiveLookId = lastActiveLookId?.trim()?.takeIf { it.isNotEmpty() },
            lastActiveLookIntensity = lastActiveLookIntensity.coerceIn(0, 100),
            pinnedMainLookIds = cleanPinned,
            activeProfileId = activeProfileId.trim().ifEmpty { HardwareProfileSlot.DEFAULT.id },
            targetUnifiedZoom = targetUnifiedZoom?.takeIf { it.isFinite() && it > 0f },
            manualIso = manualIso?.takeIf { it > 0 },
            manualShutterNs = manualShutterNs?.takeIf { it > 0L },
            manualWbKelvin = manualWbKelvin?.takeIf { it in MIN_WB_KELVIN..MAX_WB_KELVIN },
            exposureCompensationEv = if (exposureCompensationEv.isFinite()) {
                exposureCompensationEv.coerceIn(-20f, 20f)
            } else {
                0f
            },
        )
    }

    fun toJsonObject(): JsonObject = JsonObject().apply {
        addProperty("saveDng", saveDng)
        addProperty("saveLinearDng", saveLinearDng)
        addProperty("strategy", strategy.wireName)
        if (lastActiveLookId != null) addProperty("lastActiveLookId", lastActiveLookId) else add("lastActiveLookId", null)
        addProperty("lastActiveLookIntensity", lastActiveLookIntensity)
        add("pinnedMainLookIds", JsonArray().apply { pinnedMainLookIds.forEach { add(it) } })
        addProperty("activeProfileId", activeProfileId)
        if (customC1 != null) add("customC1", JsonParser.parseString(HardwareProfile.toJson(customC1))) else add("customC1", null)
        if (customC2 != null) add("customC2", JsonParser.parseString(HardwareProfile.toJson(customC2))) else add("customC2", null)
        if (preferredLensId != null) addProperty("preferredLensId", preferredLensId) else add("preferredLensId", null)
        if (targetUnifiedZoom != null) addProperty("targetUnifiedZoom", targetUnifiedZoom) else add("targetUnifiedZoom", null)
        if (manualIso != null) addProperty("manualIso", manualIso) else add("manualIso", null)
        if (manualShutterNs != null) addProperty("manualShutterNs", manualShutterNs) else add("manualShutterNs", null)
        if (manualWbKelvin != null) addProperty("manualWbKelvin", manualWbKelvin) else add("manualWbKelvin", null)
        addProperty("exposureCompensationEv", exposureCompensationEv)
    }

    companion object {
        const val MIN_WB_KELVIN: Int = 1000
        const val MAX_WB_KELVIN: Int = 15000

        /** S1B + S3A + S4A defaults for Snap: single-frame priority, saveDng=false, clean 5 daily looks. */
        fun snapDefault(): ModeCaptureProfile = ModeCaptureProfile(
            saveDng = false,
            saveLinearDng = false,
            strategy = CaptureStrategyPreference.S1B_SINGLE_AUTO_LOWLIGHT,
            lastActiveLookId = null,
            lastActiveLookIntensity = 100,
            pinnedMainLookIds = KameraSettings.DEFAULT_PINNED_MAIN_LOOK_IDS,
            activeProfileId = HardwareProfileSlot.DEFAULT.id,
            customC1 = null,
            customC2 = null,
            preferredLensId = null,
            targetUnifiedZoom = null,
            manualIso = null,
            manualShutterNs = null,
            manualWbKelvin = null,
            exposureCompensationEv = 0f,
        )

        /**
         * Pro defaults: P3A quality multi-frame default. saveDng keeps legacy single-frame DNG
         * enabled for Pro compatibility; P4A merged linear DNG (saveLinearDng) defaults to off.
         */
        fun proDefault(): ModeCaptureProfile = snapDefault().copy(
            saveDng = true,
            saveLinearDng = false,
            strategy = CaptureStrategyPreference.P3A_QUALITY_MULTI_FRAME,
        )

        fun fromJsonObject(obj: JsonObject?, mode: KameraMode): ModeCaptureProfile {
            val def = if (mode == KameraMode.SNAP) snapDefault() else proDefault()
            if (obj == null) return def
            val pinned = obj.get("pinnedMainLookIds")
                ?.takeIf { it.isJsonArray }
                ?.asJsonArray
                ?.mapNotNull { el ->
                    runCatching { el.takeIf { it.isJsonPrimitive }?.asString }.getOrNull()
                }
                ?: def.pinnedMainLookIds

            return def.copy(
                saveDng = obj.optBoolean("saveDng") ?: def.saveDng,
                saveLinearDng = obj.optBoolean("saveLinearDng") ?: def.saveLinearDng,
                strategy = CaptureStrategyPreference.fromWireName(obj.optString("strategy")) ?: def.strategy,
                lastActiveLookId = obj.optNullableString("lastActiveLookId"),
                lastActiveLookIntensity = obj.optInt("lastActiveLookIntensity") ?: def.lastActiveLookIntensity,
                pinnedMainLookIds = pinned,
                activeProfileId = obj.optString("activeProfileId") ?: def.activeProfileId,
                customC1 = obj.get("customC1")
                    ?.takeIf { it.isJsonObject }
                    ?.let { runCatching { HardwareProfile.fromJson(it.toString(), HardwareProfileSlot.C1) }.getOrNull() },
                customC2 = obj.get("customC2")
                    ?.takeIf { it.isJsonObject }
                    ?.let { runCatching { HardwareProfile.fromJson(it.toString(), HardwareProfileSlot.C2) }.getOrNull() },
                preferredLensId = obj.optNullableString("preferredLensId"),
                targetUnifiedZoom = obj.optFloat("targetUnifiedZoom"),
                manualIso = obj.optInt("manualIso"),
                manualShutterNs = obj.optLong("manualShutterNs"),
                manualWbKelvin = obj.optInt("manualWbKelvin"),
                exposureCompensationEv = obj.optFloat("exposureCompensationEv") ?: def.exposureCompensationEv,
            ).sanitizedFor(mode)
        }
    }
}

/**
 * Immutable vault holding two independent per-mode profiles.
 * All updates are pure copies; writing one mode's slot never mutates the other mode's slot.
 */
data class ModeCaptureSettingsVault(
    val schemaVersion: Int = SCHEMA_VERSION,
    val snap: ModeCaptureProfile = ModeCaptureProfile.snapDefault(),
    val pro: ModeCaptureProfile = ModeCaptureProfile.proDefault(),
) {
    fun profileFor(mode: KameraMode): ModeCaptureProfile = when (mode) {
        KameraMode.SNAP -> snap
        KameraMode.PRO -> pro
    }

    fun updateProfile(
        mode: KameraMode,
        transform: (ModeCaptureProfile) -> ModeCaptureProfile,
    ): ModeCaptureSettingsVault = when (mode) {
        KameraMode.SNAP -> copy(snap = transform(snap).sanitizedFor(KameraMode.SNAP))
        KameraMode.PRO -> copy(pro = transform(pro).sanitizedFor(KameraMode.PRO))
    }

    /**
     * One-way field adapter for gradually migrating existing flat KameraSettings callers:
     * reads the overlapping fields into the target mode's slot without touching the other slot.
     * Callers still own wiring non-KameraSettings fields (zoom, lens, manual ISO/shutter/WB, strategy).
     */
    fun syncOverlapFromKameraSettings(settings: KameraSettings, mode: KameraMode): ModeCaptureSettingsVault =
        updateProfile(mode) { current ->
            current.copy(
                saveDng = settings.saveDng,
                lastActiveLookId = settings.lastActiveLookId,
                lastActiveLookIntensity = settings.lastActiveLookIntensity,
                pinnedMainLookIds = settings.pinnedMainLookIds,
                activeProfileId = settings.activeProfileId,
                customC1 = settings.customC1,
                customC2 = settings.customC2,
            )
        }

    fun toJson(): String = JsonObject().apply {
        addProperty("schemaVersion", schemaVersion)
        add("snap", snap.toJsonObject())
        add("pro", pro.toJsonObject())
    }.toString()

    companion object {
        const val SCHEMA_VERSION: Int = 1

        fun defaults(): ModeCaptureSettingsVault = ModeCaptureSettingsVault()

        fun fromJson(raw: String?): ModeCaptureSettingsVault {
            if (raw.isNullOrBlank()) return defaults()
            return runCatching {
                val root = JsonParser.parseString(raw).takeIf { it.isJsonObject }?.asJsonObject ?: return defaults()
                ModeCaptureSettingsVault(
                    schemaVersion = SCHEMA_VERSION,
                    snap = ModeCaptureProfile.fromJsonObject(root.get("snap")?.takeIf { it.isJsonObject }?.asJsonObject, KameraMode.SNAP),
                    pro = ModeCaptureProfile.fromJsonObject(root.get("pro")?.takeIf { it.isJsonObject }?.asJsonObject, KameraMode.PRO),
                )
            }.getOrElse { defaults() }
        }
    }
}

private fun JsonObject.optBoolean(name: String): Boolean? =
    get(name)?.takeIf { it.isJsonPrimitive }?.let { runCatching { it.asBoolean }.getOrNull() }

private fun JsonObject.optInt(name: String): Int? =
    get(name)?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isNumber }?.let { runCatching { it.asInt }.getOrNull() }

private fun JsonObject.optLong(name: String): Long? =
    get(name)?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isNumber }?.let { runCatching { it.asLong }.getOrNull() }

private fun JsonObject.optFloat(name: String): Float? =
    get(name)?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isNumber }?.let { runCatching { it.asFloat }.getOrNull() }

private fun JsonObject.optString(name: String): String? =
    get(name)?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.let { runCatching { it.asString }.getOrNull() }

private fun JsonObject.optNullableString(name: String): String? = optString(name)?.takeIf { it.isNotBlank() }
