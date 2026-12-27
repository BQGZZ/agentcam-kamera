package fam.agentcam.kamera.hdr

import android.graphics.Bitmap
import android.graphics.Gainmap
import android.os.Build
import androidx.annotation.RequiresApi

/** Gainmap output descriptor shared by JPEG-R (UltraHDR) and HEIC exporters. */
data class GainmapResult(
    val gainmap: Gainmap,
    val gainmapContents: Bitmap? = null,
    val ratioMin: FloatArray = floatArrayOf(1f, 1f, 1f),
    val ratioMax: FloatArray = floatArrayOf(4f, 4f, 4f),
    val gamma: FloatArray = floatArrayOf(1f, 1f, 1f),
    val epsilonSdr: FloatArray = floatArrayOf(0.015625f, 0.015625f, 0.015625f),
    val epsilonHdr: FloatArray = floatArrayOf(0.015625f, 0.015625f, 0.015625f),
    val minDisplayRatioForHdrTransition: Float = 1f,
    val displayRatioForFullHdr: Float = 4f,
)
