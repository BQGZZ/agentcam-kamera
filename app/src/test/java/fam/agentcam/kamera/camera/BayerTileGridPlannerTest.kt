package fam.agentcam.kamera.camera

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class BayerTileGridPlannerTest {

    private fun assertGridInvariants(level: BayerTileGridPlanner.PyramidLevelPlan) {
        assertEquals(level.cols, level.originsX.size)
        assertEquals(level.rows, level.originsY.size)
        assertEquals(level.cols * level.rows, level.totalTiles())
        assertTrue(level.tileWidth >= 1 && level.tileHeight >= 1)

        // Alignment plane origins stay in bounds and full tile footprint reaches plane edge
        assertEquals(0, level.originsX.first())
        assertEquals(0, level.originsY.first())
        assertEquals(level.planeWidth, level.originsX.last() + level.tileWidth)
        assertEquals(level.planeHeight, level.originsY.last() + level.tileHeight)

        // Adjacent origins never leave gaps larger than tile width/height
        for (i in 1 until level.originsX.size) {
            assertTrue(level.originsX[i] - level.originsX[i - 1] <= level.tileWidth)
            assertTrue(level.originsX[i] > level.originsX[i - 1])
        }
        for (i in 1 until level.originsY.size) {
            assertTrue(level.originsY[i] - level.originsY[i - 1] <= level.tileHeight)
        }

        // Every tile in Bayer space aligns to even CFA 2x2 boundaries and never exceeds valid CFA area
        for (row in 0 until level.rows) {
            for (col in 0 until level.cols) {
                val r = level.tileRectBayer(col, row)
                assertEquals(0, r[0] % 2)
                assertEquals(0, r[1] % 2)
                assertTrue(r[0] >= 0 && r[1] >= 0)
                assertTrue(r[2] > 0 && r[3] > 0)
                assertTrue(r[0] + r[2] <= level.validBayerWidth)
                assertTrue(r[1] + r[3] <= level.validBayerHeight)
                assertEquals(level.originsX[col] * level.downsampleFromBayer, r[0])
                assertEquals(level.tileWidth * level.downsampleFromBayer, r[2])
            }
        }
    }

    @Test
    fun typical12MpAnd50MpPlansHaveExpectedPyramidDimensions() {
        val plan12 = BayerTileGridPlanner.planPyramid(4096, 3072, tileSize = 32, stride = 16, requestedLevels = 4)
        assertEquals(4, plan12.size)
        assertEquals(2048, plan12[0].planeWidth)
        assertEquals(1536, plan12[0].planeHeight)
        assertEquals(1024, plan12[1].planeWidth)
        assertEquals(2, plan12[0].downsampleFromBayer)
        assertEquals(4, plan12[1].downsampleFromBayer)
        assertEquals(16, plan12[3].downsampleFromBayer)
        assertEquals(0, plan12[0].croppedRightBayerPx)
        plan12.forEach(::assertGridInvariants)

        val plan50 = BayerTileGridPlanner.planPyramid(8192, 6144, tileSize = 16, stride = 8, requestedLevels = 4)
        assertEquals(4096, plan50[0].planeWidth)
        assertEquals(3072, plan50[0].planeHeight)
        assertEquals(8192, plan50[0].validBayerWidth)
        assertEquals(511, plan50[0].cols) // (4096 - 16) / 8 + 1 = 511
        assertEquals(383, plan50[0].rows) // (3072 - 16) / 8 + 1 = 383
        plan50.forEach(::assertGridInvariants)
    }

    @Test
    fun oddBayerDimensionsCropOnlyTrailingHalfCfaAndKeepEvenPhase() {
        val plan = BayerTileGridPlanner.planPyramid(4095, 3073, tileSize = 32, stride = 16, requestedLevels = 5)
        assertTrue(plan.isNotEmpty())
        for (l in plan) {
            assertEquals(4094, l.validBayerWidth)
            assertEquals(3072, l.validBayerHeight)
            assertEquals(1, l.croppedRightBayerPx)
            assertEquals(1, l.croppedBottomBayerPx)
            assertGridInvariants(l)
        }
        assertEquals(2047, plan[0].planeWidth)
        assertEquals(1536, plan[0].planeHeight)
    }

    @Test
    fun smallBayerPlanesTerminatePyramidCleanlyAndCoverWholePlane() {
        // 3x5 Bayer -> base 2x2 downsample plane is 1x2 -> level 1 would be 0x1, so pyramid stops at L0
        val levels = BayerTileGridPlanner.planPyramid(3, 5, tileSize = 32, stride = 16, requestedLevels = 4)
        assertEquals(1, levels.size)
        val l0 = levels[0]
        assertEquals(1, l0.planeWidth)
        assertEquals(2, l0.planeHeight)
        assertEquals(1, l0.tileWidth)
        assertEquals(2, l0.tileHeight)
        assertEquals(1, l0.cols)
        assertEquals(1, l0.rows)
        assertGridInvariants(l0)

        // Exact odd single quad 2x2 Bayer -> 1x1 alignment plane
        val tiny = BayerTileGridPlanner.planPyramid(2, 2, tileSize = 16, stride = 8, requestedLevels = 3)
        assertEquals(1, tiny.size)
        assertEquals(1, tiny[0].planeWidth)
        assertEquals(1, tiny[0].planeHeight)
        assertEquals(1, tiny[0].cols)
        assertGridInvariants(tiny[0])
    }

    @Test
    fun plannerWorksWithConfigOverlapStrideForTile16And32() {
        val cfg32 = HdrPlusLiteConfig(tileSize = 32, overlapFraction = 0.5f)
        val levels = BayerTileGridPlanner.planPyramid(8190, 6144, cfg32.tileSize, cfg32.overlapStride(), cfg32.pyramidLevels)
        assertEquals(cfg32.pyramidLevels, levels.size)
        levels.forEach {
            assertEquals(16, it.stride)
            assertGridInvariants(it)
        }

        val cfg16 = HdrPlusLiteConfig.snapTile16()
        val levels16 = BayerTileGridPlanner.planPyramid(8192, 6144, cfg16.tileSize, cfg16.overlapStride(), cfg16.pyramidLevels)
        levels16.forEach {
            assertEquals(8, it.stride)
            assertEquals(16, it.tileWidth)
            assertGridInvariants(it)
        }
    }

    @Test
    fun deterministicAndInvalidInputsRejected() {
        val a = BayerTileGridPlanner.planPyramid(4095, 3071, 32, 16, 4)
        val b = BayerTileGridPlanner.planPyramid(4095, 3071, 32, 16, 4)
        assertEquals(a, b)

        assertThrows(IllegalArgumentException::class.java) { BayerTileGridPlanner.planPyramid(1, 10) }
        assertThrows(IllegalArgumentException::class.java) { BayerTileGridPlanner.planPyramid(10, 1) }
        assertThrows(IllegalArgumentException::class.java) { BayerTileGridPlanner.planPyramid(100, 100, tileSize = 32, stride = 40) }
        assertThrows(IllegalArgumentException::class.java) { BayerTileGridPlanner.planPyramid(100, 100, tileSize = 32, stride = 0) }
        assertThrows(IllegalArgumentException::class.java) { BayerTileGridPlanner.planPyramid(100, 100, requestedLevels = 0) }
        assertThrows(IllegalArgumentException::class.java) { BayerTileGridPlanner.axisOrigins(10, 4, 5) }
    }
}
