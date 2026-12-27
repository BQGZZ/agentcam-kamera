package fam.agentcam.kamera.core.plugin

import com.google.gson.Gson
import com.google.gson.annotations.SerializedName
import fam.agentcam.kamera.core.color.ColorRecipe
import fam.agentcam.kamera.core.settings.HardwareProfile
import java.io.InputStream
import java.util.zip.ZipInputStream

/**
 * L1 Declarative Plugin Pack (.agentcam.zip or standalone .json recipe).
 *
 * Strictly declarative data only (recipes, .cube LUTs, hardware profiles) — zero dynamic code loading.
 */
data class PluginPackManifest(
    @SerializedName("schemaVersion") val schemaVersion: Int = 1,
    @SerializedName("packId") val packId: String = "",
    @SerializedName("title") val title: String = "",
    @SerializedName("author") val author: String = "",
    @SerializedName("license") val license: String = "Apache-2.0",
)

data class ParsedPluginPack(
    val manifest: PluginPackManifest,
    val recipes: List<ColorRecipe>,
    val hardwareProfiles: List<HardwareProfile>,
    val cubeLutFiles: Map<String, ByteArray>,
)

object PluginPackParser {
    private const val MAX_ENTRY_COUNT = 128
    private const val MAX_ENTRY_BYTES = 8 * 1024 * 1024 // 8 MB safety ceiling per entry
    private const val MAX_TOTAL_BYTES = 24 * 1024 * 1024
    private val gson = Gson()

    fun isSafeZipEntryName(name: String): Boolean {
        if (name.isBlank() || name.startsWith("/") || name.startsWith("\\")) return false
        val segments = name.replace('\\', '/').split('/')
        return segments.none { it == ".." }
    }

    /** Parses either a single ColorRecipe JSON object or a JSON array of ColorRecipes. */
    fun parseRecipeJson(jsonText: String): List<ColorRecipe> {
        val trimmed = jsonText.trim()
        if (trimmed.isEmpty()) return emptyList()
        return if (trimmed.startsWith("[")) {
            ColorRecipe.listFromJson(trimmed)
        } else {
            listOfNotNull(ColorRecipe.fromJson(trimmed))
        }
    }

    /** Safely unpacks an L1 declarative .agentcam.zip stream with Zip-Slip, entry-count, & size-bomb guards. */
    fun parseZipStream(input: InputStream): ParsedPluginPack {
        var manifest = PluginPackManifest()
        val recipes = mutableListOf<ColorRecipe>()
        val profiles = mutableListOf<HardwareProfile>()
        val cubes = LinkedHashMap<String, ByteArray>()
        var totalRead = 0L
        var entryCount = 0

        ZipInputStream(input).use { zis ->
            var entry = zis.nextEntry
            while (entry != null) {
                entryCount++
                require(entryCount <= MAX_ENTRY_COUNT) {
                    "Plugin pack exceeds max entry count ($MAX_ENTRY_COUNT)"
                }
                val name = entry.name
                require(isSafeZipEntryName(name)) { "Unsafe zip entry path: $name" }
                if (!entry.isDirectory) {
                    val bytes = readBounded(zis, MAX_ENTRY_BYTES)
                    totalRead += bytes.size
                    require(totalRead <= MAX_TOTAL_BYTES) { "Plugin pack exceeds size limit" }

                    val lower = name.lowercase()
                    when {
                        lower == "manifest.json" || lower.endsWith("/manifest.json") -> {
                            runCatching {
                                gson.fromJson(bytes.toString(Charsets.UTF_8), PluginPackManifest::class.java)
                            }.getOrNull()?.let { manifest = it }
                        }
                        lower.endsWith(".recipe.json") || lower.contains("recipes/") && lower.endsWith(".json") -> {
                            recipes += parseRecipeJson(bytes.toString(Charsets.UTF_8))
                        }
                        lower.endsWith(".profile.json") -> {
                            runCatching {
                                gson.fromJson(bytes.toString(Charsets.UTF_8), HardwareProfile::class.java)
                            }.getOrNull()?.let { profiles += it }
                        }
                        lower.endsWith(".cube") -> {
                            val fileName = name.substringAfterLast('/')
                            cubes[fileName] = bytes
                        }
                    }
                }
                zis.closeEntry()
                entry = zis.nextEntry
            }
        }
        return ParsedPluginPack(
            manifest = manifest,
            recipes = recipes.distinctBy { it.id },
            hardwareProfiles = profiles.distinctBy { it.id },
            cubeLutFiles = cubes,
        )
    }

    private fun readBounded(stream: InputStream, maxBytes: Int): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        val buf = ByteArray(8192)
        var total = 0
        while (true) {
            val n = stream.read(buf)
            if (n < 0) break
            total += n
            require(total <= maxBytes) { "Zip entry exceeds max allowed size ($maxBytes bytes)" }
            out.write(buf, 0, n)
        }
        return out.toByteArray()
    }
}
