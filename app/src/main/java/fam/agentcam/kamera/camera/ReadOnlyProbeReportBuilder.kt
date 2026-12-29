package fam.agentcam.kamera.camera

import com.google.gson.GsonBuilder
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import kotlin.math.round
import kotlin.math.sqrt

/**
 * Pure-JVM report formatting, key merging and value sanitization for read-only hardware diagnostics.
 *
 * Zero Android imports so unit tests run on plain JVM. Never calls CaptureRequest.Builder.set and never
 * formats non-numeric vendor strings into output JSON (replaced with NON_NUMERIC_PLACEHOLDER).
 */
object ReadOnlyProbeReportBuilder {

    const val SCHEMA_VERSION: Int = 1
    const val DEFAULT_MAX_REQUEST_CANDIDATES: Int = 24
    const val DEFAULT_MAX_SESSION_CANDIDATES: Int = 12
    const val DEFAULT_MAX_VENDOR_KEY_NAMES: Int = 160
    const val MAX_VALUE_TEXT_LENGTH: Int = 80
    const val NON_NUMERIC_PLACEHOLDER: String = "<non-numeric>"
    private const val MAX_ARRAY_ITEMS_IN_TEXT: Int = 24
    private const val FULL_FRAME_DIAGONAL_MM: Double = 43.2666

    private val gson = GsonBuilder().disableHtmlEscaping().serializeNulls().create()

    enum class KeyKind(
        val wireName: String,
        val isSessionOnly: Boolean,
        val isRepeatingRequest: Boolean,
        val isCharacteristic: Boolean,
    ) {
        CHAR("char", isSessionOnly = false, isRepeatingRequest = false, isCharacteristic = true),
        REQUEST("req", isSessionOnly = false, isRepeatingRequest = true, isCharacteristic = false),
        CHAR_AND_REQUEST("req+char", isSessionOnly = false, isRepeatingRequest = true, isCharacteristic = true),
        SESSION_REQUEST("sessionReq", isSessionOnly = true, isRepeatingRequest = false, isCharacteristic = false),
        SESSION_CHAR("sessionChar", isSessionOnly = true, isRepeatingRequest = false, isCharacteristic = true),
    }

    data class RawKeyEntry(
        val name: String,
        val valueType: String,
        val kind: KeyKind,
        val rawValue: String? = null,
    )

    data class LensMetadata(
        val cameraId: String,
        val hardwareLevel: Int? = null,
        val focalLengthsMm: List<Float> = emptyList(),
        val physicalSizeMm: List<Float>? = null,
        val activeArray: List<Int>? = null,
        val preCorrectionActiveArray: List<Int>? = null,
        val pixelArray: List<Int>? = null,
        val zoomRatioRange: List<Float>? = null,
        val minFocusDiopters: Float? = null,
        val apertures: List<Float> = emptyList(),
        val opticalStabilizationModes: List<Int> = emptyList(),
        val afModes: List<Int> = emptyList(),
        val physicalCameraIds: List<String> = emptyList(),
    )

    private data class MergedKey(
        val name: String,
        var valueType: String,
        var kind: KeyKind,
        var sanitizedValue: String?,
    )

    fun friendlyTypeName(type: Class<*>?): String {
        if (type == null) return "unknown"
        if (type.isArray) {
            val component = type.componentType
            val componentName = if (component?.isArray == true) {
                friendlyTypeName(component).removeSuffix("[]")
            } else {
                component?.simpleName?.takeIf { it.isNotBlank() } ?: component?.name.orUnknown()
            }
            return "$componentName[]"
        }
        return type.simpleName.takeIf { it.isNotBlank() } ?: type.name
    }

    fun valueTypeName(value: Any?): String = friendlyTypeName(value?.javaClass)

    /** Array-aware value formatting so float[] / int[] never degrade into identity hash strings like "[F@1a2b". */
    fun valueToText(value: Any?): String? = when (value) {
        null -> null
        is FloatArray -> value.take(MAX_ARRAY_ITEMS_IN_TEXT).joinToString(", ", "[", "]")
        is DoubleArray -> value.take(MAX_ARRAY_ITEMS_IN_TEXT).joinToString(", ", "[", "]")
        is IntArray -> value.take(MAX_ARRAY_ITEMS_IN_TEXT).joinToString(", ", "[", "]")
        is LongArray -> value.take(MAX_ARRAY_ITEMS_IN_TEXT).joinToString(", ", "[", "]")
        is ByteArray -> value.take(MAX_ARRAY_ITEMS_IN_TEXT).joinToString(", ", "[", "]")
        is ShortArray -> value.take(MAX_ARRAY_ITEMS_IN_TEXT).joinToString(", ", "[", "]")
        is BooleanArray -> value.take(MAX_ARRAY_ITEMS_IN_TEXT).joinToString(", ", "[", "]")
        is Array<*> -> value.take(MAX_ARRAY_ITEMS_IN_TEXT).joinToString(", ", "[", "]") { it.toString() }
        is Collection<*> -> value.take(MAX_ARRAY_ITEMS_IN_TEXT).joinToString(", ", "[", "]") { it.toString() }
        else -> value.toString().take(MAX_VALUE_TEXT_LENGTH * 3)
    }

    /**
     * Keeps only numeric / numeric-array literals (digits and basic numeric punctuation). Any alphabetic
     * or non-printable content (apart from scientific-notation e/E) becomes NON_NUMERIC_PLACEHOLDER so
     * vendor strings can never leak through a plausible-looking key name.
     */
    fun sanitizeNumericValueText(raw: String?): String? {
        val trimmed = raw?.trim().orEmpty()
        if (trimmed.isEmpty()) return null
        var hasDigit = false
        for (ch in trimmed) {
            when (ch) {
                in '0'..'9' -> hasDigit = true
                '.', ',', '+', '-', '[', ']', '(', ')', ':', ' ', '\t', 'e', 'E' -> Unit
                else -> return NON_NUMERIC_PLACEHOLDER
            }
        }
        if (!hasDigit) return NON_NUMERIC_PLACEHOLDER
        return trimmed.take(MAX_VALUE_TEXT_LENGTH)
    }

    fun buildApertureProbeJson(
        openCameraId: String,
        entries: List<RawKeyEntry>,
        maxRequestCandidates: Int = DEFAULT_MAX_REQUEST_CANDIDATES,
        maxSessionCandidates: Int = DEFAULT_MAX_SESSION_CANDIDATES,
    ): String {
        require(maxRequestCandidates >= 0) { "maxRequestCandidates must be >= 0" }
        require(maxSessionCandidates >= 0) { "maxSessionCandidates must be >= 0" }

        val mergedByBucket = LinkedHashMap<String, MergedKey>()
        for (entry in entries) {
            if (entry.name.isBlank()) continue
            val bucketPrefix = if (entry.kind.isSessionOnly) "S|" else "N|"
            val mapKey = bucketPrefix + entry.name
            val sanitized = sanitizeNumericValueText(entry.rawValue)
            val existing = mergedByBucket[mapKey]
            if (existing == null) {
                mergedByBucket[mapKey] = MergedKey(entry.name, entry.valueType, entry.kind, sanitized)
            } else {
                existing.kind = mergeKind(existing.kind, entry.kind)
                if (existing.valueType == "unknown" && entry.valueType != "unknown") {
                    existing.valueType = entry.valueType
                }
                val currentIsPlaceholder = existing.sanitizedValue == null ||
                    existing.sanitizedValue == NON_NUMERIC_PLACEHOLDER
                val nextIsBetter = candidateValBetter(sanitized)
                if (currentIsPlaceholder && nextIsBetter) {
                    existing.sanitizedValue = sanitized
                }
            }
        }

        val distinctNames = mergedByBucket.values.map { it.name }.toSet()
        val privacyFilteredCount = distinctNames.count { ApertureVendorProbe.isPrivacySensitiveKey(it) }

        val nonSession = mergedByBucket.filterKeys { it.startsWith("N|") }.values.toList()
        val session = mergedByBucket.filterKeys { it.startsWith("S|") }.values.toList()

        val nonSessionDescriptors = nonSession.map { m ->
            ApertureVendorProbe.KeyDescriptor(
                name = m.name,
                valueType = m.valueType,
                isRequestKey = m.kind.isRepeatingRequest,
                isCharacteristicsKey = m.kind.isCharacteristic,
                currentValueText = m.sanitizedValue,
            )
        }
        val nonSessionReport = ApertureVendorProbe.buildReport(null, nonSessionDescriptors)
        val nonSessionKindByName = nonSession.associate { it.name to it.kind.wireName }

        val sessionDescriptors = session.map { m ->
            ApertureVendorProbe.KeyDescriptor(
                name = m.name,
                valueType = m.valueType,
                isRequestKey = m.kind == KeyKind.SESSION_REQUEST,
                isCharacteristicsKey = m.kind == KeyKind.SESSION_CHAR,
                currentValueText = null,
            )
        }
        val sessionReport = ApertureVendorProbe.buildReport(null, sessionDescriptors)
        val sessionKindByName = session.associate { it.name to it.kind.wireName }

        val requestArray = JsonArray()
        nonSessionReport.candidates.take(maxRequestCandidates).forEach { c ->
            val obj = JsonObject()
            obj.addProperty("name", c.name)
            obj.addProperty("type", c.valueType)
            obj.addProperty("kind", nonSessionKindByName[c.name] ?: KeyKind.CHAR.wireName)
            obj.addProperty("score", c.score)
            obj.addProperty("value", c.currentValueText)
            requestArray.add(obj)
        }

        val sessionArray = JsonArray()
        sessionReport.candidates.take(maxSessionCandidates).forEach { c ->
            val obj = JsonObject()
            obj.addProperty("name", c.name)
            obj.addProperty("type", c.valueType)
            obj.addProperty("kind", sessionKindByName[c.name] ?: KeyKind.SESSION_REQUEST.wireName)
            obj.addProperty("score", c.score)
            sessionArray.add(obj)
        }

        val root = JsonObject()
        root.addProperty("schema", SCHEMA_VERSION)
        root.addProperty("openCameraId", openCameraId)
        root.addProperty("scannedKeys", distinctNames.size)
        root.addProperty("privacyFilteredKeys", privacyFilteredCount)
        root.addProperty("requestCandidateTotal", nonSessionReport.candidates.size)
        root.addProperty("sessionCandidateTotal", sessionReport.candidates.size)
        root.add("requestCandidates", requestArray)
        root.add("sessionCandidates", sessionArray)
        return gson.toJson(root)
    }

    fun buildLensMetadataJson(meta: LensMetadata): String {
        val root = JsonObject()
        root.addProperty("cameraId", meta.cameraId)
        root.addProperty("hardwareLevel", meta.hardwareLevel)

        val focalArray = JsonArray()
        meta.focalLengthsMm.forEach { focalArray.add(r3(it)) }
        root.add("focalLengthsMm", focalArray)

        val physicalW = meta.physicalSizeMm?.getOrNull(0)
        val physicalH = meta.physicalSizeMm?.getOrNull(1)
        val sensorDiag = if (physicalW != null && physicalH != null && physicalW > 0f && physicalH > 0f) {
            sqrt(physicalW.toDouble() * physicalW + physicalH.toDouble() * physicalH)
        } else {
            0.0
        }

        val eq35Array = JsonArray()
        if (sensorDiag > 0.0 && meta.focalLengthsMm.isNotEmpty()) {
            meta.focalLengthsMm.forEach { f ->
                if (f.isFinite() && f > 0f) {
                    eq35Array.add(r2(f.toDouble() * FULL_FRAME_DIAGONAL_MM / sensorDiag))
                }
            }
            root.add("eq35mmFromEachFocal", eq35Array)
        } else {
            root.add("eq35mmFromEachFocal", null)
        }

        root.add("physicalSizeMm", floatListJson(meta.physicalSizeMm, 3))
        root.add("activeArray", intListJson(meta.activeArray))
        root.add("preCorrActiveArray", intListJson(meta.preCorrectionActiveArray))
        root.add("pixelArray", intListJson(meta.pixelArray))
        root.add("zoomRatioRange", floatListJson(meta.zoomRatioRange, 3))
        root.addProperty("minFocusDiopters", meta.minFocusDiopters?.takeIf { it.isFinite() }?.let { r3(it) })
        val minFocusCm = meta.minFocusDiopters
            ?.takeIf { it.isFinite() && it > 0f }
            ?.let { r2(100.0 / it.toDouble()) }
        root.addProperty("minFocusCm", minFocusCm)

        val aperturesArray = JsonArray()
        meta.apertures.forEach { aperturesArray.add(r3(it)) }
        root.add("apertures", aperturesArray)
        root.add("oisModes", intListJson(meta.opticalStabilizationModes))
        root.add("afModes", intListJson(meta.afModes))

        val physIdsArray = JsonArray()
        meta.physicalCameraIds.forEach { physIdsArray.add(it) }
        root.add("physicalIds", physIdsArray)
        return gson.toJson(root)
    }

    /**
     * Emits a compact single-line JSON listing ONLY non-`android.*` vendor key names
     * (characteristics / capture request / session) after privacy filtering.
     *
     * Strictly emits ZERO key values so OEM strings/serials can never leak, while allowing
     * one-shot verification of whether a device hides aperture or optical controls under a
     * non-standard vendor namespace (e.g., on logical multi-cam IDs such as Z70U cam=4).
     */
    fun buildVendorKeyNamesJson(
        cameraId: String,
        charKeyNames: Collection<String>,
        requestKeyNames: Collection<String>,
        sessionKeyNames: Collection<String>,
        maxKeysPerBucket: Int = DEFAULT_MAX_VENDOR_KEY_NAMES,
    ): String {
        require(maxKeysPerBucket >= 0) { "maxKeysPerBucket must be >= 0" }

        fun filterVendor(raw: Collection<String>): List<String> = raw.asSequence()
            .map { it.trim() }
            .filter {
                it.isNotEmpty() &&
                    !it.lowercase().startsWith("android.") &&
                    !ApertureVendorProbe.isPrivacySensitiveKey(it)
            }
            .distinct()
            .sorted()
            .toList()

        val charVendor = filterVendor(charKeyNames)
        val reqVendor = filterVendor(requestKeyNames)
        val sessionVendor = filterVendor(sessionKeyNames)

        val allDistinctPrivacy = (charKeyNames + requestKeyNames + sessionKeyNames)
            .asSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() && !it.lowercase().startsWith("android.") }
            .distinct()
            .count { ApertureVendorProbe.isPrivacySensitiveKey(it) }
        val allDistinctVendor = (charVendor + reqVendor + sessionVendor).distinct().size

        fun toJsonArray(list: List<String>): JsonArray {
            val arr = JsonArray()
            list.take(maxKeysPerBucket).forEach { arr.add(it) }
            return arr
        }

        val root = JsonObject()
        root.addProperty("schema", SCHEMA_VERSION)
        root.addProperty("cameraId", cameraId)
        root.addProperty("totalVendorKeys", allDistinctVendor)
        root.addProperty("privacyFilteredKeys", allDistinctPrivacy)
        root.addProperty("charTotal", charVendor.size)
        root.addProperty("reqTotal", reqVendor.size)
        root.addProperty("sessionTotal", sessionVendor.size)
        root.add("charKeys", toJsonArray(charVendor))
        root.add("reqKeys", toJsonArray(reqVendor))
        root.add("sessionKeys", toJsonArray(sessionVendor))
        return gson.toJson(root)
    }

    private fun candidateValBetter(value: String?): Boolean =
        value != null && value != NON_NUMERIC_PLACEHOLDER

    private fun mergeKind(a: KeyKind, b: KeyKind): KeyKind {
        if (a.isSessionOnly || b.isSessionOnly) {
            return if (a == KeyKind.SESSION_REQUEST || b == KeyKind.SESSION_REQUEST) {
                KeyKind.SESSION_REQUEST
            } else {
                KeyKind.SESSION_CHAR
            }
        }
        val req = a.isRepeatingRequest || b.isRepeatingRequest
        val ch = a.isCharacteristic || b.isCharacteristic
        return when {
            req && ch -> KeyKind.CHAR_AND_REQUEST
            req -> KeyKind.REQUEST
            else -> KeyKind.CHAR
        }
    }

    private fun floatListJson(values: List<Float>?, decimals: Int): JsonArray? {
        if (values == null) return null
        val arr = JsonArray()
        values.forEach { v -> arr.add(if (decimals == 3) r3(v) else r2(v.toDouble())) }
        return arr
    }

    private fun intListJson(values: List<Int>?): JsonArray? {
        if (values == null) return null
        val arr = JsonArray()
        values.forEach { arr.add(it) }
        return arr
    }

    private fun r3(v: Float): Double = round(v.toDouble() * 1000.0) / 1000.0

    private fun r2(v: Double): Double = round(v * 100.0) / 100.0

    private fun String?.orUnknown(): String = if (this.isNullOrBlank()) "unknown" else this
}
