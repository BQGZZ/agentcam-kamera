package fam.agentcam.kamera.core.color

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CoreColorPipelineTest {

    @Test
    fun pbrNeutralPreservesMidtonesAndCompressesHighlights() {
        val mid = PbrNeutralToneShader.apply(0.4f, 0.4f, 0.4f)
        assertTrue(mid[0] in 0.30f..0.42f)
        val hi = PbrNeutralToneShader.apply(4.0f, 3.5f, 3.0f)
        assertTrue(hi[0] in 0.85f..1.0f)
        assertTrue(hi[0] >= hi[1] && hi[1] >= hi[2])
    }

    @Test
    fun okLabRoundTripAndWeirdGreenDetection() {
        val lab = OkLabMath.srgbToOkLab(0.8f, 0.4f, 0.25f)
        val back = OkLabMath.okLabToLinearSrgb(lab)
        assertEquals(OkLabMath.srgbToLinear(0.8f), back[0], 0.01f)
        assertEquals(OkLabMath.srgbToLinear(0.4f), back[1], 0.01f)
        assertEquals(OkLabMath.srgbToLinear(0.25f), back[2], 0.01f)

        // Pure emerald-green neon scene should flag weird light
        val greenSamples = FloatArray(100 * 3) { idx ->
            when (idx % 3) {
                0 -> 0.10f
                1 -> 0.78f
                else -> 0.35f
            }
        }
        val fp = OkLabMath.analyzeAmbientRgbSamples(greenSamples)
        assertTrue("Green neon scene should be detected as weird light", fp.isWeirdLight)
        assertEquals(AmbientLightMood.WEIRD_GREEN_FLUORESCENT, fp.mood)
        assertTrue(fp.suggestedSoftAttenuation >= 0.15f)
    }

    @Test
    fun colorRecipeJsonRoundTripAndPalette() {
        val recipe = ColorRecipe(
            id = "recipe_test",
            name = "夜间复古",
            temperature = 0.25f,
            tint = -0.1f,
            contrast = 0.3f,
            highlights = -0.2f,
            shadows = 0.15f,
            saturation = -0.1f,
            fade = 0.2f,
            grain = 0.18f,
        )
        assertFalse(recipe.isIdentity())
        assertEquals(3, recipe.previewPaletteArgb().size)

        val restored = ColorRecipe.fromJson(recipe.toJson())
        assertNotNull(restored)
        assertEquals("夜间复古", restored!!.name)
        assertEquals(0.25f, restored.temperature, 0.0001f)
        assertEquals(0.2f, restored.fade, 0.0001f)
    }

    @Test
    fun curatedCatalogExcludesVideoLogLutsAndDuplicateNone() {
        val raw = listOf(
            "none" to "无",
            "log_restore_apple_log2" to "Apple Log 2",
            "log_restore_flog2" to "F-Log2",
            "canon_portrait" to "佳能人像",
            "ricoh_positive" to "理光正片",
            "cc" to "富士CC",
            "nc" to "富士NC",
            "monochrome" to "黑白",
            "film_kodak_portra_400" to "柯达Portra400",
        )
        val catalog = CuratedLookCatalog.buildCatalog(raw, emptyList())
        assertFalse(catalog.any { it.id == "none" })
        assertFalse(catalog.any { it.id.startsWith("log_restore_") })
        assertEquals(6, catalog.size)

        val main5 = CuratedLookCatalog.resolveMainStripLooks(
            catalog,
            listOf("film_kodak_portra_400", "ricoh_positive", "cc", "nc", "monochrome"),
        )
        assertEquals(5, main5.size)
        assertEquals("film_kodak_portra_400", main5.first().id)
    }

    @Test
    fun liveColorHookEffectiveMixHonorsWeirdLightAndAttenuation() {
        val normal = LiveColorPipelineState(activeLookId = "cc", intensity = 1.0f, softAttenuation = 0f, preserveWeirdLight = false)
        assertEquals(1.0f, normal.effectiveMix(), 0.001f)

        val weird = normal.copy(softAttenuation = 0.4f, preserveWeirdLight = true)
        assertEquals(0.8f * 0.85f, weird.effectiveMix(), 0.001f)
    }

    @Test
    fun trilinearIdentityLutMatchesInput() {
        val size = 4
        val data = FloatArray(size * size * size * 3)
        var i = 0
        for (b in 0 until size) {
            for (g in 0 until size) {
                for (r in 0 until size) {
                    data[i++] = r / (size - 1f)
                    data[i++] = g / (size - 1f)
                    data[i++] = b / (size - 1f)
                }
            }
        }
        val lut = TrilinearLutTable(size, data)
        val out = FloatArray(3)
        lut.sample(0.25f, 0.60f, 0.85f, out)
        assertEquals(0.25f, out[0], 0.001f)
        assertEquals(0.60f, out[1], 0.001f)
        assertEquals(0.85f, out[2], 0.001f)
    }
}
