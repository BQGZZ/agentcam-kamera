package fam.agentcam.kamera.core.color

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HighlightReconstructionGoldenTest {

    private fun loadRoot(): JsonObject {
        val stream = javaClass.classLoader.getResourceAsStream("golden/highlight_reconstruction_v1.json")
        assertNotNull("Missing classpath resource golden/highlight_reconstruction_v1.json", stream)
        val raw = stream!!.bufferedReader(Charsets.UTF_8).use { it.readText() }
        assertTrue("Golden JSON must not contain NaN or Infinity literals", !raw.contains("NaN") && !raw.contains("Infinity"))
        return JsonParser.parseString(raw).asJsonObject
    }

    private fun toFloatArray(arr: JsonArray): FloatArray =
        FloatArray(arr.size()) { i -> arr.get(i).asFloat }

    @Test
    fun goldenVectorsMatchReferenceWithinToleranceAndDoNotMutateInput() {
        val root = loadRoot()
        assertEquals(1, root.get("schemaVersion").asInt)

        val cfgNode = root.getAsJsonObject("defaultConfig")
        val defaultCfg = HighlightReconstruction.Config()
        assertEquals(defaultCfg.searchRadius, cfgNode.get("searchRadius").asInt)
        assertEquals(defaultCfg.minSamples, cfgNode.get("minSamples").asInt)
        assertEquals(defaultCfg.maxRecoveryGain, cfgNode.get("maxRecoveryGain").asFloat, 0f)
        assertEquals(defaultCfg.neutralBlendStart, cfgNode.get("neutralBlendStart").asFloat, 0f)
        assertEquals(defaultCfg.neutralBlendFull, cfgNode.get("neutralBlendFull").asFloat, 0f)
        assertEquals(defaultCfg.ratioEpsilon, cfgNode.get("ratioEpsilon").asFloat, 0f)

        val cases = root.getAsJsonArray("cases")
        assertTrue("Expected at least 5 golden cases", cases.size() >= 5)
        val names = mutableSetOf<String>()
        val report = StringBuilder()

        for (i in 0 until cases.size()) {
            val c: JsonObject = cases.get(i).asJsonObject
            val name = c.get("name").asString
            names.add(name)
            val width = c.get("width").asInt
            val height = c.get("height").asInt
            val clipWhite = toFloatArray(c.getAsJsonArray("clipWhite"))
            val input = toFloatArray(c.getAsJsonArray("inputRgb"))
            val expected = toFloatArray(c.getAsJsonArray("expectedRgb"))
            val tolerance = c.get("maxAbsTolerance").asFloat

            assertEquals(3, clipWhite.size)
            assertEquals(width * height * 3, input.size)
            assertEquals(input.size, expected.size)
            input.forEach { assertTrue("$name input non-finite: $it", it.isFinite()) }
            expected.forEach { assertTrue("$name expected non-finite: $it", it.isFinite()) }

            val inputCopy = input.copyOf()
            val actual = HighlightReconstruction.reconstruct(input, width, height, clipWhite)
            assertArrayEquals("$name input was mutated", inputCopy, input, 0f)
            assertEquals(input.size, actual.size)

            var maxAbsDiff = 0f
            for (k in actual.indices) {
                val d = kotlin.math.abs(actual[k] - expected[k])
                if (d > maxAbsDiff) maxAbsDiff = d
                assertTrue("$name[$k] diff=$d exceeds tolerance=$tolerance", d <= tolerance)
            }
            report.append("$name: maxAbsDiff=$maxAbsDiff, tolerance=$tolerance\n")
        }

        // Required 5 scenarios from Issue #12 must all be present
        val required = listOf(
            "unclipped_identity",
            "single_channel_sky_clip",
            "dual_channel_neon_clip",
            "triple_channel_overexposed",
            "edge_and_corner_clip",
        )
        for (r in required) assertTrue("Missing required scenario $r in $names", names.contains(r))

        // Guard against degenerate all-identity vectors: active scenarios must actually alter input samples
        val mustChange = setOf("single_channel_sky_clip", "dual_channel_neon_clip", "edge_and_corner_clip", "recovery_gain_cap")
        for (i in 0 until cases.size()) {
            val c = cases.get(i).asJsonObject
            val n = c.get("name").asString
            val input = toFloatArray(c.getAsJsonArray("inputRgb"))
            val expected = toFloatArray(c.getAsJsonArray("expectedRgb"))
            val changedCount = (0 until input.size).count { kotlin.math.abs(input[it] - expected[it]) > 1e-5f }
            if (n in mustChange) {
                assertTrue("$n should modify some samples, but was pure identity", changedCount > 0)
            }
        }
        println("HighlightReconstructionGoldenTest report:\n$report")
    }

    @Test
    fun unclippedIdentityIsBitExactAndFinite() {
        val root = loadRoot()
        val cases = root.getAsJsonArray("cases")
        for (i in 0 until cases.size()) {
            val c = cases.get(i).asJsonObject
            if (c.get("name").asString == "unclipped_identity") {
                val input = toFloatArray(c.getAsJsonArray("inputRgb"))
                val expected = toFloatArray(c.getAsJsonArray("expectedRgb"))
                val out = HighlightReconstruction.reconstruct(
                    input,
                    c.get("width").asInt,
                    c.get("height").asInt,
                    toFloatArray(c.getAsJsonArray("clipWhite")),
                )
                assertArrayEquals(expected, out, 0f)
                assertArrayEquals(input, out, 0f)
                return
            }
        }
        throw AssertionError("unclipped_identity case not found")
    }
}
