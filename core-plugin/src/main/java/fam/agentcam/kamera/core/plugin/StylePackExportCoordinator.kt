// SPDX-FileCopyrightText: 2026 AgentKamera Contributors
// SPDX-License-Identifier: Apache-2.0

package fam.agentcam.kamera.core.plugin

import fam.agentcam.kamera.core.color.ColorRecipe
import fam.agentcam.kamera.core.settings.HardwareProfile
import java.io.File
import java.io.FileOutputStream
import java.io.IOException

/**
 * Pure-JVM coordinator for exporting user style packs (.agentcam.zip) on top of PR #50
 * [PluginPackParser.exportPluginPackZip] (Task 2B, AGENT_CHARTER §1.2 / §2).
 *
 * Rules enforced here:
 * - Only recipes' referenced custom LUTs ("custom_*") are read from custom_luts; built-in LUT IDs
 *   ("cc", "nc", etc.) are never read from disk or embedded — receiver already has built-in assets.
 * - Custom .plut files are not silently mislabeled as .cube: they are left as-is and surfaced in warnings.
 * - Custom .cube files are read via a bounded stream (never File.readBytes() on an unbounded file) and
 *   symlink escapes outside customLutDir are rejected by canonical-path containment checks.
 * - Filename-stem collisions and per-entry / total / count ceilings are turned into clear Chinese
 *   messages naming the offending item, never raw stack traces.
 * - Pure logic has zero Android imports; writeZipFileToCache() is pure java.io.File so JVM tests cover it.
 */
object StylePackExportCoordinator {

    const val MAX_CUBE_ENTRY_BYTES: Int = 8 * 1024 * 1024 // 8 MB, mirrors PluginPackParser.MAX_ENTRY_BYTES
    const val MAX_TOTAL_UNCOMPRESSED_BYTES: Long = 24L * 1024L * 1024L // 24 MB
    const val MAX_ZIP_ENTRIES: Int = 128
    const val CUSTOM_LUT_PREFIX: String = "custom_"
    const val ZIP_SUFFIX: String = ".agentcam.zip"
    private const val MAX_CACHE_STEM_LENGTH = 40

    enum class ErrorReason {
        EMPTY_PACK,
        STEM_COLLISION,
        CUBE_TOO_LARGE,
        TOTAL_TOO_LARGE,
        ENTRY_TOO_LARGE,
        TOO_MANY_ITEMS,
        INVALID_RECIPE_DATA,
        EMPTY_CUBE,
        CUBE_READ_FAILED,
        WRITE_FAILED,
        UNKNOWN,
    }

    data class StylePackSummary(
        val recipeCount: Int,
        val profileCount: Int,
        val embeddedCustomCubeCount: Int,
    )

    sealed interface StylePackExportResult {
        data class Success(
            val zipBytes: ByteArray,
            val suggestedFileName: String,
            val summary: StylePackSummary,
            val warnings: List<String>,
            val missingCustomLutIds: List<String>,
            val skippedNonCubeLutIds: List<String>,
        ) : StylePackExportResult

        data class Failure(
            val messageZh: String,
            val reason: ErrorReason,
        ) : StylePackExportResult
    }

    /** Lightweight UI state for StylePackExportCard (keeps ByteArray out of Compose equality checks). */
    sealed interface UiState {
        data object Idle : UiState
        data object Exporting : UiState
        data class Ready(
            val suggestedFileName: String,
            val zipByteCount: Int,
            val summary: StylePackSummary,
            val warnings: List<String>,
        ) : UiState

        data class Failed(val messageZh: String, val reason: ErrorReason) : UiState
    }

    /** Pre-export inspection result so UI can show summary + warnings before user taps confirm. */
    data class CustomLutInspection(
        val summary: StylePackSummary,
        val warnings: List<String>,
        val referencedCustomIds: List<String>,
        val cubeFilesById: Map<String, File>,
        val missingCustomLutIds: List<String>,
        val skippedNonCubeLutIds: List<String>,
        val collisionGroups: List<List<String>>,
    )

    /**
     * Scans only regular .cube / .plut files directly inside [customLutDir] (canonical containment).
     * Built-in LUTs never live in this directory and non-"custom_" IDs are never looked up here.
     */
    fun inspectCustomLutDirectory(
        customLutDir: File,
        recipes: List<ColorRecipe>,
        hardwareProfiles: List<HardwareProfile> = emptyList(),
        includeUnreferencedCustomCubes: Boolean = false,
    ): CustomLutInspection {
        val files = runCatching { customLutDir.listFiles() }.getOrNull().orEmpty().orEmpty()
        val canonicalDir = runCatching { customLutDir.canonicalFile }.getOrNull()
        val safeCubeFiles = LinkedHashMap<String, File>()
        val plutIds = HashSet<String>()
        files.filter { it.isFile }.sortedBy { it.name.lowercase() }.forEach { file ->
            val insideDir = canonicalDir != null &&
                runCatching { file.canonicalFile.parentFile == canonicalDir }.getOrDefault(false)
            if (!insideDir) return@forEach
            when {
                file.name.endsWith(".cube", ignoreCase = true) ->
                    safeCubeFiles.putIfAbsent("$CUSTOM_LUT_PREFIX${file.nameWithoutExtension}", file)
                file.name.endsWith(".plut", ignoreCase = true) ->
                    plutIds.add("$CUSTOM_LUT_PREFIX${file.nameWithoutExtension}")
            }
        }

        val referencedCustomIds = recipes.asSequence()
            .mapNotNull { it.baseLutId?.trim()?.takeIf(String::isNotEmpty) }
            .filter { it.startsWith(CUSTOM_LUT_PREFIX) }
            .distinct()
            .toList()

        val targetCubeIds = buildList {
            addAll(referencedCustomIds.filter { it in safeCubeFiles.keys })
            if (includeUnreferencedCustomCubes) {
                safeCubeFiles.keys.filter { it !in this }.forEach { add(it) }
            }
        }

        val missing = referencedCustomIds.filter { it !in safeCubeFiles.keys && it !in plutIds }.sorted()
        val skippedPlut = referencedCustomIds.filter { it in plutIds && it !in safeCubeFiles.keys }.sorted()

        val collisionGroups = targetCubeIds
            .groupBy { PluginPackParser.canonicalLutCubeStem(it) }
            .values.filter { it.size > 1 }
            .map { group -> group.sorted() }
            .sortedBy { it.first() }

        val warnings = buildWarnings(
            missingCustomIds = missing,
            skippedPlutIds = skippedPlut,
            hasCollision = collisionGroups.isNotEmpty(),
        )

        return CustomLutInspection(
            summary = StylePackSummary(
                recipeCount = recipes.distinctBy { it.id }.size,
                profileCount = hardwareProfiles.distinctBy { it.id }.size,
                embeddedCustomCubeCount = targetCubeIds.size,
            ),
            warnings = warnings,
            referencedCustomIds = referencedCustomIds,
            cubeFilesById = targetCubeIds.associateWith { safeCubeFiles.getValue(it) },
            missingCustomLutIds = missing,
            skippedNonCubeLutIds = skippedPlut,
            collisionGroups = collisionGroups,
        )
    }

    /** File-based export (call on Dispatchers.IO). Returns Chinese failures instead of throwing. */
    fun exportFromCustomLutDirectory(
        customLutDir: File,
        recipes: List<ColorRecipe>,
        hardwareProfiles: List<HardwareProfile> = emptyList(),
        manifest: PluginPackManifest,
        includeUnreferencedCustomCubes: Boolean = false,
        maxCubeBytes: Int = MAX_CUBE_ENTRY_BYTES,
        cacheTitleForFileName: String = manifest.title.ifBlank { manifest.packId },
    ): StylePackExportResult {
        val inspection = inspectCustomLutDirectory(
            customLutDir = customLutDir,
            recipes = recipes,
            hardwareProfiles = hardwareProfiles,
            includeUnreferencedCustomCubes = includeUnreferencedCustomCubes,
        )
        inspection.collisionGroups.firstOrNull()?.let { group ->
            return StylePackExportResult.Failure(
                messageZh = collisionMessage(group),
                reason = ErrorReason.STEM_COLLISION,
            )
        }

        val bytesById = LinkedHashMap<String, ByteArray>()
        for ((id, file) in inspection.cubeFilesById) {
            val len = runCatching { file.length() }.getOrDefault(0L)
            if (len > maxCubeBytes.toLong()) {
                return StylePackExportResult.Failure(
                    messageZh = cubeTooLargeMessage(id, len, maxCubeBytes),
                    reason = ErrorReason.CUBE_TOO_LARGE,
                )
            }
            val read = readBoundedCube(file, maxCubeBytes)
            if (read.tooLarge) {
                return StylePackExportResult.Failure(
                    messageZh = cubeTooLargeMessage(id, maxCubeBytes.toLong() + 1L, maxCubeBytes),
                    reason = ErrorReason.CUBE_TOO_LARGE,
                )
            }
            if (read.error != null) {
                return StylePackExportResult.Failure(
                    messageZh = "读取自定义滤镜「$id」文件失败，请稍后重试或重新导入该滤镜。",
                    reason = ErrorReason.CUBE_READ_FAILED,
                )
            }
            bytesById[id] = read.bytes
        }

        val baseResult = exportFromLoadedBytes(
            recipes = recipes,
            hardwareProfiles = hardwareProfiles,
            customCubeBytesById = bytesById,
            manifest = manifest,
            cacheTitleForFileName = cacheTitleForFileName,
        )
        if (baseResult is StylePackExportResult.Success) {
            return baseResult.copy(
                warnings = buildWarnings(
                    missingCustomIds = inspection.missingCustomLutIds,
                    skippedPlutIds = inspection.skippedNonCubeLutIds,
                    hasCollision = false,
                ),
                missingCustomLutIds = inspection.missingCustomLutIds,
                skippedNonCubeLutIds = inspection.skippedNonCubeLutIds,
            )
        }
        return baseResult
    }

    /**
     * Pure in-memory export. Even if customCubeBytesById contains built-in IDs, only "custom_*" keys
     * (and referenced ones unless includeUnreferencedCustomCubes=true) are eligible for embedding.
     */
    fun exportFromLoadedBytes(
        recipes: List<ColorRecipe>,
        hardwareProfiles: List<HardwareProfile>,
        customCubeBytesById: Map<String, ByteArray>,
        manifest: PluginPackManifest,
        includeUnreferencedCustomCubes: Boolean = false,
        cacheTitleForFileName: String = manifest.title.ifBlank { manifest.packId },
    ): StylePackExportResult {
        val cleanCustomMap = LinkedHashMap<String, ByteArray>()
        for ((kRaw, v) in customCubeBytesById) {
            val k = kRaw.trim()
            if (k.startsWith(CUSTOM_LUT_PREFIX) && k.length > CUSTOM_LUT_PREFIX.length) {
                cleanCustomMap[k] = v
            }
        }
        val referencedCustomIds = recipes.mapNotNull { it.baseLutId?.trim()?.takeIf(String::isNotEmpty) }
            .filter { it.startsWith(CUSTOM_LUT_PREFIX) }
            .distinct()

        val referencedMissing = referencedCustomIds.filter { it !in cleanCustomMap.keys }.sorted()
        val selectedIds = buildList {
            addAll(referencedCustomIds.filter { it in cleanCustomMap.keys })
            if (includeUnreferencedCustomCubes) {
                cleanCustomMap.keys.filter { it !in this }.forEach { add(it) }
            }
        }

        val collisionGroups = selectedIds
            .groupBy { PluginPackParser.canonicalLutCubeStem(it) }
            .values.filter { it.size > 1 }
            .map { g -> g.sorted() }
            .sortedBy { it.first() }
        if (collisionGroups.isNotEmpty()) {
            return StylePackExportResult.Failure(
                messageZh = collisionMessage(collisionGroups.first()),
                reason = ErrorReason.STEM_COLLISION,
            )
        }

        val chosenCubes = LinkedHashMap<String, ByteArray>()
        var cubeBytesTotal = 0L
        for (id in selectedIds) {
            val bytes = cleanCustomMap[id] ?: continue
            if (bytes.isEmpty()) {
                return StylePackExportResult.Failure(
                    messageZh = "自定义滤镜「$id」文件内容为空，无法内嵌导出。请重新导入有效的 .cube 文件。",
                    reason = ErrorReason.EMPTY_CUBE,
                )
            }
            if (bytes.size > MAX_CUBE_ENTRY_BYTES) {
                return StylePackExportResult.Failure(
                    messageZh = cubeTooLargeMessage(id, bytes.size.toLong(), MAX_CUBE_ENTRY_BYTES),
                    reason = ErrorReason.CUBE_TOO_LARGE,
                )
            }
            cubeBytesTotal += bytes.size.toLong()
            if (cubeBytesTotal > MAX_TOTAL_UNCOMPRESSED_BYTES) {
                return StylePackExportResult.Failure(
                    messageZh = "内嵌自定义滤镜合计已超过 ${MAX_TOTAL_UNCOMPRESSED_BYTES / (1024 * 1024)}MB 未压缩上限（在「$id」处超出）。请减少一次导出的内嵌滤镜数量。",
                    reason = ErrorReason.TOTAL_TOO_LARGE,
                )
            }
            chosenCubes[id] = bytes
        }

        if (recipes.isEmpty() && hardwareProfiles.isEmpty() && chosenCubes.isEmpty()) {
            return StylePackExportResult.Failure(
                messageZh = "风格整包至少需要 1 套色彩预设、1 个拍摄档位或 1 个自定义滤镜，当前没有可导出的内容。",
                reason = ErrorReason.EMPTY_PACK,
            )
        }

        val warnings = buildWarnings(
            missingCustomIds = referencedMissing,
            skippedPlutIds = emptyList(),
            hasCollision = false,
        )

        val input = PluginPackExportInput(
            manifest = manifest.copy(
                packId = manifest.packId.trim().ifEmpty { "style_pack" },
                title = manifest.title.trim().ifEmpty { "Kamera 风格整包" },
            ),
            recipes = recipes,
            hardwareProfiles = hardwareProfiles,
            cubeLutsByBaseId = chosenCubes,
        )

        return try {
            val zipBytes = PluginPackParser.exportPluginPackZip(input)
            StylePackExportResult.Success(
                zipBytes = zipBytes,
                suggestedFileName = safeCacheFileName(cacheTitleForFileName, manifest.packId),
                summary = StylePackSummary(
                    recipeCount = recipes.distinctBy { it.id }.size,
                    profileCount = hardwareProfiles.distinctBy { it.id }.size,
                    embeddedCustomCubeCount = chosenCubes.size,
                ),
                warnings = warnings,
                missingCustomLutIds = referencedMissing,
                skippedNonCubeLutIds = emptyList(),
            )
        } catch (e: IllegalArgumentException) {
            mapParserIllegalArgument(e.message.orEmpty())
        } catch (e: Exception) {
            StylePackExportResult.Failure(
                messageZh = "打包风格整包时出现异常，未生成文件。请重试或缩小导出范围。（${e.javaClass.simpleName}）",
                reason = ErrorReason.UNKNOWN,
            )
        }
    }

    /** Deterministic, traversal-proof cache filename ending in .agentcam.zip (Chinese preserved). */
    fun safeCacheFileName(title: String, packId: String = ""): String {
        var raw = title.trim().ifEmpty { packId.trim() }
        repeat(4) {
            val lower = raw.lowercase()
            raw = when {
                lower.endsWith(ZIP_SUFFIX) -> raw.dropLast(ZIP_SUFFIX.length).trim()
                lower.endsWith(".zip") -> raw.dropLast(4).trim()
                else -> raw
            }
        }
        val stem = raw.replace(Regex("[^a-zA-Z0-9_\\-\\u4e00-\\u9fa5]+"), "_")
            .trim('_')
            .trim('.')
            .take(MAX_CACHE_STEM_LENGTH)
            .trimEnd('_', '.')
            .ifEmpty { "kamera_style_pack" }
        return "$stem$ZIP_SUFFIX"
    }

    /**
     * Atomically writes zip bytes into cacheDir with safe leaf filename, canonical containment and
     * fsync before rename. Returns written File or null on failure (never escapes cacheDir).
     */
    fun writeZipFileToCache(
        cacheDir: File,
        fileName: String,
        zipBytes: ByteArray,
    ): File? {
        val canonicalDir = runCatching { cacheDir.canonicalFile }.getOrNull() ?: return null
        val leaf = safeCacheFileName(fileName, "")
        val target = File(canonicalDir, leaf)
        if (runCatching { target.canonicalFile.parentFile != canonicalDir }.getOrDefault(true)) return null
        if (!canonicalDir.exists() && !canonicalDir.mkdirs()) return null
        val tmp = File(canonicalDir, "$leaf.tmp")
        return runCatching {
            FileOutputStream(tmp).use { out ->
                out.write(zipBytes)
                out.fd.sync()
            }
            if (target.exists() && !target.delete()) {
                throw IOException("Could not replace previous cache file")
            }
            if (!tmp.renameTo(target)) {
                tmp.copyTo(target, overwrite = true)
            }
            if (!tmp.delete() && tmp.exists()) tmp.deleteOnExit()
            target.takeIf { it.isFile && it.length() == zipBytes.size.toLong() }
        }.onFailure {
            if (tmp.exists()) tmp.delete()
        }.getOrNull()
    }

    fun writeResultToCache(
        cacheDir: File,
        result: StylePackExportResult.Success,
    ): File? = writeZipFileToCache(cacheDir, result.suggestedFileName, result.zipBytes)


    private data class BoundedRead(val bytes: ByteArray = ByteArray(0), val tooLarge: Boolean = false, val error: String? = null)

    private fun readBoundedCube(file: File, maxBytes: Int): BoundedRead {
        return try {
            val out = java.io.ByteArrayOutputStream()
            file.inputStream().use { input ->
                val buf = ByteArray(16 * 1024)
                var total = 0L
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    total += n
                    if (total > maxBytes) return BoundedRead(tooLarge = true)
                    out.write(buf, 0, n)
                }
            }
            BoundedRead(bytes = out.toByteArray())
        } catch (e: Exception) {
            BoundedRead(error = e.message ?: "read error")
        }
    }

    private fun buildWarnings(
        missingCustomIds: List<String>,
        skippedPlutIds: List<String>,
        hasCollision: Boolean,
    ): List<String> = buildList {
        if (missingCustomIds.isNotEmpty()) {
            add("以下自定义基底滤镜未随包内嵌（本地无 .cube 文件）：${missingCustomIds.joinToString("、")}。对方若未导入同名滤镜，会只应用调色参数、不叠加该基底。")
        }
        if (skippedPlutIds.isNotEmpty()) {
            add("以下自定义基底为 .plut 格式，整包仅内嵌 .cube：${skippedPlutIds.joinToString("、")}。本次保留原 ID 不内嵌，对方需自行导入对应 LUT。")
        }
        if (hasCollision) {
            add("有自定义滤镜清洗文件名后会重名，需先重命名再导出。")
        }
    }

    private fun collisionMessage(group: List<String>): String =
        "以下自定义滤镜清洗文件名后会重名（都会导出为同名 .cube）：${group.joinToString("、")}。请把其中一个自定义滤镜重命名后再导出。"

    private fun cubeTooLargeMessage(id: String, sizeBytes: Long, limitBytes: Int): String {
        val sizeMb = String.format(java.util.Locale.US, "%.2f", sizeBytes / (1024.0 * 1024.0))
        val limitMb = limitBytes / (1024 * 1024)
        return "自定义滤镜「$id」大小约 ${sizeMb}MB，超过单个内嵌 LUT 的 ${limitMb}MB 上限。请减少 LUT 尺寸档位后重新导出该滤镜。"
    }

    private fun mapParserIllegalArgument(msg: String): StylePackExportResult.Failure = when {
        msg.contains("collision", ignoreCase = true) -> StylePackExportResult.Failure(
            "存在清洗后重名的自定义滤镜，无法打包。请重命名冲突的滤镜后再导出。",
            ErrorReason.STEM_COLLISION,
        )
        msg.contains("entry count", ignoreCase = true) -> StylePackExportResult.Failure(
            "整包文件条目数超过上限 $MAX_ZIP_ENTRIES（含说明、预设和 LUT 文件）。请减少一次导出的预设或内嵌滤镜数量。",
            ErrorReason.TOO_MANY_ITEMS,
        )
        msg.contains("total uncompressed size", ignoreCase = true) -> StylePackExportResult.Failure(
            "整包未压缩总大小超过 ${MAX_TOTAL_UNCOMPRESSED_BYTES / (1024 * 1024)}MB 上限。请减少内嵌自定义滤镜数量。",
            ErrorReason.TOTAL_TOO_LARGE,
        )
        msg.contains("Embedded .cube exceeds max entry size", ignoreCase = true) -> StylePackExportResult.Failure(
            "内嵌的自定义 .cube 文件超过单文件 ${MAX_CUBE_ENTRY_BYTES / (1024 * 1024)}MB 上限。",
            ErrorReason.CUBE_TOO_LARGE,
        )
        msg.contains("max entry size", ignoreCase = true) -> StylePackExportResult.Failure(
            "预设或拍摄档位 JSON 数据超过单文件 ${MAX_CUBE_ENTRY_BYTES / (1024 * 1024)}MB 上限，请先精简内容。",
            ErrorReason.ENTRY_TOO_LARGE,
        )
        msg.contains("must not be blank", ignoreCase = true) -> StylePackExportResult.Failure(
            "预设或拍摄档位中存在空白 ID / 基底字段，请先给预设命名并重新保存后再导出。",
            ErrorReason.INVALID_RECIPE_DATA,
        )
        else -> StylePackExportResult.Failure(
            "导出风格整包的数据校验未通过：$msg",
            ErrorReason.INVALID_RECIPE_DATA,
        )
    }
}

/** Maps a finished export into lightweight Compose state without ByteArray equality cost. */
fun StylePackExportCoordinator.StylePackExportResult.Success.toUiState(): StylePackExportCoordinator.UiState =
    StylePackExportCoordinator.UiState.Ready(
        suggestedFileName = suggestedFileName,
        zipByteCount = zipBytes.size,
        summary = summary,
        warnings = warnings,
    )
