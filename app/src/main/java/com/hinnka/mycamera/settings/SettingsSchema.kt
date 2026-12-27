package com.hinnka.mycamera.settings

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.hinnka.mycamera.utils.OfflineGate
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.kameraSettingsDataStore by preferencesDataStore(name = "kamera_settings_v4")

/** Minimal dual-mode capture paradigm. */
enum class KameraMode(val labelZh: String, val labelEn: String) {
    SNAP("瞬拍", "Snap"),
    DIRECTOR("导演精拍", "Director"),
}

/** Built-in 5 offline scene presets (0 on-device LLM required). */
enum class OfflineScenePreset(
    val id: String,
    val titleZh: String,
    val subtitleZh: String,
    val defaultMode: KameraMode,
    val saveDng: Boolean,
    val preserveWeirdLight: Boolean,
    val nightStealth: Boolean,
) {
    DAILY_SNAP(
        id = "daily_snap",
        titleZh = "日常随手",
        subtitleZh = "低热瞬拍 + sRGB 防偏色直出",
        defaultMode = KameraMode.SNAP,
        saveDng = true,
        preserveWeirdLight = false,
        nightStealth = false,
    ),
    STREET_35MM(
        id = "street_35mm",
        titleZh = "街头人文",
        subtitleZh = "35mm 主摄 + 实体快门抓拍优先",
        defaultMode = KameraMode.SNAP,
        saveDng = true,
        preserveWeirdLight = false,
        nightStealth = false,
    ),
    NIGHT_AMBIENT(
        id = "night_ambient",
        titleZh = "暗夜剧场",
        subtitleZh = "忠于现场怪光 + 暗夜低扰隐身",
        defaultMode = KameraMode.SNAP,
        saveDng = true,
        preserveWeirdLight = true,
        nightStealth = true,
    ),
    PORTRAIT_NATURAL(
        id = "portrait_natural",
        titleZh = "自然人像",
        subtitleZh = "柔和肤色保护 + 导演景深预备",
        defaultMode = KameraMode.DIRECTOR,
        saveDng = true,
        preserveWeirdLight = false,
        nightStealth = false,
    ),
    SERIOUS_STUDIO(
        id = "serious_studio",
        titleZh = "严肃创作",
        subtitleZh = "导演精拍 + 全尺寸 DNG 底片",
        defaultMode = KameraMode.DIRECTOR,
        saveDng = true,
        preserveWeirdLight = true,
        nightStealth = false,
    );

    companion object {
        fun fromId(id: String?): OfflineScenePreset =
            entries.firstOrNull { it.id == id } ?: DAILY_SNAP
    }
}

/**
 * Single source of truth for V4 Dual-Layer Settings.
 *
 * Normal layer exposes 1 collapsible offline preset bar + 5 zero-jargon switches.
 * Pro layer organizes advanced options into 5 strictly orthogonal sections (max depth 2).
 */
data class KameraSettings(
    // Normal layer: 1 collapsible preset bar + 5 zero-jargon switches
    val activeScenePreset: OfflineScenePreset = OfflineScenePreset.DAILY_SNAP,
    val saveDng: Boolean = true,
    val shutterSoundAndHaptics: Boolean = true,
    val recordGpsLocation: Boolean = false,
    val hardwareShutterAndVolumeKeys: Boolean = true,
    val cloudAiByokEnabled: Boolean = false,

    // Pro Section 1: UI
    val showRuleOfThirdsGrid: Boolean = true,
    val showLevelIndicator: Boolean = true,
    val showLiveParameterBar: Boolean = true,

    // Pro Section 2: Capture Parameters
    val defaultMode: KameraMode = KameraMode.SNAP,
    val autoResetFilterOnIdle: Boolean = true,
    val rawPreviewInDirector: Boolean = false,

    // Pro Section 3: File Parameters
    val jpgQuality: Int = 95,
    val socialSrgbGuard: Boolean = true,

    // Pro Section 4: Agent Features (strictly offline unless BYOK enabled)
    val positiveCueOnly: Boolean = true,
    val depthDirectorAssistEnabled: Boolean = false,

    // Pro Section 5: Lab Features
    val nubiaHalfPressDirectorBorrow: Boolean = true,
    val thermalThrottleGuard: Boolean = true,
) {
    companion object {
        val STABLE_DEFAULT = KameraSettings()
    }
}

class KameraSettingsRepository(private val context: Context) {

    private object Keys {
        val SCENE_PRESET = stringPreferencesKey("scene_preset")
        val SAVE_DNG = booleanPreferencesKey("save_dng")
        val SHUTTER_SOUND_HAPTICS = booleanPreferencesKey("shutter_sound_haptics")
        val RECORD_GPS = booleanPreferencesKey("record_gps")
        val HARDWARE_SHUTTER_KEYS = booleanPreferencesKey("hardware_shutter_keys")
        val CLOUD_AI_BYOK = booleanPreferencesKey("cloud_ai_byok")

        val SHOW_GRID = booleanPreferencesKey("show_grid")
        val SHOW_LEVEL = booleanPreferencesKey("show_level")
        val SHOW_PARAM_BAR = booleanPreferencesKey("show_param_bar")

        val DEFAULT_MODE = stringPreferencesKey("default_mode")
        val AUTO_RESET_FILTER = booleanPreferencesKey("auto_reset_filter")
        val RAW_PREVIEW_DIRECTOR = booleanPreferencesKey("raw_preview_director")

        val JPG_QUALITY = intPreferencesKey("jpg_quality")
        val SOCIAL_SRGB_GUARD = booleanPreferencesKey("social_srgb_guard")

        val POSITIVE_CUE_ONLY = booleanPreferencesKey("positive_cue_only")
        val DEPTH_DIRECTOR_ASSIST = booleanPreferencesKey("depth_director_assist")

        val NUBIA_HALF_PRESS_BORROW = booleanPreferencesKey("nubia_half_press_borrow")
        val THERMAL_THROTTLE_GUARD = booleanPreferencesKey("thermal_throttle_guard")
    }

    val settings: Flow<KameraSettings> = context.kameraSettingsDataStore.data.map { p ->
        val byok = p[Keys.CLOUD_AI_BYOK] ?: false
        OfflineGate.setByokEnabled(byok)
        KameraSettings(
            activeScenePreset = OfflineScenePreset.fromId(p[Keys.SCENE_PRESET]),
            saveDng = p[Keys.SAVE_DNG] ?: true,
            shutterSoundAndHaptics = p[Keys.SHUTTER_SOUND_HAPTICS] ?: true,
            recordGpsLocation = p[Keys.RECORD_GPS] ?: false,
            hardwareShutterAndVolumeKeys = p[Keys.HARDWARE_SHUTTER_KEYS] ?: true,
            cloudAiByokEnabled = byok,
            showRuleOfThirdsGrid = p[Keys.SHOW_GRID] ?: true,
            showLevelIndicator = p[Keys.SHOW_LEVEL] ?: true,
            showLiveParameterBar = p[Keys.SHOW_PARAM_BAR] ?: true,
            defaultMode = runCatching {
                KameraMode.valueOf(p[Keys.DEFAULT_MODE] ?: KameraMode.SNAP.name)
            }.getOrDefault(KameraMode.SNAP),
            autoResetFilterOnIdle = p[Keys.AUTO_RESET_FILTER] ?: true,
            rawPreviewInDirector = p[Keys.RAW_PREVIEW_DIRECTOR] ?: false,
            jpgQuality = (p[Keys.JPG_QUALITY] ?: 95).coerceIn(75, 100),
            socialSrgbGuard = p[Keys.SOCIAL_SRGB_GUARD] ?: true,
            positiveCueOnly = p[Keys.POSITIVE_CUE_ONLY] ?: true,
            depthDirectorAssistEnabled = p[Keys.DEPTH_DIRECTOR_ASSIST] ?: false,
            nubiaHalfPressDirectorBorrow = p[Keys.NUBIA_HALF_PRESS_BORROW] ?: true,
            thermalThrottleGuard = p[Keys.THERMAL_THROTTLE_GUARD] ?: true,
        )
    }

    suspend fun update(transform: (KameraSettings) -> KameraSettings) {
        context.kameraSettingsDataStore.edit { p ->
            val current = KameraSettings(
                activeScenePreset = OfflineScenePreset.fromId(p[Keys.SCENE_PRESET]),
                saveDng = p[Keys.SAVE_DNG] ?: true,
                shutterSoundAndHaptics = p[Keys.SHUTTER_SOUND_HAPTICS] ?: true,
                recordGpsLocation = p[Keys.RECORD_GPS] ?: false,
                hardwareShutterAndVolumeKeys = p[Keys.HARDWARE_SHUTTER_KEYS] ?: true,
                cloudAiByokEnabled = p[Keys.CLOUD_AI_BYOK] ?: false,
                showRuleOfThirdsGrid = p[Keys.SHOW_GRID] ?: true,
                showLevelIndicator = p[Keys.SHOW_LEVEL] ?: true,
                showLiveParameterBar = p[Keys.SHOW_PARAM_BAR] ?: true,
                defaultMode = runCatching {
                    KameraMode.valueOf(p[Keys.DEFAULT_MODE] ?: KameraMode.SNAP.name)
                }.getOrDefault(KameraMode.SNAP),
                autoResetFilterOnIdle = p[Keys.AUTO_RESET_FILTER] ?: true,
                rawPreviewInDirector = p[Keys.RAW_PREVIEW_DIRECTOR] ?: false,
                jpgQuality = (p[Keys.JPG_QUALITY] ?: 95).coerceIn(75, 100),
                socialSrgbGuard = p[Keys.SOCIAL_SRGB_GUARD] ?: true,
                positiveCueOnly = p[Keys.POSITIVE_CUE_ONLY] ?: true,
                depthDirectorAssistEnabled = p[Keys.DEPTH_DIRECTOR_ASSIST] ?: false,
                nubiaHalfPressDirectorBorrow = p[Keys.NUBIA_HALF_PRESS_BORROW] ?: true,
                thermalThrottleGuard = p[Keys.THERMAL_THROTTLE_GUARD] ?: true,
            )
            val next = transform(current)
            OfflineGate.setByokEnabled(next.cloudAiByokEnabled)
            p[Keys.SCENE_PRESET] = next.activeScenePreset.id
            p[Keys.SAVE_DNG] = next.saveDng
            p[Keys.SHUTTER_SOUND_HAPTICS] = next.shutterSoundAndHaptics
            p[Keys.RECORD_GPS] = next.recordGpsLocation
            p[Keys.HARDWARE_SHUTTER_KEYS] = next.hardwareShutterAndVolumeKeys
            p[Keys.CLOUD_AI_BYOK] = next.cloudAiByokEnabled
            p[Keys.SHOW_GRID] = next.showRuleOfThirdsGrid
            p[Keys.SHOW_LEVEL] = next.showLevelIndicator
            p[Keys.SHOW_PARAM_BAR] = next.showLiveParameterBar
            p[Keys.DEFAULT_MODE] = next.defaultMode.name
            p[Keys.AUTO_RESET_FILTER] = next.autoResetFilterOnIdle
            p[Keys.RAW_PREVIEW_DIRECTOR] = next.rawPreviewInDirector
            p[Keys.JPG_QUALITY] = next.jpgQuality
            p[Keys.SOCIAL_SRGB_GUARD] = next.socialSrgbGuard
            p[Keys.POSITIVE_CUE_ONLY] = next.positiveCueOnly
            p[Keys.DEPTH_DIRECTOR_ASSIST] = next.depthDirectorAssistEnabled
            p[Keys.NUBIA_HALF_PRESS_BORROW] = next.nubiaHalfPressDirectorBorrow
            p[Keys.THERMAL_THROTTLE_GUARD] = next.thermalThrottleGuard
        }
    }

    suspend fun resetToStableDefaults() {
        update { KameraSettings.STABLE_DEFAULT }
    }
}
