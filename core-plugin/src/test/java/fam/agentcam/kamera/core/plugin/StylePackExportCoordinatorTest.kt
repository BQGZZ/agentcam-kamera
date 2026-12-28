// SPDX-FileCopyrightText: 2026 AgentKamera Contributors
// SPDX-License-Identifier: Apache-2.0

package fam.agentcam.kamera.core.plugin

import fam.agentcam.kamera.core.color.ColorRecipe
import fam.agentcam.kamera.core.plugin.StylePackExportCoordinator.StylePackExportResult
import fam.agentcam.kamera.core.settings.HardwareProfile
import java.io.ByteArrayInputStream
import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StylePackExportCoordinatorTest {

    private val cubeBytes = "LUT_3D_SIZE 2\n".toByteArray(Charsets.UTF_8)

    @Test
    fun embedsOnlyReferencedCustomCubesAndNeverBuiltInLuts() {
        val recipes = listOf(
            ColorRecipe(id = "recipe_builtin", name = "内置基底", baseLutId = "cc"),
            ColorRecipe(id = "recipe_custom", name = "自定义基底", baseLutId = "custom_film_a"),
            ColorRecipe(id = "recipe_missing", name = "缺失基底", baseLutId = "custom_missing"),
            ColorRecipe(id = "recipe_none", name = "无基底", baseLutId = null),
        )
        val map = mapOf(
            "custom_film_a" to cubeBytes,
            "custom_unreferenced" to "OTHER_LUT".toByteArray(),
            // Even if caller accidentally supplies built-in bytes under key "cc", it must not embed:
            "cc" to "MUST_NOT_EMBED".toByteArray(),
        )
        val res = StylePackExportCoordinator.exportFromLoadedBytes(
            recipes = recipes,
            hardwareProfiles = emptyList(),
            customCubeBytesById = map,
            manifest = PluginPackManifest(packId = "p1", title = "我的风格"),
        )
        assertTrue(res is StylePackExportResult.Success)
        val ok = res as StylePackExportResult.Success
        assertEquals("我的风格.agentcam.zip", ok.suggestedFileName)
        assertEquals(1, ok.summary.embeddedCustomCubeCount)
        assertEquals(listOf("custom_missing"), ok.missingCustomLutIds)
        assertTrue(ok.warnings.any { it.contains("custom_missing") && it.contains("只应用调色参数") })

        val parsed = PluginPackParser.parseZipStream(ByteArrayInputStream(ok.zipBytes))
        assertEquals(setOf("film_a.cube"), parsed.cubeLutFiles.keys)
        val byId = parsed.recipes.associateBy { it.id }
        assertEquals("cc", byId.getValue("recipe_builtin").baseLutId)
        assertEquals("custom_film_a", byId.getValue("recipe_custom").baseLutId)
        assertEquals("custom_missing", byId.getValue("recipe_missing").baseLutId)
        assertEquals(null, byId.getValue("recipe_none").baseLutId)
        assertArrayEquals(cubeBytes, parsed.cubeLutFiles.getValue("film_a.cube"))

        // Opt-in includeUnreferencedCustomCubes includes it too (still never "cc").
        val resAll = StylePackExportCoordinator.exportFromLoadedBytes(
            recipes = recipes,
            hardwareProfiles = emptyList(),
            customCubeBytesById = map,
            manifest = PluginPackManifest(packId = "p_all"),
            includeUnreferencedCustomCubes = true,
        ) as StylePackExportResult.Success
        assertEquals(2, resAll.summary.embeddedCustomCubeCount)
        val parsedAll = PluginPackParser.parseZipStream(ByteArrayInputStream(resAll.zipBytes))
        assertEquals(2, parsedAll.cubeLutFiles.size)
    }

    @Test
    fun directoryLoaderExcludesBuiltInSkipsPlutAndBlocksSymlinkEscape() {
        val root = Files.createTempDirectory("stylepack_test").toFile()
        try {
            val customDir = File(root, "custom_luts").apply { mkdirs() }
            File(customDir, "cc.cube").writeBytes("USER_CC_FILE".toByteArray()) // ID custom_cc, not built-in cc!
            File(customDir, "film_a.cube").writeBytes(cubeBytes)
            File(customDir, "film_p.plut").writeBytes("PLUT_BYTES".toByteArray())
            File(customDir, "empty.cube").writeBytes(ByteArray(0))
            val sub = File(customDir, "nested_dir").apply { mkdirs() }
            File(sub, "hidden.cube").writeBytes("HIDDEN".toByteArray())

            val outsideSecret = File(root, "secret.cube").apply { writeBytes("SECRET_OUTSIDE_DIR".toByteArray()) }
            var symlinkCreated = false
            try {
                Files.createSymbolicLink(File(customDir, "escape.cube").toPath(), outsideSecret.toPath())
                symlinkCreated = true
            } catch (_: Exception) {
                // Filesystem may disallow symlinks; skip symlink-specific assertion in that case.
            }

            val referenced = mutableListOf(
                ColorRecipe(id = "recipe_r1", name = "内置cc", baseLutId = "cc"),
                ColorRecipe(id = "recipe_r2", name = "我的film_a", baseLutId = "custom_film_a"),
                ColorRecipe(id = "recipe_r3", name = "plut", baseLutId = "custom_film_p"),
                ColorRecipe(id = "recipe_r4", name = "嵌套", baseLutId = "custom_hidden"),
                ColorRecipe(id = "recipe_r5", name = "逃逸", baseLutId = "custom_escape"),
            )
            if (symlinkCreated) referenced.add(ColorRecipe(id = "recipe_r6", name = "escape2", baseLutId = "custom_escape"))

            val ins = StylePackExportCoordinator.inspectCustomLutDirectory(customDir, referenced)
            assertFalse("custom_cc" in ins.cubeFilesById.keys)
            assertFalse("custom_hidden" in ins.cubeFilesById.keys)
            assertFalse("custom_escape" in ins.cubeFilesById.keys)
            assertTrue("custom_hidden" in ins.missingCustomLutIds)
            assertTrue("custom_escape" in ins.missingCustomLutIds)
            assertEquals(listOf("custom_film_p"), ins.skippedNonCubeLutIds)
            assertTrue(ins.warnings.any { it.contains(".plut") && it.contains("custom_film_p") })

            val res = StylePackExportCoordinator.exportFromCustomLutDirectory(
                customLutDir = customDir,
                recipes = referenced,
                manifest = PluginPackManifest(packId = "dir_test", title = "目录测试"),
            ) as StylePackExportResult.Success
            assertEquals(listOf("custom_film_p"), res.skippedNonCubeLutIds)
            // Both .plut skip warning AND missing warning survive merge into Success.
            assertTrue(res.warnings.any { it.contains(".plut") && it.contains("custom_film_p") })
            assertTrue(res.warnings.any { it.contains("custom_escape") })

            val parsed = PluginPackParser.parseZipStream(ByteArrayInputStream(res.zipBytes))
            assertEquals(setOf("film_a.cube"), parsed.cubeLutFiles.keys)
            assertArrayEquals(cubeBytes, parsed.cubeLutFiles.values.first())
            // Built-in cc keeps ID "cc" untouched.
            assertEquals("cc", parsed.recipes.first { it.id == "recipe_r1" }.baseLutId)
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun stemCollisionsAreReportedInChineseNamingCulpritsBeforeWritingZip() {
        val res = StylePackExportCoordinator.exportFromLoadedBytes(
            recipes = listOf(
                ColorRecipe(id = "a", name = "A", baseLutId = "custom_a b"),
                ColorRecipe(id = "b", name = "B", baseLutId = "custom_a_b"),
            ),
            hardwareProfiles = emptyList(),
            customCubeBytesById = mapOf("custom_a b" to cubeBytes, "custom_a_b" to cubeBytes),
            manifest = PluginPackManifest(packId = "col"),
        )
        assertTrue(res is StylePackExportResult.Failure)
        val fail = res as StylePackExportResult.Failure
        assertEquals(StylePackExportCoordinator.ErrorReason.STEM_COLLISION, fail.reason)
        assertTrue(fail.messageZh.contains("重名"))
        assertTrue(fail.messageZh.contains("custom_a b"))
        assertTrue(fail.messageZh.contains("custom_a_b"))

        // Directory variant pre-check also catches stems from disk names.
        val dir = Files.createTempDirectory("stylepack_col").toFile()
        try {
            File(dir, "a b.cube").writeBytes(cubeBytes)
            File(dir, "a_b.cube").writeBytes(cubeBytes)
            val dres = StylePackExportCoordinator.exportFromCustomLutDirectory(
                customLutDir = dir,
                recipes = listOf(
                    ColorRecipe(id = "a", name = "A", baseLutId = "custom_a b"),
                    ColorRecipe(id = "b", name = "B", baseLutId = "custom_a_b"),
                ),
                manifest = PluginPackManifest(packId = "col_dir"),
            )
            assertTrue(dres is StylePackExportResult.Failure)
            assertEquals(
                StylePackExportCoordinator.ErrorReason.STEM_COLLISION,
                (dres as StylePackExportResult.Failure).reason,
            )
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun sizeAndCountCeilingsMapToActionableChineseMessages() {
        // Per-cube >8MB pure check
        val huge = StylePackExportCoordinator.exportFromLoadedBytes(
            recipes = listOf(ColorRecipe(id = "r", name = "R", baseLutId = "custom_huge")),
            hardwareProfiles = emptyList(),
            customCubeBytesById = mapOf("custom_huge" to ByteArray(StylePackExportCoordinator.MAX_CUBE_ENTRY_BYTES + 1)),
            manifest = PluginPackManifest(packId = "huge"),
        ) as StylePackExportResult.Failure
        assertEquals(StylePackExportCoordinator.ErrorReason.CUBE_TOO_LARGE, huge.reason)
        assertTrue(huge.messageZh.contains("custom_huge") && huge.messageZh.contains("8MB"))

        // Bounded directory read with small injected ceiling proves stream stops early at boundary.
        val dir = Files.createTempDirectory("stylepack_sz").toFile()
        try {
            File(dir, "small.cube").writeBytes(ByteArray(1024) { 1 })
            val okSmall = StylePackExportCoordinator.exportFromCustomLutDirectory(
                customLutDir = dir,
                recipes = listOf(ColorRecipe(id = "s", name = "S", baseLutId = "custom_small")),
                manifest = PluginPackManifest(packId = "small"),
                maxCubeBytes = 1024,
            )
            assertTrue(okSmall is StylePackExportResult.Success)

            File(dir, "over.cube").writeBytes(ByteArray(1025) { 1 })
            val overSmall = StylePackExportCoordinator.exportFromCustomLutDirectory(
                customLutDir = dir,
                recipes = listOf(ColorRecipe(id = "o", name = "O", baseLutId = "custom_over")),
                manifest = PluginPackManifest(packId = "over"),
                maxCubeBytes = 1024,
            )
            assertTrue(overSmall is StylePackExportResult.Failure)
        } finally {
            dir.deleteRecursively()
        }

        // Aggregate >24MB (4 cubes of 7MB each are each under 8MB).
        val sevenMb = ByteArray(7 * 1024 * 1024) { 3 }
        val totalOver = StylePackExportCoordinator.exportFromLoadedBytes(
            recipes = (1..4).map { ColorRecipe(id = "r$it", name = "R$it", baseLutId = "custom_c$it") },
            hardwareProfiles = emptyList(),
            customCubeBytesById = (1..4).associate { "custom_c$it" to sevenMb },
            manifest = PluginPackManifest(packId = "total_over"),
        ) as StylePackExportResult.Failure
        assertEquals(StylePackExportCoordinator.ErrorReason.TOTAL_TOO_LARGE, totalOver.reason)
        assertTrue(totalOver.messageZh.contains("24MB"))

        // 128 recipes + manifest = 129 > 128 entries -> mapped from PluginPackParser require.
        val tooMany = StylePackExportCoordinator.exportFromLoadedBytes(
            recipes = (1..128).map { ColorRecipe(id = "recipe_$it", name = "P$it") },
            hardwareProfiles = emptyList(),
            customCubeBytesById = emptyMap(),
            manifest = PluginPackManifest(packId = "cnt"),
        ) as StylePackExportResult.Failure
        assertEquals(StylePackExportCoordinator.ErrorReason.TOO_MANY_ITEMS, tooMany.reason)
        assertTrue(tooMany.messageZh.contains("128"))
    }

    @Test
    fun emptyPackBlankIdAndBlankBaseLutIdProduceChineseFailures() {
        val empty = StylePackExportCoordinator.exportFromLoadedBytes(
            recipes = emptyList(),
            hardwareProfiles = emptyList(),
            customCubeBytesById = emptyMap(),
            manifest = PluginPackManifest(packId = "e"),
        ) as StylePackExportResult.Failure
        assertEquals(StylePackExportCoordinator.ErrorReason.EMPTY_PACK, empty.reason)
        assertTrue(empty.messageZh.contains("至少需要"))

        val blankId = StylePackExportCoordinator.exportFromLoadedBytes(
            recipes = listOf(ColorRecipe(id = "  ", name = "X")),
            hardwareProfiles = emptyList(),
            customCubeBytesById = emptyMap(),
            manifest = PluginPackManifest(packId = "bi"),
        ) as StylePackExportResult.Failure
        assertEquals(StylePackExportCoordinator.ErrorReason.INVALID_RECIPE_DATA, blankId.reason)
        assertTrue(blankId.messageZh.contains("空白"))

        val blankBase = StylePackExportCoordinator.exportFromLoadedBytes(
            recipes = listOf(ColorRecipe(id = "r", name = "X", baseLutId = "   ")),
            hardwareProfiles = emptyList(),
            customCubeBytesById = emptyMap(),
            manifest = PluginPackManifest(packId = "bb"),
        ) as StylePackExportResult.Failure
        assertEquals(StylePackExportCoordinator.ErrorReason.INVALID_RECIPE_DATA, blankBase.reason)

        val emptyCube = StylePackExportCoordinator.exportFromLoadedBytes(
            recipes = listOf(ColorRecipe(id = "r", name = "X", baseLutId = "custom_e")),
            hardwareProfiles = emptyList(),
            customCubeBytesById = mapOf("custom_e" to ByteArray(0)),
            manifest = PluginPackManifest(packId = "ec"),
        ) as StylePackExportResult.Failure
        assertEquals(StylePackExportCoordinator.ErrorReason.EMPTY_CUBE, emptyCube.reason)
    }

    @Test
    fun hardwareProfilesOnlyPackIsAllowedAndRoundTrips() {
        val hp = HardwareProfile(
            id = "c1_test",
            labelZh = "C1",
            subtitleZh = "35mm",
            isUserSlot = true,
            targetUnifiedZoom = 1f,
        )
        val res = StylePackExportCoordinator.exportFromLoadedBytes(
            recipes = emptyList(),
            hardwareProfiles = listOf(hp),
            customCubeBytesById = emptyMap(),
            manifest = PluginPackManifest(packId = "hw_only", title = "纯档位包"),
        ) as StylePackExportResult.Success
        val parsed = PluginPackParser.parseZipStream(ByteArrayInputStream(res.zipBytes))
        assertEquals(1, parsed.hardwareProfiles.size)
        assertEquals("c1_test", parsed.hardwareProfiles.first().id)
    }

    @Test
    fun safeCacheFileNameBlocksTraversalDoubleSuffixAndControlChars() {
        val f1 = StylePackExportCoordinator.safeCacheFileName("../../我的 胶片.v2.agentcam.zip")
        assertTrue(f1.endsWith(".agentcam.zip"))
        assertFalse(f1.contains("/") || f1.contains("\\") || f1.contains(".."))
        assertTrue(f1.startsWith("我的_胶片"))
        assertEquals(f1, StylePackExportCoordinator.safeCacheFileName("我的 胶片.v2.agentcam.zip.agentcam.zip"))

        assertEquals("kamera_style_pack.agentcam.zip", StylePackExportCoordinator.safeCacheFileName(""))
        assertEquals("kamera_style_pack.agentcam.zip", StylePackExportCoordinator.safeCacheFileName("！！！"))
        assertFalse(StylePackExportCoordinator.safeCacheFileName(".hidden").startsWith("."))

        val longCn = StylePackExportCoordinator.safeCacheFileName("长".repeat(100))
        assertEquals(40 + ".agentcam.zip".length, longCn.length)
        assertFalse(longCn.contains('\n'))
        assertEquals("夜间_霓虹.agentcam.zip", StylePackExportCoordinator.safeCacheFileName("夜间/霓虹.zip\n"))
    }

    @Test
    fun atomicCacheWriteStaysInsideCacheDirAndProducesParseableZip() {
        val cacheDir = Files.createTempDirectory("stylepack_cache").toFile()
        try {
            val src = StylePackExportCoordinator.exportFromLoadedBytes(
                recipes = listOf(ColorRecipe(id = "recipe_cache", name = "缓存测试", contrast = 0.2f)),
                hardwareProfiles = emptyList(),
                customCubeBytesById = emptyMap(),
                manifest = PluginPackManifest(packId = "cache", title = "缓存测试"),
            ) as StylePackExportResult.Success

            val written = StylePackExportCoordinator.writeResultToCache(cacheDir, src)
            assertNotNull(written)
            written!!
            assertEquals(cacheDir.canonicalFile, written.canonicalFile.parentFile)
            assertArrayEquals(src.zipBytes, written.readBytes())
            assertEquals("recipe_cache", PluginPackParser.parseZipStream(written.inputStream()).recipes.first().id)
            assertTrue(cacheDir.listFiles()!!.none { it.name.endsWith(".tmp") })

            val traversal = StylePackExportCoordinator.writeZipFileToCache(
                cacheDir, "../../escape.agentcam.zip", src.zipBytes,
            )
            assertNotNull(traversal)
            assertEquals(cacheDir.canonicalFile, traversal!!.canonicalFile.parentFile)
            assertFalse(File(cacheDir.parentFile, "escape.agentcam.zip").exists())

            val uiState = src.toUiState() as StylePackExportCoordinator.UiState.Ready
            assertEquals(src.suggestedFileName, uiState.suggestedFileName)
            assertEquals(src.zipBytes.size, uiState.zipByteCount)
            assertEquals(src.summary, uiState.summary)
        } finally {
            cacheDir.deleteRecursively()
        }
    }

    @Test
    fun nonPrefixedIdsFollowColorRecipeFromJsonNormalizationContract() {
        // Documents ColorRecipe.fromJson line 145: bare IDs gain "recipe_" on import, recipe_* round-trips.
        val res = StylePackExportCoordinator.exportFromLoadedBytes(
            recipes = listOf(
                ColorRecipe(id = "bare_id", name = "裸ID"),
                ColorRecipe(id = "recipe_clean", name = "标准ID"),
            ),
            hardwareProfiles = emptyList(),
            customCubeBytesById = emptyMap(),
            manifest = PluginPackManifest(packId = "id_norm"),
        ) as StylePackExportResult.Success
        val parsed = PluginPackParser.parseZipStream(ByteArrayInputStream(res.zipBytes))
        assertEquals(setOf("recipe_bare_id", "recipe_clean"), parsed.recipes.map { it.id }.toSet())
    }
}
