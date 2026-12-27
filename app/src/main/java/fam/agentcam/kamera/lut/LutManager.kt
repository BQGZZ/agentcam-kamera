package fam.agentcam.kamera.lut

import android.content.Context
import android.util.LruCache
import fam.agentcam.kamera.utils.PLog
import java.io.File

/**
 * Clean-room LUT manager loading built-in Apache-2.0 LUT assets and user-imported
 * L1 .cube/.plut files from app-private storage (zero MGC / VIP / Room coupling).
 */
class LutManager(private val context: Context) {

    companion object {
        private const val TAG = "LutManager"
        private const val CACHE_SIZE = 5
        private const val BUILT_IN_LUT_FOLDER = "luts"
        private const val CUSTOM_LUT_DIR = "custom_luts"
    }

    private val lutCache = LruCache<String, LutConfig>(CACHE_SIZE)
    private var availableLuts: List<LutInfo> = emptyList()

    fun initialize() {
        val builtInLuts = runCatching {
            LutParser.listAvailableLuts(context, BUILT_IN_LUT_FOLDER)
        }.onFailure {
            PLog.w(TAG, "Failed listing built-in LUTs", it)
        }.getOrDefault(emptyList())

        val customLuts = listCustomLuts()
        val allLuts = (customLuts + builtInLuts).distinctBy { it.id }

        availableLuts = allLuts.map { lut ->
            val encoding = if (lut.fileName.isBlank()) null else runCatching {
                val input = if (lut.isBuiltIn) context.assets.open(lut.fileName)
                else File(lut.fileName).inputStream()
                input.use(LutParser::readInputEncoding)
            }.getOrNull()
            lut.copy(
                isVip = false,
                inputCurve = encoding?.first,
                inputColorSpace = encoding?.second,
            )
        }
        PLog.d(TAG, "Loaded ${availableLuts.size} LUTs (${customLuts.size} custom, ${builtInLuts.size} built-in)")
    }

    private fun listCustomLuts(): List<LutInfo> {
        val dir = File(context.filesDir, CUSTOM_LUT_DIR)
        if (!dir.isDirectory) return emptyList()
        return dir.listFiles().orEmpty()
            .filter { it.isFile && (it.name.endsWith(".cube", true) || it.name.endsWith(".plut", true)) }
            .sortedBy { it.name.lowercase() }
            .map { file ->
                val stem = file.nameWithoutExtension
                LutInfo(
                    id = "custom_$stem",
                    nameMap = mapOf("en" to stem, "zh" to stem),
                    fileName = file.absolutePath,
                    isBuiltIn = false,
                    category = "custom",
                )
            }
    }

    fun getAvailableLuts(): List<LutInfo> = availableLuts

    fun getLutInfo(id: String): LutInfo? = availableLuts.find { it.id == id }

    fun loadLut(id: String): LutConfig? {
        lutCache.get(id)?.let { return it }
        val info = getLutInfo(id) ?: return null
        return try {
            val stream = if (info.isBuiltIn) context.assets.open(info.fileName)
            else File(info.fileName).inputStream()
            stream.use { input ->
                val config = if (info.fileName.endsWith(".cube", ignoreCase = true)) {
                    CubeLutParser.parse(input)
                } else {
                    LutParser.parse(input, info.getName())
                }
                config.takeIf { it.isValid() }?.also { lutCache.put(id, it) }
            }
        } catch (t: Throwable) {
            PLog.e(TAG, "Failed to load LUT $id", t)
            null
        }
    }

    fun importCustomCube(displayName: String, bytes: ByteArray): LutInfo? {
        if (bytes.isEmpty()) return null
        val validConfig = runCatching {
            CubeLutParser.parse(bytes.inputStream())
        }.getOrNull()?.takeIf { it.isValid() } ?: return null

        val rawStem = displayName.substringAfterLast('/').substringAfterLast('\\')
            .substringBeforeLast('.')
        val safeStem = rawStem.replace(Regex("[^a-zA-Z0-9_\\-\\u4e00-\\u9fa5]+"), "_")
            .trim('_')
            .ifEmpty { "imported_lut_${System.currentTimeMillis()}" }
            .take(48)

        val dir = File(context.filesDir, CUSTOM_LUT_DIR)
        if (!dir.isDirectory && !dir.mkdirs()) return null
        val target = File(dir, "$safeStem.cube")
        val tmp = File(dir, "$safeStem.cube.tmp")
        return try {
            tmp.outputStream().use { out ->
                out.write(bytes)
                out.fd.sync()
            }
            if (target.exists()) target.delete()
            if (!tmp.renameTo(target)) {
                tmp.copyTo(target, overwrite = true)
                tmp.delete()
            }
            val lutId = "custom_$safeStem"
            lutCache.put(lutId, validConfig)
            initialize()
            getLutInfo(lutId)
        } catch (t: Throwable) {
            tmp.delete()
            PLog.e(TAG, "Failed importing custom .cube LUT: $displayName", t)
            null
        }
    }

    fun clearCache() {
        lutCache.evictAll()
    }
}
