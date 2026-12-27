package fam.agentcam.kamera.data

import android.content.Context
import kotlin.math.hypot

/** Physical sensor diagonal classification for multi-camera grouping. */
enum class PhotonSensorSizeGroup(val key: String) {
    MAIN("main"),
    MID("mid"),
    SMALL("small");

    companion object {
        fun fromPhysicalSize(widthMm: Float?, heightMm: Float?): PhotonSensorSizeGroup {
            if (widthMm == null || heightMm == null || widthMm <= 0f || heightMm <= 0f) return MID
            val diagonalMm = hypot(widthMm.toDouble(), heightMm.toDouble())
            return when {
                diagonalMm >= 10.5 -> MAIN
                diagonalMm >= 6.5 -> MID
                else -> SMALL
            }
        }
    }
}

/** Clean per-device RAW tuning override (expanded in Milestone 0B via L1 .jsonc plugins). */
data class RawTuningOverride(
    val enabled: Boolean = false,
    val hdrPlusFrameCount: Int? = null,
    val ultraHighResolutionFrameCount: Int? = null,
)

data class ResolvedRawTuningSettings(
    val hdrPlusFrameCount: Int = 1,
    val ultraHighResolutionFrameCount: Int = 1,
)

class RawTuningConfiguration(
    val lenses: Map<String, RawTuningOverride> = emptyMap(),
) {
    fun settingsForLens(@Suppress("UNUSED_PARAMETER") cameraId: String?): ResolvedRawTuningSettings =
        ResolvedRawTuningSettings()

    companion object {
        val bundled: RawTuningConfiguration = RawTuningConfiguration()

        fun bundled(@Suppress("UNUSED_PARAMETER") context: Context? = null): RawTuningConfiguration =
            bundled
    }
}
