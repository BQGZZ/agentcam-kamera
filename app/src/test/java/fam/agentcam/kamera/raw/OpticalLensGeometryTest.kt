package fam.agentcam.kamera.raw

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OpticalLensGeometryTest {

    @Test
    fun jsonRoundTripPreservesDistortionAndIntrinsic() {
        val orig = OpticalLensGeometry(
            preCorrectionWidth = 4096,
            preCorrectionHeight = 3072,
            activeLeft = 128,
            activeTop = 96,
            activeRight = 3968,
            activeBottom = 2976,
            distortion = floatArrayOf(-0.18f, 0.04f, -0.005f, 0.0002f, -0.0001f),
            intrinsic = floatArrayOf(2100f, 2100f, 2048f, 1536f, 0f),
            isUltraWide = true,
        )
        assertTrue(orig.hasNonZeroDistortion())
        assertTrue(orig.hasActiveCropInset())
        assertTrue(orig.isUltraWide)

        val json = OpticalLensGeometry.toJson(orig)
        val restored = OpticalLensGeometry.fromJson(json)
        assertNotNull(restored)
        assertEquals(orig, restored)
        assertTrue(restored!!.isUltraWide)
    }

    @Test
    fun detectsZeroDistortionAndFullFrameCorrectly() {
        val flat = OpticalLensGeometry(
            preCorrectionWidth = 4000,
            preCorrectionHeight = 3000,
            activeLeft = 0,
            activeTop = 0,
            activeRight = 4000,
            activeBottom = 3000,
            distortion = floatArrayOf(0f, 0f, 0f, 0f, 0f),
            intrinsic = floatArrayOf(3200f, 3200f, 2000f, 1500f, 0f),
        )
        assertFalse(flat.hasNonZeroDistortion())
        assertFalse(flat.hasActiveCropInset())
        assertFalse(flat.copy(distortion = floatArrayOf(-0.2f, 0f, 0f, 0f, 0f), intrinsic = null).hasNonZeroDistortion())
    }
}
