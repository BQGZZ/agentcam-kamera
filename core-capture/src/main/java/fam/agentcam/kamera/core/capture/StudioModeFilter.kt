// SPDX-FileCopyrightText: 2026 AgentKamera Contributors
// SPDX-License-Identifier: Apache-2.0

package fam.agentcam.kamera.core.capture

import fam.agentcam.kamera.core.settings.KameraMode

/** Origin of a photo in Studio; UNKNOWN covers untagged history and external ACTION_SEND imports. */
enum class StudioCaptureOrigin { SNAP, PRO, UNKNOWN }

/**
 * Studio mode filter: 「全部 / 瞬拍 / 专业」.
 * UNKNOWN (untagged history, external ACTION_SEND imports, corrupt/conflicting tags) matches ONLY [StudioModeFilter.ALL].
 * Physical files remain in the single shared Pictures/Kamera folder — never split into separate albums.
 */
enum class StudioModeFilter { ALL, SNAP, PRO }

data class StudioFilterCounts(
    val all: Int,
    val snap: Int,
    val pro: Int,
    val unknown: Int,
) {
    val total: Int get() = all

    fun countFor(filter: StudioModeFilter): Int = when (filter) {
        StudioModeFilter.ALL -> all
        StudioModeFilter.SNAP -> snap
        StudioModeFilter.PRO -> pro
    }
}

object StudioModeFilterLogic {
    fun matches(origin: StudioCaptureOrigin, filter: StudioModeFilter): Boolean = when (filter) {
        StudioModeFilter.ALL -> true // UNKNOWN intentionally visible under ALL only
        StudioModeFilter.SNAP -> origin == StudioCaptureOrigin.SNAP
        StudioModeFilter.PRO -> origin == StudioCaptureOrigin.PRO
    }

    fun <T> filter(
        items: List<T>,
        filter: StudioModeFilter,
        originOf: (T) -> StudioCaptureOrigin,
    ): List<T> = items.filter { matches(originOf(it), filter) }

    /** Single-pass counts; invariant `all == snap + pro + unknown` always holds. */
    fun <T> countByFilter(
        items: List<T>,
        originOf: (T) -> StudioCaptureOrigin,
    ): StudioFilterCounts {
        var all = 0
        var snap = 0
        var pro = 0
        var unknown = 0
        for (item in items) {
            all++
            when (originOf(item)) {
                StudioCaptureOrigin.SNAP -> snap++
                StudioCaptureOrigin.PRO -> pro++
                StudioCaptureOrigin.UNKNOWN -> unknown++
            }
        }
        return StudioFilterCounts(all = all, snap = snap, pro = pro, unknown = unknown)
    }
}

/**
 * Pure-JVM metadata tag codec and 「全部 / 瞬拍 / 专业」 filter for Studio (Task 4, AGENT_CHARTER §4).
 *
 * Physical files remain in a single shared Pictures/Kamera folder (never split albums).
 * Tag protocol v1 is a pure printable ASCII token inside EXIF UserComment (tag 0x9286, UNDEFINED):
 *   KAMERA_MODE:v1:SNAP   or   KAMERA_MODE:v1:PRO
 * - Carries ZERO privacy fields: no GPS, timestamp, device ID, serial number, prompt or user key.
 * - UNKNOWN origin is NEVER written as a tag; writing UNKNOWN / merging UNKNOWN leaves files untagged.
 * - Reading tolerates surrounding non-Kamera text (merges without destroying existing ASCII notes),
 *   rejects look-alike tokens ("MYKAMERA_MODE..."), future versions (v2) and conflicting SNAP+PRO tags
 *   by classifying them as UNKNOWN (visible ONLY under 「全部」).
 *
 * Verified against AndroidX ExifInterface source (1.4.x):
 * - setAttribute(TAG_USER_COMMENT, value) on UNDEFINED writes value.getBytes(ASCII) verbatim (no auto
 *   8-byte header, non-ASCII chars become '?'), when formatIfUndefined == IFD_UNDEFINED_FORMAT_NONE.
 * - getAttribute(TAG_USER_COMMENT) strips exactly "ASCII\0\0\0" (8 bytes) if present, then reads chars
 *   up to the first NUL byte (non-ASCII bytes >=128 would be mangled, so we always encode pure ASCII).
 * Use [StudioModeTagCodec.writeTagForAndroidxSetAttribute] for ExifInterface.setAttribute, and
 * [StudioModeTagCodec.encodeExifBytes] / [StudioModeTagCodec.decodeExifBytes] for raw TIFF/DNG tag 0x9286.
 */
object StudioModeTagCodec {

    const val TAG_NAME_EXIF: String = "UserComment" // ExifInterface.TAG_USER_COMMENT / tag 0x9286
    const val TAG_TOKEN_PREFIX: String = "KAMERA_MODE:"
    const val V1_SNAP_TOKEN: String = "KAMERA_MODE:v1:SNAP"
    const val V1_PRO_TOKEN: String = "KAMERA_MODE:v1:PRO"

    private val ASCII_HEADER = byteArrayOf(0x41, 0x53, 0x43, 0x49, 0x49, 0, 0, 0) // "ASCII\0\0\0"
    private val UNICODE_HEADER = byteArrayOf(0x55, 0x4E, 0x49, 0x43, 0x4F, 0x44, 0x45, 0) // "UNICODE\0"

    private val V1_TOKEN_REGEX =
        Regex("(?<![A-Za-z0-9_])KAMERA_MODE:v1:(SNAP|PRO)(?![A-Za-z0-9_])")
    private val ANY_KNOWN_SHAPE_TOKEN_REGEX =
        Regex("(?<![A-Za-z0-9_])KAMERA_MODE:v\\d+:(?:SNAP|PRO)(?![A-Za-z0-9_])")

    fun tokenFor(origin: StudioCaptureOrigin): String? = when (origin) {
        StudioCaptureOrigin.SNAP -> V1_SNAP_TOKEN
        StudioCaptureOrigin.PRO -> V1_PRO_TOKEN
        StudioCaptureOrigin.UNKNOWN -> null
    }

    fun fromKameraMode(mode: KameraMode): StudioCaptureOrigin = when (mode) {
        KameraMode.SNAP -> StudioCaptureOrigin.SNAP
        KameraMode.PRO -> StudioCaptureOrigin.PRO
    }

    /** Encodes the value returned by ExifInterface.getAttribute(TAG_USER_COMMENT) into an origin. */
    fun readOriginFromUserComment(userComment: String?): StudioCaptureOrigin {
        if (userComment.isNullOrBlank()) return StudioCaptureOrigin.UNKNOWN
        val distinctModes = V1_TOKEN_REGEX.findAll(userComment)
            .map { it.groupValues[1] }
            .distinct()
            .toList()
        // Zero matches, or conflicting SNAP + PRO tags from external/merged files -> UNKNOWN (safe).
        if (distinctModes.size != 1) return StudioCaptureOrigin.UNKNOWN
        return when (distinctModes.first()) {
            "SNAP" -> StudioCaptureOrigin.SNAP
            "PRO" -> StudioCaptureOrigin.PRO
            else -> StudioCaptureOrigin.UNKNOWN
        }
    }

    /**
     * Merges a Kamera tag into an existing UserComment body (no header), preserving surrounding text.
     * For UNKNOWN returns [existing] untouched (never pollutes external/untagged photos with markers).
     */
    fun mergeIntoUserComment(
        existingUserCommentBody: String?,
        origin: StudioCaptureOrigin,
    ): String {
        val token = tokenFor(origin) ?: return existingUserCommentBody.orEmpty()
        val existing = existingUserCommentBody.orEmpty()
            .replace(ANY_KNOWN_SHAPE_TOKEN_REGEX, "")
            .replace(Regex(" {2,}"), " ")
            .trim(' ', '|', '\r', '\n', '\u0000')
        return if (existing.isEmpty()) token else "$existing $token"
    }

    /**
     * Full wrapper for ExifInterface.setAttribute(TAG_USER_COMMENT, value):
     * returns null when origin==UNKNOWN (caller MUST skip setAttribute so original comment is untouched).
     * Otherwise returns "ASCII\u0000\u0000\u0000" + printable-ASCII body + "\u0000".
     */
    fun writeTagForAndroidxSetAttribute(
        existingGetAttributeValue: String?,
        origin: StudioCaptureOrigin,
    ): String? {
        if (origin == StudioCaptureOrigin.UNKNOWN) return null
        val merged = mergeIntoUserComment(existingGetAttributeValue, origin)
        val asciiSafe = buildString(merged.length) {
            for (ch in merged) append(if (ch.code in 0x20..0x7E) ch else '?')
        }
        return "ASCII\u0000\u0000\u0000$asciiSafe\u0000"
    }

    /** Raw EXIF tag 0x9286 bytes for direct TIFF/DNG writes: ASCII\0\0\0 + token + NUL (null for UNKNOWN). */
    fun encodeExifBytes(origin: StudioCaptureOrigin): ByteArray? {
        val token = tokenFor(origin) ?: return null
        val body = token.toByteArray(Charsets.US_ASCII)
        return ASCII_HEADER + body + byteArrayOf(0)
    }

    /**
     * Decodes raw EXIF tag 0x9286 bytes (DNG/TIFF readers or byte-level JPEG segment tools).
     * Supports ASCII\0\0\0, UNICODE\0 (BOM or [tiffByteOrderBigEndian]), undefined 8xNUL/8xSPACE headers,
     * and headerless raw text (JIS header conservatively UNKNOWN). Body stops at first NUL byte.
     * Malformed/truncated payloads safely return UNKNOWN.
     */
    fun decodeExifBytes(
        bytes: ByteArray?,
        tiffByteOrderBigEndian: Boolean = true,
    ): StudioCaptureOrigin {
        if (bytes == null || bytes.isEmpty()) return StudioCaptureOrigin.UNKNOWN
        if (bytes.size >= 8 && bytes.copyOfRange(0, 8).contentEquals(ASCII_HEADER)) {
            val body = bytes.copyOfRange(8, bytes.size)
            return readOriginFromUserComment(singleByteAsciiString(body))
        }
        if (bytes.size >= 8 && bytes.copyOfRange(0, 8).contentEquals(UNICODE_HEADER)) {
            val body = bytes.copyOfRange(8, bytes.size)
            val decoded = decodeUnicodePayload(body, tiffByteOrderBigEndian)
                ?: return StudioCaptureOrigin.UNKNOWN
            return readOriginFromUserComment(decoded)
        }
        // JIS X 0208 header: double-byte codes fall in printable ASCII 0x21..0x7E and can spell false tokens;
        // we never decode JIS, so conservatively classify as UNKNOWN (visible only under ALL).
        if (bytes.size >= 8 && bytes[0] == 'J'.code.toByte() && bytes[1] == 'I'.code.toByte() &&
            bytes[2] == 'S'.code.toByte() && bytes[3].toInt() == 0
        ) {
            return StudioCaptureOrigin.UNKNOWN
        }
        val allZeroOrSpace = bytes.size >= 8 &&
            (bytes.copyOfRange(0, 8).all { it.toInt() == 0 } || bytes.copyOfRange(0, 8).all { it.toInt() == 0x20 })
        if (allZeroOrSpace) {
            return readOriginFromUserComment(singleByteAsciiString(bytes.copyOfRange(8, bytes.size)))
        }
        return readOriginFromUserComment(singleByteAsciiString(bytes))
    }

    private fun singleByteAsciiString(bytes: ByteArray): String {
        // Cut at FIRST NUL byte, matching EXIF C-string semantics and AndroidX getAttribute loop.
        // Never scan past the terminator into trailing garbage / second tokens.
        val s = buildString(bytes.size) {
            for (b in bytes) {
                val u = b.toInt() and 0xFF
                if (u == 0) break
                append(u.toChar())
            }
        }
        return s
    }

    private fun decodeUnicodePayload(body: ByteArray, tiffBigEndian: Boolean): String? {
        var start = 0
        var charset = if (tiffBigEndian) Charsets.UTF_16BE else Charsets.UTF_16LE
        if (body.size >= 2) {
            val b0 = body[0].toInt() and 0xFF
            val b1 = body[1].toInt() and 0xFF
            when {
                b0 == 0xFE && b1 == 0xFF -> { charset = Charsets.UTF_16BE; start = 2 }
                b0 == 0xFF && b1 == 0xFE -> { charset = Charsets.UTF_16LE; start = 2 }
            }
        }
        val rest = body.size - start
        if (rest < 0 || rest % 2 != 0) return null // truncated odd-length UTF-16 -> reject to UNKNOWN
        val text = runCatching {
            String(body, start, rest, charset)
        }.getOrNull() ?: return null
        // Cut at first double-NUL code unit (standard UCS-2 terminator) then trim trailing NULs.
        val nulIdx = text.indexOf('\u0000')
        val cut = if (nulIdx >= 0) text.substring(0, nulIdx) else text
        return cut.trimEnd('\u0000')
    }
}
