package fam.agentcam.kamera.core.color

import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cbrt
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

data class OkLabColor(val l: Float, val a: Float, val b: Float) {
    val chroma: Float get() = sqrt(a * a + b * b)
    val hueDegrees: Float
        get() {
            val deg = (atan2(b.toDouble(), a.toDouble()) * 180.0 / PI).toFloat()
            return if (deg < 0f) deg + 360f else deg
        }
}

enum class AmbientLightMood(val labelZh: String) {
    NEUTRAL("自然光"),
    WARM_GOLDEN("暖调金光"),
    COOL_SHADE("冷调阴影"),
    WEIRD_GREEN_FLUORESCENT("霓虹/绿调氛围光"),
    WEIRD_MAGENTA_NEON("红紫霓虹氛围光"),
    WEIRD_SODIUM_AMBER("高饱和暖钠灯"),
}

data class AmbientColorFingerprint(
    val meanOkLab: OkLabColor,
    val chromaP90: Float,
    val mood: AmbientLightMood,
    val isWeirdLight: Boolean,
    val suggestedSoftAttenuation: Float,
)

/**
 * Perceptual OKLab / OKLCh math (Björn Ottosson, Public Domain / MIT)
 * used for 1ms ambient weird-light classification, skin-tone awareness,
 * and dynamic LUT soft attenuation.
 */
object OkLabMath {

    fun srgbToLinear(c: Float): Float {
        val v = c.coerceIn(0f, 1f)
        return if (v <= 0.04045f) v / 12.92f else ((v + 0.055f) / 1.055f).toDouble().pow(2.4).toFloat()
    }

    fun linearToSrgb(c: Float): Float {
        val v = c.coerceIn(0f, 1f)
        return if (v <= 0.0031308f) 12.92f * v else (1.055 * v.toDouble().pow(1.0 / 2.4) - 0.055).toFloat()
    }

    fun linearSrgbToOkLab(r: Float, g: Float, b: Float): OkLabColor {
        val l = 0.4122214708f * r + 0.5363325363f * g + 0.0514459929f * b
        val m = 0.2119034982f * r + 0.6806995451f * g + 0.1073969566f * b
        val s = 0.0883024619f * r + 0.2817188376f * g + 0.6299787005f * b

        val lRoot = cbrt(l.coerceAtLeast(0f).toDouble()).toFloat()
        val mRoot = cbrt(m.coerceAtLeast(0f).toDouble()).toFloat()
        val sRoot = cbrt(s.coerceAtLeast(0f).toDouble()).toFloat()

        return OkLabColor(
            l = 0.2104542553f * lRoot + 0.7936177850f * mRoot - 0.0040720468f * sRoot,
            a = 1.9779984951f * lRoot - 2.4285922050f * mRoot + 0.4505937099f * sRoot,
            b = 0.0259040371f * lRoot + 0.7827717662f * mRoot - 0.8086757660f * sRoot,
        )
    }

    fun okLabToLinearSrgb(lab: OkLabColor): FloatArray {
        val lRoot = lab.l + 0.3963377774f * lab.a + 0.2158037573f * lab.b
        val mRoot = lab.l - 0.1055613458f * lab.a - 0.0638541728f * lab.b
        val sRoot = lab.l - 0.0894841775f * lab.a - 1.2914855480f * lab.b

        val l = lRoot * lRoot * lRoot
        val m = mRoot * mRoot * mRoot
        val s = sRoot * sRoot * sRoot

        return floatArrayOf(
            (+4.0767416621f * l - 3.3077115913f * m + 0.2309699292f * s).coerceIn(0f, 1f),
            (-1.2684380046f * l + 2.6097574011f * m - 0.3413193965f * s).coerceIn(0f, 1f),
            (-0.0041960863f * l - 0.7034186147f * m + 1.7076147010f * s).coerceIn(0f, 1f),
        )
    }

    fun srgbToOkLab(r: Float, g: Float, b: Float): OkLabColor =
        linearSrgbToOkLab(srgbToLinear(r), srgbToLinear(g), srgbToLinear(b))

    /**
     * Evaluates an RGB sample array (packed RGB floats 0..1, length = sampleCount * 3) in <1ms
     * to detect dramatic/colored ("weird") ambient lighting such as emerald subway/neon signs
     * or red stage lighting so Kamera can preserve mood instead of neutralizing it.
     */
    fun analyzeAmbientRgbSamples(rgbSamples: FloatArray): AmbientColorFingerprint {
        val count = rgbSamples.size / 3
        if (count <= 0) {
            return AmbientColorFingerprint(
                meanOkLab = OkLabColor(0.5f, 0f, 0f),
                chromaP90 = 0f,
                mood = AmbientLightMood.NEUTRAL,
                isWeirdLight = false,
                suggestedSoftAttenuation = 0f,
            )
        }
        var sumL = 0f
        var sumA = 0f
        var sumB = 0f
        val chromas = FloatArray(count)
        for (i in 0 until count) {
            val base = i * 3
            val lab = srgbToOkLab(rgbSamples[base], rgbSamples[base + 1], rgbSamples[base + 2])
            sumL += lab.l
            sumA += lab.a
            sumB += lab.b
            chromas[i] = lab.chroma
        }
        chromas.sort()
        val p90 = chromas[((count - 1) * 0.90f).toInt().coerceIn(0, count - 1)]
        val mean = OkLabColor(sumL / count, sumA / count, sumB / count)
        val meanChroma = mean.chroma
        val hue = mean.hueDegrees

        val mood = when {
            meanChroma >= 0.065f && hue in 105f..185f -> AmbientLightMood.WEIRD_GREEN_FLUORESCENT
            meanChroma >= 0.075f && (hue >= 310f || hue <= 25f) -> AmbientLightMood.WEIRD_MAGENTA_NEON
            meanChroma >= 0.095f && hue in 45f..95f && mean.l < 0.55f -> AmbientLightMood.WEIRD_SODIUM_AMBER
            meanChroma >= 0.045f && hue in 35f..95f -> AmbientLightMood.WARM_GOLDEN
            meanChroma >= 0.045f && hue in 200f..280f -> AmbientLightMood.COOL_SHADE
            else -> AmbientLightMood.NEUTRAL
        }
        val isWeird = mood == AmbientLightMood.WEIRD_GREEN_FLUORESCENT ||
            mood == AmbientLightMood.WEIRD_MAGENTA_NEON ||
            mood == AmbientLightMood.WEIRD_SODIUM_AMBER

        // Soft attenuation dampens overly aggressive LUT stacking when scene chroma is already extreme
        val attenuation = when {
            isWeird -> ((meanChroma - 0.05f) * 3.5f).coerceIn(0.15f, 0.55f)
            p90 > 0.18f -> ((p90 - 0.18f) * 2.0f).coerceIn(0f, 0.30f)
            else -> 0f
        }

        return AmbientColorFingerprint(
            meanOkLab = mean,
            chromaP90 = p90,
            mood = mood,
            isWeirdLight = isWeird,
            suggestedSoftAttenuation = attenuation,
        )
    }

    /** True if the OKLab color lies in the perceptual human skin-tone cone. */
    fun isSkinTone(lab: OkLabColor): Boolean {
        val h = lab.hueDegrees
        val c = lab.chroma
        return lab.l in 0.25f..0.90f && c in 0.025f..0.16f && h in 20f..75f
    }

    /** Adjusts chroma cleanly in OKLCh without shifting hue. */
    fun scaleChroma(lab: OkLabColor, factor: Float): OkLabColor {
        val c = (lab.chroma * factor).coerceAtLeast(0f)
        val rad = atan2(lab.b.toDouble(), lab.a.toDouble())
        return OkLabColor(
            l = lab.l,
            a = (c * cos(rad)).toFloat(),
            b = (c * sin(rad)).toFloat(),
        )
    }
}
