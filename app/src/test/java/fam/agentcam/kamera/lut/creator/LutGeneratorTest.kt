// SPDX-FileCopyrightText: 2026 AgentKamera Contributors
// SPDX-License-Identifier: Apache-2.0

package fam.agentcam.kamera.lut.creator

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * JVM tests for the reserved multi-image style-extraction seed LUT generator.
 *
 * Locks down the pure-math contracts before this module is wired into Studio style extraction:
 * exact identity baseline, perceptual round-trip stability, channel bounds/finiteness,
 * PAVA primary monotonicity, monochrome neutrality, and standard .cube serialization layout.
 */
class LutGeneratorTest {

    @Test
    fun emptyRecipeProducesExactIdentityLut() {
        val size = 17
        val lut = LutGenerator.generateLut(LutRecipe(controlPoints = emptyList()), size)
        assertEquals(size * size * size * 3, lut.size)
        for (b in 0 until size) {
            for (g in 0 until size) {
                for (r in 0 until size) {
                    val off = ((b * size + g) * size + r) * 3
                    assertEquals(r.toFloat() / (size - 1), lut[off], 0f)
                    assertEquals(g.toFloat() / (size - 1), lut[off + 1], 0f)
                    assertEquals(b.toFloat() / (size - 1), lut[off + 2], 0f)
                }
            }
        }
    }

    @Test
    fun identityControlPointsStayNearIdentityAndMonotonic() {
        val size = 33
        val identityPoints = listOf(
            ControlPoint(0f, 0f, 0f, 0f, 0f, 0f),
            ControlPoint(1f, 1f, 1f, 1f, 1f, 1f),
            ControlPoint(0.25f, 0.25f, 0.25f, 0.25f, 0.25f, 0.25f),
            ControlPoint(0.5f, 0.5f, 0.5f, 0.5f, 0.5f, 0.5f),
            ControlPoint(0.75f, 0.75f, 0.75f, 0.75f, 0.75f, 0.75f),
            ControlPoint(1f, 0f, 0f, 1f, 0f, 0f),
            ControlPoint(0f, 1f, 0f, 0f, 1f, 0f),
            ControlPoint(0f, 0f, 1f, 0f, 0f, 1f),
        )
        val lut = LutGenerator.generateLut(LutRecipe(identityPoints), size)
        var maxDiff = 0f
        for (i in 0 until size) {
            for (j in 0 until size) {
                for (k in 0 until size) {
                    val off = ((i * size + j) * size + k) * 3
                    maxDiff = maxOf(
                        maxDiff,
                        kotlin.math.abs(lut[off] - k.toFloat() / (size - 1)),
                        kotlin.math.abs(lut[off + 1] - j.toFloat() / (size - 1)),
                        kotlin.math.abs(lut[off + 2] - i.toFloat() / (size - 1)),
                    )
                }
            }
        }
        assertTrue("Identity control points drifted too far: maxDiff=$maxDiff", maxDiff < 0.001f)
        assertTrue("Monotonic violation detected", LutGenerator.maxPrimaryMonotonicViolation(lut, size) <= 0.0001f)
    }

    @Test
    fun nonMonotonicIntentIsConstrainedWithoutInversionsOrNaN() {
        // Conflicting control points intentionally fight over nearby source colors.
        val conflicting = listOf(
            ControlPoint(0.20f, 0.20f, 0.20f, 0.85f, 0.10f, 0.15f, 1f),
            ControlPoint(0.25f, 0.25f, 0.25f, 0.05f, 0.90f, 0.80f, 1f),
            ControlPoint(0.30f, 0.30f, 0.30f, 0.95f, 0.05f, 0.85f, 1f),
            ControlPoint(0.80f, 0.30f, 0.20f, 0.10f, 0.80f, 0.90f, 0.5f),
            ControlPoint(0.40f, 0.50f, 0.60f, 0.90f, 0.20f, 0.30f, 0.8f),
            ControlPoint(0.10f, 0.70f, 0.40f, 0.60f, 0.15f, 0.75f, 0.6f),
        )
        val size = 33
        val lut = LutGenerator.generateLut(LutRecipe(conflicting), size)
        assertEquals(size * size * size * 3, lut.size)
        for (v in lut) {
            assertTrue("Non-finite LUT entry: $v", v.isFinite())
            assertTrue("LUT entry out of [0,1]: $v", v in 0f..1f)
        }
        assertTrue(
            "Primary monotonicity violation too large",
            LutGenerator.maxPrimaryMonotonicViolation(lut, size) <= 0.001f,
        )
    }

    @Test
    fun monochromeRecipeProducesNeutralChannels() {
        val size = 17
        val points = listOf(
            ControlPoint(0f, 0f, 0f, 0.05f, 0.02f, 0.01f),
            ControlPoint(1f, 1f, 1f, 0.98f, 0.95f, 0.90f),
            ControlPoint(0.5f, 0.5f, 0.5f, 0.55f, 0.50f, 0.45f),
        )
        val lut = LutGenerator.generateLut(LutRecipe(points, isMonochrome = true), size)
        for (i in lut.indices step 3) {
            assertEquals(lut[i], lut[i + 1], 0.0001f)
            assertEquals(lut[i], lut[i + 2], 0.0001f)
        }
    }

    @Test(expected = IllegalArgumentException::class)
    fun outOfRangeControlPointIsRejected() {
        LutGenerator.generateLut(
            LutRecipe(listOf(ControlPoint(0f, 0f, 0f, 1.5f, 0f, 0f))),
            17,
        )
    }

    @Test
    fun exportToCubeStringMatchesStandardCubeLayout() {
        val size = 4
        val lut = FloatArray(size * size * size * 3) { (it % 7) / 7f }
        val cube = LutGenerator.exportToCubeString(lut, size, title = "KameraTest")
        val lines = cube.trim().lines()
        assertEquals("TITLE \"KameraTest\"", lines[0])
        assertEquals("LUT_3D_SIZE 4", lines[1])
        val dataLines = lines.dropWhile { it.isBlank() || it.startsWith("TITLE") || it.startsWith("LUT_3D_SIZE") || it.startsWith("DOMAIN_") }
            .filter { it.isNotBlank() }
        assertEquals(size * size * size, dataLines.size)
        // First row corresponds to (r=0, g=0, b=0) -> lut[0..2]; last row to (r=3, g=3, b=3).
        assertEquals(String.format(java.util.Locale.US, "%.6f %.6f %.6f", lut[0], lut[1], lut[2]), dataLines.first())
        val lastOff = (size * size * size - 1) * 3
        assertEquals(
            String.format(java.util.Locale.US, "%.6f %.6f %.6f", lut[lastOff], lut[lastOff + 1], lut[lastOff + 2]),
            dataLines.last(),
        )
    }

    @Test
    fun oklchOklabRoundTripPreservesSrgb() {
        val samples = listOf(
            floatArrayOf(0.1f, 0.2f, 0.3f),
            floatArrayOf(0.8f, 0.6f, 0.4f),
            floatArrayOf(0.2f, 0.7f, 0.4f),
            floatArrayOf(0.05f, 0.05f, 0.05f),
            floatArrayOf(0.95f, 0.95f, 0.95f),
        )
        for (rgb in samples) {
            val lab = OklchConverter.linearSrgbToOklab(
                OklchConverter.srgbToLinear(rgb[0]),
                OklchConverter.srgbToLinear(rgb[1]),
                OklchConverter.srgbToLinear(rgb[2]),
            )
            val back = OklchConverter.oklabToLinearSrgb(lab[0], lab[1], lab[2])
            assertEquals(rgb[0], OklchConverter.linearToSrgb(back[0]), 0.002f)
            assertEquals(rgb[1], OklchConverter.linearToSrgb(back[1]), 0.002f)
            assertEquals(rgb[2], OklchConverter.linearToSrgb(back[2]), 0.002f)
        }
    }
}
