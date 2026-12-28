package fam.agentcam.kamera.camera

import androidx.annotation.Keep
import com.google.gson.annotations.SerializedName
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.roundToInt

/**
 * HDR+ Lite burst alignment & merge configuration (ROADMAP ALG-01 / GAP-01, 0.3.0-alpha).
 *
 * Pure Kotlin serializable model (Gson @SerializedName + R8 @Keep), zero Android imports.
 * Default Snap tier: 4–6 ZSL short frames (default 4), 2x2 Bayer-downsampled alignment pyramid
 * (4 levels L0..L3), tileSize 32 (16 also supported via [snapTile16]), 50% overlap Hann window,
 * and Wiener noise coefficient c. Thermal tiers deterministically reduce frame count and pyramid
 * depth as Android PowerManager thermal status rises (0=NONE .. 6=SHUTDOWN).
 */
@Keep
data class HdrPlusLiteConfig(
    @SerializedName("minFrameCount") val minFrameCount: Int = 4,
    @SerializedName("maxFrameCount") val maxFrameCount: Int = 6,
    @SerializedName("defaultFrameCount") val defaultFrameCount: Int = 4,
    @SerializedName("bayerDownsampleFactor") val bayerDownsampleFactor: Int = 2,
    @SerializedName("pyramidLevels") val pyramidLevels: Int = 4,
    @SerializedName("tileSize") val tileSize: Int = 32,
    @SerializedName("overlapFraction") val overlapFraction: Float = 0.5f,
    @SerializedName("useHanningWindow") val useHanningWindow: Boolean = true,
    @SerializedName("wienerNoiseCoefficient") val wienerNoiseCoefficient: Float = 1.0f,
    @SerializedName("defaultNoiseVariance") val defaultNoiseVariance: Float = 0.01f,
    @SerializedName("thermalTiers") val thermalTiers: List<ThermalFrameTier> = defaultThermalTiers(defaultFrameCount, pyramidLevels),
) {
    @Keep
    data class ThermalFrameTier(
        @SerializedName("minThermalStatus") val minThermalStatus: Int,
        @SerializedName("frameCount") val frameCount: Int,
        @SerializedName("pyramidLevels") val pyramidLevels: Int,
    ) {
        init {
            require(minThermalStatus >= 0) { "minThermalStatus must be >= 0" }
            require(frameCount >= 1) { "frameCount must be >= 1" }
            require(pyramidLevels >= 1) { "pyramidLevels must be >= 1" }
        }
    }

    init {
        require(minFrameCount >= 1 && maxFrameCount >= minFrameCount) { "require 1 <= minFrameCount <= maxFrameCount" }
        require(defaultFrameCount in minFrameCount..maxFrameCount) { "defaultFrameCount must be inside [minFrameCount, maxFrameCount]" }
        require(bayerDownsampleFactor == 2) { "Bayer alignment plane requires 2x2 downsample factor" }
        require(pyramidLevels in 1..16) { "pyramidLevels must be in 1..16" }
        require(tileSize in SUPPORTED_TILE_SIZES) { "tileSize must be one of $SUPPORTED_TILE_SIZES" }
        require(overlapFraction.isFinite() && overlapFraction >= 0f && overlapFraction < 1f) {
            "overlapFraction must be in [0, 1)"
        }
        require(wienerNoiseCoefficient.isFinite() && wienerNoiseCoefficient >= 0f) {
            "wienerNoiseCoefficient must be finite and >= 0"
        }
        require(defaultNoiseVariance.isFinite() && defaultNoiseVariance >= 0f) {
            "defaultNoiseVariance must be finite and >= 0"
        }
        require(thermalTiers.isNotEmpty()) { "thermalTiers must not be empty" }
        require(thermalTiers.first().minThermalStatus == 0) { "thermalTiers must start at thermal status 0" }
        for (i in 1 until thermalTiers.size) {
            require(thermalTiers[i].minThermalStatus > thermalTiers[i - 1].minThermalStatus) {
                "thermalTiers minThermalStatus must be strictly increasing"
            }
        }
    }

    /** Tile hop distance in pixels for overlapFraction (50% of 16/32 -> exact 8/16). */
    fun overlapStride(): Int =
        (tileSize.toDouble() * (1.0 - overlapFraction.toDouble())).roundToInt().coerceAtLeast(1)

    /** Selects the active tier for an Android thermal status code (0..6; higher unknown codes use hottest tier). */
    fun tierForThermalStatus(thermalStatus: Int): ThermalFrameTier {
        require(thermalStatus >= 0) { "thermalStatus must be >= 0" }
        var selected = thermalTiers.first()
        for (tier in thermalTiers) {
            if (thermalStatus >= tier.minThermalStatus) selected = tier
        }
        return selected
    }

    fun multiFrameEnabledForStatus(thermalStatus: Int): Boolean =
        tierForThermalStatus(thermalStatus).frameCount >= 2

    companion object {
        val SUPPORTED_TILE_SIZES: List<Int> = listOf(16, 32)

        fun snapTile16(): HdrPlusLiteConfig = HdrPlusLiteConfig(tileSize = 16)

        fun defaultThermalTiers(frameCount: Int, pyramidLevels: Int): List<ThermalFrameTier> = listOf(
            // NONE(0) / LIGHT(1): full default Snap budget
            ThermalFrameTier(minThermalStatus = 0, frameCount = frameCount, pyramidLevels = pyramidLevels),
            // MODERATE(2): trim burst length slightly
            ThermalFrameTier(minThermalStatus = 2, frameCount = (frameCount - 1).coerceAtLeast(3), pyramidLevels = pyramidLevels),
            // SEVERE(3): minimal 2-frame merge and shallower alignment pyramid
            ThermalFrameTier(minThermalStatus = 3, frameCount = 2, pyramidLevels = pyramidLevels.coerceAtMost(2)),
            // CRITICAL(4) / EMERGENCY(5) / SHUTDOWN(6): single-frame fallback, burst merge off
            ThermalFrameTier(minThermalStatus = 4, frameCount = 1, pyramidLevels = 1),
        )

        /**
         * 1D window weights of exact length [size].
         * Hann: 0.5 * (1 - cos(2*pi*i/N)) — periodic Hann with exact partition-of-unity under 50% hop.
         * Cosine: cos(pi * (i - (N-1)/2) / N) — symmetric raised cosine lobe in (0, 1].
         */
        fun window1D(size: Int, useHanning: Boolean = true): FloatArray {
            require(size >= 1) { "window size must be >= 1" }
            if (size == 1) return floatArrayOf(1f)
            return FloatArray(size) { i ->
                if (useHanning) {
                    (0.5 - 0.5 * cos(2.0 * PI * i.toDouble() / size.toDouble())).toFloat()
                } else {
                    cos(PI * (i.toDouble() - (size - 1) / 2.0) / size.toDouble()).toFloat()
                }
            }
        }

        /** Separable 2D window weight = wx * wy (matches outer-product window multiply in GLSL). */
        fun window2DWeight(x: Int, y: Int, size: Int, useHanning: Boolean = true): Float {
            require(size >= 1) { "window size must be >= 1" }
            val wx = window1D(size, useHanning)
            require(x in 0 until size && y in 0 until size) { "window index out of bounds" }
            return wx[x] * wx[y]
        }
    }
}
