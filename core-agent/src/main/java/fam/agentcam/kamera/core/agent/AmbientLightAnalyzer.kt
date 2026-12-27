package fam.agentcam.kamera.core.agent

import fam.agentcam.kamera.core.color.AmbientColorFingerprint
import fam.agentcam.kamera.core.color.OkLabMath

data class LiveSceneAnalysis(
    val histogramBins: FloatArray,
    val meanLuma: Float,
    val highlightClippedFraction: Float,
    val shadowCrushedFraction: Float,
    val suggestedEvDeltaSteps: Int,
    val ambientFingerprint: AmbientColorFingerprint,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is LiveSceneAnalysis) return false
        return histogramBins.contentEquals(other.histogramBins) &&
            meanLuma == other.meanLuma &&
            highlightClippedFraction == other.highlightClippedFraction &&
            shadowCrushedFraction == other.shadowCrushedFraction &&
            suggestedEvDeltaSteps == other.suggestedEvDeltaSteps &&
            ambientFingerprint == other.ambientFingerprint
    }

    override fun hashCode(): Int = histogramBins.contentHashCode() * 31 + ambientFingerprint.hashCode()
}

/**
 * L1 (<1ms, zero-model) low-res frame analyzer producing:
 *  - 64-bin normalized luminance histogram (for Pro mode live HUD)
 *  - Highlight/shadow clipping exposure bias advice
 *  - OKLab ambient weird-light fingerprint & dynamic soft attenuation
 */
object AmbientLightAnalyzer {

    const val HISTOGRAM_BIN_COUNT = 64

    fun analyzeRgbaSamples(argbPixels: IntArray, evStepSize: Float = 1f / 3f): LiveSceneAnalysis {
        val bins = IntArray(HISTOGRAM_BIN_COUNT)
        val n = argbPixels.size
        if (n == 0) {
            return LiveSceneAnalysis(
                histogramBins = FloatArray(HISTOGRAM_BIN_COUNT),
                meanLuma = 0.5f,
                highlightClippedFraction = 0f,
                shadowCrushedFraction = 0f,
                suggestedEvDeltaSteps = 0,
                ambientFingerprint = OkLabMath.analyzeAmbientRgbSamples(FloatArray(0)),
            )
        }

        val rgbSamples = FloatArray(n * 3)
        var lumaSum = 0f
        var clippedHigh = 0
        var crushedLow = 0
        val inv255 = 1f / 255f

        for (i in 0 until n) {
            val px = argbPixels[i]
            val r = ((px ushr 16) and 0xFF) * inv255
            val g = ((px ushr 8) and 0xFF) * inv255
            val b = (px and 0xFF) * inv255
            val base = i * 3
            rgbSamples[base] = r
            rgbSamples[base + 1] = g
            rgbSamples[base + 2] = b

            val luma = (0.2126f * r + 0.7152f * g + 0.0722f * b).coerceIn(0f, 1f)
            lumaSum += luma
            val bin = (luma * (HISTOGRAM_BIN_COUNT - 1)).toInt().coerceIn(0, HISTOGRAM_BIN_COUNT - 1)
            bins[bin]++
            if (luma >= 0.96f) clippedHigh++
            if (luma <= 0.04f) crushedLow++
        }

        val maxBin = bins.maxOrNull()?.coerceAtLeast(1) ?: 1
        val normalizedBins = FloatArray(HISTOGRAM_BIN_COUNT) { idx ->
            bins[idx].toFloat() / maxBin.toFloat()
        }
        val meanLuma = lumaSum / n.toFloat()
        val highFrac = clippedHigh.toFloat() / n.toFloat()
        val lowFrac = crushedLow.toFloat() / n.toFloat()

        // Gentle highlight protection / underexposure recovery
        val evStops = when {
            highFrac > 0.14f && meanLuma > 0.52f -> -0.67f
            highFrac > 0.07f && meanLuma > 0.45f -> -0.33f
            meanLuma < 0.22f && highFrac < 0.01f && lowFrac > 0.35f -> +0.33f
            else -> 0f
        }
        val step = evStepSize.coerceAtLeast(0.1f)
        val deltaSteps = (evStops / step).toInt().coerceIn(-3, 2)

        return LiveSceneAnalysis(
            histogramBins = normalizedBins,
            meanLuma = meanLuma,
            highlightClippedFraction = highFrac,
            shadowCrushedFraction = lowFrac,
            suggestedEvDeltaSteps = deltaSteps,
            ambientFingerprint = OkLabMath.analyzeAmbientRgbSamples(rgbSamples),
        )
    }
}
