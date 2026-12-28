package fam.agentcam.kamera.core.plugin

import com.google.gson.Gson
import com.google.gson.annotations.SerializedName
import fam.agentcam.kamera.core.color.ColorRecipe
import fam.agentcam.kamera.core.settings.HardwareProfile
import java.io.InputStream
import java.util.zip.ZipInputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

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


/**
 * Declarative input for [PluginPackParser.exportPluginPackZip] (symmetric with parseZipStream).
 *
 * cubeLutsByBaseId maps a recipe's baseLutId to raw .cube file bytes to embed into the pack.
 * Embedded cubes are named luts/<stem>.cube so LutManager.importCustomCube yields ID "custom_<stem>";
 * recipes referencing an embedded baseLutId are rebound to that exact imported ID on export.
 * Base LUT IDs omitted from cubeLutsByBaseId keep their original IDs (e.g. built-in LUTs on receiver).
 */
data class PluginPackExportInput(
    val manifest: PluginPackManifest,
    val recipes: List<ColorRecipe>,
    val hardwareProfiles: List<HardwareProfile> = emptyList(),
    val cubeLutsByBaseId: Map<String, ByteArray> = emptyMap(),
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
                            val fileName = name.substringAfterLast('/').substringAfterLast('\\')
                            require(fileName.isNotBlank() && !cubes.containsKey(fileName)) {
                                "Duplicate .cube file name in plugin pack: $fileName"
                            }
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

    /**
     * Exports an L1 declarative .agentcam.zip byte array readable by [parseZipStream].
     *
     * - Mirrors parser limits (entry count, per-entry size, total size, safe entry names) at write time.
     * - Rebinds embedded LUT IDs to exactly what LutManager.importCustomCube produces on import,
     *   preventing silent loss of recipe base LUTs on the receiving device.
     * - Preserves caller recipe order (importer selects pack.recipes.firstOrNull()) and fixed ZipEntry time.
     */
    fun exportPluginPackZip(input: PluginPackExportInput): ByteArray {
        val recipesDistinct = input.recipes.distinctBy { it.id }
        val profilesDistinct = input.hardwareProfiles.distinctBy { it.id }

        for (r in recipesDistinct) {
            require(r.id.isNotBlank()) { "Recipe id must not be blank" }
            val baseLut = r.baseLutId
            require(baseLut == null || baseLut.isNotBlank()) { "Recipe baseLutId must not be blank string" }
        }

        val cleanManifest = input.manifest.copy(
            schemaVersion = 1,
            packId = input.manifest.packId.trim(),
            title = input.manifest.title.trim(),
            author = input.manifest.author.trim(),
            license = input.manifest.license.trim().ifEmpty { "Apache-2.0" },
        )

        // 1. Compute canonical .cube entry names and rebound IDs with a fixed-point stem rule.
        val cubeEntries = LinkedHashMap<String, ByteArray>()
        val reboundLutIdByBase = HashMap<String, String>()
        var cubeIndex = 0
        for ((baseIdRaw, bytes) in input.cubeLutsByBaseId) {
            val baseId = baseIdRaw.trim()
            require(baseId.isNotEmpty()) { "cubeLutsByBaseId contains blank base LUT ID" }
            require(bytes.isNotEmpty()) { "Embedded .cube bytes must not be empty for $baseId" }
            require(bytes.size <= MAX_ENTRY_BYTES) { "Embedded .cube exceeds max entry size ($MAX_ENTRY_BYTES bytes) for $baseId" }

            val stem = canonicalLutCubeStem(baseId, fallbackStem = "pack_lut_$cubeIndex")
            cubeIndex++
            val entryPath = "luts/$stem.cube"
            require(!cubeEntries.containsKey(entryPath)) {
                "Base LUT ID collision after filename sanitization on '$entryPath'; export colliding custom LUTs separately"
            }
            val importedLutId = "custom_$stem"
            cubeEntries[entryPath] = bytes
            reboundLutIdByBase[baseId] = importedLutId
        }

        // 2. Build ordered entry list: manifest -> recipes -> profiles -> cubes.
        val orderedEntries = LinkedHashMap<String, ByteArray>()
        orderedEntries["manifest.json"] = gson.toJson(cleanManifest).toByteArray(Charsets.UTF_8)

        val usedSlugs = HashSet<String>()
        for (r in recipesDistinct) {
            val slug = uniqueSlug(sanitizeSlug(r.id, "recipe"), usedSlugs)
            usedSlugs.add(slug)
            val rawBase = r.baseLutId
            val normalizedBase = rawBase?.trim()?.takeIf { it.isNotEmpty() }
            val baseToWrite = if (normalizedBase != null) (reboundLutIdByBase[normalizedBase] ?: normalizedBase) else null
            val outRecipe = if (baseToWrite != r.baseLutId) r.copy(baseLutId = baseToWrite) else r
            orderedEntries["recipes/$slug.recipe.json"] = outRecipe.toJson().toByteArray(Charsets.UTF_8)
        }

        val usedProfileSlugs = HashSet<String>()
        for (p in profilesDistinct) {
            require(p.id.isNotBlank()) { "HardwareProfile id must not be blank" }
            val slug = uniqueSlug(sanitizeSlug(p.id, "profile"), usedProfileSlugs)
            usedProfileSlugs.add(slug)
            orderedEntries["profiles/$slug.profile.json"] = HardwareProfile.toJson(p).toByteArray(Charsets.UTF_8)
        }

        for ((path, bytes) in cubeEntries) {
            orderedEntries[path] = bytes
        }

        // 3. Enforce parser safety ceilings on export too.
        require(orderedEntries.size <= MAX_ENTRY_COUNT) {
            "Export entry count ${orderedEntries.size} exceeds parser limit ($MAX_ENTRY_COUNT)"
        }
        var totalBytes = 0L
        for ((path, bytes) in orderedEntries) {
            require(isSafeZipEntryName(path)) { "Unsafe export zip entry path: $path" }
            require(bytes.size <= MAX_ENTRY_BYTES) { "Export entry '$path' exceeds max entry size ($MAX_ENTRY_BYTES bytes)" }
            totalBytes += bytes.size.toLong()
            require(totalBytes <= MAX_TOTAL_BYTES) { "Export total uncompressed size exceeds limit ($MAX_TOTAL_BYTES bytes)" }
        }

        // 4. Deterministic zip container.
        val baos = java.io.ByteArrayOutputStream()
        ZipOutputStream(baos).use { zos ->
            for ((path, bytes) in orderedEntries) {
                val entry = ZipEntry(path)
                entry.time = 0L
                zos.putNextEntry(entry)
                zos.write(bytes)
                zos.closeEntry()
            }
        }
        return baos.toByteArray()
    }

    /**
     * Produces a stem that is an exact fixed point under LutManager.importCustomCube's stem rule:
     *   raw.replace(Regex("[^a-zA-Z0-9_\\-\\u4e00-\\u9fa5]+"), "_").trim('_').take(48)
     * and contains no '.' or leading/trailing '_'. Thus stripping custom_ prefix, sanitizing,
     * and prepending custom_ after import round-trips to the exact same lutId.
     */
    fun canonicalLutCubeStem(baseLutId: String, fallbackStem: String = "pack_lut"): String {
        val raw = if (baseLutId.startsWith("custom_")) baseLutId.removePrefix("custom_") else baseLutId
        val cleaned = sanitizeLutStemRaw(raw)
        return if (cleaned.isNotEmpty()) cleaned else sanitizeLutStemRaw(fallbackStem).ifEmpty { "pack_lut" }
    }

    private fun sanitizeLutStemRaw(rawStem: String): String =
        rawStem.replace(Regex("[^a-zA-Z0-9_\\-\\u4e00-\\u9fa5]+"), "_")
            .trim('_')
            .take(48)
            .trim('_')

    private fun sanitizeSlug(raw: String, fallback: String): String {
        val s = raw.replace(Regex("[^a-zA-Z0-9_\\-\\u4e00-\\u9fa5]+"), "_")
            .trim('_')
            .take(48)
            .trim('_')
        return s.ifEmpty { fallback }
    }

    private fun uniqueSlug(baseSlug: String, used: Set<String>): String {
        if (baseSlug !in used) return baseSlug
        var n = 2
        while (true) {
            val candidate = "${baseSlug.take(44)}_$n"
            if (candidate !in used) return candidate
            n++
        }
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
