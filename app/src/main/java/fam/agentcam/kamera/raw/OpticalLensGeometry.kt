package fam.agentcam.kamera.raw

import android.content.Context
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CaptureResult
import androidx.annotation.Keep
import com.google.gson.Gson
import com.google.gson.annotations.SerializedName
import java.io.File
import kotlin.math.abs

/**
 * Lightweight per-capture optical lens metadata saved alongside Kamera captures so Studio
 * DNG re-development can apply the exact Camera2 Brown-Conrady distortion model & active-array crop
 * even though Android's DngCreator omits LENS_DISTORTION opcodes on several devices (e.g., Z70U 18mm).
 */
@Keep
data class OpticalLensGeometry(
    @SerializedName("preCorrectionWidth") val preCorrectionWidth: Int,
    @SerializedName("preCorrectionHeight") val preCorrectionHeight: Int,
    @SerializedName("activeLeft") val activeLeft: Int,
    @SerializedName("activeTop") val activeTop: Int,
    @SerializedName("activeRight") val activeRight: Int,
    @SerializedName("activeBottom") val activeBottom: Int,
    @SerializedName("distortion") val distortion: FloatArray? = null,
    @SerializedName("intrinsic") val intrinsic: FloatArray? = null,
    @SerializedName("isUltraWide") val isUltraWide: Boolean = false,
) {
    fun hasNonZeroDistortion(): Boolean {
        val d = distortion
        val intr = intrinsic
        return d != null && d.size == 5 && d.any { abs(it) > 1e-6f } &&
            intr != null && intr.size == 5 && intr[0] > 1f && intr[1] > 1f
    }

    fun hasActiveCropInset(): Boolean =
        preCorrectionWidth > 0 && preCorrectionHeight > 0 &&
            activeRight > activeLeft && activeBottom > activeTop &&
            (activeLeft > 0 || activeTop > 0 ||
                activeRight < preCorrectionWidth || activeBottom < preCorrectionHeight)

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is OpticalLensGeometry) return false
        return preCorrectionWidth == other.preCorrectionWidth &&
            preCorrectionHeight == other.preCorrectionHeight &&
            activeLeft == other.activeLeft &&
            activeTop == other.activeTop &&
            activeRight == other.activeRight &&
            activeBottom == other.activeBottom &&
            isUltraWide == other.isUltraWide &&
            ((distortion == null && other.distortion == null) ||
                (distortion != null && other.distortion != null && distortion.contentEquals(other.distortion))) &&
            ((intrinsic == null && other.intrinsic == null) ||
                (intrinsic != null && other.intrinsic != null && intrinsic.contentEquals(other.intrinsic)))
    }

    override fun hashCode(): Int {
        var result = preCorrectionWidth
        result = 31 * result + preCorrectionHeight
        result = 31 * result + activeLeft
        result = 31 * result + activeTop
        result = 31 * result + activeRight
        result = 31 * result + activeBottom
        result = 31 * result + isUltraWide.hashCode()
        result = 31 * result + (distortion?.contentHashCode() ?: 0)
        result = 31 * result + (intrinsic?.contentHashCode() ?: 0)
        return result
    }

    companion object {
        private const val SIDECAR_DIR = "optical_meta"
        private val gson = Gson()

        fun fromCamera2(
            chars: CameraCharacteristics?,
            result: CaptureResult?,
            isUltraWide: Boolean = false,
        ): OpticalLensGeometry? {
            if (chars == null) return null
            val pre = chars.get(CameraCharacteristics.SENSOR_INFO_PRE_CORRECTION_ACTIVE_ARRAY_SIZE)
                ?: chars.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE)
                ?: return null
            val active = chars.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE) ?: pre

            val preW = pre.width()
            val preH = pre.height()
            if (preW <= 0 || preH <= 0) return null

            val actL = (active.left - pre.left).coerceIn(0, preW - 1)
            val actT = (active.top - pre.top).coerceIn(0, preH - 1)
            val actR = (active.right - pre.left).coerceIn(actL + 1, preW)
            val actB = (active.bottom - pre.top).coerceIn(actT + 1, preH)

            val dist = result?.get(CaptureResult.LENS_DISTORTION)
                ?: chars.get(CameraCharacteristics.LENS_DISTORTION)
            val intr = result?.get(CaptureResult.LENS_INTRINSIC_CALIBRATION)
                ?: chars.get(CameraCharacteristics.LENS_INTRINSIC_CALIBRATION)

            return OpticalLensGeometry(
                preCorrectionWidth = preW,
                preCorrectionHeight = preH,
                activeLeft = actL,
                activeTop = actT,
                activeRight = actR,
                activeBottom = actB,
                distortion = dist?.copyOf(),
                intrinsic = intr?.copyOf(),
                isUltraWide = isUltraWide,
            )
        }

        fun toJson(geometry: OpticalLensGeometry): String = gson.toJson(geometry)

        fun fromJson(json: String?): OpticalLensGeometry? {
            if (json.isNullOrBlank()) return null
            return runCatching { gson.fromJson(json, OpticalLensGeometry::class.java) }.getOrNull()
        }

        fun saveSidecar(context: Context, stem: String, geometry: OpticalLensGeometry) {
            runCatching {
                val dir = File(context.filesDir, SIDECAR_DIR).apply { mkdirs() }
                File(dir, "$stem.json").writeText(toJson(geometry))
            }
        }

        fun loadSidecar(context: Context, stem: String): OpticalLensGeometry? {
            return runCatching {
                val file = File(File(context.filesDir, SIDECAR_DIR), "$stem.json")
                if (!file.isFile) return null
                fromJson(file.readText())
            }.getOrNull()
        }
    }
}
