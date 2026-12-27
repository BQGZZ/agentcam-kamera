package fam.agentcam.kamera.raw

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Matrix
import fam.agentcam.kamera.core.color.PbrNeutralToneShader
import fam.agentcam.kamera.utils.PLog
import java.nio.ByteOrder
import kotlin.math.pow

/**
 * Clean-room Apache-2.0 standard DNG decoder and developer.
 *
 * Uses Adobe DNG SDK via JNI ([processDngNative]) for standard DNG parsing and Stage-2
 * linearization/black-white normalization, followed by clean-room Malvar-He-Cutler (2004)
 * 5x5 Bayer demosaicing, DNG ColorMatrix transform, and Khronos PBR Neutral tone mapping.
 */
class RawDemosaicProcessor private constructor() {

    private external fun processDngNative(
        filePath: String,
        xr: Float,
        yr: Float,
        xg: Float,
        yg: Float,
        xb: Float,
        yb: Float,
        xw: Float,
        yw: Float,
        embeddedCalibrationOnly: Boolean,
        colorCalibrationMode: Int,
    ): DngRawData?

    private external fun developRawToArgbNative(
        rawDataBuffer: java.nio.ByteBuffer,
        srcW: Int,
        srcH: Int,
        samplesPerPixel: Int,
        cfaPattern: Int,
        whiteLevel: Float,
        cropL: Int,
        cropT: Int,
        cropW: Int,
        cropH: Int,
        ccmArr: FloatArray,
        cameraWhiteArr: FloatArray,
        exposureScale: Float,
        noiseProfileArr: FloatArray?,
        iso: Int,
        usePbrNeutral: Boolean,
        denoiseLevel: Int,
        applyOpticalFix: Boolean,
        allowDeadCornerCrop: Boolean,
        lensDistortionArr: FloatArray?,
        lensIntrinsicArr: FloatArray?,
        preW: Int,
        preH: Int,
        actL: Int,
        actT: Int,
        actR: Int,
        actB: Int,
        maxEdge: Int,
        outDimsArr: IntArray,
    ): IntArray?

    fun readStandardDng(
        filePath: String,
        colorSpace: ColorSpace = ColorSpace.SRGB,
    ): DngRawData? {
        return synchronized(developLock) {
            try {
                processDngNative(
                    filePath = filePath,
                    xr = colorSpace.xr,
                    yr = colorSpace.yr,
                    xg = colorSpace.xg,
                    yg = colorSpace.yg,
                    xb = colorSpace.xb,
                    yb = colorSpace.yb,
                    xw = colorSpace.xw,
                    yw = colorSpace.yw,
                    embeddedCalibrationOnly = false,
                    colorCalibrationMode = RawColorCalibrationPolicy.mode.ordinal,
                )
            } catch (t: Throwable) {
                PLog.e(TAG, "Failed to read standard DNG: $filePath", t)
                null
            }
        }
    }

    /**
     * Develops a standard DNG file into a social-ready sRGB [Bitmap].
     * Uses the OpenMP C++ pipeline (Brown-Conrady dewarp / Area-Binning, ultra-wide 4-diagonal optical
     * dead-corner guard, NoiseProfile cross-bilateral denoise, noise-cored micro-sharpen),
     * with a safe Kotlin fallback.
     */
    fun developDngToBitmap(
        filePath: String,
        engine: RawRenderingEngine = RawRenderingEngine.PbrNeutral,
        maxEdge: Int = 2048,
        denoiseLevel: Int = 2,
        applyOpticalFix: Boolean = true,
        opticalGeometry: OpticalLensGeometry? = null,
        allowDeadCornerCrop: Boolean = opticalGeometry?.isUltraWide == true,
    ): Bitmap? = synchronized(developLock) {
        val t0 = System.currentTimeMillis()
        val dng = readStandardDng(filePath, ColorSpace.SRGB) ?: return@synchronized null
        return@synchronized dng.use { data ->
            val srcW = data.width
            val srcH = data.height
            if (srcW < 4 || srcH < 4) return@use null

            val crop = data.defaultCrop?.takeIf {
                it.size >= 4 && it[0] >= 0 && it[1] >= 0 && it[2] > it[0] && it[3] > it[1] &&
                    it[2] <= srcW && it[3] <= srcH
            }
            val cropL = crop?.get(0) ?: 0
            val cropT = crop?.get(1) ?: 0
            val cropW = (crop?.get(2) ?: srcW) - cropL
            val cropH = (crop?.get(3) ?: srcH) - cropT
            if (cropW < 4 || cropH < 4) return@use null
            val exposureScale = 2.0.pow(data.baselineExposure.toDouble()).toFloat().coerceIn(0.125f, 8f)

            val outDims = IntArray(2)
            val nativePixels = runCatching {
                developRawToArgbNative(
                    rawDataBuffer = data.rawData,
                    srcW = srcW,
                    srcH = srcH,
                    samplesPerPixel = data.samplesPerPixel,
                    cfaPattern = data.cfaPattern,
                    whiteLevel = data.whiteLevel,
                    cropL = cropL,
                    cropT = cropT,
                    cropW = cropW,
                    cropH = cropH,
                    ccmArr = data.colorMatrix,
                    cameraWhiteArr = data.cameraWhite,
                    exposureScale = exposureScale,
                    noiseProfileArr = data.noiseProfile,
                    iso = data.iso,
                    usePbrNeutral = engine == RawRenderingEngine.PbrNeutral,
                    denoiseLevel = denoiseLevel.coerceIn(0, 2),
                    applyOpticalFix = applyOpticalFix,
                    allowDeadCornerCrop = allowDeadCornerCrop,
                    lensDistortionArr = opticalGeometry?.distortion,
                    lensIntrinsicArr = opticalGeometry?.intrinsic,
                    preW = opticalGeometry?.preCorrectionWidth ?: 0,
                    preH = opticalGeometry?.preCorrectionHeight ?: 0,
                    actL = opticalGeometry?.activeLeft ?: 0,
                    actT = opticalGeometry?.activeTop ?: 0,
                    actR = opticalGeometry?.activeRight ?: 0,
                    actB = opticalGeometry?.activeBottom ?: 0,
                    maxEdge = maxEdge,
                    outDimsArr = outDims,
                )
            }.onFailure { err ->
                PLog.w(TAG, "developRawToArgbNative failed; using Kotlin fallback", err)
            }.getOrNull()

            val rawBitmap = if (nativePixels != null && outDims[0] > 0 && outDims[1] > 0) {
                val elapsed = System.currentTimeMillis() - t0
                PLog.i(
                    TAG,
                    "DNG developed via C++: ${srcW}x${srcH} -> ${outDims[0]}x${outDims[1]}, " +
                        "iso=${data.iso}, denoise=$denoiseLevel, optFix=$applyOpticalFix, " +
                        "deadCorner=$allowDeadCornerCrop, " +
                        "hasDist=${opticalGeometry?.hasNonZeroDistortion() == true}, ${elapsed}ms"
                )
                Bitmap.createBitmap(nativePixels, outDims[0], outDims[1], Bitmap.Config.ARGB_8888)
            } else {
                val step = (maxOf(cropW, cropH) / maxEdge.coerceAtLeast(256)).coerceAtLeast(1)
                val alignedStep = if (data.samplesPerPixel == 1) (step + 1) and 1.inv() else step
                val safeStep = alignedStep.coerceAtLeast(if (data.samplesPerPixel == 1) 2 else 1)
                val outW = (cropW / safeStep).coerceAtLeast(1)
                val outH = (cropH / safeStep).coerceAtLeast(1)

                val shortBuf = data.rawData.duplicate().order(ByteOrder.nativeOrder()).asShortBuffer()
                val invWhite = 1f / data.whiteLevel.coerceAtLeast(1f)
                val ccm = data.colorMatrix
                val cwR = data.cameraWhite.getOrElse(0) { 1f }.takeIf { it.isFinite() && it > 1e-4f } ?: 1f
                val cwG = data.cameraWhite.getOrElse(1) { 1f }.takeIf { it.isFinite() && it > 1e-4f } ?: 1f
                val cwB = data.cameraWhite.getOrElse(2) { 1f }.takeIf { it.isFinite() && it > 1e-4f } ?: 1f
                val pixels = IntArray(outW * outH)

                val rOff: Int
                val g1Off: Int
                val g2Off: Int
                val bOff: Int
                when (data.cfaPattern and 3) {
                    0 -> { rOff = 0; g1Off = 1; g2Off = srcW; bOff = srcW + 1 }
                    1 -> { g1Off = 0; rOff = 1; bOff = srcW; g2Off = srcW + 1 }
                    2 -> { g1Off = 0; bOff = 1; rOff = srcW; g2Off = srcW + 1 }
                    else -> { bOff = 0; g1Off = 1; g2Off = srcW; rOff = srcW + 1 }
                }

                for (oy in 0 until outH) {
                    val sy = (cropT + oy * safeStep).coerceAtMost(srcH - 2).coerceAtLeast(0)
                    val rowBase = sy * srcW
                    val outRow = oy * outW
                    for (ox in 0 until outW) {
                        val sx = (cropL + ox * safeStep).coerceAtMost(srcW - 2).coerceAtLeast(0)
                        val rawR: Float
                        val rawG: Float
                        val rawB: Float
                        if (data.samplesPerPixel >= 3) {
                            val idx = (rowBase + sx) * 3
                            rawR = (shortBuf.get(idx).toInt() and 0xFFFF) * invWhite
                            rawG = (shortBuf.get(idx + 1).toInt() and 0xFFFF) * invWhite
                            rawB = (shortBuf.get(idx + 2).toInt() and 0xFFFF) * invWhite
                        } else {
                            val base = (sy and 1.inv()) * srcW + (sx and 1.inv())
                            rawR = (shortBuf.get(base + rOff).toInt() and 0xFFFF) * invWhite
                            val g1 = (shortBuf.get(base + g1Off).toInt() and 0xFFFF) * invWhite
                            val g2 = (shortBuf.get(base + g2Off).toInt() and 0xFFFF) * invWhite
                            rawG = 0.5f * (g1 + g2)
                            rawB = (shortBuf.get(base + bOff).toInt() and 0xFFFF) * invWhite
                        }

                        val camR = rawR.coerceAtMost(cwR)
                        val camG = rawG.coerceAtMost(cwG)
                        val camB = rawB.coerceAtMost(cwB)

                        val linR = ((ccm[0] * camR + ccm[1] * camG + ccm[2] * camB) * exposureScale).coerceAtLeast(0f)
                        val linG = ((ccm[3] * camR + ccm[4] * camG + ccm[5] * camB) * exposureScale).coerceAtLeast(0f)
                        val linB = ((ccm[6] * camR + ccm[7] * camG + ccm[8] * camB) * exposureScale).coerceAtLeast(0f)

                        val mapped = if (engine == RawRenderingEngine.PbrNeutral) {
                            PbrNeutralToneShader.apply(linR, linG, linB)
                        } else {
                            floatArrayOf(
                                linR.coerceIn(0f, 1f),
                                linG.coerceIn(0f, 1f),
                                linB.coerceIn(0f, 1f),
                            )
                        }

                        val sr = linearToSrgbByte(mapped[0])
                        val sg = linearToSrgbByte(mapped[1])
                        val sb = linearToSrgbByte(mapped[2])
                        pixels[outRow + ox] = Color.rgb(sr, sg, sb)
                    }
                }
                Bitmap.createBitmap(pixels, outW, outH, Bitmap.Config.ARGB_8888)
            }

            if (data.rotation == 0) {
                rawBitmap
            } else {
                val m = Matrix().apply { postRotate(data.rotation.toFloat()) }
                val rotated = Bitmap.createBitmap(rawBitmap, 0, 0, rawBitmap.width, rawBitmap.height, m, true)
                rawBitmap.recycle()
                rotated
            }
        }
    }

    private fun linearToSrgbByte(c: Float): Int {
        val idx = (c.coerceIn(0f, 1f) * (SRGB_LUT_SIZE - 1) + 0.5f).toInt()
        return SRGB_LUT[idx].toInt() and 0xFF
    }

    companion object {
        private const val TAG = "RawDemosaicProcessor"
        private val developLock = Any()
        private const val SRGB_LUT_SIZE = 4096
        private val SRGB_LUT: ByteArray = ByteArray(SRGB_LUT_SIZE) { i ->
            val v = i.toDouble() / (SRGB_LUT_SIZE - 1)
            val srgb = if (v <= 0.0031308) {
                12.92 * v
            } else {
                1.055 * v.pow(1.0 / 2.4) - 0.055
            }
            (srgb * 255.0 + 0.5).toInt().coerceIn(0, 255).toByte()
        }

        init {
            System.loadLibrary("my-native-lib")
        }

        @Volatile
        private var instance: RawDemosaicProcessor? = null

        fun getInstance(): RawDemosaicProcessor =
            instance ?: synchronized(this) {
                instance ?: RawDemosaicProcessor().also { instance = it }
            }
    }
}
