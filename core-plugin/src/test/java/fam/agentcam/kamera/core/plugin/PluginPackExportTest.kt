package fam.agentcam.kamera.core.plugin

import fam.agentcam.kamera.core.color.ColorRecipe
import fam.agentcam.kamera.core.settings.HardwareProfile
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.util.zip.ZipInputStream

class PluginPackExportTest {

    /** Exact mirror of LutManager.importCustomCube ID rule applied to zip entry file name. */
    private fun simulateImportCustomLutId(zipEntryName: String): String {
        val displayName = zipEntryName.substringAfterLast('/')
        val rawStem = displayName.substringAfterLast('/').substringAfterLast('\\').substringBeforeLast('.')
        val safeStem = rawStem.replace(Regex("[^a-zA-Z0-9_\\-\\u4e00-\\u9fa5]+"), "_")
            .trim('_')
            .ifEmpty { "imported_lut_FALLBACK" }
            .take(48)
        return "custom_$safeStem"
    }

    private fun entryNames(zipBytes: ByteArray): List<String> {
        val out = mutableListOf<String>()
        ZipInputStream(ByteArrayInputStream(zipBytes)).use { zis ->
            var e = zis.nextEntry
            while (e != null) {
                out.add(e.name)
                e = zis.nextEntry
            }
        }
        return out
    }

    @Test
    fun exportThenParseRoundTripsEverything() {
        val r1 = ColorRecipe(id = "recipe_tokyo", name = "东京雨夜", temperature = -0.2f, contrast = 0.25f, baseLutId = "cc")
        val r2 = ColorRecipe(id = "recipe_warm", name = "暖棕人像", tint = 0.1f, saturation = 0.2f, baseLutId = "custom_myfilm")
        val prof = HardwareProfile(id = "c1", labelZh = "C1", subtitleZh = "35mm f2", manualIso = 400, targetUnifiedZoom = 1.0f)
        val cubeBytes = "LUT_3D_SIZE 2\n0 0 0\n1 0 0\n0 1 0\n1 1 0\n0 0 1\n1 0 1\n0 1 1\n1 1 1\n".toByteArray()

        val input = PluginPackExportInput(
            manifest = PluginPackManifest(packId = " street_pack ", title = " 街头精选 ", author = " Tester ", license = "Apache-2.0"),
            recipes = listOf(r1, r2),
            hardwareProfiles = listOf(prof),
            cubeLutsByBaseId = mapOf("custom_myfilm" to cubeBytes),
        )
        val zip = PluginPackParser.exportPluginPackZip(input)
        val parsed = PluginPackParser.parseZipStream(ByteArrayInputStream(zip))

        assertEquals("street_pack", parsed.manifest.packId)
        assertEquals("街头精选", parsed.manifest.title)
        assertEquals("Tester", parsed.manifest.author)
        assertEquals("Apache-2.0", parsed.manifest.license)
        assertEquals(2, parsed.recipes.size)
        assertEquals("recipe_tokyo", parsed.recipes[0].id)
        assertEquals("cc", parsed.recipes[0].baseLutId) // non-embedded built-in stays original ID
        assertEquals(-0.2f, parsed.recipes[0].temperature, 0.0001f)
        assertEquals("custom_myfilm", parsed.recipes[1].baseLutId)
        assertEquals(1, parsed.hardwareProfiles.size)
        assertEquals("c1", parsed.hardwareProfiles[0].id)
        assertEquals(400, parsed.hardwareProfiles[0].manualIso)
        assertEquals(1, parsed.cubeLutFiles.size)
        assertArrayEquals(cubeBytes, parsed.cubeLutFiles.getValue("myfilm.cube"))
    }

    @Test
    fun embeddedLutRebindingMatchesSimulatedLutManagerImportIdExactly() {
        val trickyIds = listOf("custom_my cool film", "cc", "custom_a.b-c", "custom_中文 胶片")
        val recipes = trickyIds.mapIndexed { i, bid ->
            ColorRecipe(id = "recipe_$i", name = "测试$i", contrast = 0.1f, baseLutId = bid)
        }
        val cubes = trickyIds.associateWith { "FAKE_CUBE_FOR_$it".toByteArray() }
        val zip = PluginPackParser.exportPluginPackZip(
            PluginPackExportInput(
                manifest = PluginPackManifest(packId = "bind_test", title = "绑定测试"),
                recipes = recipes,
                cubeLutsByBaseId = cubes,
            )
        )

        val names = entryNames(zip)
        val cubeEntryNames = names.filter { it.endsWith(".cube") }
        assertEquals(trickyIds.size, cubeEntryNames.size)

        // Simulate importPluginPackZip: every embedded cube goes through importCustomCube -> set of produced LUT IDs
        val producedLutIds = cubeEntryNames.map { simulateImportCustomLutId(it) }.toSet()
        val parsed = PluginPackParser.parseZipStream(ByteArrayInputStream(zip))
        assertEquals(recipes.size, parsed.recipes.size)

        for (r in parsed.recipes) {
            assertNotNull(r.baseLutId)
            assertTrue("Rebound baseLutId ${r.baseLutId} must be produced by importCustomCube", r.baseLutId in producedLutIds)
        }
        // Each recipe maps to a distinct embedded LUT (no collisions)
        assertEquals(trickyIds.size, parsed.recipes.map { it.baseLutId }.toSet().size)
    }

    @Test
    fun nonEmbeddedBuiltInKeepsIdAndPreservesCallerOrderForFirstSelection() {
        val recipes = listOf(
            ColorRecipe(id = "recipe_zzz", name = "第一个", baseLutId = "nc"),
            ColorRecipe(id = "recipe_aaa", name = "第二个", baseLutId = null),
        )
        val zip = PluginPackParser.exportPluginPackZip(
            PluginPackExportInput(manifest = PluginPackManifest(packId = "order"), recipes = recipes)
        )
        assertTrue(entryNames(zip).none { it.endsWith(".cube") })
        val parsed = PluginPackParser.parseZipStream(ByteArrayInputStream(zip))
        assertEquals("recipe_zzz", parsed.recipes.first().id)
        assertEquals("nc", parsed.recipes.first().baseLutId)
        assertNull(parsed.recipes[1].baseLutId)
    }

    @Test
    fun stemIsFixedPointUnderLutManagerRuleAndCollisionsFailFast() {
        val edge = "custom_ " + "长".repeat(30) + "___tail_"
        val stem1 = PluginPackParser.canonicalLutCubeStem(edge)
        val simulatedSecondImportStem = simulateImportCustomLutId("luts/$stem1.cube").removePrefix("custom_")
        assertEquals(stem1, simulatedSecondImportStem)

        try {
            PluginPackParser.exportPluginPackZip(
                PluginPackExportInput(
                    manifest = PluginPackManifest(packId = "x"),
                    recipes = emptyList(),
                    cubeLutsByBaseId = linkedMapOf(
                        "custom_a b" to "A".toByteArray(),
                        "custom_a_b" to "B".toByteArray(),
                    ),
                )
            )
            throw AssertionError("Expected IllegalArgumentException for colliding stems")
        } catch (expected: IllegalArgumentException) {
            assertTrue(expected.message!!.contains("collision"))
        }
    }

    @Test
    fun deterministicBytesAndSizeGuards() {
        val input = PluginPackExportInput(
            manifest = PluginPackManifest(packId = "det", title = "确定性"),
            recipes = listOf(ColorRecipe(id = "recipe_a", name = "A", contrast = 0.1f)),
        )
        assertArrayEquals(PluginPackParser.exportPluginPackZip(input), PluginPackParser.exportPluginPackZip(input))

        // Entry size bomb rejected at export (>8 MB single cube)
        try {
            PluginPackParser.exportPluginPackZip(
                PluginPackExportInput(
                    manifest = PluginPackManifest(packId = "big"),
                    recipes = emptyList(),
                    cubeLutsByBaseId = mapOf("custom_big" to ByteArray(8 * 1024 * 1024 + 1)),
                )
            )
            throw AssertionError("Expected size limit failure")
        } catch (expected: IllegalArgumentException) {
            assertTrue(expected.message!!.contains("max entry size"))
        }

        // Blank recipe id rejected
        try {
            PluginPackParser.exportPluginPackZip(
                PluginPackExportInput(manifest = PluginPackManifest(), recipes = listOf(ColorRecipe(id = " ", name = "x")))
            )
            throw AssertionError("Expected blank id rejection")
        } catch (expected: IllegalArgumentException) {
            assertTrue(expected.message!!.contains("id"))
        }
        assertFalse(PluginPackParser.isSafeZipEntryName("../bad.cube"))
    }

    @Test
    fun baseLutIdWhitespaceIsNormalizedForRebindingAndNonEmbeddedLuts() {
        val cubeBytes = "LUT_3D_SIZE 2\n".toByteArray()
        val zip = PluginPackParser.exportPluginPackZip(
            PluginPackExportInput(
                manifest = PluginPackManifest(packId = "trim_test"),
                recipes = listOf(
                    ColorRecipe(id = "recipe_ws_embed", name = "空白内嵌", baseLutId = "  custom_myfilm  "),
                    ColorRecipe(id = "recipe_ws_builtin", name = "空白内置", baseLutId = "  cc  "),
                ),
                cubeLutsByBaseId = mapOf("  custom_myfilm  " to cubeBytes),
            )
        )
        val parsed = PluginPackParser.parseZipStream(ByteArrayInputStream(zip))
        assertEquals("custom_myfilm", parsed.recipes[0].baseLutId)
        assertEquals("cc", parsed.recipes[1].baseLutId)
        assertEquals(1, parsed.cubeLutFiles.size)
        assertArrayEquals(cubeBytes, parsed.cubeLutFiles.getValue("myfilm.cube"))
        assertTrue(parsed.recipes[0].baseLutId!! in parsed.cubeLutFiles.keys.map { simulateImportCustomLutId("luts/$it") })
    }

    @Test
    fun exportEnforcesParserEntryCountLimit() {
        // 127 recipes + manifest.json = 128 entries (parser maximum, accepted)
        val recipes127 = (1..127).map { ColorRecipe(id = "recipe_$it", name = "风格$it") }
        val okZip = PluginPackParser.exportPluginPackZip(
            PluginPackExportInput(manifest = PluginPackManifest(packId = "cap128"), recipes = recipes127)
        )
        assertEquals(128, entryNames(okZip).size)
        assertEquals(127, PluginPackParser.parseZipStream(ByteArrayInputStream(okZip)).recipes.size)

        // 128 recipes + manifest.json = 129 entries -> rejected at export before writing
        val recipes128 = (1..128).map { ColorRecipe(id = "recipe_$it", name = "风格$it") }
        try {
            PluginPackParser.exportPluginPackZip(
                PluginPackExportInput(manifest = PluginPackManifest(packId = "cap129"), recipes = recipes128)
            )
            throw AssertionError("Expected entry count ceiling failure")
        } catch (expected: IllegalArgumentException) {
            assertTrue(expected.message!!.contains("entry count"))
        }
    }
}
