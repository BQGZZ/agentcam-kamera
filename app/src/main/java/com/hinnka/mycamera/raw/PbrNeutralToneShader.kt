package com.hinnka.mycamera.raw

/**
 * Khronos PBR Neutral Tone Mapper (Apache-2.0).
 *
 * Reference: https://github.com/KhronosGroup/ToneMapping/tree/main/PBR_Neutral
 * Designed for faithful, hue-preserving highlight compression in Original (no-filter) mode.
 */
object PbrNeutralToneShader {
    const val GLSL_FUNCTION: String = """
        vec3 pbrNeutralToneMapping(vec3 color) {
            const float startCompression = 0.8 - 0.04;
            const float desaturation = 0.15;

            float x = min(color.r, min(color.g, color.b));
            float offset = x < 0.08 ? x - 6.25 * x * x : 0.04;
            color -= offset;

            float peak = max(color.r, max(color.g, color.b));
            if (peak < startCompression) return color;

            const float d = 1.0 - startCompression;
            float newPeak = 1.0 - d * d / (peak + d - startCompression);
            color *= newPeak / peak;

            float g = 1.0 - 1.0 / (desaturation * (peak - newPeak) + 1.0);
            return mix(color, vec3(newPeak), g);
        }
    """

    /** Pure Kotlin scalar equivalent for JVM verification and CPU DNG fallback. */
    fun apply(rIn: Float, gIn: Float, bIn: Float): FloatArray {
        val startCompression = 0.8f - 0.04f
        val desaturation = 0.15f

        var r = rIn.coerceAtLeast(0f)
        var g = gIn.coerceAtLeast(0f)
        var b = bIn.coerceAtLeast(0f)

        val x = minOf(r, g, b)
        val offset = if (x < 0.08f) x - 6.25f * x * x else 0.04f
        r -= offset
        g -= offset
        b -= offset

        val peak = maxOf(r, g, b)
        if (peak < startCompression) {
            return floatArrayOf(r.coerceIn(0f, 1f), g.coerceIn(0f, 1f), b.coerceIn(0f, 1f))
        }

        val d = 1f - startCompression
        val newPeak = 1f - d * d / (peak + d - startCompression)
        val scale = newPeak / peak
        r *= scale
        g *= scale
        b *= scale

        val desat = 1f - 1f / (desaturation * (peak - newPeak) + 1f)
        r = r + (newPeak - r) * desat
        g = g + (newPeak - g) * desat
        b = b + (newPeak - b) * desat
        return floatArrayOf(r.coerceIn(0f, 1f), g.coerceIn(0f, 1f), b.coerceIn(0f, 1f))
    }
}
