package fam.agentcam.kamera.core.color

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class HighlightReconstructionTest {

    private fun packed(pixels: List<FloatArray>): FloatArray {
        val out = FloatArray(pixels.size * 3)
        pixels.forEachIndexed { i, p ->
            out[i * 3] = p[0]
            out[i * 3 + 1] = p[1]
            out[i * 3 + 2] = p[2]
        }
        return out
    }

    @Test
    fun unsaturatedPixelsAreZeroModifiedAndInputIsNotMutated() {
        val clip = floatArrayOf(1.0f, 1.2f, 1.1f)
        val input = FloatArray(5 * 4 * 3) { i ->
            // Include negative black-level noise and values right below per-channel thresholds
            when (i % 11) {
                0 -> -0.002f
                1 -> 0.0f
                else -> ((i * 37) % 95) / 100f
            }
        }
        // Make sure nothing reaches clip thresholds
        for (p in 0 until 20) {
            input[p * 3] = input[p * 3].coerceAtMost(0.99f)
            input[p * 3 + 1] = input[p * 3 + 1].coerceAtMost(1.19f)
            input[p * 3 + 2] = input[p * 3 + 2].coerceAtMost(1.09f)
        }
        val snapshot = input.copyOf()

        val out = HighlightReconstruction.reconstruct(input, 5, 4, clip)

        assertArrayEquals("unsaturated pixels must be bit-identical", input, out, 0.0f)
        assertArrayEquals("input buffer must not be mutated", snapshot, input, 0.0f)
        assertTrue("returned array must be a new instance", out !== input)
    }

    @Test
    fun singleChannelSaturatedBlueSkyRecoversChromaWithoutMagentaCast() {
        val clip = floatArrayOf(1.2f, 1.2f, 1.2f)
        val w = 9
        val h = 9
        val trueRatios = floatArrayOf(0.4f, 0.65f, 1.0f) // blue sky in linear camera RGB
        val input = FloatArray(w * h * 3)

        for (y in 0 until h) {
            for (x in 0 until w) {
                val inCore = x in 3..5 && y in 3..5
                val scale = if (inCore) 1.7f else 0.85f
                val i = (y * w + x) * 3
                for (c in 0 until 3) {
                    val v = trueRatios[c] * scale
                    input[i + c] = minOf(v, clip[c]) // only B (c=2) clips in the core
                }
            }
        }
        // Sanity check fixture: core center has only B saturated
        val centerBase = (4 * w + 4) * 3
        assertTrue(input[centerBase] < clip[0])
        assertTrue(input[centerBase + 1] < clip[1])
        assertTrue(input[centerBase + 2] >= clip[2])

        val out = HighlightReconstruction.reconstruct(input, w, h, clip)

        // Unsaturated ring unchanged
        for (y in 0 until h) {
            for (x in 0 until w) {
                if (!(x in 3..5 && y in 3..5)) {
                    val i = (y * w + x) * 3
                    assertArrayEquals(floatArrayOf(input[i], input[i + 1], input[i + 2]), out.copyOfRange(i, i + 3), 0f)
                }
            }
        }

        // Core center recovers ground-truth B ≈ 1.7 while keeping R, G unchanged
        assertEquals(0.68f, out[centerBase], 1e-5f)
        assertEquals(1.105f, out[centerBase + 1], 1e-4f)
        assertEquals(1.70f, out[centerBase + 2], 0.02f)

        // No magenta shift: G/B must remain sky-like (0.65) rather than depressed pinkish ratio
        val recoveredGbOverB = out[centerBase + 1] / out[centerBase + 2]
        val trueGbOverB = trueRatios[1] / trueRatios[2]
        assertEquals(trueGbOverB, recoveredGbOverB, 0.02f)
        assertTrue(out[centerBase + 2] > out[centerBase]) // blue stays blue dominant
    }

    @Test
    fun singleChannelSaturatedRedLightRecoversRedWithoutPinkOrMagentaWash() {
        val clip = floatArrayOf(1.5f, 1.5f, 1.5f)
        val w = 8
        val h = 8
        val trueRatios = floatArrayOf(1.0f, 0.35f, 0.25f) // saturated red lamp
        val input = FloatArray(w * h * 3)
        for (y in 0 until h) {
            for (x in 0 until w) {
                val inCore = x in 3..4 && y in 3..4
                val scale = if (inCore) 2.0f else 0.6f
                val i = (y * w + x) * 3
                for (c in 0 until 3) {
                    input[i + c] = minOf(trueRatios[c] * scale, clip[c])
                }
            }
        }

        val out = HighlightReconstruction.reconstruct(input, w, h, clip)
        val centerBase = (3 * w + 3) * 3
        assertEquals(0.7f, out[centerBase + 1], 1e-5f) // G untouched
        assertEquals(0.5f, out[centerBase + 2], 1e-5f) // B untouched
        assertEquals(2.0f, out[centerBase], 0.03f)

        // Magenta wash signature would be B rising toward R; here G/B must stay red-light-like (~1.4)
        val gb = out[centerBase + 1] / out[centerBase + 2]
        assertEquals(0.35f / 0.25f, gb, 0.03f)
    }

    @Test
    fun twoChannelSaturatedRecoversBothMissingChannelsFromSingleReference() {
        val clip = floatArrayOf(1.0f, 1.0f, 1.0f)
        val w = 7
        val h = 7
        val trueRatios = floatArrayOf(1.0f, 0.45f, 0.35f)
        val input = FloatArray(w * h * 3)
        for (y in 0 until h) {
            for (x in 0 until w) {
                val inCore = x in 2..4 && y in 2..4
                val scale = if (inCore) 2.5f else 0.4f
                val i = (y * w + x) * 3
                for (c in 0 until 3) {
                    input[i + c] = minOf(trueRatios[c] * scale, clip[c])
                }
            }
        }
        val centerBase = (3 * w + 3) * 3
        assertTrue(input[centerBase] >= 1.0f)
        assertTrue(input[centerBase + 1] >= 1.0f)
        assertTrue(input[centerBase + 2] < 1.0f) // only B unsaturated

        val out = HighlightReconstruction.reconstruct(input, w, h, clip)
        assertEquals(2.5f, out[centerBase], 0.02f)
        assertEquals(1.125f, out[centerBase + 1], 0.015f)
        assertEquals(0.875f, out[centerBase + 2], 1e-6f)
    }

    @Test
    fun allThreeSaturatedConvergesToNeutralWithoutMagentaTint() {
        val clip = floatArrayOf(1.0f, 1.0f, 1.0f)
        val input = floatArrayOf(
            4.0f, 1.5f, 1.3f, // center pixel: min ratio = 1.3 >= default full blend 1.25 -> t = 1
            0.4f, 0.5f, 0.3f, // unsaturated neighbor 1
            0.3f, 0.4f, 0.5f, // unsaturated neighbor 2
        )
        val out = HighlightReconstruction.reconstruct(input, 3, 1, clip)
        val expectedLevel = (4.0f + 1.5f + 1.3f) / 3f
        assertEquals(expectedLevel, out[0], 1e-5f)
        assertEquals(expectedLevel, out[1], 1e-5f)
        assertEquals(expectedLevel, out[2], 1e-5f)
        // Exact R = G = B (no pink/magenta bias at all)
        assertEquals(out[0], out[1], 1e-6f)
        assertEquals(out[1], out[2], 1e-6f)
        // Unsaturated neighbors bit-identical
        assertEquals(0.4f, out[3], 0f)
        assertEquals(0.5f, out[4], 0f)
        assertEquals(0.3f, out[5], 0f)
    }

    @Test
    fun allThreeSaturatedRespectsPerChannelWhiteLevelsAndSmoothOnset() {
        val clip = floatArrayOf(1.0f, 1.4f, 1.2f)
        // All deeply overexposed: normalized ratios [2.2, 3.2/1.4≈2.28, 3.6/1.2=3.0] -> neutral along clipWhite axis
        val input = floatArrayOf(2.2f, 3.2f, 3.6f)
        val out = HighlightReconstruction.reconstruct(input, 1, 1, clip)
        assertEquals(out[0] / clip[0], out[1] / clip[1], 1e-5f)
        assertEquals(out[1] / clip[1], out[2] / clip[2], 1e-5f)

        // Right at threshold (min normalized ratio = 1.0 <= start 1.02) -> smooth onset leaves values untouched
        val near = floatArrayOf(1.0f, 1.41f, 1.21f)
        val outNear = HighlightReconstruction.reconstruct(near, 1, 1, clip)
        assertArrayEquals(near, outNear, 0.0f)
    }

    @Test
    fun smallImagesAndBorderPixelsNeverReadOutOfBoundsOrProduceNaN() {
        val clip = floatArrayOf(1.0f, 1.0f, 1.0f)
        val sizes = listOf(1 to 1, 1 to 2, 2 to 1, 2 to 2, 1 to 7, 7 to 1, 3 to 5)
        for ((w, h) in sizes) {
            val pixels = mutableListOf<FloatArray>()
            for (i in 0 until w * h) {
                // deterministic pattern putting saturated pixels on corners, borders and interior
                val mode = (i * 7 + w + h) % 5
                val px = when (mode) {
                    0 -> floatArrayOf(0.4f, 0.5f, 0.6f)
                    1 -> floatArrayOf(2.0f, 0.5f, 0.4f)
                    2 -> floatArrayOf(2.0f, 1.8f, 0.4f)
                    3 -> floatArrayOf(2.0f, 1.8f, 2.2f)
                    else -> floatArrayOf(1.0f, 0.9f, 0.99f) // exact boundary 1.0 >= clip -> saturated R
                }
                pixels.add(px)
            }
            val input = packed(pixels)
            val out = HighlightReconstruction.reconstruct(input, w, h, clip)
            assertEquals(input.size, out.size)
            assertTrue("all outputs must be finite for ${w}x${h}", out.all { it.isFinite() })
            for (p in 0 until w * h) {
                val r = input[p * 3]
                val g = input[p * 3 + 1]
                val b = input[p * 3 + 2]
                val satCount = (if (r >= 1f) 1 else 0) + (if (g >= 1f) 1 else 0) + (if (b >= 1f) 1 else 0)
                if (satCount == 0) {
                    assertArrayEquals(floatArrayOf(r, g, b), out.copyOfRange(p * 3, p * 3 + 3), 0f)
                } else if (satCount in 1..2) {
                    // unsaturated channels of partially saturated pixels never move
                    if (r < 1f) assertEquals(r, out[p * 3], 0f)
                    if (g < 1f) assertEquals(g, out[p * 3 + 1], 0f)
                    if (b < 1f) assertEquals(b, out[p * 3 + 2], 0f)
                    if (r >= 1f) assertTrue(out[p * 3] >= r)
                    if (g >= 1f) assertTrue(out[p * 3 + 1] >= g)
                    if (b >= 1f) assertTrue(out[p * 3 + 2] >= b)
                }
            }
        }
    }

    @Test
    fun isolatedSingleChannelPixelFallbackNeverDarkensAndStaysFinite() {
        val out = HighlightReconstruction.reconstruct(floatArrayOf(3.0f, 0.4f, 0.2f), 1, 1, floatArrayOf(1f, 1f, 1f))
        assertEquals(3.0f, out[0], 0f)
        assertEquals(0.4f, out[1], 0f)
        assertEquals(0.2f, out[2], 0f)
    }

    @Test
    fun deterministicAcrossRuns() {
        val input = FloatArray(10 * 10 * 3) { ((it * 13) % 50) / 20f }
        val clip = floatArrayOf(1.0f, 1.1f, 0.95f)
        val a = HighlightReconstruction.reconstruct(input, 10, 10, clip)
        val b = HighlightReconstruction.reconstruct(input, 10, 10, clip)
        assertArrayEquals(a, b, 0f)
    }

    @Test
    fun invalidArgumentsAreRejectedWithIllegalArgumentException() {
        val okClip = floatArrayOf(1f, 1f, 1f)
        assertThrows(IllegalArgumentException::class.java) {
            HighlightReconstruction.reconstruct(floatArrayOf(), 0, 1, okClip)
        }
        assertThrows(IllegalArgumentException::class.java) {
            HighlightReconstruction.reconstruct(FloatArray(5), 2, 1, okClip)
        }
        assertThrows(IllegalArgumentException::class.java) {
            HighlightReconstruction.reconstruct(floatArrayOf(0.5f, 0.5f, 0.5f), 1, 1, floatArrayOf(1f, 1f))
        }
        assertThrows(IllegalArgumentException::class.java) {
            HighlightReconstruction.reconstruct(floatArrayOf(0.5f, 0.5f, 0.5f), 1, 1, floatArrayOf(1f, 0f, 1f))
        }
        assertThrows(IllegalArgumentException::class.java) {
            HighlightReconstruction.reconstruct(floatArrayOf(Float.NaN, 0.5f, 0.5f), 1, 1, okClip)
        }
        assertThrows(IllegalArgumentException::class.java) {
            HighlightReconstruction.Config(neutralBlendStart = 1.5f, neutralBlendFull = 1.2f)
        }
    }

    @Test
    fun scalarSmoothstepAndCombinerBehaveMonotonically() {
        assertEquals(0f, HighlightReconstruction.smoothstep(1f, 2f, 0.5f), 0f)
        assertEquals(1f, HighlightReconstruction.smoothstep(1f, 2f, 3f), 0f)
        val mid = HighlightReconstruction.smoothstep(1f, 2f, 1.5f)
        assertEquals(0.5f, mid, 1e-6f)
        assertFalse(HighlightReconstruction.isClipped(0.999f, 1f))
        assertTrue(HighlightReconstruction.isClipped(1f, 1f))

        val combined = HighlightReconstruction.combineChannelEstimates(
            currentValue = 1.2f,
            clipWhiteChannel = 1f,
            candidates = floatArrayOf(1.8f, 1.4f, 1.6f),
            maxRecoveryGain = 8f,
        )
        assertEquals(1.6f, combined, 1e-5f)
        val capped = HighlightReconstruction.combineChannelEstimates(
            currentValue = 1.2f,
            clipWhiteChannel = 1f,
            candidates = floatArrayOf(20f),
            maxRecoveryGain = 4f,
        )
        assertEquals(4.0f, capped, 1e-5f)
    }
}
