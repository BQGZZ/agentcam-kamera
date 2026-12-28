package fam.agentcam.kamera.camera

import com.google.gson.GsonBuilder
import kotlin.math.abs

/**
 * Pure-Kotlin ranking and parsing model for AGT-HW-01 vendor aperture probing.
 *
 * Android callers pass plain key descriptors extracted from CameraCharacteristics / CaptureRequest
 * (names, type names and already-redacted string values); this object has zero Android imports so it
 * runs in local JVM unit tests. Probe reports never include privacy-sensitive keys.
 */
object ApertureVendorProbe {
    const val SCHEMA_VERSION: Int = 1
    const val MIN_PLAUSIBLE_APERTURE: Float = 0.8f
    const val MAX_PLAUSIBLE_APERTURE: Float = 32.0f
    private const val DEDUP_EPSILON: Float = 1e-3f

    private val privacyExcludeKeywords = listOf(
        "serial", "imei", "meid", "imsi", "iccid", "android_id", "androidid",
        "gps", "latitude", "longitude", "location", "altitude", "mac_address", "wifimac",
        "passport", "barcode"
    )

    private val strongApertureKeywords = listOf("aperture", "fnumber", "f_number")
    private val weakApertureKeywords = listOf("iris", "f_stop", "fstop")
    private val nubiaVendorHints = listOf("nubia", "zte", "redmagic")
    private val genericVendorHints = listOf("vendor", "priv", "custom", "qcom", "qti")

    data class KeyDescriptor(
        val name: String,
        val valueType: String,
        val isRequestKey: Boolean,
        val isCharacteristicsKey: Boolean,
        val currentValueText: String? = null,
    )

    data class RankedCandidate(
        val name: String,
        val valueType: String,
        val isRequestKey: Boolean,
        val isCharacteristicsKey: Boolean,
        val score: Int,
        val reasons: List<String>,
        val currentValueText: String? = null,
    )

    data class ApertureProbeReport(
        val schemaVersion: Int = SCHEMA_VERSION,
        val deviceModel: String? = null,
        val scannedKeyCount: Int,
        val filteredPrivacyKeyCount: Int,
        val candidates: List<RankedCandidate>,
    ) {
        fun toJson(): String = GsonBuilder().disableHtmlEscaping().serializeNulls().create().toJson(this)
    }

    fun isPrivacySensitiveKey(name: String): Boolean {
        val lower = name.lowercase()
        return privacyExcludeKeywords.any { it in lower }
    }

    fun isApertureRelatedKey(name: String): Boolean {
        if (isPrivacySensitiveKey(name)) return false
        val lower = name.lowercase()
        return strongApertureKeywords.any { it in lower } || weakApertureKeywords.any { it in lower }
    }

    fun buildReport(deviceModel: String?, keys: List<KeyDescriptor>): ApertureProbeReport {
        val distinctByName = LinkedHashMap<String, KeyDescriptor>()
        for (key in keys) {
            val existing = distinctByName[key.name]
            if (existing == null) {
                distinctByName[key.name] = key
            } else {
                distinctByName[key.name] = key.copy(
                    isRequestKey = existing.isRequestKey || key.isRequestKey,
                    isCharacteristicsKey = existing.isCharacteristicsKey || key.isCharacteristicsKey,
                    currentValueText = key.currentValueText ?: existing.currentValueText,
                )
            }
        }
        val filteredPrivacyCount = distinctByName.keys.count { isPrivacySensitiveKey(it) }
        val ranked = distinctByName.values
            .filter { isApertureRelatedKey(it.name) }
            .map { scoreCandidate(it) }
            .sortedWith(compareByDescending<RankedCandidate> { it.score }.thenBy { it.name })

        return ApertureProbeReport(
            deviceModel = deviceModel?.takeIf { it.isNotBlank() && !isPrivacySensitiveKey(it) },
            scannedKeyCount = distinctByName.size,
            filteredPrivacyKeyCount = filteredPrivacyCount,
            candidates = ranked,
        )
    }

    private fun scoreCandidate(key: KeyDescriptor): RankedCandidate {
        val lower = key.name.lowercase()
        val reasons = mutableListOf<String>()
        var score = 0

        when {
            strongApertureKeywords.any { it in lower } -> {
                score += 40
                reasons += "命中光圈主关键词"
            }
            weakApertureKeywords.any { it in lower } -> {
                score += 25
                reasons += "命中 iris/fstop 关键词"
            }
        }

        if (nubiaVendorHints.any { it in lower }) {
            score += 25
            reasons += "努比亚/中兴/红魔命名空间"
        } else if (genericVendorHints.any { it in lower }) {
            score += 12
            reasons += "厂商私有命名特征"
        }

        if (!lower.startsWith("android.")) {
            score += 10
            reasons += "非标准 android.* 前缀（疑似私有键）"
        } else {
            score -= 15
            reasons += "标准 android.* 键（仅作对照）"
        }

        if (key.isRequestKey && key.isCharacteristicsKey) {
            score += 15
            reasons += "同时在 Characteristics 与 Request 键集合中（可写候选）"
        } else if (key.isRequestKey) {
            score += 8
            reasons += "存在于 Request 键集合"
        } else if (key.isCharacteristicsKey) {
            reasons += "仅存在于 Characteristics（只读属性可能较大）"
        }

        val typeLower = key.valueType.lowercase()
        when {
            // Check arrays/lists first so float[] / double[] / Integer[] are not swallowed as scalars
            typeLower.contains("[]") || typeLower.contains("array") || typeLower.contains("list") -> {
                score += 6
                reasons += "数组/列表类型（可能为档位表）"
            }
            typeLower.contains("float") || typeLower.contains("double") || typeLower.contains("integer") || typeLower == "int" -> {
                score += 10
                reasons += "数值类型 ${key.valueType}"
            }
        }

        val stops = parsePlausibleApertureStopsFromText(key.currentValueText)
        if (stops.isNotEmpty()) {
            score += 15
            reasons += "当前值落在合理光圈物理区间 ${MIN_PLAUSIBLE_APERTURE}..${MAX_PLAUSIBLE_APERTURE}"
        }

        return RankedCandidate(
            name = key.name,
            valueType = key.valueType,
            isRequestKey = key.isRequestKey,
            isCharacteristicsKey = key.isCharacteristicsKey,
            score = score,
            reasons = reasons,
            currentValueText = key.currentValueText,
        )
    }

    /**
     * Strictly parses numeric list strings such as "[1.59, 2.0, 2.8, 4.0]" or "1.59".
     * Rejects mixed label strings like "mode 1" so unrelated integers are never treated as F-numbers.
     */
    fun parsePlausibleApertureStopsFromText(text: String?): List<Float> {
        if (text.isNullOrBlank()) return emptyList()
        var body = text.trim()
        if (body.startsWith("[") && body.endsWith("]")) {
            body = body.substring(1, body.length - 1).trim()
        } else if (body.startsWith("(") && body.endsWith(")")) {
            body = body.substring(1, body.length - 1).trim()
        }
        if (body.isEmpty()) return emptyList()
        val tokens = body.split(',', ' ', '\t', '\n', '\r').filter { it.isNotBlank() }
        if (tokens.isEmpty()) return emptyList()
        val parsed = ArrayList<Float>(tokens.size)
        for (token in tokens) {
            val value = token.toFloatOrNull() ?: return emptyList()
            parsed.add(value)
        }
        return normalizeApertureStops(parsed)
    }

    fun normalizeApertureStops(rawValues: Collection<Number>): List<Float> {
        val valid = rawValues
            .map { it.toFloat() }
            .filter { it.isFinite() && it >= MIN_PLAUSIBLE_APERTURE && it <= MAX_PLAUSIBLE_APERTURE }
            .sorted()
        val result = ArrayList<Float>()
        for (v in valid) {
            if (result.isEmpty() || abs(v - result.last()) > DEDUP_EPSILON) {
                result.add(v)
            }
        }
        return result
    }
}
