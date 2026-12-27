package fam.agentcam.kamera.raw

import androidx.annotation.Keep

/**
 * Source color calibration used for rendering and profile selection.
 *
 * The ColorMatrix fields retain DNG semantics: they map XYZ (under the
 * corresponding reference illuminant) to camera RGB. They are deliberately
 * separate from [RawMetadata.colorCorrectionMatrix], which is a per-frame
 * render matrix and may include the current white balance and working space.
 * Camera2 captures can supply an ISP-derived calibration specific to the shot.
 */
@Keep
class RawCameraCalibration(
    colorMatrix1: FloatArray?,
    colorMatrix2: FloatArray?,
    val calibrationIlluminant1: Int = 0,
    val calibrationIlluminant2: Int = 0,
    analogBalance: FloatArray? = null,
    cameraCalibration1: FloatArray? = null,
    cameraCalibration2: FloatArray? = null,
    forwardMatrix1: FloatArray? = null,
    forwardMatrix2: FloatArray? = null,
) {
    /** DNG ColorMatrix1, with XYZ as input and camera RGB as output. */
    val colorMatrix1: FloatArray? = colorMatrix1?.copyAndValidate("colorMatrix1")

    /** DNG ColorMatrix2, with XYZ as input and camera RGB as output. */
    val colorMatrix2: FloatArray? = colorMatrix2?.copyAndValidate("colorMatrix2")

    val forwardMatrix1: FloatArray? = forwardMatrix1?.copyAndValidate("forwardMatrix1")
    val forwardMatrix2: FloatArray? = forwardMatrix2?.copyAndValidate("forwardMatrix2")
    val isForwardOnly: Boolean get() = colorMatrix1 == null && colorMatrix2 == null

    /** DNG AnalogBalance, if the source profile supplied it. */
    val analogBalance: FloatArray? = analogBalance?.copyAndValidate("analogBalance", 3)

    /** DNG CameraCalibration1, if the source profile supplied it. */
    val cameraCalibration1: FloatArray? =
        cameraCalibration1?.copyAndValidate("cameraCalibration1")

    /** DNG CameraCalibration2, if the source profile supplied it. */
    val cameraCalibration2: FloatArray? =
        cameraCalibration2?.copyAndValidate("cameraCalibration2")

    init {
        require(colorMatrix1 != null || colorMatrix2 != null ||
            forwardMatrix1 != null || forwardMatrix2 != null) {
            "Raw camera calibration requires a ColorMatrix or ForwardMatrix"
        }
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is RawCameraCalibration) return false
        return calibrationIlluminant1 == other.calibrationIlluminant1 &&
            calibrationIlluminant2 == other.calibrationIlluminant2 &&
            colorMatrix1.contentEqualsNullable(other.colorMatrix1) &&
            colorMatrix2.contentEqualsNullable(other.colorMatrix2) &&
            forwardMatrix1.contentEqualsNullable(other.forwardMatrix1) &&
            forwardMatrix2.contentEqualsNullable(other.forwardMatrix2) &&
            analogBalance.contentEqualsNullable(other.analogBalance) &&
            cameraCalibration1.contentEqualsNullable(other.cameraCalibration1) &&
            cameraCalibration2.contentEqualsNullable(other.cameraCalibration2)
    }

    override fun hashCode(): Int {
        var result = calibrationIlluminant1
        result = 31 * result + calibrationIlluminant2
        result = 31 * result + (colorMatrix1?.contentHashCode() ?: 0)
        result = 31 * result + (colorMatrix2?.contentHashCode() ?: 0)
        result = 31 * result + (forwardMatrix1?.contentHashCode() ?: 0)
        result = 31 * result + (forwardMatrix2?.contentHashCode() ?: 0)
        result = 31 * result + (analogBalance?.contentHashCode() ?: 0)
        result = 31 * result + (cameraCalibration1?.contentHashCode() ?: 0)
        result = 31 * result + (cameraCalibration2?.contentHashCode() ?: 0)
        return result
    }

    override fun toString(): String {
        return "RawCameraCalibration(" +
            "illuminant1=$calibrationIlluminant1, " +
            "illuminant2=$calibrationIlluminant2, " +
            "colorMatrix1=${colorMatrix1?.contentToString()}, " +
            "colorMatrix2=${colorMatrix2?.contentToString()}, " +
            "forwardMatrix1=${forwardMatrix1?.contentToString()}, " +
            "forwardMatrix2=${forwardMatrix2?.contentToString()})"
    }

    companion object {
        /** Builds fixed calibration from Camera2 static characteristics. */
        fun fromCameraCharacteristics(
            colorMatrix1: FloatArray?,
            colorMatrix2: FloatArray?,
            calibrationIlluminant1: Int,
            calibrationIlluminant2: Int,
        ): RawCameraCalibration? {
            if (colorMatrix1 == null && colorMatrix2 == null) return null
            return RawCameraCalibration(
                colorMatrix1 = colorMatrix1,
                colorMatrix2 = colorMatrix2,
                calibrationIlluminant1 = calibrationIlluminant1,
                calibrationIlluminant2 = calibrationIlluminant2,
            )
        }
    }

    private fun FloatArray.copyAndValidate(name: String, expectedSize: Int = 9): FloatArray {
        require(size == expectedSize) { "$name must contain $expectedSize values" }
        require(all(Float::isFinite)) { "$name must contain finite values" }
        return copyOf()
    }

    private fun FloatArray?.contentEqualsNullable(other: FloatArray?): Boolean {
        return when {
            this == null -> other == null
            other == null -> false
            else -> contentEquals(other)
        }
    }
}
