package fam.agentcam.kamera.camera

/**
 * Pure Kotlin reference for HDR+ Lite Wiener shrinkage and robust frame-blend weights
 * (ROADMAP ALG-01 / GAP-01, 0.3.0-alpha; clean-room from Hasinoff et al. SIGGRAPH Asia 2016 math).
 *
 * Two explicitly separated roles (documented so C++/GLSL ports do not mix them up):
 *
 * 1. [shrinkageWeight] — exact Wiener shrinkage factor A from the Issue formula:
 *       A = |D|^2 / (|D|^2 + c * sigma^2)
 *    A in [0, 1] multiplies a frequency-domain signal/coefficient to suppress noise: A rises with
 *    coefficient energy |D|^2 and falls as noise term c*sigma^2 grows. Degenerate 0/0 at
 *    |D|^2 = 0 and c*sigma^2 = 0 is defined as A = 0 (no signal energy -> fully shrunk).
 *
 * 2. Frame-fusion weights [alternativeMergeWeight] / [referenceMergeWeight] — used by [mergeSample] and
 *    [mergeBlocks] for `out = (1 - wAlt) * ref + wAlt * alt`. Note: a single linear blend weight built
 *    directly from A cannot simultaneously make wRef increase with motion and wAlt increase as noise
 *    decreases, because A = x/(x+k) moves in the same direction for increases in x and decreases in k.
 *    For the frame-blend contract requested in the Issue ("motion larger -> closer to reference;
 *    noise smaller -> trust alternative more") on normalized linear intensities, we use:
 *       wAlt = 1 / (1 + |D|^2 + c * sigma^2),  wRef = 1 - wAlt
 *    which is dimensionally consistent on normalized [0,1] pixel intensities and strictly satisfies
 *    both frame-trust monotonicities.
 */
object WienerMergeReference {

    /** Exact Wiener shrinkage factor A = |D|^2 / (|D|^2 + c * sigma^2) in [0, 1]. */
    fun shrinkageWeight(dSquared: Float, sigmaSquared: Float, c: Float): Float {
        requireNonNegativeFinite("dSquared", dSquared)
        requireNonNegativeFinite("sigmaSquared", sigmaSquared)
        requireNonNegativeFinite("c", c)
        val x = dSquared.toDouble()
        val k = c.toDouble() * sigmaSquared.toDouble()
        val denom = x + k
        if (denom <= 0.0) return 0f
        return (x / denom).toFloat().coerceIn(0f, 1f)
    }

    /** Alternative-frame blend weight wAlt in (0, 1]: smaller with motion, larger with smaller noise. */
    fun alternativeMergeWeight(dSquared: Float, sigmaSquared: Float, c: Float): Float {
        requireNonNegativeFinite("dSquared", dSquared)
        requireNonNegativeFinite("sigmaSquared", sigmaSquared)
        requireNonNegativeFinite("c", c)
        val denom = 1.0 + dSquared.toDouble() + c.toDouble() * sigmaSquared.toDouble()
        return (1.0 / denom).toFloat().coerceIn(0f, 1f)
    }

    /** Reference-frame blend weight wRef = 1 - wAlt: approaches 1 with large motion, smaller with less noise. */
    fun referenceMergeWeight(dSquared: Float, sigmaSquared: Float, c: Float): Float {
        return (1.0f - alternativeMergeWeight(dSquared, sigmaSquared, c)).coerceIn(0f, 1f)
    }

    /** Merges one scalar sample or frequency coefficient pair: out = wRef*ref + wAlt*alt. */
    fun mergeSample(
        referenceSample: Float,
        alternativeSample: Float,
        dSquared: Float,
        sigmaSquared: Float,
        c: Float,
    ): Float {
        val wAlt = alternativeMergeWeight(dSquared, sigmaSquared, c)
        val wRef = 1f - wAlt
        return wRef * referenceSample + wAlt * alternativeSample
    }

    /** Computes per-coefficient shrinkage factors A from a frequency-coefficient |D|^2 buffer. */
    fun shrinkageWeights(dSquaredBuffer: FloatArray, sigmaSquared: Float, c: Float): FloatArray {
        require(dSquaredBuffer.isNotEmpty()) { "dSquaredBuffer must not be empty" }
        return FloatArray(dSquaredBuffer.size) { i -> shrinkageWeight(dSquaredBuffer[i], sigmaSquared, c) }
    }

    /**
     * Merges reference and alternative blocks.
     * - If [diffSquared] is provided (e.g. frequency-domain |D|^2 per coefficient), its length must equal
     *   the block length and each entry is used directly as |D|^2.
     * - Otherwise |D|^2[i] is computed from spatial residuals `(ref[i] - alt[i])^2` (accumulated in Double).
     * Output length equals input block length; inputs are not mutated.
     */
    fun mergeBlocks(
        referenceBlock: FloatArray,
        alternativeBlock: FloatArray,
        sigmaSquared: Float,
        c: Float,
        diffSquared: FloatArray? = null,
    ): FloatArray {
        require(referenceBlock.isNotEmpty()) { "blocks must not be empty" }
        require(referenceBlock.size == alternativeBlock.size) { "reference and alternative block sizes must match" }
        requireNonNegativeFinite("sigmaSquared", sigmaSquared)
        requireNonNegativeFinite("c", c)
        if (diffSquared != null) {
            require(diffSquared.size == referenceBlock.size) { "diffSquared size must match block size" }
        }
        return FloatArray(referenceBlock.size) { i ->
            val ref = referenceBlock[i]
            val alt = alternativeBlock[i]
            require(ref.isFinite() && alt.isFinite()) { "block contains non-finite sample" }
            val d2 = if (diffSquared != null) {
                diffSquared[i].also { requireNonNegativeFinite("diffSquared[$i]", it) }
            } else {
                val delta = ref.toDouble() - alt.toDouble()
                delta * delta
            }.toFloat()
            mergeSample(ref, alt, d2, sigmaSquared, c)
        }
    }

    private fun requireNonNegativeFinite(name: String, value: Float) {
        require(value.isFinite() && value >= 0f) { "$name must be finite and >= 0, got $value" }
    }
}
