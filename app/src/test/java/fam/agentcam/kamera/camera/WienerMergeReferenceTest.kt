package fam.agentcam.kamera.camera

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class WienerMergeReferenceTest {

    @Test
    fun exactShrinkageFormulaValue() {
        // A = 3 / (3 + 2*0.5) = 3/4 = 0.75
        val a = WienerMergeReference.shrinkageWeight(dSquared = 3f, sigmaSquared = 0.5f, c = 2f)
        assertEquals(0.75f, a, 1e-6f)
        assertEquals(0f, WienerMergeReference.shrinkageWeight(0f, 0.5f, 2f), 0f)
        assertEquals(0f, WienerMergeReference.shrinkageWeight(0f, 0f, 2f), 0f) // 0/0 guard -> 0, never NaN
        assertEquals(1f, WienerMergeReference.shrinkageWeight(2f, 1f, 0f), 1e-6f) // c = 0
    }

    @Test
    fun shrinkageWeightMonotonicityAndBounds() {
        val dValues = floatArrayOf(0f, 1e-4f, 1e-2f, 0.1f, 1f, 10f, 1000f, 1e8f)
        for (i in 1 until dValues.size) {
            val w1 = WienerMergeReference.shrinkageWeight(dValues[i - 1], sigmaSquared = 0.2f, c = 1f)
            val w2 = WienerMergeReference.shrinkageWeight(dValues[i], sigmaSquared = 0.2f, c = 1f)
            assertTrue(w2 >= w1)
            assertTrue(w2 in 0f..1f)
        }
        // Shrinkage A decreases as noise variance increases
        val sValues = floatArrayOf(0f, 1e-4f, 0.01f, 0.1f, 1f, 100f)
        for (i in 1 until sValues.size) {
            val w1 = WienerMergeReference.shrinkageWeight(0.5f, sValues[i - 1], 1f)
            val w2 = WienerMergeReference.shrinkageWeight(0.5f, sValues[i], 1f)
            assertTrue(w2 <= w1)
        }
    }

    @Test
    fun frameBlendMonotonicityMotionTendsToReferenceAndLowNoiseTrustsAlternative() {
        // Motion |D|^2 increases -> referenceMergeWeight increases toward 1, merged output approaches reference
        val motionGrid = floatArrayOf(0f, 0.001f, 0.01f, 0.1f, 1f, 100f, 1e6f)
        val ref = 0.4f
        val alt = 0.9f
        var prevOut = Float.NaN
        for (i in motionGrid.indices) {
            val wRef = WienerMergeReference.referenceMergeWeight(motionGrid[i], sigmaSquared = 0.05f, c = 1f)
            val out = WienerMergeReference.mergeSample(ref, alt, motionGrid[i], sigmaSquared = 0.05f, c = 1f)
            if (i > 0) {
                val wRefPrev = WienerMergeReference.referenceMergeWeight(motionGrid[i - 1], 0.05f, 1f)
                assertTrue(wRef >= wRefPrev)
            }
            if (i > 0) assertTrue(out <= prevOut + 1e-6f) // since ref < alt, more reference means output decreases toward ref
            prevOut = out
        }
        val highMotionOut = WienerMergeReference.mergeSample(ref, alt, 1e6f, 0.05f, 1f)
        assertEquals(ref, highMotionOut, 0.001f)

        // Noise variance decreases -> alternativeMergeWeight increases -> output trusts alternative more
        val noiseGrid = floatArrayOf(10f, 1f, 0.1f, 0.01f, 0.001f) // descending noise
        var prevAltWeight = -1f
        for (sigma in noiseGrid) {
            val wAlt = WienerMergeReference.alternativeMergeWeight(0.05f, sigma, c = 1f)
            assertTrue(wAlt > prevAltWeight)
            prevAltWeight = wAlt
        }
        val cleanNoiseOut = WienerMergeReference.mergeSample(0.2f, 0.8f, 0.01f, sigmaSquared = 1e-4f, c = 1f)
        assertEquals(0.8f, cleanNoiseOut, 0.01f)
    }

    @Test
    fun mergeBlocksSupportsSpatialResidualsAndExplicitDiffSquared() {
        val ref = floatArrayOf(0.2f, 0.4f, 0.6f)
        val alt = floatArrayOf(0.2f, 0.9f, 0.6f) // index 0 and 2 identical, index 1 differs
        val refSnapshot = ref.copyOf()
        val altSnapshot = alt.copyOf()

        val mergedSpatial = WienerMergeReference.mergeBlocks(ref, alt, sigmaSquared = 0.05f, c = 1f)
        assertEquals(ref[0], mergedSpatial[0], 1e-6f)
        assertEquals(ref[2], mergedSpatial[2], 1e-6f)
        assertTrue(mergedSpatial[1] in ref[1]..alt[1])
        assertArrayEquals(refSnapshot, ref, 0f)
        assertArrayEquals(altSnapshot, alt, 0f)

        // Explicit |D|^2 override: zero noise + zero diff -> weight fully on alternative
        val explicit = WienerMergeReference.mergeBlocks(ref, alt, sigmaSquared = 0f, c = 1f, diffSquared = floatArrayOf(0f, 0f, 0f))
        assertArrayEquals(alt, explicit, 1e-6f)
        val explicitMotion = WienerMergeReference.mergeBlocks(ref, alt, sigmaSquared = 0.01f, c = 1f, diffSquared = floatArrayOf(1e9f, 1e9f, 1e9f))
        for (i in ref.indices) assertEquals(ref[i], explicitMotion[i], 1e-4f)

        val weights = WienerMergeReference.shrinkageWeights(floatArrayOf(0f, 3f), sigmaSquared = 0.5f, c = 2f)
        assertEquals(2, weights.size)
        assertEquals(0f, weights[0], 0f)
        assertEquals(0.75f, weights[1], 1e-6f)
    }

    @Test
    fun invalidInputsRejected() {
        assertThrows(IllegalArgumentException::class.java) { WienerMergeReference.shrinkageWeight(-0.1f, 0.1f, 1f) }
        assertThrows(IllegalArgumentException::class.java) { WienerMergeReference.shrinkageWeight(Float.NaN, 0.1f, 1f) }
        assertThrows(IllegalArgumentException::class.java) { WienerMergeReference.shrinkageWeight(0.1f, -1f, 1f) }
        assertThrows(IllegalArgumentException::class.java) { WienerMergeReference.shrinkageWeight(0.1f, 0.1f, -1f) }
        assertThrows(IllegalArgumentException::class.java) {
            WienerMergeReference.mergeBlocks(floatArrayOf(), floatArrayOf(), 0.1f, 1f)
        }
        assertThrows(IllegalArgumentException::class.java) {
            WienerMergeReference.mergeBlocks(floatArrayOf(0.1f), floatArrayOf(0.1f, 0.2f), 0.1f, 1f)
        }
        assertThrows(IllegalArgumentException::class.java) {
            WienerMergeReference.mergeBlocks(floatArrayOf(0.1f), floatArrayOf(0.1f), 0.1f, 1f, floatArrayOf(0f, 1f))
        }
    }
}
