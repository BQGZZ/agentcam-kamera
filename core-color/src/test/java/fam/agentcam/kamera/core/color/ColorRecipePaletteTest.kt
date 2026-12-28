// SPDX-FileCopyrightText: 2026 AgentKamera Contributors
// SPDX-License-Identifier: Apache-2.0

package fam.agentcam.kamera.core.color

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ColorRecipePaletteTest {

    @Test
    fun noBaseLutOrNullSamplerKeepsLegacySwatch() {
        val recipe = ColorRecipe(
            id = "recipe_plain",
            name = "纯配方",
            temperature = 0.2f,
            contrast = 0.3f,
        )
        assertEquals(recipe.previewPaletteArgb(), recipe.previewPaletteArgb(null))
    }

    @Test
    fun samplerIsIgnoredWhenBaseLutIdIsNull() {
        val recipe = ColorRecipe(id = "recipe_nolut", name = "无基底", contrast = 0.2f)
        val swatchWithSampler = recipe.previewPaletteArgb { floatArrayOf(1f, 0f, 0f) }
        assertEquals(recipe.previewPaletteArgb(), swatchWithSampler)
    }

    @Test
    fun samplerAppliesLutBeforeRecipeInMatchingRenderOrder() {
        val baseLutSample: (FloatArray) -> FloatArray = { rgb ->
            // Simulate a cool/cyan-tinted LUT that raises blue and lowers red.
            floatArrayOf(
                (rgb[0] - 0.15f).coerceIn(0f, 1f),
                rgb[1],
                (rgb[2] + 0.15f).coerceIn(0f, 1f),
            )
        }
        val recipe = ColorRecipe(
            id = "recipe_cool",
            name = "冷调基底微调",
            temperature = -0.2f,
            baseLutId = "nc",
        )
        val expected = listOf(
            Triple(0.18f, 0.18f, 0.20f),
            Triple(0.55f, 0.50f, 0.46f),
            Triple(0.86f, 0.85f, 0.82f),
        ).map { (r, g, b) ->
            val lutOut = baseLutSample(floatArrayOf(r, g, b))
            val res = recipe.applyToSrgb(lutOut[0], lutOut[1], lutOut[2])
            val ri = (res[0] * 255f + 0.5f).toInt()
            val gi = (res[1] * 255f + 0.5f).toInt()
            val bi = (res[2] * 255f + 0.5f).toInt()
            (0xFF shl 24) or (ri shl 16) or (gi shl 8) or bi
        }
        val actual = recipe.previewPaletteArgb(baseLutSample)
        assertEquals(expected, actual)
        assertNotEquals(recipe.previewPaletteArgb(), actual)
        assertEquals(3, actual.size)
    }

    @Test
    fun catalogUsesBaseLutSamplerOnlyForMatchingCustomRecipeBase() {
        val calledIds = mutableListOf<String>()
        val samplerForId: (String) -> ((FloatArray) -> FloatArray)? = { id ->
            calledIds += id
            if (id == "nc") {
                { rgb -> floatArrayOf(rgb[0] * 0.7f, rgb[1], rgb[2]) }
            } else {
                null
            }
        }
        val r1 = ColorRecipe(id = "recipe_a", name = "配方A", contrast = 0.1f, baseLutId = "nc")
        val r2 = ColorRecipe(id = "recipe_b", name = "配方B", contrast = 0.1f)
        val catalog = CuratedLookCatalog.buildCatalog(listOf("nc" to "清冷日系"), listOf(r1, r2), samplerForId)
        assertEquals(listOf("nc"), calledIds)
        val c1 = catalog.first { it.id == "recipe_a" }
        val c2 = catalog.first { it.id == "recipe_b" }
        assertEquals(r1.previewPaletteArgb(samplerForId("nc")), c1.paletteArgb)
        assertTrue(c1.paletteArgb.size == 3 && c2.paletteArgb.size == 3)
    }
}
