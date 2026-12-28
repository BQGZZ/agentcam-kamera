package fam.agentcam.kamera.core.settings

import com.google.gson.Gson
import com.google.gson.annotations.SerializedName

enum class HardwareProfileSlot(val id: String, val labelZh: String, val isUserWritable: Boolean) {
    DEFAULT("default", "默认", false),
    STREET_35MM("street_35mm", "街头35mm", false),
    NIGHT_LOW_NOISE("night_low_noise", "暗夜低噪", false),
    PORTRAIT_SHALLOW("portrait_shallow", "人像浅景深", false),
    C1("c1", "C1", true),
    C2("c2", "C2", true),
}

enum class MeteringHint {
    MATRIX,
    CENTER,
    HIGHLIGHT_PROTECT,
    FACE_PRIORITY,
}

/**
 * Hardware-only shooting snapshot applied once to the currently active mode.
 *
 * Binds focal length & physical/exposure parameters ONLY — never binds color LUT/recipes.
 * Applying a snapshot to Snap or Pro does NOT merge or overwrite the other mode's persisted
 * settings (each mode keeps its own independent settings baseline).
 *
 * Product positioning (AGENT_CHARTER): shooting profiles anchor the *physical visual language*
 * of a Session/series (perspective, depth of field, shutter time feel, WB baseline), not dynamic
 * anti-blur guarantees. Dynamic anti-blur / exposure safety belongs to the host (Agent).
 */
data class HardwareProfile(
    @SerializedName("id") val id: String,
    @SerializedName("labelZh") val labelZh: String,
    @SerializedName("subtitleZh") val subtitleZh: String,
    @SerializedName("isUserSlot") val isUserSlot: Boolean = false,
    @SerializedName("isPopulated") val isPopulated: Boolean = true,
    /** Target unified zoom ratio (main rear sensor = 1.0x, e.g. 35mm on Nubia Z70U). Null = keep current. */
    @SerializedName("targetUnifiedZoom") val targetUnifiedZoom: Float? = null,
    /** Target physical aperture (e.g. f/1.59, f/2.0, f/2.8, f/4.0 on Z70U 35mm). Null = auto. */
    @SerializedName("targetAperture") val targetAperture: Float? = null,
    /** Minimum safe shutter speed in nanoseconds (e.g., 1/125s = 8_000_000L). Null = no floor. */
    @SerializedName("shutterFloorNs") val shutterFloorNs: Long? = null,
    /** Exposure compensation bias in EV stops (e.g., -0.3f for night highlight preservation). */
    @SerializedName("exposureBiasEv") val exposureBiasEv: Float = 0f,
    /** Optional fixed ISO (null = auto ISO). */
    @SerializedName("manualIso") val manualIso: Int? = null,
    /** Optional fixed shutter speed in ns (null = auto shutter). */
    @SerializedName("manualShutterNs") val manualShutterNs: Long? = null,
    /** Optional fixed white balance in Kelvin (null = auto WB). */
    @SerializedName("manualWbKelvin") val manualWbKelvin: Int? = null,
    @SerializedName("meteringHint") val meteringHint: MeteringHint = MeteringHint.MATRIX,
) {
    companion object {
        private val gson = Gson()

        val BUILT_IN_DEFAULT = HardwareProfile(
            id = HardwareProfileSlot.DEFAULT.id,
            labelZh = "默认",
            subtitleZh = "自动平衡曝光与焦段",
            isUserSlot = false,
            targetUnifiedZoom = null,
            targetAperture = null,
            shutterFloorNs = null,
            exposureBiasEv = 0f,
            meteringHint = MeteringHint.MATRIX,
        )

        val BUILT_IN_STREET_35MM = HardwareProfile(
            id = HardwareProfileSlot.STREET_35MM.id,
            labelZh = "街头35mm",
            subtitleZh = "35mm 主摄 · f/2.0 · 1/125s 防糊抓拍",
            isUserSlot = false,
            targetUnifiedZoom = 1.0f,
            targetAperture = 2.0f,
            shutterFloorNs = 8_000_000L, // 1/125s
            exposureBiasEv = -0.3f,
            meteringHint = MeteringHint.HIGHLIGHT_PROTECT,
        )

        val BUILT_IN_NIGHT_LOW_NOISE = HardwareProfile(
            id = HardwareProfileSlot.NIGHT_LOW_NOISE.id,
            labelZh = "暗夜低噪",
            subtitleZh = "最大物理光圈 f/1.59 · 高光保护 -0.3EV",
            isUserSlot = false,
            targetUnifiedZoom = 1.0f,
            targetAperture = 1.59f,
            shutterFloorNs = 66_666_666L, // 1/15s handheld OIS floor
            exposureBiasEv = -0.3f,
            meteringHint = MeteringHint.HIGHLIGHT_PROTECT,
        )

        val BUILT_IN_PORTRAIT_SHALLOW = HardwareProfile(
            id = HardwareProfileSlot.PORTRAIT_SHALLOW.id,
            labelZh = "人像浅景深",
            subtitleZh = "大光圈虚化 · 人脸优先测光对焦",
            isUserSlot = false,
            targetUnifiedZoom = 1.0f,
            targetAperture = 1.59f,
            shutterFloorNs = 16_666_666L, // 1/60s
            exposureBiasEv = 0.0f,
            meteringHint = MeteringHint.FACE_PRIORITY,
        )

        fun emptyUserSlot(slot: HardwareProfileSlot): HardwareProfile = HardwareProfile(
            id = slot.id,
            labelZh = slot.labelZh,
            subtitleZh = "长按保存当前焦段与曝光参数",
            isUserSlot = true,
            isPopulated = false,
        )

        val BUILT_INS: List<HardwareProfile> = listOf(
            BUILT_IN_DEFAULT,
            BUILT_IN_STREET_35MM,
            BUILT_IN_NIGHT_LOW_NOISE,
            BUILT_IN_PORTRAIT_SHALLOW,
        )

        fun allProfiles(c1: HardwareProfile?, c2: HardwareProfile?): List<HardwareProfile> = listOf(
            BUILT_IN_DEFAULT,
            BUILT_IN_STREET_35MM,
            BUILT_IN_NIGHT_LOW_NOISE,
            BUILT_IN_PORTRAIT_SHALLOW,
            c1 ?: emptyUserSlot(HardwareProfileSlot.C1),
            c2 ?: emptyUserSlot(HardwareProfileSlot.C2),
        )

        fun toJson(profile: HardwareProfile?): String =
            if (profile == null) "" else gson.toJson(profile)

        fun fromJson(json: String?, fallbackSlot: HardwareProfileSlot): HardwareProfile? {
            if (json.isNullOrBlank()) return null
            return runCatching {
                gson.fromJson(json, HardwareProfile::class.java)?.copy(
                    id = fallbackSlot.id,
                    labelZh = fallbackSlot.labelZh,
                    isUserSlot = true,
                    isPopulated = true,
                )
            }.getOrNull()
        }
    }
}
