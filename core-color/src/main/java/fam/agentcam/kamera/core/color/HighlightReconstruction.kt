package fam.agentcam.kamera.core.color

/**
 * Clean-room chroma-preserving highlight reconstruction reference (ROADMAP ALG-04, 0.3.0-alpha).
 *
 * Pure JVM scalar / FloatArray math with zero Android dependencies. Intended as the golden numerical
 * reference for later C++ / GLES 3.1 Compute ports (pixel indexing, masks and equations are defined
 * explicitly so ports can align bit-for-bit within floating-point rounding).
 *
 * Input model:
 * - [input] is packed interleaved linear Camera RGB (`[R0, G0, B0, R1, G1, B1, ...]`) with exact length
 *   `width * height * 3`. It is never mutated; a new FloatArray is returned.
 * - [clipWhite] holds the 3 per-channel saturation thresholds in the same linear space. A channel is
 *   saturated iff `value >= clipWhite[c]`. In this normalized linear space, neutral white follows the
 *   ray `(level * clipWhite[0], level * clipWhite[1], level * clipWhite[2])`.
 *
 * Mathematical rules per pixel:
 * 1. Zero or unsaturated-only pixels: returned verbatim (exact bit-for-bit copy of all 3 channels).
 * 2. One or two saturated channels (`m` missing, `U` unsaturated reference channels):
 *    For every `k` in `U`, collect neighbor ratios `v[m] / v[k]` from pixels in the clamped square
 *    window `(2 * searchRadius + 1)^2` that satisfy: both `m` and `k` are unsaturated in the neighbor
 *    (`v[m] < clipWhite[m]` and `v[k] < clipWhite[k]`) and `v[k] > ratioEpsilon`. The median ratio
 *    `M(m,k)` gives candidate `est_k = M(m,k) * center[k]` (only if sample count >= `minSamples`).
 *    Candidates across `k` are combined by their median and clamped to
 *    `[currentValue, clipWhite[m] * maxRecoveryGain]` — a saturated channel never darkens below its
 *    input and never blows up from tiny denominators. Unsaturated channels `U` are left untouched.
 *    If no reference channel has enough samples (isolated tiny highlight), candidate falls back to
 *    `clipWhite[m] * min(normalized known channel ratios)` and is still floored by `currentValue`.
 * 3. All three channels saturated: let `n_c = center[c] / clipWhite[c]` and
 *    `level = (n_0 + n_1 + n_2) / 3`. Target neutral is `neutral_c = level * clipWhite[c]`.
 *    Blend weight `t = smoothstep(neutralBlendStart, neutralBlendFull, min(n_0, n_1, n_2))` blends
 *    `center[c] * (1 - t) + neutral_c * t`, smoothly converging to exact neutral chromaticity and
 *    preventing pink/magenta highlight tint.
 *
 * Clean-room notice: written solely from the mathematical description above (local chroma-ratio
 * estimation + smooth neutral-axis desaturation). No GPL/AGPL source (darktable, RawTherapee,
 * Burst Photo, etc.) was copied or referenced for code structure.
 */
object HighlightReconstruction {

    data class Config(
        val searchRadius: Int = 3,
        val minSamples: Int = 4,
        val maxRecoveryGain: Float = 8f,
        val neutralBlendStart: Float = 1.02f,
        val neutralBlendFull: Float = 1.25f,
        val ratioEpsilon: Float = 1e-4f,
    ) {
        init {
            require(searchRadius >= 1) { "searchRadius must be >= 1" }
            require(minSamples >= 1) { "minSamples must be >= 1" }
            require(maxRecoveryGain.isFinite() && maxRecoveryGain > 0f) { "maxRecoveryGain must be finite and > 0" }
            require(neutralBlendStart.isFinite() && neutralBlendFull.isFinite() && neutralBlendStart >= 0f && neutralBlendStart < neutralBlendFull) {
                "require 0 <= neutralBlendStart < neutralBlendFull"
            }
            require(ratioEpsilon.isFinite() && ratioEpsilon > 0f) { "ratioEpsilon must be finite and > 0" }
        }
    }

    /** Scalar saturation predicate shared with future GPU/C++ ports. */
    fun isClipped(value: Float, whiteThreshold: Float): Boolean = value >= whiteThreshold

    /** Hermite smoothstep: 0 for x <= edge0, 1 for x >= edge1, smooth monotonic in between. */
    fun smoothstep(edge0: Float, edge1: Float, x: Float): Float {
        if (x <= edge0) return 0f
        if (x >= edge1) return 1f
        val t = (x - edge0) / (edge1 - edge0)
        return t * t * (3f - 2f * t)
    }

    /**
     * Scalar combiner for candidate missing-channel estimates from multiple unsaturated references.
     * Returns median(candidates) floored by [currentValue] and capped at `clipWhite * maxRecoveryGain`
     * (the cap is also applied after flooring so it never undercuts [currentValue] itself).
     */
    fun combineChannelEstimates(
        currentValue: Float,
        clipWhiteChannel: Float,
        candidates: FloatArray,
        maxRecoveryGain: Float,
    ): Float {
        require(candidates.isNotEmpty()) { "candidates must not be empty" }
        val sorted = candidates.copyOf().also { it.sort() }
        val n = sorted.size
        val median = if (n % 2 == 1) {
            sorted[n / 2]
        } else {
            (sorted[n / 2 - 1] + sorted[n / 2]) * 0.5f
        }
        val cap = clipWhiteChannel * maxRecoveryGain
        return maxOf(currentValue, minOf(median, cap))
    }

    /**
     * Runs reference highlight reconstruction on packed linear RGB.
     *
     * @return new FloatArray of exact same size; all originally unsaturated pixels and all
     *   unsaturated channels of 1-/2-saturated pixels remain bit-identical to [input].
     */
    fun reconstruct(
        input: FloatArray,
        width: Int,
        height: Int,
        clipWhite: FloatArray,
        config: Config = Config(),
    ): FloatArray {
        require(width > 0 && height > 0) { "width and height must be positive" }
        val expectedSize = width.toLong() * height.toLong() * 3L
        require(expectedSize == input.size.toLong()) {
            "input size ${input.size} does not match width*height*3 = $expectedSize"
        }
        require(clipWhite.size == 3) { "clipWhite must contain exactly 3 channel thresholds" }
        for (c in 0 until 3) {
            require(clipWhite[c].isFinite() && clipWhite[c] > 0f) { "clipWhite[$c] must be finite and > 0" }
        }
        for (v in input) {
            require(v.isFinite()) { "input contains non-finite value" }
        }

        val out = input.copyOf()
        val pixelCount = width * height
        val windowCapacity = (2 * config.searchRadius + 1) * (2 * config.searchRadius + 1)
        val ratioScratch = FloatArray(windowCapacity)

        for (p in 0 until pixelCount) {
            val base = p * 3
            val r = input[base]
            val g = input[base + 1]
            val b = input[base + 2]

            val satR = isClipped(r, clipWhite[0])
            val satG = isClipped(g, clipWhite[1])
            val satB = isClipped(b, clipWhite[2])
            val satCount = (if (satR) 1 else 0) + (if (satG) 1 else 0) + (if (satB) 1 else 0)

            if (satCount == 0) continue // exact zero-change path for unsaturated pixels

            if (satCount == 3) {
                val n0 = r / clipWhite[0]
                val n1 = g / clipWhite[1]
                val n2 = b / clipWhite[2]
                val minNorm = minOf(n0, n1, n2)
                val t = smoothstep(config.neutralBlendStart, config.neutralBlendFull, minNorm)
                if (t > 0f) {
                    val level = (n0 + n1 + n2) / 3f
                    val invT = 1f - t
                    out[base] = r * invT + (level * clipWhite[0]) * t
                    out[base + 1] = g * invT + (level * clipWhite[1]) * t
                    out[base + 2] = b * invT + (level * clipWhite[2]) * t
                }
                continue
            }

            val x = p % width
            val y = p / width
            val x0 = (x - config.searchRadius).coerceAtLeast(0)
            val x1 = (x + config.searchRadius).coerceAtMost(width - 1)
            val y0 = (y - config.searchRadius).coerceAtLeast(0)
            val y1 = (y + config.searchRadius).coerceAtMost(height - 1)

            val center = floatArrayOf(r, g, b)
            val refs = IntArray(2)
            var refCount = 0
            for (c in 0 until 3) {
                if (!isClipped(center[c], clipWhite[c])) {
                    refs[refCount++] = c
                }
            }

            for (m in 0 until 3) {
                if (!isClipped(center[m], clipWhite[m])) continue

                val candidates = FloatArray(refCount)
                var candidateCount = 0

                for (ri in 0 until refCount) {
                    val k = refs[ri]
                    var sampleCount = 0
                    for (ny in y0..y1) {
                        for (nx in x0..x1) {
                            if (nx == x && ny == y) continue
                            val nBase = (ny * width + nx) * 3
                            val nm = input[nBase + m]
                            val nk = input[nBase + k]
                            // Only unsaturated neighbors with positive, non-negligible reference give valid ratios
                            if (isClipped(nm, clipWhite[m]) || isClipped(nk, clipWhite[k])) continue
                            if (nk <= config.ratioEpsilon) continue
                            ratioScratch[sampleCount++] = nm / nk
                        }
                    }

                    if (sampleCount >= config.minSamples) {
                        val sorted = ratioScratch.copyOf(sampleCount).also { it.sort() }
                        val medianRatio = if (sampleCount % 2 == 1) {
                            sorted[sampleCount / 2]
                        } else {
                            (sorted[sampleCount / 2 - 1] + sorted[sampleCount / 2]) * 0.5f
                        }
                        val est = medianRatio * center[k]
                        if (est.isFinite()) {
                            candidates[candidateCount++] = est
                        }
                    }
                }

                if (candidateCount > 0) {
                    out[base + m] = combineChannelEstimates(
                        currentValue = center[m],
                        clipWhiteChannel = clipWhite[m],
                        candidates = candidates.copyOf(candidateCount),
                        maxRecoveryGain = config.maxRecoveryGain,
                    )
                } else {
                    // Fallback for isolated highlight without enough local samples:
                    // preserve the lowest normalized brightness of known channels, never darken input.
                    var minNormKnown = Float.MAX_VALUE
                    for (ri in 0 until refCount) {
                        val k = refs[ri]
                        val norm = (center[k] / clipWhite[k]).coerceAtLeast(0f)
                        if (norm < minNormKnown) minNormKnown = norm
                    }
                    val fallbackEst = (clipWhite[m] * minNormKnown).coerceAtMost(clipWhite[m] * config.maxRecoveryGain)
                    out[base + m] = maxOf(center[m], fallbackEst)
                }
            }
        }

        return out
    }
}
