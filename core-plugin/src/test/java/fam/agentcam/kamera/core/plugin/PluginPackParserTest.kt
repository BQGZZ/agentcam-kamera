package fam.agentcam.kamera.core.plugin

import fam.agentcam.kamera.core.color.ColorRecipe
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class PluginPackParserTest {

    @Test
    fun rejectsZipSlipPaths() {
        assertFalse(PluginPackParser.isSafeZipEntryName("../evil.cube"))
        assertFalse(PluginPackParser.isSafeZipEntryName("/etc/passwd"))
        assertTrue(PluginPackParser.isSafeZipEntryName("recipes/warm_street.recipe.json"))
    }

    @Test
    fun parsesRecipeJsonAndAgentCamZipPack() {
        val recipe = ColorRecipe(id = "recipe_tokyo", name = "东京雨夜", temperature = -0.2f, contrast = 0.25f)
        val singleParsed = PluginPackParser.parseRecipeJson(recipe.toJson())
        assertEquals(1, singleParsed.size)
        assertEquals("东京雨夜", singleParsed.first().name)

        val baos = ByteArrayOutputStream()
        ZipOutputStream(baos).use { zos ->
            zos.putNextEntry(ZipEntry("manifest.json"))
            zos.write("""{"packId":"street_v1","title":"Street Pack","license":"Apache-2.0"}""".toByteArray())
            zos.closeEntry()

            zos.putNextEntry(ZipEntry("recipes/tokyo.recipe.json"))
            zos.write(recipe.toJson().toByteArray())
            zos.closeEntry()
        }

        val pack = PluginPackParser.parseZipStream(ByteArrayInputStream(baos.toByteArray()))
        assertEquals("street_v1", pack.manifest.packId)
        assertEquals(1, pack.recipes.size)
        assertEquals("东京雨夜", pack.recipes.first().name)
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsDuplicateCubeBasenameAcrossDirectories() {
        val baos = ByteArrayOutputStream()
        ZipOutputStream(baos).use { zos ->
            zos.putNextEntry(ZipEntry("luts/dup.cube"))
            zos.write("FIRST".toByteArray())
            zos.closeEntry()
            zos.putNextEntry(ZipEntry("other/dup.cube"))
            zos.write("SECOND".toByteArray())
            zos.closeEntry()
        }
        PluginPackParser.parseZipStream(ByteArrayInputStream(baos.toByteArray()))
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsTooManyEntriesZipBomb() {
        val baos = ByteArrayOutputStream()
        ZipOutputStream(baos).use { zos ->
            for (i in 0..128) {
                zos.putNextEntry(ZipEntry("empty_$i.txt"))
                zos.closeEntry()
            }
        }
        PluginPackParser.parseZipStream(ByteArrayInputStream(baos.toByteArray()))
    }
}
