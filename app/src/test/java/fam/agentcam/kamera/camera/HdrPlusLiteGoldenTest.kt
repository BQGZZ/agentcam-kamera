package fam.agentcam.kamera.camera

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HdrPlusLiteGoldenTest {

    private fun loadRoot(): JsonObject {
        val stream = javaClass.classLoader.getResourceAsStream("golden/hdr_plus_lite_v1.json")
        assertNotNull("Missing classpath resource golden/hdr_plus_lite_v1.json", stream)
        val raw = stream!!.bufferedReader(Charsets.UTF_8).use { it.readText() }
        assertTrue("Golden JSON must not contain NaN or Infinity literals", !raw.contains("NaN") && !raw.contains("Infinity"))
        return JsonParser.parseString(raw).asJsonObject
    }

    private fun toFloatArray(arr: JsonArray): FloatArray = FloatArray(arr.size()) { i -> arr.get(i).asFloat }
    private fun toIntArray(arr: JsonArray): IntArray = IntArray(arr.size()) { i -> arr.get(i).asInt }

    @Test
    fun pyramidPlansMatchPlannerAndRespectBayerPhaseContract() {
        val root = loadRoot()
        assertEquals(1, root.get("schemaVersion").asInt)
        val plans = root.getAsJsonArray("pyramidPlans")
        assertTrue(plans.size() >= 6) // 3 sizes x 2 tile configs

        val names = mutableSetOf<String>()
        for (i in 0 until plans.size()) {
            val p = plans.get(i).asJsonObject
            val name = p.get("name").asString
            names.add(name)
            val w = p.get("bayerWidth").asInt
            val h = p.get("bayerHeight").asInt
            val tileSize = p.get("tileSize").asInt
            val stride = p.get("stride").asInt
            val requested = p.get("requestedLevels").asInt

            val actualLevels = BayerTileGridPlanner.planPyramid(w, h, tileSize, stride, requested)
            assertEquals(p.get("levelCount").asInt, actualLevels.size)
            assertTrue(actualLevels.isNotEmpty())

            val lvArr = p.getAsJsonArray("levels")
            assertEquals(actualLevels.size, lvArr.size())

            for (li in actualLevels.indices) {
                val actual = actualLevels[li]
                val lv = lvArr.get(li).asJsonObject
                assertEquals(name, actual.level, lv.get("level").asInt)
                assertEquals(actual.downsampleFromBayer, lv.get("downsampleFromBayer").asInt)
                assertEquals(actual.planeWidth, lv.get("planeWidth").asInt)
                assertEquals(actual.planeHeight, lv.get("planeHeight").asInt)
                assertEquals(actual.tileWidth, lv.get("tileWidth").asInt)
                assertEquals(actual.tileHeight, lv.get("tileHeight").asInt)
                assertEquals(actual.stride, lv.get("stride").asInt)
                assertEquals(actual.cols, lv.get("cols").asInt)
                assertEquals(actual.rows, lv.get("rows").asInt)
                assertEquals(actual.totalTiles(), lv.get("totalTiles").asInt)

                assertEquals(p.get("validBayerWidth").asInt, actual.validBayerWidth)
                assertEquals(p.get("validBayerHeight").asInt, actual.validBayerHeight)
                assertEquals(p.get("croppedRightBayerPx").asInt, actual.croppedRightBayerPx)
                assertEquals(p.get("croppedBottomBayerPx").asInt, actual.croppedBottomBayerPx)

                val sampled = lv.getAsJsonArray("sampledTiles")
                assertTrue(sampled.size() >= 4)
                // First sampled tile must be origin (0,0), last sampled must reach bottom-right last tile
                val firstS = sampled.get(0).asJsonObject
                assertEquals(0, firstS.get("col").asInt)
                assertEquals(0, firstS.get("row").asInt)
                val lastS = sampled.get(sampled.size() - 1).asJsonObject
                assertEquals(actual.cols - 1, lastS.get("col").asInt)
                assertEquals(actual.rows - 1, lastS.get("row").asInt)

                for (s in sampled) {
                    val so = s.asJsonObject
                    val col = so.get("col").asInt
                    val row = so.get("row").asInt
                    val ox = actual.originBayerX(col)
                    val oy = actual.originBayerY(row)
                    assertEquals(ox, so.get("originBayerX").asInt)
                    assertEquals(oy, so.get("originBayerY").asInt)
                    assertEquals(0, ox % 2)
                    assertEquals(0, oy % 2)
                    assertArrayEquals(actual.tileRectBayer(col, row), toIntArray(so.getAsJsonArray("tileRectBayer")))
                    val rect = toIntArray(so.getAsJsonArray("tileRectBayer"))
                    assertTrue(rect[0] + rect[2] <= actual.validBayerWidth)
                    assertTrue(rect[1] + rect[3] <= actual.validBayerHeight)
                }
            }
        }
        val requiredNames = listOf(
            "12mp_4096x3072_tile32_default", "12mp_4096x3072_tile16_snap",
            "50mp_8192x6144_tile32_default", "50mp_8192x6144_tile16_snap",
            "odd_4001x3001_tile32_default", "odd_4001x3001_tile16_snap",
        )
        for (rn in requiredNames) assertTrue("Missing pyramid plan $rn", names.contains(rn))
        assertEquals(4000, p0ValidX(plans, "odd_4001x3001_tile32_default"))
    }

    private fun p0ValidX(plans: JsonArray, target: String): Int {
        for (i in 0 until plans.size()) {
            val p = plans.get(i).asJsonObject
            if (p.get("name").asString == target) return p.get("validBayerWidth").asInt
        }
        throw AssertionError("plan $target not found")
    }

    @Test
    fun wienerCasesDistinguishShrinkageFromBlendWeights() {
        val root = loadRoot()
        val cases = root.getAsJsonArray("wienerCases")
        assertEquals(16, cases.size())
        var sawZeroZero = false
        var sawZeroCZeroD = false
        for (i in 0 until cases.size()) {
            val c = cases.get(i).asJsonObject
            val d2 = c.get("dSquared").asFloat
            val s2 = c.get("sigmaSquared").asFloat
            val coef = c.get("c").asFloat
            val tol = c.get("maxAbsTolerance").asFloat
            assertTrue(d2.isFinite() && s2.isFinite() && coef.isFinite())

            val a = WienerMergeReference.shrinkageWeight(d2, s2, coef)
            val wAlt = WienerMergeReference.alternativeMergeWeight(d2, s2, coef)
            val wRef = WienerMergeReference.referenceMergeWeight(d2, s2, coef)
            assertEquals(c.get("expectedShrinkageA").asFloat, a, tol)
            assertEquals(c.get("expectedAltWeight").asFloat, wAlt, tol)
            assertEquals(c.get("expectedRefWeight").asFloat, wRef, tol)
            assertEquals(1f, wAlt + wRef, 1e-5f)
            if (d2 == 0f && s2 == 0f && coef == 1f) {
                sawZeroZero = true
                assertEquals(0f, a, 0f)
            }
            if (d2 == 0f && coef == 0f && s2 > 0f) {
                sawZeroCZeroD = true
                assertEquals(0f, a, 0f)
                assertEquals(1f, wAlt, 0f)
            }
        }
        assertTrue(sawZeroZero && sawZeroCZeroD)
    }

    @Test
    fun blockMergeCasesMatchWithinTolerance() {
        val root = loadRoot()
        val cases = root.getAsJsonArray("blockMergeCases")
        assertTrue(cases.size() >= 2)
        for (i in 0 until cases.size()) {
            val c = cases.get(i).asJsonObject
            val name = c.get("name").asString
            val ref = toFloatArray(c.getAsJsonArray("referenceBlock"))
            val alt = toFloatArray(c.getAsJsonArray("alternativeBlock"))
            val refCopy = ref.copyOf()
            val altCopy = alt.copyOf()
            val sigma2 = c.get("sigmaSquared").asFloat
            val coef = c.get("c").asFloat
            val tol = c.get("maxAbsTolerance").asFloat
            assertEquals(16, ref.size)
            assertEquals(16, alt.size)
            assertEquals(1e-5f, tol, 0f)
            val expected = toFloatArray(c.getAsJsonArray("expectedMerged"))
            val dsNode = c.get("diffSquared")
            val actual = if (dsNode != null && !dsNode.isJsonNull) {
                WienerMergeReference.mergeBlocks(ref, alt, sigma2, coef, toFloatArray(dsNode.asJsonArray))
            } else {
                WienerMergeReference.mergeBlocks(ref, alt, sigma2, coef)
            }
            var maxDiff = 0f
            for (k in actual.indices) {
                maxDiff = maxOf(maxDiff, kotlin.math.abs(actual[k] - expected[k]))
            }
            assertTrue("$name maxDiff=$maxDiff exceeds tol=$tol", maxDiff <= tol)
            assertArrayEquals(refCopy, ref, 0f)
            assertArrayEquals(altCopy, alt, 0f)
        }
    }

    @Test
    fun thermalTiersMatchDefaultConfigTableAndCriticalFallback() {
        val root = loadRoot()
        val tiers = root.getAsJsonArray("thermalTiers")
        assertEquals(7, tiers.size())
        val cfg = HdrPlusLiteConfig()
        assertEquals(32, cfg.tileSize)
        for (i in 0 until tiers.size()) {
            val t = tiers.get(i).asJsonObject
            val status = t.get("thermalStatus").asInt
            assertEquals(i, status)
            val tier = cfg.tierForThermalStatus(status)
            assertEquals(t.get("frameCount").asInt, tier.frameCount)
            assertEquals(t.get("pyramidLevels").asInt, tier.pyramidLevels)
            assertEquals(t.get("multiFrameEnabled").asBoolean, cfg.multiFrameEnabledForStatus(status))
            if (status >= 4) {
                assertEquals(1, tier.frameCount)
                assertFalse(cfg.multiFrameEnabledForStatus(status))
            }
        }
    }
}
