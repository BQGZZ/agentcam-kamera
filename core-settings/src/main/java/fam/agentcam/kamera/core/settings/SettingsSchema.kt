package fam.agentcam.kamera.core.settings

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.kameraSettingsDataStore by preferencesDataStore(name = "kamera_settings_v5")

/** Minimal dual-mode capture paradigm: Snap (clean fast capture) vs Pro (full 6-dial manual + histogram). */
enum class KameraMode(val labelZh: String, val labelEn: String) {
    SNAP("瞬拍", "Snap"),
    PRO("专业", "Pro"),
}

enum class RawDenoiseLevel(val levelCode: Int, val labelZh: String) {
    OFF(0, "关闭"),
    LIGHT(1, "轻度"),
    STANDARD(2, "标准"),
    ;

    companion object {
        fun fromName(raw: String?): RawDenoiseLevel =
            entries.firstOrNull { it.name == raw } ?: STANDARD
    }
}

/**
 * Single source of truth for V4 Dual-Layer Settings (Milestone 0B / 0.2.0).
 *
 * - Normal layer: zero-jargon daily switches (hollow preset library removed in favor of real
 *   top-bar HardwareProfiles + C1/C2).
 * - Pro layer: 5 strictly orthogonal sections (UI, Capture, File, Agent, Lab) with max depth 2.
 */
data class KameraSettings(
    // Normal layer: daily zero-jargon switches
    val saveDng: Boolean = true,
    val shutterSoundAndHaptics: Boolean = true,
    val recordGpsLocation: Boolean = false,
    val hardwareShutterAndVolumeKeys: Boolean = true,

    // Pro Section 1: UI
    val showRuleOfThirdsGrid: Boolean = true,
    val showLevelIndicator: Boolean = true,
    val showLiveParameterBar: Boolean = true,
    val showProHistogram: Boolean = true,

    // Pro Section 2: Capture Parameters
    val defaultMode: KameraMode = KameraMode.SNAP,
    /** Re-opening after 30+ minutes resets look back to Original (Khronos PBR Neutral). */
    val autoResetFilterOnIdle: Boolean = true,
    val rawPreviewInPro: Boolean = false,

    // Pro Section 3: File Parameters
    val jpgQuality: Int = 95,
    val socialSrgbGuard: Boolean = true,
    val rawDenoiseLevel: RawDenoiseLevel = RawDenoiseLevel.STANDARD,
    val ultraWideOpticalFixEnabled: Boolean = true,

    // Pro Section 4: On-Device Agent Features (0.2.0 is 100% offline; L3 BYOK deferred to 0.3.0)
    val positiveCueOnly: Boolean = true,
    val depthAssistEnabled: Boolean = true,

    // Pro Section 5: Lab Features
    val halfPressAgentTuneEnabled: Boolean = true,
    val thermalThrottleGuard: Boolean = true,

    // Persisted camera workspace state
    val activeProfileId: String = HardwareProfileSlot.DEFAULT.id,
    val customC1: HardwareProfile? = null,
    val customC2: HardwareProfile? = null,
    /** Ordered 5 look IDs pinned onto the main camera strip (after "original"). */
    val pinnedMainLookIds: List<String> = DEFAULT_PINNED_MAIN_LOOK_IDS,
    /** Serialized JSON array of user-created custom ColorRecipes. */
    val customRecipesJson: String = "[]",
    /** Last persisted camera pause timestamp (survives cold-start process death for 30-min reset). */
    val lastSessionPauseMs: Long = 0L,
    /** Last selected look ID (restored if returning within 30 min or autoResetFilterOnIdle=false). */
    val lastActiveLookId: String? = null,
    val lastActiveLookIntensity: Int = 100,
) {
    companion object {
        const val IDLE_RESET_THRESHOLD_MS: Long = 30L * 60L * 1000L // 30 minutes

        val DEFAULT_PINNED_MAIN_LOOK_IDS: List<String> = listOf(
            "canon_portrait",   // 人像柔和
            "ricoh_positive",   // 街头高反差
            "cc",               // 暖调胶片 (富士CC)
            "nc",               // 清冷胶片 (富士NC)
            "monochrome",       // 纯正黑白
        )

        val STABLE_DEFAULT = KameraSettings()
    }
}

class KameraSettingsRepository(private val context: Context) {

    private object Keys {
        val SAVE_DNG = booleanPreferencesKey("save_dng")
        val SHUTTER_SOUND_HAPTICS = booleanPreferencesKey("shutter_sound_haptics")
        val RECORD_GPS = booleanPreferencesKey("record_gps")
        val HARDWARE_SHUTTER_KEYS = booleanPreferencesKey("hardware_shutter_keys")

        val SHOW_GRID = booleanPreferencesKey("show_grid")
        val SHOW_LEVEL = booleanPreferencesKey("show_level")
        val SHOW_PARAM_BAR = booleanPreferencesKey("show_param_bar")
        val SHOW_PRO_HISTOGRAM = booleanPreferencesKey("show_pro_histogram")

        val DEFAULT_MODE = stringPreferencesKey("default_mode")
        val AUTO_RESET_FILTER = booleanPreferencesKey("auto_reset_filter")
        val RAW_PREVIEW_PRO = booleanPreferencesKey("raw_preview_pro")

        val JPG_QUALITY = intPreferencesKey("jpg_quality")
        val SOCIAL_SRGB_GUARD = booleanPreferencesKey("social_srgb_guard")
        val RAW_DENOISE_LEVEL = stringPreferencesKey("raw_denoise_level")
        val ULTRAWIDE_OPTICAL_FIX = booleanPreferencesKey("ultrawide_optical_fix")

        val POSITIVE_CUE_ONLY = booleanPreferencesKey("positive_cue_only")
        val DEPTH_ASSIST = booleanPreferencesKey("depth_assist")

        val HALF_PRESS_AGENT_TUNE = booleanPreferencesKey("half_press_agent_tune")
        val THERMAL_THROTTLE_GUARD = booleanPreferencesKey("thermal_throttle_guard")

        val ACTIVE_PROFILE_ID = stringPreferencesKey("active_profile_id")
        val CUSTOM_C1_JSON = stringPreferencesKey("custom_c1_json")
        val CUSTOM_C2_JSON = stringPreferencesKey("custom_c2_json")
        val PINNED_MAIN_LOOKS = stringPreferencesKey("pinned_main_looks")
        val CUSTOM_RECIPES_JSON = stringPreferencesKey("custom_recipes_json")
        val LAST_PAUSE_MS = longPreferencesKey("last_pause_ms")
        val LAST_LOOK_ID = stringPreferencesKey("last_look_id")
        val LAST_LOOK_INTENSITY = intPreferencesKey("last_look_intensity")
    }

    val settings: Flow<KameraSettings> = context.kameraSettingsDataStore.data.map { p ->
        // 0.2.0 enforces strict offline-first 0-byte outbound default.
        OfflineGate.setByokEnabled(false)
        val pinnedRaw = p[Keys.PINNED_MAIN_LOOKS]
        val pinned = if (pinnedRaw.isNullOrBlank()) {
            KameraSettings.DEFAULT_PINNED_MAIN_LOOK_IDS
        } else {
            pinnedRaw.split(',').map { it.trim() }.filter { it.isNotEmpty() }.take(5)
                .ifEmpty { KameraSettings.DEFAULT_PINNED_MAIN_LOOK_IDS }
        }
        KameraSettings(
            saveDng = p[Keys.SAVE_DNG] ?: true,
            shutterSoundAndHaptics = p[Keys.SHUTTER_SOUND_HAPTICS] ?: true,
            recordGpsLocation = p[Keys.RECORD_GPS] ?: false,
            hardwareShutterAndVolumeKeys = p[Keys.HARDWARE_SHUTTER_KEYS] ?: true,
            showRuleOfThirdsGrid = p[Keys.SHOW_GRID] ?: true,
            showLevelIndicator = p[Keys.SHOW_LEVEL] ?: true,
            showLiveParameterBar = p[Keys.SHOW_PARAM_BAR] ?: true,
            showProHistogram = p[Keys.SHOW_PRO_HISTOGRAM] ?: true,
            defaultMode = parseMode(p[Keys.DEFAULT_MODE]),
            autoResetFilterOnIdle = p[Keys.AUTO_RESET_FILTER] ?: true,
            rawPreviewInPro = p[Keys.RAW_PREVIEW_PRO] ?: false,
            jpgQuality = (p[Keys.JPG_QUALITY] ?: 95).coerceIn(75, 100),
            socialSrgbGuard = p[Keys.SOCIAL_SRGB_GUARD] ?: true,
            rawDenoiseLevel = RawDenoiseLevel.fromName(p[Keys.RAW_DENOISE_LEVEL]),
            ultraWideOpticalFixEnabled = p[Keys.ULTRAWIDE_OPTICAL_FIX] ?: true,
            positiveCueOnly = p[Keys.POSITIVE_CUE_ONLY] ?: true,
            depthAssistEnabled = p[Keys.DEPTH_ASSIST] ?: true,
            halfPressAgentTuneEnabled = p[Keys.HALF_PRESS_AGENT_TUNE] ?: true,
            thermalThrottleGuard = p[Keys.THERMAL_THROTTLE_GUARD] ?: true,
            activeProfileId = p[Keys.ACTIVE_PROFILE_ID] ?: HardwareProfileSlot.DEFAULT.id,
            customC1 = HardwareProfile.fromJson(p[Keys.CUSTOM_C1_JSON], HardwareProfileSlot.C1),
            customC2 = HardwareProfile.fromJson(p[Keys.CUSTOM_C2_JSON], HardwareProfileSlot.C2),
            pinnedMainLookIds = pinned,
            customRecipesJson = p[Keys.CUSTOM_RECIPES_JSON] ?: "[]",
            lastSessionPauseMs = p[Keys.LAST_PAUSE_MS] ?: 0L,
            lastActiveLookId = p[Keys.LAST_LOOK_ID]?.takeIf { it.isNotBlank() },
            lastActiveLookIntensity = (p[Keys.LAST_LOOK_INTENSITY] ?: 100).coerceIn(0, 100),
        )
    }

    suspend fun update(transform: (KameraSettings) -> KameraSettings) {
        context.kameraSettingsDataStore.edit { p ->
            val current = KameraSettings(
                saveDng = p[Keys.SAVE_DNG] ?: true,
                shutterSoundAndHaptics = p[Keys.SHUTTER_SOUND_HAPTICS] ?: true,
                recordGpsLocation = p[Keys.RECORD_GPS] ?: false,
                hardwareShutterAndVolumeKeys = p[Keys.HARDWARE_SHUTTER_KEYS] ?: true,
                showRuleOfThirdsGrid = p[Keys.SHOW_GRID] ?: true,
                showLevelIndicator = p[Keys.SHOW_LEVEL] ?: true,
                showLiveParameterBar = p[Keys.SHOW_PARAM_BAR] ?: true,
                showProHistogram = p[Keys.SHOW_PRO_HISTOGRAM] ?: true,
                defaultMode = parseMode(p[Keys.DEFAULT_MODE]),
                autoResetFilterOnIdle = p[Keys.AUTO_RESET_FILTER] ?: true,
                rawPreviewInPro = p[Keys.RAW_PREVIEW_PRO] ?: false,
                jpgQuality = (p[Keys.JPG_QUALITY] ?: 95).coerceIn(75, 100),
                socialSrgbGuard = p[Keys.SOCIAL_SRGB_GUARD] ?: true,
                rawDenoiseLevel = RawDenoiseLevel.fromName(p[Keys.RAW_DENOISE_LEVEL]),
                ultraWideOpticalFixEnabled = p[Keys.ULTRAWIDE_OPTICAL_FIX] ?: true,
                positiveCueOnly = p[Keys.POSITIVE_CUE_ONLY] ?: true,
                depthAssistEnabled = p[Keys.DEPTH_ASSIST] ?: true,
                halfPressAgentTuneEnabled = p[Keys.HALF_PRESS_AGENT_TUNE] ?: true,
                thermalThrottleGuard = p[Keys.THERMAL_THROTTLE_GUARD] ?: true,
                activeProfileId = p[Keys.ACTIVE_PROFILE_ID] ?: HardwareProfileSlot.DEFAULT.id,
                customC1 = HardwareProfile.fromJson(p[Keys.CUSTOM_C1_JSON], HardwareProfileSlot.C1),
                customC2 = HardwareProfile.fromJson(p[Keys.CUSTOM_C2_JSON], HardwareProfileSlot.C2),
                pinnedMainLookIds = p[Keys.PINNED_MAIN_LOOKS]
                    ?.split(',')?.map { it.trim() }?.filter { it.isNotEmpty() }?.take(5)
                    ?.ifEmpty { KameraSettings.DEFAULT_PINNED_MAIN_LOOK_IDS }
                    ?: KameraSettings.DEFAULT_PINNED_MAIN_LOOK_IDS,
                customRecipesJson = p[Keys.CUSTOM_RECIPES_JSON] ?: "[]",
                lastSessionPauseMs = p[Keys.LAST_PAUSE_MS] ?: 0L,
                lastActiveLookId = p[Keys.LAST_LOOK_ID]?.takeIf { it.isNotBlank() },
                lastActiveLookIntensity = (p[Keys.LAST_LOOK_INTENSITY] ?: 100).coerceIn(0, 100),
            )
            val next = transform(current)
            p[Keys.SAVE_DNG] = next.saveDng
            p[Keys.SHUTTER_SOUND_HAPTICS] = next.shutterSoundAndHaptics
            p[Keys.RECORD_GPS] = next.recordGpsLocation
            p[Keys.HARDWARE_SHUTTER_KEYS] = next.hardwareShutterAndVolumeKeys
            p[Keys.SHOW_GRID] = next.showRuleOfThirdsGrid
            p[Keys.SHOW_LEVEL] = next.showLevelIndicator
            p[Keys.SHOW_PARAM_BAR] = next.showLiveParameterBar
            p[Keys.SHOW_PRO_HISTOGRAM] = next.showProHistogram
            p[Keys.DEFAULT_MODE] = next.defaultMode.name
            p[Keys.AUTO_RESET_FILTER] = next.autoResetFilterOnIdle
            p[Keys.RAW_PREVIEW_PRO] = next.rawPreviewInPro
            p[Keys.JPG_QUALITY] = next.jpgQuality.coerceIn(75, 100)
            p[Keys.SOCIAL_SRGB_GUARD] = next.socialSrgbGuard
            p[Keys.RAW_DENOISE_LEVEL] = next.rawDenoiseLevel.name
            p[Keys.ULTRAWIDE_OPTICAL_FIX] = next.ultraWideOpticalFixEnabled
            p[Keys.POSITIVE_CUE_ONLY] = next.positiveCueOnly
            p[Keys.DEPTH_ASSIST] = next.depthAssistEnabled
            p[Keys.HALF_PRESS_AGENT_TUNE] = next.halfPressAgentTuneEnabled
            p[Keys.THERMAL_THROTTLE_GUARD] = next.thermalThrottleGuard
            p[Keys.ACTIVE_PROFILE_ID] = next.activeProfileId
            p[Keys.CUSTOM_C1_JSON] = HardwareProfile.toJson(next.customC1)
            p[Keys.CUSTOM_C2_JSON] = HardwareProfile.toJson(next.customC2)
            p[Keys.PINNED_MAIN_LOOKS] = next.pinnedMainLookIds.take(5).joinToString(",")
            p[Keys.CUSTOM_RECIPES_JSON] = next.customRecipesJson
            p[Keys.LAST_PAUSE_MS] = next.lastSessionPauseMs
            p[Keys.LAST_LOOK_ID] = next.lastActiveLookId.orEmpty()
            p[Keys.LAST_LOOK_INTENSITY] = next.lastActiveLookIntensity.coerceIn(0, 100)
        }
    }

    suspend fun resetToStableDefaults() {
        update { current ->
            // Preserve user's saved C1/C2 profiles and custom color recipes while resetting switches to stable defaults.
            KameraSettings.STABLE_DEFAULT.copy(
                customC1 = current.customC1,
                customC2 = current.customC2,
                customRecipesJson = current.customRecipesJson,
            )
        }
    }

    private fun parseMode(raw: String?): KameraMode = when (raw) {
        KameraMode.PRO.name, "DIRECTOR" -> KameraMode.PRO
        else -> KameraMode.SNAP
    }
}
