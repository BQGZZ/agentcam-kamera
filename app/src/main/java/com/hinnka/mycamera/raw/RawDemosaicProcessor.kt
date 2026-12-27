package com.hinnka.mycamera.raw

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Matrix
import com.hinnka.mycamera.utils.PLog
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

    fun readStandardDng(
        filePath: String,
        colorSpace: ColorSpace = ColorSpace.SRGB,
    ): DngRawData? {
        return try {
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

    /**
     * Develops a standard DNG file into a social-ready sRGB [Bitmap].
     * Uses optional [maxEdge] downsampling for fast studio previews.
     */
    fun developDngToBitmap(
        filePath: String,
        engine: RawRenderingEngine = RawRenderingEngine.PbrNeutral,
        maxEdge: Int = 2048,
    ): Bitmap? {
        val dng = readStandardDng(filePath, ColorSpace.SRGB) ?: return null
        return dng.use { data ->
            val srcW = data.width
            val srcH = data.height
            if (srcW <= 0 || srcH <= 0) return@use null

            val step = (maxOf(srcW, srcH) / maxEdge.coerceAtLeast(256)).coerceAtLeast(1)
            val alignedStep = if (data.samplesPerPixel == 1) (step + 1) and 1.inv() else step
            val safeStep = alignedStep.coerceAtLeast(if (data.samplesPerPixel == 1) 2 else 1)
            val outW = (srcW / safeStep).coerceAtLeast(1)
            val outH = (srcH / safeStep).coerceAtLeast(1)

            val shortBuf = data.rawData.duplicate().order(ByteOrder.nativeOrder()).asShortBuffer()
            val invWhite = 1f / data.whiteLevel.coerceAtLeast(1f)
            val wb = data.whiteBalance
            val ccm = data.colorMatrix
            val exposureScale = 2.0.pow(data.baselineExposure.toDouble()).toFloat().coerceIn(0.125f, 8f)
            val pixels = IntArray(outW * outH)

            val rOff: Int
            val g1Off: Int
            val g2Off: Int
            val bOff: Int
            when (data.cfaPattern and 3) {
                0 -> { rOff = 0; g1Off = 1; g2Off = srcW; bOff = srcW + 1 } // RGGB
                1 -> { g1Off = 0; rOff = 1; bOff = srcW; g2Off = srcW + 1 } // GRBG
                2 -> { g1Off = 0; bOff = 1; rOff = srcW; g2Off = srcW + 1 } // GBRG
                else -> { bOff = 0; g1Off = 1; g2Off = srcW; rOff = srcW + 1 } // BGGR
            }

            for (oy in 0 until outH) {
                val sy = (oy * safeStep).coerceAtMost(srcH - 2).coerceAtLeast(0)
                val rowBase = sy * srcW
                val outRow = oy * outW
                for (ox in 0 until outW) {
                    val sx = (ox * safeStep).coerceAtMost(srcW - 2).coerceAtLeast(0)
                    val camR: Float
                    val camG: Float
                    val camB: Float
                    if (data.samplesPerPixel >= 3) {
                        val idx = (rowBase + sx) * 3
                        camR = (shortBuf.get(idx).toInt() and 0xFFFF) * invWhite
                        camG = (shortBuf.get(idx + 1).toInt() and 0xFFFF) * invWhite
                        camB = (shortBuf.get(idx + 2).toInt() and 0xFFFF) * invWhite
                    } else {
                        val base = (sy and 1.inv()) * srcW + (sx and 1.inv())
                        camR = (shortBuf.get(base + rOff).toInt() and 0xFFFF) * invWhite * wb[0]
                        val g1 = (shortBuf.get(base + g1Off).toInt() and 0xFFFF) * invWhite * wb[1]
                        val g2 = (shortBuf.get(base + g2Off).toInt() and 0xFFFF) * invWhite * wb[2]
                        camG = 0.5f * (g1 + g2)
                        camB = (shortBuf.get(base + bOff).toInt() and 0xFFFF) * invWhite * wb[3]
                    }

                    val linR = (ccm[0] * camR + ccm[1] * camG + ccm[2] * camB) * exposureScale
                    val linG = (ccm[3] * camR + ccm[4] * camG + ccm[5] * camB) * exposureScale
                    val linB = (ccm[6] * camR + ccm[7] * camG + ccm[8] * camB) * exposureScale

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

            val rawBitmap = Bitmap.createBitmap(pixels, outW, outH, Bitmap.Config.ARGB_8888)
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
