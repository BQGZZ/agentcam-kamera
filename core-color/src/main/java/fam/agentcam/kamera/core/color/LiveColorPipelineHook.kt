package fam.agentcam.kamera.core.color

import android.graphics.Bitmap
import kotlin.math.floor
import kotlin.math.min
import kotlin.math.sin

/**
 * Milestone 0B Cut #2: Unified LiveColorPipelineHook shared across:
 *  1. Real-time GLES 3.0 Viewfinder preview
 *  2. Captured companion JPG baking (WYSIWYG; DNG remains 100% untouched linear RAW)
 *  3. Studio non-destructive DNG re-development & 1-second Bright Social Copy export
 */
data class LiveColorPipelineState(
    val activeLookId: String? = null,
    /** Strength in [0f, 1f] applied to active LUT and/or ColorRecipe. */
    val intensity: Float = 1f,
    /** Active custom recipe (null when using pure Original or pure LUT). */
    val recipe: ColorRecipe? = null,
    /** OKLab dynamic soft attenuation in [0f, 1f] preventing oversaturated stacking. */
    val softAttenuation: Float = 0f,
    /** When true, preserves green/magenta dramatic ambient light instead of flattening it. */
    val preserveWeirdLight: Boolean = false,
    /** Focus peaking highlight overlay for Pro manual focus (viewfinder only, never baked into JPG). */
    val focusPeakingEnabled: Boolean = false,
) {
    fun effectiveMix(): Float {
        var mix = intensity.coerceIn(0f, 1f) * (1f - 0.5f * softAttenuation.coerceIn(0f, 1f))
        if (preserveWeirdLight) {
            mix *= 0.85f
        }
        return mix.coerceIn(0f, 1f)
    }

    val isNoOpForBake: Boolean
        get() = activeLookId == null && (recipe == null || recipe.isIdentity())
}

/**
 * Lightweight 3D LUT container decoupled from :app so :core-color can bake LUTs + recipes
 * identically across capture and Studio without depending on Camera2/Android assets.
 */
class TrilinearLutTable(
    val size: Int,
    /** Packed float RGB values in [0..1], length = size^3 * 3, indexed as ((b * size + g) * size + r) * 3. */
    val rgbData: FloatArray,
) {
    init {
        require(size >= 2 && rgbData.size == size * size * size * 3) {
            "Invalid 3D LUT dimensions: size=$size len=${rgbData.size}"
        }
    }

    fun sample(rIn: Float, gIn: Float, bIn: Float, out: FloatArray) {
        val maxIdx = size - 1
        val rf = rIn.coerceIn(0f, 1f) * maxIdx
        val gf = gIn.coerceIn(0f, 1f) * maxIdx
        val bf = bIn.coerceIn(0f, 1f) * maxIdx

        val r0 = floor(rf).toInt().coerceIn(0, maxIdx)
        val g0 = floor(gf).toInt().coerceIn(0, maxIdx)
        val b0 = floor(bf).toInt().coerceIn(0, maxIdx)
        val r1 = min(r0 + 1, maxIdx)
        val g1 = min(g0 + 1, maxIdx)
        val b1 = min(b0 + 1, maxIdx)

        val dr = rf - r0
        val dg = gf - g0
        val db = bf - b0

        val s = size
        val s2 = s * s
        val i000 = (b0 * s2 + g0 * s + r0) * 3
        val i100 = (b0 * s2 + g0 * s + r1) * 3
        val i010 = (b0 * s2 + g1 * s + r0) * 3
        val i110 = (b0 * s2 + g1 * s + r1) * 3
        val i001 = (b1 * s2 + g0 * s + r0) * 3
        val i101 = (b1 * s2 + g0 * s + r1) * 3
        val i011 = (b1 * s2 + g1 * s + r0) * 3
        val i111 = (b1 * s2 + g1 * s + r1) * 3

        for (c in 0 until 3) {
            val c00 = rgbData[i000 + c] + (rgbData[i100 + c] - rgbData[i000 + c]) * dr
            val c10 = rgbData[i010 + c] + (rgbData[i110 + c] - rgbData[i010 + c]) * dr
            val c01 = rgbData[i001 + c] + (rgbData[i101 + c] - rgbData[i001 + c]) * dr
            val c11 = rgbData[i011 + c] + (rgbData[i111 + c] - rgbData[i011 + c]) * dr
            val c0 = c00 + (c10 - c00) * dg
            val c1 = c01 + (c11 - c01) * dg
            out[c] = (c0 + (c1 - c0) * db).coerceIn(0f, 1f)
        }
    }
}

object LiveColorPipelineProcessor {

    /**
     * Optional native fast-path hook installed by `:app` (`NativeColorBaker.install()`).
     * Returns a newly baked ARGB_8888 Bitmap, or `null` to fall back to the Kotlin implementation.
     */
    @Volatile
    var nativeBaker: ((Bitmap, TrilinearLutTable?, LiveColorPipelineState) -> Bitmap?)? = null

    /**
     * Runs [nativeAttempt] guarded against any failure/null return and falls back cleanly
     * to [kotlinFallback]. Extracted for pure-JVM unit testing without Robolectric.
     */
    internal fun <T> executeWithNativeFallback(
        nativeAttempt: () -> T?,
        kotlinFallback: () -> T,
    ): T {
        val nativeResult = runCatching { nativeAttempt() }.getOrNull()
        return nativeResult ?: kotlinFallback()
    }

    /**
     * Bakes [state] (optional 3D LUT + optional ColorRecipe + intensity + weird-light attenuation)
     * into an ARGB_8888 bitmap in sRGB space. Returns a new bitmap so callers can safely keep the source.
     */
    fun bakeBitmap(
        source: Bitmap,
        lutTable: TrilinearLutTable?,
        state: LiveColorPipelineState,
    ): Bitmap = executeWithNativeFallback(
        nativeAttempt = { nativeBaker?.invoke(source, lutTable, state) },
        kotlinFallback = { bakeBitmapKotlin(source, lutTable, state) },
    )

    private fun bakeBitmapKotlin(
        source: Bitmap,
        lutTable: TrilinearLutTable?,
        state: LiveColorPipelineState,
    ): Bitmap {
        val w = source.width
        val h = source.height
        val outBitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val pixels = IntArray(w * h)
        source.getPixels(pixels, 0, w, 0, 0, w, h)
        if (!state.isNoOpForBake || lutTable != null) {
            bakeArgbPixels(pixels, w, h, lutTable, state)
        }
        outBitmap.setPixels(pixels, 0, w, 0, 0, w, h)
        return outBitmap
    }

    /**
     * Pure-JVM ARGB_8888 in-place reference baker matching the GLES preview and native C++17 core.
     */
    internal fun bakeArgbPixels(
        pixels: IntArray,
        width: Int,
        height: Int,
        lutTable: TrilinearLutTable?,
        state: LiveColorPipelineState,
    ) {
        if (width <= 0 || height <= 0 || pixels.size < width * height) return
        if (state.isNoOpForBake && lutTable == null) return

        val mix = state.effectiveMix()
        val recipe = state.recipe?.takeIf { !it.isIdentity() }
        val grainStrength = (recipe?.grain ?: 0f) * mix
        val tmp = FloatArray(3)
        val inv255 = 1f / 255f

        for (y in 0 until height) {
            val rowOff = y * width
            for (x in 0 until width) {
                val px = pixels[rowOff + x]
                val a = px and (0xFF shl 24)
                val r0 = ((px ushr 16) and 0xFF) * inv255
                val g0 = ((px ushr 8) and 0xFF) * inv255
                val b0 = (px and 0xFF) * inv255

                var r = r0
                var g = g0
                var b = b0

                if (lutTable != null && mix > 0.001f) {
                    lutTable.sample(r, g, b, tmp)
                    r = r + (tmp[0] - r) * mix
                    g = g + (tmp[1] - g) * mix
                    b = b + (tmp[2] - b) * mix
                }

                if (recipe != null && mix > 0.001f) {
                    val graded = recipe.applyToSrgb(r, g, b)
                    r = r + (graded[0] - r) * mix
                    g = g + (graded[1] - g) * mix
                    b = b + (graded[2] - b) * mix
                }

                if (grainStrength > 0.005f) {
                    // Deterministic pseudo-random luminance film grain
                    val seed = sin((x * 12.9898 + y * 78.233)).toFloat() * 43758.547f
                    val noise = ((seed - floor(seed)) - 0.5f) * 0.14f * grainStrength
                    r = (r + noise).coerceIn(0f, 1f)
                    g = (g + noise).coerceIn(0f, 1f)
                    b = (b + noise).coerceIn(0f, 1f)
                }

                val ri = (r * 255f + 0.5f).toInt().coerceIn(0, 255)
                val gi = (g * 255f + 0.5f).toInt().coerceIn(0, 255)
                val bi = (b * 255f + 0.5f).toInt().coerceIn(0, 255)
                pixels[rowOff + x] = a or (ri shl 16) or (gi shl 8) or bi
            }
        }
    }

    /**
     * Axiom #3: "1-Second Bright Social Copy" (1秒明亮社交分身).
     * Lifts shadow midtones gently in OKLab-friendly sRGB while protecting highlights via
     * Khronos PBR Neutral rolloff and preserving skin tones for social-media viewing.
     */
    fun createBrightSocialCopy(source: Bitmap): Bitmap {
        val w = source.width
        val h = source.height
        val pixels = IntArray(w * h)
        source.getPixels(pixels, 0, w, 0, 0, w, h)
        val inv255 = 1f / 255f

        for (i in pixels.indices) {
            val px = pixels[i]
            val a = px and (0xFF shl 24)
            val rSrgb = ((px ushr 16) and 0xFF) * inv255
            val gSrgb = ((px ushr 8) and 0xFF) * inv255
            val bSrgb = (px and 0xFF) * inv255

            val rLin = OkLabMath.srgbToLinear(rSrgb)
            val gLin = OkLabMath.srgbToLinear(gSrgb)
            val bLin = OkLabMath.srgbToLinear(bSrgb)

            // Adaptive shadow/midtone exposure lift (+0.45 EV in shadows, rolling off cleanly in highlights)
            val lumaLin = 0.2126f * rLin + 0.7152f * gLin + 0.0722f * bLin
            val liftGain = 1.12f + 0.30f * (1f - lumaLin.coerceIn(0f, 1f))
            val mapped = PbrNeutralToneShader.apply(
                rLin * liftGain,
                gLin * liftGain,
                bLin * liftGain,
            )
            // Micro clarity & gentle vibrance boost for compressed social feeds
            var r = OkLabMath.linearToSrgb(mapped[0])
            var g = OkLabMath.linearToSrgb(mapped[1])
            var b = OkLabMath.linearToSrgb(mapped[2])

            val lab = OkLabMath.srgbToOkLab(r, g, b)
            if (!OkLabMath.isSkinTone(lab)) {
                val boosted = OkLabMath.scaleChroma(lab, 1.08f)
                val lin = OkLabMath.okLabToLinearSrgb(boosted)
                r = OkLabMath.linearToSrgb(lin[0])
                g = OkLabMath.linearToSrgb(lin[1])
                b = OkLabMath.linearToSrgb(lin[2])
            }

            val ri = (r * 255f + 0.5f).toInt().coerceIn(0, 255)
            val gi = (g * 255f + 0.5f).toInt().coerceIn(0, 255)
            val bi = (b * 255f + 0.5f).toInt().coerceIn(0, 255)
            pixels[i] = a or (ri shl 16) or (gi shl 8) or bi
        }
        return Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).apply {
            setPixels(pixels, 0, w, 0, 0, w, h)
        }
    }
}
