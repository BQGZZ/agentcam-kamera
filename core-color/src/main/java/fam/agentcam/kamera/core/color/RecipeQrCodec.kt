// SPDX-FileCopyrightText: 2026 AgentKamera Contributors
// SPDX-License-Identifier: Apache-2.0

package fam.agentcam.kamera.core.color

import java.io.ByteArrayOutputStream
import java.math.BigDecimal
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.security.MessageDigest
import java.util.Locale

/**
 * Compact, deterministic, strict-decoding QR payload codec for Kamera color presets/recipes (Task 3).
 *
 * Format (protocol v1, pure JVM, zero third-party dependencies):
 *   kamera://r1?n=<name>[&b=<baseLutId>][&t=..][&ti=..][&c=..][&h=..][&s=..][&sa=..][&f=..][&g=..][&i=..]
 *
 * Canonicalization rules (make same payload -> byte-identical URI):
 * - Fixed query key order: n, b, t, ti, c, h, s, sa, f, g, i.
 * - Float parameters are range-clamped, rounded to 4 decimal places and trailing zeros stripped.
 * - Zero-valued 8 color params and default intensity 1.0 are omitted; null baseLutId is omitted.
 * - Strings use RFC 3986 unreserved chars directly and UTF-8 uppercase %HH for everything else.
 *
 * Local DB `id` is intentionally NOT encoded. [RecipeQrPayload.toColorRecipe] derives a deterministic
 * content-hash `recipe_qr_*` ID so importing the same QR twice naturally deduplicates by ID.
 */
object RecipeQrCodec {

    const val SCHEME_PREFIX: String = "kamera://"
    const val VERSION_AUTHORITY: String = "r1"
    const val URI_PREFIX: String = "kamera://r1?"
    const val MAX_NAME_CODE_POINTS: Int = 32

    /** Matches ColorRecipe.clamped() `.take(32)` (UTF-16 code units) so persisted recipes never rename/truncate. */
    const val MAX_NAME_UTF16_LENGTH: Int = 32
    const val MAX_BASE_LUT_CODE_POINTS: Int = 64
    const val MAX_URI_LENGTH: Int = 1024

    data class RecipeQrPayload(
        val name: String,
        val baseLutId: String? = null,
        val temperature: Float = 0f,
        val tint: Float = 0f,
        val contrast: Float = 0f,
        val highlights: Float = 0f,
        val shadows: Float = 0f,
        val saturation: Float = 0f,
        val fade: Float = 0f,
        val grain: Float = 0f,
        val recommendedIntensity: Float = 1f,
    ) {
        /**
         * Builds a ColorRecipe with deterministic content-hash ID (prefix recipe_, safe for customRecipesJson).
         * Note: recommendedIntensity is NOT a ColorRecipe field; the caller must apply it to the active look
         * intensity setting when selecting/applying the imported recipe.
         */
        fun toColorRecipe(id: String = deterministicRecipeId()): ColorRecipe = ColorRecipe(
            id = id,
            name = name,
            temperature = temperature,
            tint = tint,
            contrast = contrast,
            highlights = highlights,
            shadows = shadows,
            saturation = saturation,
            fade = fade,
            grain = grain,
            baseLutId = baseLutId,
        )

        fun deterministicRecipeId(): String {
            val canonical = RecipeQrCodec.encodeOrNull(this) ?: "invalid"
            val digest = MessageDigest.getInstance("SHA-256").digest(canonical.toByteArray(Charsets.UTF_8))
            val hex = digest.joinToString("") { "%02x".format(Locale.US, it) }.take(16)
            return "${ColorRecipe.RECIPE_ID_PREFIX}qr_$hex"
        }

        companion object {
            fun fromRecipe(recipe: ColorRecipe, recommendedIntensity: Float = 1f): RecipeQrPayload =
                RecipeQrPayload(
                    name = recipe.name,
                    baseLutId = recipe.baseLutId,
                    temperature = recipe.temperature,
                    tint = recipe.tint,
                    contrast = recipe.contrast,
                    highlights = recipe.highlights,
                    shadows = recipe.shadows,
                    saturation = recipe.saturation,
                    fade = recipe.fade,
                    grain = recipe.grain,
                    recommendedIntensity = recommendedIntensity,
                )
        }
    }

    enum class DecodeError {
        EMPTY_INPUT,
        WHITESPACE_PADDING,
        URI_TOO_LONG,
        BAD_SCHEME,
        BAD_VERSION,
        MALFORMED_URI,
        BAD_ENCODING,
        UNKNOWN_PARAM,
        DUPLICATE_PARAM,
        MISSING_NAME,
        BLANK_NAME,
        NAME_TOO_LONG,
        INVALID_NAME,
        INVALID_BASE_LUT,
        NON_NUMERIC_OR_NON_FINITE,
    }

    sealed interface DecodeResult {
        data class Success(val payload: RecipeQrPayload) : DecodeResult
        data class Failure(val error: DecodeError, val messageZh: String) : DecodeResult
    }

    /** Encodes payload deterministically. Throws IllegalArgumentException on invalid name or non-finite floats. */
    fun encode(payload: RecipeQrPayload): String {
        requireValidForEncode(payload)
        val pairs = ArrayList<Pair<String, String>>()
        pairs.add("n" to payload.name)
        payload.baseLutId?.let { pairs.add("b" to it) }

        addNonZero(pairs, "t", payload.temperature, -1f, 1f)
        addNonZero(pairs, "ti", payload.tint, -1f, 1f)
        addNonZero(pairs, "c", payload.contrast, -1f, 1f)
        addNonZero(pairs, "h", payload.highlights, -1f, 1f)
        addNonZero(pairs, "s", payload.shadows, -1f, 1f)
        addNonZero(pairs, "sa", payload.saturation, -1f, 1f)
        addNonZero(pairs, "f", payload.fade, 0f, 1f)
        addNonZero(pairs, "g", payload.grain, 0f, 1f)

        val intensityText = canonicalNumber(payload.recommendedIntensity, 0f, 1f)
        if (intensityText != "1") pairs.add("i" to intensityText)

        return URI_PREFIX + pairs.joinToString("&") { (k, v) -> "$k=${percentEncode(v)}" }
    }

    fun encodeOrNull(payload: RecipeQrPayload): String? =
        runCatching { encode(payload) }.getOrNull()

    fun decode(raw: String?): DecodeResult {
        if (raw.isNullOrBlank()) return fail(DecodeError.EMPTY_INPUT, "二维码内容为空。")
        if (raw != raw.trim()) return fail(DecodeError.WHITESPACE_PADDING, "二维码内容首尾存在多余空白字符。")
        if (raw.length > MAX_URI_LENGTH) return fail(DecodeError.URI_TOO_LONG, "二维码内容超长（超过 $MAX_URI_LENGTH 字符）。")
        if (!raw.startsWith(SCHEME_PREFIX)) {
            return fail(DecodeError.BAD_SCHEME, "不是 Kamera 配方二维码（须以 $SCHEME_PREFIX 开头）。")
        }
        val rest = raw.removePrefix(SCHEME_PREFIX)
        val qIndex = rest.indexOf('?')
        if (qIndex < 0) return fail(DecodeError.MALFORMED_URI, "二维码 URI 缺少参数段。")
        val authority = rest.substring(0, qIndex)
        if (authority != VERSION_AUTHORITY) {
            return fail(DecodeError.BAD_VERSION, "不支持的配方二维码版本「$authority」（当前仅支持 $VERSION_AUTHORITY）。")
        }
        val query = rest.substring(qIndex + 1)
        if (query.isEmpty() || '#' in query || '?' in query) {
            return fail(DecodeError.MALFORMED_URI, "二维码参数段为空或含有非法保留字符。")
        }

        val knownKeys = setOf("n", "b", "t", "ti", "c", "h", "s", "sa", "f", "g", "i")
        val values = HashMap<String, String>()
        for (segment in query.split('&')) {
            if (segment.isEmpty()) return fail(DecodeError.MALFORMED_URI, "二维码参数列表含有空段。")
            val eq = segment.indexOf('=')
            if (eq <= 0) return fail(DecodeError.MALFORMED_URI, "二维码参数段缺少键或等号。")
            val keyRaw = segment.substring(0, eq)
            val valRaw = segment.substring(eq + 1)
            val key = percentDecodeStrict(keyRaw)
                ?: return fail(DecodeError.BAD_ENCODING, "二维码参数键含有非法编码。")
            val value = percentDecodeStrict(valRaw)
                ?: return fail(DecodeError.BAD_ENCODING, "参数「$key」含有非法百分号或 UTF-8 编码。")
            if (key !in knownKeys) {
                return fail(DecodeError.UNKNOWN_PARAM, "不识别的参数「$key」，可能来自更高版本协议。")
            }
            if (values.put(key, value) != null) {
                return fail(DecodeError.DUPLICATE_PARAM, "参数「$key」重复出现，已拒绝以避免歧义。")
            }
        }

        val nameRaw = values["n"] ?: return fail(DecodeError.MISSING_NAME, "二维码缺少预设名称参数 n。")
        if (nameRaw.isEmpty() || nameRaw != nameRaw.trim()) {
            return fail(DecodeError.BLANK_NAME, "预设名称为空或首尾带有空白字符。")
        }
        if (nameRaw.any { it.isISOControl() }) {
            return fail(DecodeError.INVALID_NAME, "预设名称含有不可见控制字符。")
        }
        if (nameRaw.codePointCount(0, nameRaw.length) > MAX_NAME_CODE_POINTS ||
            nameRaw.length > MAX_NAME_UTF16_LENGTH
        ) {
            return fail(
                DecodeError.NAME_TOO_LONG,
                "预设名称超出存储上限（最多 $MAX_NAME_UTF16_LENGTH 个 UTF-16 字符且不超过 $MAX_NAME_CODE_POINTS 码点），已拒绝以避免落库截断。",
            )
        }

        val baseLut = values["b"]?.let { b ->
            if (b.isEmpty() || b != b.trim() || b.any { it.isISOControl() } ||
                b.codePointCount(0, b.length) > MAX_BASE_LUT_CODE_POINTS
            ) {
                return fail(DecodeError.INVALID_BASE_LUT, "基底滤镜 ID 为空、含首尾空白/控制字符或超长。")
            }
            b
        }

        fun num(key: String, default: Float, min: Float, max: Float): Float? {
            val text = values[key] ?: return default
            if (!DECIMAL_REGEX.matches(text)) return null
            val d = text.toDoubleOrNull() ?: return null
            if (!d.isFinite()) return null
            val f = d.toFloat()
            if (!f.isFinite()) return null
            val clamped = f.coerceIn(min, max)
            return if (clamped == 0f) 0f else clamped // normalize -0.0f
        }

        val t = num("t", 0f, -1f, 1f) ?: return badNumber("t")
        val ti = num("ti", 0f, -1f, 1f) ?: return badNumber("ti")
        val c = num("c", 0f, -1f, 1f) ?: return badNumber("c")
        val h = num("h", 0f, -1f, 1f) ?: return badNumber("h")
        val s = num("s", 0f, -1f, 1f) ?: return badNumber("s")
        val sa = num("sa", 0f, -1f, 1f) ?: return badNumber("sa")
        val f = num("f", 0f, 0f, 1f) ?: return badNumber("f")
        val g = num("g", 0f, 0f, 1f) ?: return badNumber("g")
        val inten = num("i", 1f, 0f, 1f) ?: return badNumber("i")

        return DecodeResult.Success(
            RecipeQrPayload(
                name = nameRaw,
                baseLutId = baseLut,
                temperature = t,
                tint = ti,
                contrast = c,
                highlights = h,
                shadows = s,
                saturation = sa,
                fade = f,
                grain = g,
                recommendedIntensity = inten,
            )
        )
    }

    fun decodeOrNull(raw: String?): RecipeQrPayload? = (decode(raw) as? DecodeResult.Success)?.payload

    private val DECIMAL_REGEX = Regex("^-?\\d{1,6}(?:\\.\\d{1,6})?$")

    private fun badNumber(key: String): DecodeResult.Failure = fail(
        DecodeError.NON_NUMERIC_OR_NON_FINITE,
        "数值参数「$key」不是合法有限十进制数（拒绝 NaN / Infinity / 非十进制格式）。",
    )

    private fun fail(error: DecodeError, messageZh: String) = DecodeResult.Failure(error, messageZh)

    private fun requireValidForEncode(payload: RecipeQrPayload) {
        val n = payload.name
        require(n.isNotEmpty() && n == n.trim() && n.none { it.isISOControl() }) { "Name must be non-blank without padding or control chars" }
        require(n.codePointCount(0, n.length) <= MAX_NAME_CODE_POINTS && n.length <= MAX_NAME_UTF16_LENGTH) {
            "Name exceeds ColorRecipe storage limit ($MAX_NAME_UTF16_LENGTH UTF-16 units / $MAX_NAME_CODE_POINTS code points)"
        }
        payload.baseLutId?.let { b ->
            require(b.isNotEmpty() && b == b.trim() && b.none { it.isISOControl() } && b.codePointCount(0, b.length) <= MAX_BASE_LUT_CODE_POINTS) {
                "Invalid baseLutId for QR encode"
            }
        }
        val nums = listOf(
            payload.temperature, payload.tint, payload.contrast, payload.highlights,
            payload.shadows, payload.saturation, payload.fade, payload.grain, payload.recommendedIntensity,
        )
        require(nums.all { it.isFinite() }) { "All numeric parameters must be finite (no NaN/Infinity)" }
    }

    private fun addNonZero(list: MutableList<Pair<String, String>>, key: String, v: Float, min: Float, max: Float) {
        val s = canonicalNumber(v, min, max)
        if (s != "0") list.add(key to s)
    }

    private fun canonicalNumber(v: Float, min: Float, max: Float): String {
        val clamped = v.coerceIn(min, max)
        val rounded = BigDecimal(String.format(Locale.US, "%.4f", clamped)).stripTrailingZeros()
        return if (rounded.signum() == 0) "0" else rounded.toPlainString()
    }

    private fun percentEncode(value: String): String {
        val bytes = value.toByteArray(Charsets.UTF_8)
        val sb = StringBuilder(bytes.size)
        val hex = "0123456789ABCDEF"
        for (b in bytes) {
            val u = b.toInt() and 0xFF
            val ch = u.toChar()
            val unreserved = (ch in 'A'..'Z') || (ch in 'a'..'z') || (ch in '0'..'9') ||
                ch == '-' || ch == '_' || ch == '.' || ch == '~'
            if (unreserved) {
                sb.append(ch)
            } else {
                sb.append('%').append(hex[u ushr 4]).append(hex[u and 0xF])
            }
        }
        return sb.toString()
    }

    private fun percentDecodeStrict(raw: String): String? {
        val out = ByteArrayOutputStream(raw.length)
        var i = 0
        while (i < raw.length) {
            val c = raw[i]
            if (c == '%') {
                if (i + 2 >= raw.length) return null
                val hi = Character.digit(raw[i + 1], 16)
                val lo = Character.digit(raw[i + 2], 16)
                if (hi < 0 || lo < 0) return null
                out.write((hi shl 4) or lo)
                i += 3
            } else {
                // Only printable ASCII is allowed unencoded; non-ASCII must be %HH UTF-8 encoded.
                if (c.code < 0x21 || c.code > 0x7E) return null
                out.write(c.code)
                i++
            }
        }
        return try {
            val decoder = Charsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
            decoder.decode(ByteBuffer.wrap(out.toByteArray())).toString()
        } catch (_: Exception) {
            null
        }
    }
}
