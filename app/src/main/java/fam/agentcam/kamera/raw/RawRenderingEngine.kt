package fam.agentcam.kamera.raw

const val RAW_RENDERING_ENGINE_DEFAULT_EXPOSURE_EV = 0.0f

enum class RawExposureCompensationDomain {
    Curve,
    Linear,
}

/**
 * Clean-room Apache-2.0 RAW rendering engines.
 *
 * All GPL (Darktable, Spektrafilm) and reverse-engineered vendor engines
 * (HNCS/Phocus, Canon DPP, LumixLab, Leica M9, OppoMaster) have been removed.
 */
enum class RawRenderingEngine(
    val shaderId: Int,
    val workingColorSpace: ColorSpace,
    val defaultExposureCompensationEv: Float,
    val exposureCompensationDomain: RawExposureCompensationDomain,
) {
    /** Honest, hue-preserving tone mapping via Khronos PBR Neutral (Apache-2.0). */
    PbrNeutral(
        shaderId = 0,
        workingColorSpace = ColorSpace.SRGB,
        defaultExposureCompensationEv = 0f,
        exposureCompensationDomain = RawExposureCompensationDomain.Linear,
    ),

    /** Standard linear sRGB / DNG curve pass. */
    Standard(
        shaderId = 1,
        workingColorSpace = ColorSpace.ProPhoto,
        defaultExposureCompensationEv = 0f,
        exposureCompensationDomain = RawExposureCompensationDomain.Curve,
    );

    val usesCameraInputDomain: Boolean
        get() = false

    fun supportsHdrReference(): Boolean = true

    companion object {
        fun fromPersistedName(
            value: String?,
            fallback: RawRenderingEngine = PbrNeutral,
        ): RawRenderingEngine {
            if (value.equals("AdobeCurve", ignoreCase = true)) return Standard
            return entries.firstOrNull { it.name.equals(value, ignoreCase = true) } ?: fallback
        }
    }
}
