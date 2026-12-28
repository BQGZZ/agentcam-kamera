package fam.agentcam.kamera.core.color

import com.google.gson.Gson
import com.google.gson.annotations.SerializedName
import com.google.gson.reflect.TypeToken

/**
 * Lightweight user-editable Color Recipe running on the exact same pipeline as built-in 3D LUTs
 * (GLES live preview, captured companion JPG bake, and Studio non-destructive DNG re-develop).
 *
 * Supports portable JSON export/import for sharing and L1 declarative bundles.
 */
data class ColorRecipe(
    @SerializedName("id") val id: String,
    @SerializedName("name") val name: String,
    /** Warm (+) / Cool (-) shift in [-1f, 1f]. */
    @SerializedName("temperature") val temperature: Float = 0f,
    /** Magenta (+) / Green (-) tint in [-1f, 1f]. */
    @SerializedName("tint") val tint: Float = 0f,
    /** S-curve contrast in [-1f, 1f]. */
    @SerializedName("contrast") val contrast: Float = 0f,
    /** Highlight recovery (-) / lift (+) in [-1f, 1f]. */
    @SerializedName("highlights") val highlights: Float = 0f,
    /** Shadow lift (+) / deepen (-) in [-1f, 1f]. */
    @SerializedName("shadows") val shadows: Float = 0f,
    /** Saturation boost (+) / desat (-) in [-1f, 1f]. */
    @SerializedName("saturation") val saturation: Float = 0f,
    /** Film matte black-level lift ("fade") in [0f, 1f]. */
    @SerializedName("fade") val fade: Float = 0f,
    /** Subtle monochrome film grain intensity in [0f, 1f]. */
    @SerializedName("grain") val grain: Float = 0f,
    /** Optional base built-in LUT ID that this recipe layers on top of (null = pure recipe). */
    @SerializedName("baseLutId") val baseLutId: String? = null,
    @SerializedName("schemaVersion") val schemaVersion: Int = SCHEMA_VERSION,
) {
    fun clamped(): ColorRecipe = copy(
        name = name.trim().ifEmpty { "自定义配方" }.take(32),
        temperature = temperature.coerceIn(-1f, 1f),
        tint = tint.coerceIn(-1f, 1f),
        contrast = contrast.coerceIn(-1f, 1f),
        highlights = highlights.coerceIn(-1f, 1f),
        shadows = shadows.coerceIn(-1f, 1f),
        saturation = saturation.coerceIn(-1f, 1f),
        fade = fade.coerceIn(0f, 1f),
        grain = grain.coerceIn(0f, 1f),
    )

    fun isIdentity(): Boolean =
        kotlin.math.abs(temperature) < 0.005f &&
            kotlin.math.abs(tint) < 0.005f &&
            kotlin.math.abs(contrast) < 0.005f &&
            kotlin.math.abs(highlights) < 0.005f &&
            kotlin.math.abs(shadows) < 0.005f &&
            kotlin.math.abs(saturation) < 0.005f &&
            fade < 0.005f &&
            grain < 0.005f

    /**
     * Derives a glanceable 3-color swatch (shadow / midtone / highlight) for UI cards.
     *
     * When [baseLutId] is set and [baseLutSample] is provided, evaluates the base LUT before
     * recipe adjustments so swatch colors match LUT -> Recipe render order in baking.
     * Omitting [baseLutSample] keeps the legacy pure-recipe swatch behavior.
     */
    fun previewPaletteArgb(baseLutSample: ((FloatArray) -> FloatArray)? = null): List<Int> {
        val baseSamples = listOf(
            floatArrayOf(0.18f, 0.18f, 0.20f),
            floatArrayOf(0.55f, 0.50f, 0.46f),
            floatArrayOf(0.86f, 0.85f, 0.82f),
        )
        return baseSamples.map { base ->
            val input = if (baseLutId != null && baseLutSample != null) {
                baseLutSample.invoke(base)
            } else {
                base
            }
            packArgb(applyToSrgb(input[0], input[1], input[2]))
        }
    }

    /** Exact scalar RGB evaluation matching the GLES fragment shader formula. */
    fun applyToSrgb(rIn: Float, gIn: Float, bIn: Float): FloatArray {
        var r = rIn.coerceIn(0f, 1f)
        var g = gIn.coerceIn(0f, 1f)
        var b = bIn.coerceIn(0f, 1f)

        // 1. White-balance temperature & tint
        r = (r + temperature * 0.11f + tint * 0.06f).coerceIn(0f, 1f)
        g = (g - tint * 0.08f).coerceIn(0f, 1f)
        b = (b - temperature * 0.11f + tint * 0.06f).coerceIn(0f, 1f)

        // 2. Highlights & Shadows tonal shaping
        val luma = 0.2126f * r + 0.7152f * g + 0.0722f * b
        val shadowMask = (1f - luma) * (1f - luma)
        val highlightMask = luma * luma
        val toneDelta = shadows * 0.22f * shadowMask + highlights * 0.22f * highlightMask
        r = (r + toneDelta).coerceIn(0f, 1f)
        g = (g + toneDelta).coerceIn(0f, 1f)
        b = (b + toneDelta).coerceIn(0f, 1f)

        // 3. Contrast around perceptual pivot 0.5
        val cFactor = 1f + contrast * 0.55f
        r = ((r - 0.5f) * cFactor + 0.5f).coerceIn(0f, 1f)
        g = ((g - 0.5f) * cFactor + 0.5f).coerceIn(0f, 1f)
        b = ((b - 0.5f) * cFactor + 0.5f).coerceIn(0f, 1f)

        // 4. Saturation
        val luma2 = 0.2126f * r + 0.7152f * g + 0.0722f * b
        val satFactor = (1f + saturation).coerceAtLeast(0f)
        r = (luma2 + (r - luma2) * satFactor).coerceIn(0f, 1f)
        g = (luma2 + (g - luma2) * satFactor).coerceIn(0f, 1f)
        b = (luma2 + (b - luma2) * satFactor).coerceIn(0f, 1f)

        // 5. Film matte fade (lifts black floor smoothly)
        if (fade > 0.001f) {
            val lift = fade * 0.14f
            r = (lift + r * (1f - lift * 0.65f)).coerceIn(0f, 1f)
            g = (lift + g * (1f - lift * 0.65f)).coerceIn(0f, 1f)
            b = (lift + b * (1f - lift * 0.65f)).coerceIn(0f, 1f)
        }

        return floatArrayOf(r, g, b)
    }

    fun toJson(): String = gson.toJson(this.clamped())

    companion object {
        const val SCHEMA_VERSION = 1
        const val RECIPE_ID_PREFIX = "recipe_"

        private val gson = Gson()
        private val listType = object : TypeToken<List<ColorRecipe>>() {}.type

        val IDENTITY = ColorRecipe(id = "recipe_identity", name = "无调整")

        fun newCustomId(nowMs: Long = System.currentTimeMillis()): String =
            "${RECIPE_ID_PREFIX}${nowMs}"

        fun isRecipeId(lookId: String?): Boolean =
            lookId != null && lookId.startsWith(RECIPE_ID_PREFIX)

        fun fromJson(json: String): ColorRecipe? = runCatching {
            val parsed = gson.fromJson(json, ColorRecipe::class.java) ?: return null
            if (parsed.id.isBlank()) return null
            val normalizedId = if (parsed.id.startsWith(RECIPE_ID_PREFIX)) parsed.id else "${RECIPE_ID_PREFIX}${parsed.id}"
            parsed.copy(id = normalizedId).clamped()
        }.getOrNull()

        fun listToJson(recipes: List<ColorRecipe>): String =
            gson.toJson(recipes.map { it.clamped() })

        fun listFromJson(json: String?): List<ColorRecipe> {
            if (json.isNullOrBlank()) return emptyList()
            return runCatching {
                val raw: List<ColorRecipe> = gson.fromJson(json, listType) ?: emptyList()
                raw.filter { it.id.isNotBlank() }.map { it.clamped() }.distinctBy { it.id }
            }.getOrDefault(emptyList())
        }

        private fun packArgb(rgb: FloatArray): Int {
            val r = (rgb[0].coerceIn(0f, 1f) * 255f + 0.5f).toInt()
            val g = (rgb[1].coerceIn(0f, 1f) * 255f + 0.5f).toInt()
            val b = (rgb[2].coerceIn(0f, 1f) * 255f + 0.5f).toInt()
            return (0xFF shl 24) or (r shl 16) or (g shl 8) or bi
        }
    }
}
