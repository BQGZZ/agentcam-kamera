package fam.agentcam.kamera.ui.camera

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.assertThrows
import org.junit.Test

class ViewfinderAspectFitTest {

    private fun assertClose(expected: Float, actual: Float, eps: Float = 1e-5f) {
        assertEquals(expected.toDouble(), actual.toDouble(), eps.toDouble())
    }

    @Test
    fun tall20To9ScreenWith4To3PortraitContentFitsWithoutHorizontalCrop() {
        // Z70 Ultra class tall display (~0.45) with 3:4 portrait preview (0.75): full width kept, letterbox top/bottom
        val viewW = 1116f
        val viewH = 2480f
        val box = ViewfinderAspectFit.fitCenter(viewW, viewH, 3f / 4f)
        assertClose(viewW, box.width)
        assertClose(1f, box.scaleX)
        assertTrue("scaleY must be <= 1 (no crop)", box.scaleY <= 1f && box.scaleY > 0.5f)
        assertClose(3f / 4f, box.width / box.height, 1e-5f)
        assertTrue(box.top > 0f && box.left == 0f)
        assertTrue(box.top + box.height < viewH)
    }

    @Test
    fun ndcQuadCornersMapToExactSamePixelsAsOverlayBox() {
        for ((w, h, aspect) in listOf(
            Triple(1116f, 2480f, 0.75f),
            Triple(1116f, 2480f, 1.0f),
            Triple(1116f, 2480f, 9f / 16f),
            Triple(2480f, 1116f, 16f / 9f),
            Triple(1000f, 1000f, 0.75f),
        )) {
            val box = ViewfinderAspectFit.fitCenter(w, h, aspect)
            // NDC vertex (-scaleX, -scaleY)..(scaleX, scaleY) maps to screen pixels (ndc + 1) * 0.5 * size
            val screenLeft = (-box.scaleX + 1f) * 0.5f * w
            val screenRight = (box.scaleX + 1f) * 0.5f * w
            val screenTop = (1f - box.scaleY) * 0.5f * h // GL NDC +scaleY (top) -> Android y = (1 - ndcY)/2 * H
            val screenBottom = (1f + box.scaleY) * 0.5f * h
            assertClose(box.left, screenLeft, 1e-3f)
            assertClose(box.left + box.width, screenRight, 1e-3f)
            assertClose(box.top, screenTop, 1e-3f)
            assertClose(box.top + box.height, screenBottom, 1e-3f)
            assertClose(box.left + box.width / 2f, w / 2f, 1e-4f)
            assertClose(box.top + box.height / 2f, h / 2f, 1e-4f)
            assertClose(aspect, box.width / box.height, 1e-4f)
        }
    }

    @Test
    fun matchesLegacyGridOverlayFormula() {
        val w = 1234f
        val h = 2712f
        val aspect = 0.75f
        val box = ViewfinderAspectFit.fitCenter(w, h, aspect)
        val legacyW = minOf(w, h * aspect)
        val legacyH = minOf(h, w / aspect)
        assertClose(legacyW, box.width)
        assertClose(legacyH, box.height)
        assertClose((w - legacyW) / 2f, box.left)
        assertClose((h - legacyH) / 2f, box.top)
    }

    @Test
    fun tapToBoxNormalizationClampsMarginsAndPreservesInterior() {
        val box = ViewfinderAspectFit.fitCenter(1000f, 2000f, 0.75f) // width=1000, height=1333.33, top=333.33
        val center = ViewfinderAspectFit.toNormalizedInBox(500f, 1000f, box)
        assertClose(0.5f, center.first, 1e-5f)
        assertClose(0.5f, center.second, 1e-5f)
        val topLeft = ViewfinderAspectFit.toNormalizedInBox(box.left, box.top, box)
        assertClose(0f, topLeft.first, 1e-5f)
        assertClose(0f, topLeft.second, 1e-5f)
        val marginTap = ViewfinderAspectFit.toNormalizedInBox(500f, 10f, box)
        assertClose(0f, marginTap.second, 0f)
        val belowTap = ViewfinderAspectFit.toNormalizedInBox(500f, 1990f, box)
        assertClose(1f, belowTap.second, 0f)
    }

    @Test
    fun invalidInputsRejected() {
        assertThrows(IllegalArgumentException::class.java) { ViewfinderAspectFit.fitCenter(0f, 100f, 0.75f) }
        assertThrows(IllegalArgumentException::class.java) { ViewfinderAspectFit.fitCenter(100f, -5f, 0.75f) }
        assertThrows(IllegalArgumentException::class.java) { ViewfinderAspectFit.fitCenter(100f, 100f, 0f) }
        assertThrows(IllegalArgumentException::class.java) { ViewfinderAspectFit.fitCenter(100f, 100f, Float.NaN) }
        assertThrows(IllegalArgumentException::class.java) { ViewfinderAspectFit.fitCenter(Float.POSITIVE_INFINITY, 100f, 0.75f) }
    }
}
