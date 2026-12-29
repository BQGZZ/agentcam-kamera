package fam.agentcam.kamera.utils

/**
 * Process-local durable snapshot store for read-only hardware diagnostics.
 *
 * Pure JVM (zero Android imports) so behavior is directly unit-testable. Survives PLog.clearLogs()
 * and the 500-entry PLog ring-buffer eviction within the same process, so exported logs still carry
 * the latest AppLocale / LensProbe / ApertureProbe snapshots and failure reasons.
 *
 * Snapshot lines keep the regular PLog line prefixes ("I/AppLocale: ", "I/LensProbe: ",
 * "I/ApertureProbe: ") so existing log parsers / grep workflows keep working. JSON payloads must
 * come from ReadOnlyProbeReportBuilder (already sanitized); failure text is control-stripped and
 * length-bounded here. Never logs keys/tokens or touches outbound network.
 */
internal object DiagnosticProbeArchive {
    const val MAX_LENS_SNAPSHOTS: Int = 16
    const val MAX_APERTURE_SNAPSHOTS: Int = 16
    const val MAX_VENDOR_KEY_SNAPSHOTS: Int = 16
    const val MAX_FAILURE_RECORDS: Int = 16
    const val MAX_SNAPSHOT_CHARS: Int = 64_000
    const val MAX_SUMMARY_CHARS: Int = 512
    const val MAX_FAILURE_DETAIL_CHARS: Int = 200

    private const val SECTION_TITLE: String = "=== 持久探针快照（不受日志清空/淘汰影响，最新值） ==="
    private const val SECTION_NOTE: String =
        "说明: 以下为进程内已捕获的 AppLocale 与只读探针最新快照/失败摘要，实时日志队列清空或淘汰后仍会保留。"

    private val lock = Any()
    private var appLocaleLine: String? = null
    private var lensSummaryLine: String? = null
    private val lensSnapshots = LinkedHashMap<String, String>()
    private val apertureSnapshots = LinkedHashMap<String, String>()
    private val vendorKeySnapshots = LinkedHashMap<String, String>()
    private val failures = LinkedHashMap<String, String>()

    fun recordAppLocale(summary: String) {
        val line = "I/AppLocale: ${sanitizeSingleLine(summary, MAX_SUMMARY_CHARS)}"
        synchronized(lock) { appLocaleLine = line }
    }

    fun recordLensSummary(summary: String) {
        val line = "I/LensProbeSummary: ${sanitizeSingleLine(summary, MAX_SUMMARY_CHARS)}"
        synchronized(lock) { lensSummaryLine = line }
    }

    fun recordLensMetadata(cameraId: String, json: String) {
        val key = sanitizeKey(cameraId)
        if (json.length > MAX_SNAPSHOT_CHARS) {
            recordFailure(
                "lensSize:$key",
                "snapshot omitted: ${json.length} chars exceeds limit $MAX_SNAPSHOT_CHARS",
            )
            return
        }
        val line = "I/LensProbe: $json"
        synchronized(lock) {
            putAndTrim(lensSnapshots, key, line, MAX_LENS_SNAPSHOTS)
        }
    }

    fun recordApertureProbe(openCameraId: String, json: String) {
        val key = sanitizeKey(openCameraId)
        if (json.length > MAX_SNAPSHOT_CHARS) {
            recordFailure(
                "apertureSize:$key",
                "snapshot omitted: ${json.length} chars exceeds limit $MAX_SNAPSHOT_CHARS",
            )
            return
        }
        val line = "I/ApertureProbe: $json"
        synchronized(lock) {
            putAndTrim(apertureSnapshots, key, line, MAX_APERTURE_SNAPSHOTS)
        }
    }

    fun recordVendorKeys(cameraId: String, json: String) {
        val key = sanitizeKey(cameraId)
        if (json.length > MAX_SNAPSHOT_CHARS) {
            recordFailure(
                "vendorKeysSize:$key",
                "snapshot omitted: ${json.length} chars exceeds limit $MAX_SNAPSHOT_CHARS",
            )
            return
        }
        val line = "I/VendorKeys: $json"
        synchronized(lock) {
            putAndTrim(vendorKeySnapshots, key, line, MAX_VENDOR_KEY_SNAPSHOTS)
        }
    }

    fun recordFailure(scope: String, detail: String) {
        val cleanScope = sanitizeSingleLine(scope, 64).ifEmpty { "unknown" }
        val cleanDetail = sanitizeSingleLine(detail, MAX_FAILURE_DETAIL_CHARS)
        val line = "W/ProbeDiag: [$cleanScope] $cleanDetail"
        synchronized(lock) {
            putAndTrim(failures, cleanScope, line, MAX_FAILURE_RECORDS)
        }
    }

    fun hasAnySnapshot(): Boolean = synchronized(lock) {
        appLocaleLine != null || lensSummaryLine != null ||
            lensSnapshots.isNotEmpty() || apertureSnapshots.isNotEmpty() ||
            vendorKeySnapshots.isNotEmpty() || failures.isNotEmpty()
    }

    /** Deterministic order: AppLocale, LensProbeSummary, sorted LensProbe, sorted ApertureProbe, sorted VendorKeys, sorted failures. */
    fun snapshotLines(): List<String> = synchronized(lock) {
        buildList {
            appLocaleLine?.let { add(it) }
            lensSummaryLine?.let { add(it) }
            lensSnapshots.toSortedMap().values.forEach { add(it) }
            apertureSnapshots.toSortedMap().values.forEach { add(it) }
            vendorKeySnapshots.toSortedMap().values.forEach { add(it) }
            failures.toSortedMap().values.forEach { add(it) }
        }
    }

    /** Returns "" when no snapshot exists; otherwise a self-contained block ending with '\n'. */
    fun formatExportSection(): String {
        val lines = snapshotLines()
        if (lines.isEmpty()) return ""
        return buildString {
            appendLine(SECTION_TITLE)
            appendLine(SECTION_NOTE)
            lines.forEach { appendLine(it) }
        }
    }

    fun clearForTests() {
        synchronized(lock) {
            appLocaleLine = null
            lensSummaryLine = null
            lensSnapshots.clear()
            apertureSnapshots.clear()
            vendorKeySnapshots.clear()
            failures.clear()
        }
    }

    private fun putAndTrim(map: LinkedHashMap<String, String>, key: String, line: String, maxEntries: Int) {
        map.remove(key)
        map[key] = line
        while (map.size > maxEntries) {
            val eldest = map.keys.firstOrNull() ?: break
            map.remove(eldest)
        }
    }

    private fun sanitizeKey(raw: String): String =
        sanitizeSingleLine(raw, 64).ifEmpty { "unknown" }

    private fun sanitizeSingleLine(raw: String, maxChars: Int): String {
        val sb = StringBuilder(minOf(raw.length, maxChars * 2))
        for (ch in raw) {
            if (Character.isISOControl(ch)) {
                if (sb.isNotEmpty() && sb.last() != ' ') sb.append(' ')
            } else {
                sb.append(ch)
            }
        }
        val cleaned = sb.toString().trim().take(maxChars)
        // Avoid leaving a dangling UTF-16 high surrogate at the cut boundary.
        return if (cleaned.isNotEmpty() && Character.isHighSurrogate(cleaned.last())) {
            cleaned.dropLast(1)
        } else {
            cleaned
        }
    }
}
