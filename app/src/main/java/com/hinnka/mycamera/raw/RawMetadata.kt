package com.hinnka.mycamera.raw

/** Clean RAW CFA pattern constants and preview source metadata. */
object RawMetadata {
    const val CFA_RGGB = 0
    const val CFA_GRBG = 1
    const val CFA_GBRG = 2
    const val CFA_BGGR = 3

    const val CFA_QUAD_RGGB = 4
    const val CFA_QUAD_GRBG = 5
    const val CFA_QUAD_GBRG = 6
    const val CFA_QUAD_BGGR = 7

    const val CFA_QUAD_8X8_RGGB = 8
    const val CFA_QUAD_8X8_GRBG = 9
    const val CFA_QUAD_8X8_GBRG = 10
    const val CFA_QUAD_8X8_BGGR = 11

    fun isQuadBayer(cfaPattern: Int): Boolean = cfaPattern in CFA_QUAD_RGGB..CFA_QUAD_8X8_BGGR

    fun isQuadBayer8x8(cfaPattern: Int): Boolean = cfaPattern in CFA_QUAD_8X8_RGGB..CFA_QUAD_8X8_BGGR
}

data class RawEnginePreviewSource(
    val cameraId: String = "",
    val iso: Int = 100,
    val calibration: RawCameraCalibration? = null,
    val whiteBalanceGains: List<Float> = emptyList(),
    val camera2Transform: List<Float>? = null,
)
