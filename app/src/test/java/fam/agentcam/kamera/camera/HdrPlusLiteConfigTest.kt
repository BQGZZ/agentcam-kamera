package fam.agentcam.kamera.camera

import com.google.gson.Gson
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class HdrPlusLiteConfigTest {

    @Test
    fun defaultSnapProfileMatchesIssueSpec() {
        val cfg = HdrPlusLiteConfig()
        assertEquals(4, cfg.minFrameCount)
        assertEquals(6, cfg.maxFrameCount)
        assertTrue(cfg.defaultFrameCount in 4..6)
        assertEquals(2, cfg.bayerDownsampleFactor)
        assertTrue(cfg.pyramidLevels >= 1)
        assertEquals(32, cfg.tileSize)
        assertEquals(0.5f, cfg.overlapFraction, 1e-6f)
        assertEquals(16, cfg.overlapStride())
        assertTrue(cfg.useHanningWindow)
        assertTrue(cfg.wienerNoiseCoefficient > 0f)

        val t16 = HdrPlusLiteConfig.snapTile16()
        assertEquals(16, t16.tileSize)
        assertEquals(8, t16.overlapStride())
    }

    @Test
    fun periodicHanningWindowHasExactHalfOverlapPartitionOfUnity() {
        val size = 32
        val stride = size / 2
        val w = HdrPlusLiteConfig.window1D(size, useHanning = true)
        // Two overlapping windows separated by 16 samples overlap on indices [16, 32)
        for (i in stride until size) {
            val sum = w[i] + w[i - stride]
            assertEquals(1.0f, sum, 1e-5f)
        }
        // Symmetry and endpoints
        assertEquals(0f, w[0], 1e-6f)
        for (i in 0 until size) {
            assertEquals(w[i], w[(size - i) % size], 1e-5f)
            assertTrue(w[i] in 0f..1f)
        }
        assertEquals(1f, HdrPlusLiteConfig.window1D(1)[0], 0f)
    }

    @Test
    fun cosineWindowIsSymmetricPositiveAndCenterPeaked() {
        val size = 16
        val w = HdrPlusLiteConfig.window1D(size, useHanning = false)
        assertEquals(w[1], w[size - 2], 1e-6f)
        for (i in 0 until size) {
            assertEquals(w[i], w[size - 1 - i], 1e-5f)
            assertTrue(w[i] > 0f && w[i] <= 1.0f)
        }
        val centerMax = w.max()
        assertTrue(centerMax > 0.95f)
        val w2 = HdrPlusLiteConfig.window2DWeight(8, 8, size, useHanning = false)
        assertEquals(centerMax * centerMax, w2, 1e-6f)
    }

    @Test
    fun thermalMappingTableDegradesMonotonicallyWithThermalStatus() {
        val cfg = HdrPlusLiteConfig()
        assertEquals(4, cfg.tierForThermalStatus(0).frameCount) // NONE
        assertEquals(4, cfg.tierForThermalStatus(1).frameCount) // LIGHT
        assertTrue(cfg.multiFrameEnabledForStatus(1))

        assertEquals(3, cfg.tierForThermalStatus(2).frameCount) // MODERATE
        assertEquals(2, cfg.tierForThermalStatus(3).frameCount) // SEVERE
        assertEquals(2, cfg.tierForThermalStatus(3).pyramidLevels)
        assertTrue(cfg.multiFrameEnabledForStatus(3))

        for (status in 4..8) {
            val tier = cfg.tierForThermalStatus(status) // CRITICAL..SHUTDOWN and unknown higher
            assertEquals(1, tier.frameCount)
            assertEquals(1, tier.pyramidLevels)
            assertFalse(cfg.multiFrameEnabledForStatus(status))
        }

        var prevFrames = Int.MAX_VALUE
        var prevLevels = Int.MAX_VALUE
        for (s in 0..6) {
            val t = cfg.tierForThermalStatus(s)
            assertTrue(t.frameCount <= prevFrames)
            assertTrue(t.pyramidLevels <= prevLevels)
            prevFrames = t.frameCount
            prevLevels = t.pyramidLevels
        }
        assertThrows(IllegalArgumentException::class.java) { cfg.tierForThermalStatus(-1) }
    }

    @Test
    fun gsonSerializationRoundTripPreservesAllFields() {
        val gson = Gson()
        val original = HdrPlusLiteConfig(tileSize = 16, useHanningWindow = false, wienerNoiseCoefficient = 1.5f)
        val json = gson.toJson(original)
        assertTrue(json.contains("\"tileSize\":16"))
        assertTrue(json.contains("\"wienerNoiseCoefficient\":1.5"))
        val restored = gson.fromJson(json, HdrPlusLiteConfig::class.java)
        assertEquals(original, restored)
        assertEquals(original.thermalTiers, restored.thermalTiers)
    }

    @Test
    fun invalidConfigsAreRejected() {
        assertThrows(IllegalArgumentException::class.java) { HdrPlusLiteConfig(minFrameCount = 5, maxFrameCount = 4) }
        assertThrows(IllegalArgumentException::class.java) { HdrPlusLiteConfig(defaultFrameCount = 2) }
        assertThrows(IllegalArgumentException::class.java) { HdrPlusLiteConfig(bayerDownsampleFactor = 3) }
        assertThrows(IllegalArgumentException::class.java) { HdrPlusLiteConfig(tileSize = 24) }
        assertThrows(IllegalArgumentException::class.java) { HdrPlusLiteConfig(overlapFraction = 1.0f) }
        assertThrows(IllegalArgumentException::class.java) { HdrPlusLiteConfig(wienerNoiseCoefficient = -1f) }
        assertThrows(IllegalArgumentException::class.java) { HdrPlusLiteConfig(thermalTiers = emptyList()) }
        assertThrows(IllegalArgumentException::class.java) {
            HdrPlusLiteConfig(
                thermalTiers = listOf(
                    HdrPlusLiteConfig.ThermalFrameTier(2, 4, 4),
                    HdrPlusLiteConfig.ThermalFrameTier(0, 2, 2),
                )
            )
        }
        assertFalse(abs(HdrPlusLiteConfig().wienerNoiseCoefficient - 1.0f) > 0.1f)
    }
}
