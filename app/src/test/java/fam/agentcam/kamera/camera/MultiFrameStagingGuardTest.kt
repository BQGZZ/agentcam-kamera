package fam.agentcam.kamera.camera

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MultiFrameStagingGuardTest {

    @Test
    fun singleFrameDualCaptureUsesCanonicalStemFilenames() {
        val guard = MultiFrameStagingGuard("KAMERA_20261228_001")

        val jpg = guard.nextJpgSlot()
        val dng = guard.nextDngSlot()

        assertTrue(jpg.isPrimary)
        assertEquals(0, jpg.frameIndexForFormat)
        assertEquals("KAMERA_20261228_001.jpg", jpg.fileName)

        assertTrue(dng.isPrimary)
        assertEquals(0, dng.frameIndexForFormat)
        assertEquals("KAMERA_20261228_001.dng", dng.fileName)

        assertEquals(0, guard.extraBurstFrameCount())
    }

    @Test
    fun multiFrameBurstAllocatesDistinctNonOverwritingNames() {
        val guard = MultiFrameStagingGuard("KAMERA_20261228_002")

        val dng0 = guard.nextDngSlot()
        val dng1 = guard.nextDngSlot()
        val dng2 = guard.nextDngSlot()
        val jpg0 = guard.nextJpgSlot()
        val jpg1 = guard.nextJpgSlot()

        assertTrue(dng0.isPrimary)
        assertEquals("KAMERA_20261228_002.dng", dng0.fileName)

        assertFalse(dng1.isPrimary)
        assertEquals(1, dng1.frameIndexForFormat)
        assertEquals("KAMERA_20261228_002_f01.dng", dng1.fileName)

        assertFalse(dng2.isPrimary)
        assertEquals(2, dng2.frameIndexForFormat)
        assertEquals("KAMERA_20261228_002_f02.dng", dng2.fileName)

        assertTrue(jpg0.isPrimary)
        assertEquals("KAMERA_20261228_002.jpg", jpg0.fileName)

        assertFalse(jpg1.isPrimary)
        assertEquals(1, jpg1.frameIndexForFormat)
        assertEquals("KAMERA_20261228_002_f01.jpg", jpg1.fileName)

        assertEquals(3, guard.extraBurstFrameCount())
    }
}
