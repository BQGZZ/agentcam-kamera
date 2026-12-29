package fam.agentcam.kamera.core.color

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

class LiveColorPipelineBakerTest {

    @Test
    fun executeWithNativeFallbackPrefersNativeResultWhenPresent() {
        var fallbackCalls = 0
        val result = LiveColorPipelineProcessor.executeWithNativeFallback(
            nativeAttempt = { "native-fast-path" },
            kotlinFallback = {
                fallbackCalls++
                "kotlin-fallback"
            },
        )
        assertEquals("native-fast-path", result)
        assertEquals(0, fallbackCalls)
    }

    @Test
    fun executeWithNativeFallbackFallsBackOnNullAndException() {
        val fromNull = LiveColorPipelineProcessor.executeWithNativeFallback(
            nativeAttempt = { null },
            kotlinFallback = { "kotlin-from-null" },
        )
        assertEquals("kotlin-from-null", fromNull)

        val fromLinkError = LiveColorPipelineProcessor.executeWithNativeFallback(
            nativeAttempt = { throw UnsatisfiedLinkError("simulated host JVM") },
            kotlinFallback = { "kotlin-from-error" },
        )
        assertEquals("kotlin-from-error", fromLinkError)
    }

    @Test
    fun bakeArgbPixelsMatchesCppGoldenVectorBitExactly() {
        // Identical LUT, input pixels, recipe, and effectiveMix=0.68 verified in
        // app/src/test/cpp/color_bake_parity_test.cpp (testSharedCrossLanguageGoldenVector).
        val lut = TrilinearLutTable(
            size = 2,
            rgbData = floatArrayOf(
                0.05f, 0.05f, 0.10f, 0.90f, 0.10f, 0.15f,
                0.08f, 0.92f, 0.12f, 0.95f, 0.95f, 0.20f,
                0.10f, 0.08f, 0.88f, 0.92f, 0.14f, 0.90f,
                0.12f, 0.90f, 0.92f, 0.98f, 0.98f, 0.96f,
            ),
        )
        val recipe = ColorRecipe(
            id = "recipe_golden",
            name = "Golden",
            temperature = 0.25f,
            tint = -0.10f,
            contrast = 0.30f,
            highlights = -0.20f,
            shadows = 0.15f,
            saturation = -0.10f,
            fade = 0.20f,
            grain = 0.18f,
        )
        // effectiveMix = 1.0 * (1 - 0.5 * 0.4) * 0.85 = 0.8 * 0.85 = 0.68
        val state = LiveColorPipelineState(
            activeLookId = "golden_lut",
            intensity = 1.0f,
            recipe = recipe,
            softAttenuation = 0.4f,
            preserveWeirdLight = true,
        )
        assertEquals(0.68f, state.effectiveMix(), 1e-6f)

        val pixels = intArrayOf(
            argb(255, 30, 60, 90),
            argb(255, 140, 110, 80),
            argb(255, 220, 200, 180),
            argb(200, 50, 180, 120),
        )

        LiveColorPipelineProcessor.bakeArgbPixels(
            pixels = pixels,
            width = 4,
            height = 1,
            lutTable = lut,
            state = state,
        )

        val expectedCppGolden = intArrayOf(
            0xFF294159.toInt(),
            0xFF94785A.toInt(),
            0xFFE0CCB3.toInt(),
            0xC843B47A.toInt(),
        )
        assertArrayEquals(expectedCppGolden, pixels)
    }

    @Test
    fun bakeArgbPixelsNoOpLeavesPixelsUntouched() {
        val original = intArrayOf(
            argb(255, 12, 34, 56),
            argb(128, 200, 150, 100),
        )
        val pixels = original.copyOf()
        LiveColorPipelineProcessor.bakeArgbPixels(
            pixels = pixels,
            width = 2,
            height = 1,
            lutTable = null,
            state = LiveColorPipelineState(),
        )
        assertArrayEquals(original, pixels)
    }

    private fun argb(a: Int, r: Int, g: Int, b: Int): Int =
        ((a and 0xFF) shl 24) or ((r and 0xFF) shl 16) or ((g and 0xFF) shl 8) or (b and 0xFF)
}
