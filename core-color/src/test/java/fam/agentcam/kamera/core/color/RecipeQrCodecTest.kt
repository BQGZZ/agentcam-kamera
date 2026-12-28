// SPDX-FileCopyrightText: 2026 AgentKamera Contributors
// SPDX-License-Identifier: Apache-2.0

package fam.agentcam.kamera.core.color

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RecipeQrCodecTest {

    private fun decodeOk(uri: String): RecipeQrCodec.RecipeQrPayload {
        val res = RecipeQrCodec.decode(uri)
        assertTrue("Expected Success but got $res", res is RecipeQrCodec.DecodeResult.Success)
        return (res as RecipeQrCodec.DecodeResult.Success).payload
    }

    private fun decodeErr(uri: String?): RecipeQrCodec.DecodeError {
        val res = RecipeQrCodec.decode(uri)
        assertTrue("Expected Failure but got $res", res is RecipeQrCodec.DecodeResult.Failure)
        return (res as RecipeQrCodec.DecodeResult.Failure).error
    }

    @Test
    fun roundTripExactAndDeterministicCanonicalReEncoding() {
        val original = RecipeQrCodec.RecipeQrPayload(
            name = "雨夜霓虹 · 冷调🌧",
            baseLutId = "custom_电影胶片",
            temperature = -0.25f,
            tint = 0.125f,
            contrast = 0.3f,
            highlights = -0.75f,
            shadows = 0.4f,
            saturation = -0.6f,
            fade = 0.05f,
            grain = 0.2f,
            recommendedIntensity = 0.65f,
        )
        val uri = RecipeQrCodec.encode(original)
        assertTrue(uri.startsWith("kamera://r1?n="))
        assertFalse(uri.contains(" "))
        val decoded = decodeOk(uri)
        assertEquals(original, decoded)
        // Re-encoding decoded payload is byte-identical canonical URI.
        assertEquals(uri, RecipeQrCodec.encode(decoded))
        // Non-canonical input (shuffled keys, trailing zeros, -0.0) decodes to same payload and canonicalizes.
        val messy = "kamera://r1?t=-0.000&n=%E9%9B%A8&c=0.3000"
        val fromMessy = decodeOk(messy)
        val canon = RecipeQrCodec.encode(fromMessy)
        assertEquals(fromMessy, decodeOk(canon))
        assertEquals("kamera://r1?n=%E9%9B%A8&c=0.3", canon)
    }

    @Test
    fun compactOmissionOmitsZeroParamsDefaultIntensityAndNullBaseLut() {
        val p = RecipeQrCodec.RecipeQrPayload(name = "原色")
        val uri = RecipeQrCodec.encode(p)
        assertEquals("kamera://r1?n=%E5%8E%9F%E8%89%B2", uri)
        assertEquals(p, decodeOk(uri))
        // Intensity default omitted, non-default included.
        assertFalse(RecipeQrCodec.encode(p.copy(recommendedIntensity = 1f)).contains("i="))
        assertTrue(RecipeQrCodec.encode(p.copy(recommendedIntensity = 0.5f)).contains("&i=0.5"))
        // Negative zero does not survive as "-0".
        assertFalse(RecipeQrCodec.encode(p.copy(temperature = -0.0f)).contains("-0"))
    }

    @Test
    fun colorRecipeBridgeRoundTripsFieldsAndProducesDeterministicRecipeId() {
        val recipe = ColorRecipe(
            id = "recipe_local_timestamp_999",
            name = "我的街拍",
            temperature = 0.12f,
            tint = -0.08f,
            contrast = 0.2f,
            highlights = -0.3f,
            shadows = 0.15f,
            saturation = 0.25f,
            fade = 0.1f,
            grain = 0.05f,
            baseLutId = "cc",
        )
        val payload = RecipeQrCodec.RecipeQrPayload.fromRecipe(recipe, recommendedIntensity = 0.8f)
        val uri = RecipeQrCodec.encode(payload)
        val decoded = decodeOk(uri)
        assertEquals(payload, decoded)
        val c1 = decoded.toColorRecipe()
        val c2 = RecipeQrCodec.decodeOrNull(uri)!!.toColorRecipe()
        assertEquals(c1, c2)
        assertTrue(ColorRecipe.isRecipeId(c1.id))
        assertEquals("我的街拍", c1.name)
        assertEquals("cc", c1.baseLutId)
        assertEquals(0.12f, c1.temperature, 0.00001f)
        assertEquals(0.8f, decoded.recommendedIntensity, 0.00001f)
        // Different payload -> different deterministic ID.
        assertNotEquals(c1.id, decoded.copy(contrast = 0.21f).deterministicRecipeId())
    }

    @Test
    fun rejectsEmptyWhitespaceBadSchemeAndVersions() {
        assertEquals(RecipeQrCodec.DecodeError.EMPTY_INPUT, decodeErr(""))
        assertEquals(RecipeQrCodec.DecodeError.EMPTY_INPUT, decodeErr("   "))
        assertNull(RecipeQrCodec.decodeOrNull(null))
        assertEquals(RecipeQrCodec.DecodeError.WHITESPACE_PADDING, decodeErr(" kamera://r1?n=a"))
        assertEquals(RecipeQrCodec.DecodeError.WHITESPACE_PADDING, decodeErr("kamera://r1?n=a\n"))
        assertEquals(RecipeQrCodec.DecodeError.BAD_SCHEME, decodeErr("https://r1?n=a"))
        assertEquals(RecipeQrCodec.DecodeError.BAD_SCHEME, decodeErr("KAMERA://r1?n=a"))
        assertEquals(RecipeQrCodec.DecodeError.BAD_SCHEME, decodeErr("kamera:/r1?n=a"))
        assertEquals(RecipeQrCodec.DecodeError.BAD_VERSION, decodeErr("kamera://r2?n=a"))
        assertEquals(RecipeQrCodec.DecodeError.BAD_VERSION, decodeErr("kamera://v1?n=a"))
        assertEquals(RecipeQrCodec.DecodeError.BAD_VERSION, decodeErr("kamera://R1?n=a"))
        assertEquals(RecipeQrCodec.DecodeError.MALFORMED_URI, decodeErr("kamera://r1"))
        assertEquals(RecipeQrCodec.DecodeError.MALFORMED_URI, decodeErr("kamera://r1?"))
        assertEquals(RecipeQrCodec.DecodeError.MALFORMED_URI, decodeErr("kamera://r1?n=a#frag"))
        assertEquals(RecipeQrCodec.DecodeError.URI_TOO_LONG, decodeErr("kamera://r1?n=" + "a".repeat(1100)))
    }

    @Test
    fun rejectsUnknownDuplicateAndMalformedSegments() {
        assertEquals(RecipeQrCodec.DecodeError.UNKNOWN_PARAM, decodeErr("kamera://r1?n=a&x=1"))
        assertEquals(RecipeQrCodec.DecodeError.DUPLICATE_PARAM, decodeErr("kamera://r1?n=a&n=b"))
        assertEquals(RecipeQrCodec.DecodeError.DUPLICATE_PARAM, decodeErr("kamera://r1?n=a&t=1&t=2"))
        assertEquals(RecipeQrCodec.DecodeError.MALFORMED_URI, decodeErr("kamera://r1?n=a&"))
        assertEquals(RecipeQrCodec.DecodeError.MALFORMED_URI, decodeErr("kamera://r1?n=a&&t=1"))
        assertEquals(RecipeQrCodec.DecodeError.MALFORMED_URI, decodeErr("kamera://r1?justkey"))
        assertEquals(RecipeQrCodec.DecodeError.MISSING_NAME, decodeErr("kamera://r1?t=0.2"))
    }

    @Test
    fun nameLengthRespectsUtf16StorageAndCodePointLimitsAndBlocksControls() {
        assertEquals(RecipeQrCodec.DecodeError.BLANK_NAME, decodeErr("kamera://r1?n="))
        assertEquals(RecipeQrCodec.DecodeError.BLANK_NAME, decodeErr("kamera://r1?n=%20a"))
        assertEquals(RecipeQrCodec.DecodeError.INVALID_NAME, decodeErr("kamera://r1?n=a%0Ab"))

        // 20 emoji = 20 code points but 40 UTF-16 chars -> rejected (ColorRecipe.clamped() .take(32) would cut it).
        assertEquals(
            RecipeQrCodec.DecodeError.NAME_TOO_LONG,
            decodeErr("kamera://r1?n=" + "🌧".repeat(20).toByteArray(Charsets.UTF_8).joinToString("") { b -> "%%%02X".format(b.toInt() and 0xFF) }),
        )

        // Must also fit ColorRecipe.clamped() .take(32) UTF-16 units so storage never truncates or splits surrogates:
        val sixteenEmoji = "🌧".repeat(16) // 16 code points, 32 UTF-16 chars -> survives ColorRecipe JSON round trip verbatim
        val e16 = decodeOk(RecipeQrCodec.encode(RecipeQrCodec.RecipeQrPayload(name = sixteenEmoji)))
        val stored16 = ColorRecipe.fromJson(e16.toColorRecipe().toJson())!!
        assertEquals(sixteenEmoji, stored16.name)
        val seventeenEmoji = "🌧".repeat(17) // 17 code points, 34 UTF-16 chars -> would be cut by ColorRecipe .take(32)
        assertNull(RecipeQrCodec.encodeOrNull(RecipeQrCodec.RecipeQrPayload(name = seventeenEmoji)))

        val thirtyThree = "长".repeat(33)
        val raw33Hex = "长".repeat(33).toByteArray(Charsets.UTF_8).joinToString("") { b -> "%%%02X".format(b.toInt() and 0xFF) }
        assertEquals(RecipeQrCodec.DecodeError.NAME_TOO_LONG, decodeErr("kamera://r1?n=$raw33Hex"))
        // encode rejects invalid name inputs too
        assertNull(RecipeQrCodec.encodeOrNull(RecipeQrCodec.RecipeQrPayload(name = "")))
        assertNull(RecipeQrCodec.encodeOrNull(RecipeQrCodec.RecipeQrPayload(name = thirtyThree)))
        assertNull(RecipeQrCodec.encodeOrNull(RecipeQrCodec.RecipeQrPayload(name = "a\nb")))
    }

    @Test
    fun rejectsNaNInfinityNonDecimalAndBadPercentOrUtf8() {
        for (bad in listOf("NaN", "nan", "Infinity", "-Infinity", "INF", "abc", "1e-2", "1E2", "0x1p0", "+1", ".5", "9".repeat(30))) {
            val uri = "kamera://r1?n=a&t=$bad"
            assertEquals("Failed for $bad", RecipeQrCodec.DecodeError.NON_NUMERIC_OR_NON_FINITE, decodeErr(uri))
        }
        assertEquals(RecipeQrCodec.DecodeError.BAD_ENCODING, decodeErr("kamera://r1?n=%2"))
        assertEquals(RecipeQrCodec.DecodeError.BAD_ENCODING, decodeErr("kamera://r1?n=%GG"))
        assertEquals(RecipeQrCodec.DecodeError.BAD_ENCODING, decodeErr("kamera://r1?n=%FF"))
        assertEquals(RecipeQrCodec.DecodeError.BAD_ENCODING, decodeErr("kamera://r1?n=%E4%B8")) // truncated UTF-8
        assertEquals(RecipeQrCodec.DecodeError.BAD_ENCODING, decodeErr("kamera://r1?n=中文")) // raw non-ASCII must be %HH
    }

    @Test
    fun nonFinitePayloadValuesRejectedByEncodeAndOutOfRangeFiniteClampedOnBothSides() {
        assertNull(RecipeQrCodec.encodeOrNull(RecipeQrCodec.RecipeQrPayload(name = "x", temperature = Float.NaN)))
        assertNull(RecipeQrCodec.encodeOrNull(RecipeQrCodec.RecipeQrPayload(name = "x", contrast = Float.POSITIVE_INFINITY)))
        assertNull(RecipeQrCodec.encodeOrNull(RecipeQrCodec.RecipeQrPayload(name = "x", recommendedIntensity = Float.NEGATIVE_INFINITY)))

        // Decode clamps finite out-of-range into physical intervals (fade/grain >= 0, temp [-1,1], i [0,1]).
        val clamped = decodeOk("kamera://r1?n=ok&t=99&ti=-99&f=-0.5&g=42&i=5&c=-2")
        assertEquals(1f, clamped.temperature, 0f)
        assertEquals(-1f, clamped.tint, 0f)
        assertEquals(0f, clamped.fade, 0f)
        assertEquals(1f, clamped.grain, 0f)
        assertEquals(1f, clamped.recommendedIntensity, 0f)
        assertEquals(-1f, clamped.contrast, 0f)

        // Encode clamps out-of-range finite input as well.
        val outEnc = RecipeQrCodec.encode(RecipeQrCodec.RecipeQrPayload(name = "ok", temperature = 50f))
        assertEquals(1f, decodeOk(outEnc).temperature, 0f)
    }

    @Test
    fun baseLutValidationRules() {
        assertEquals(RecipeQrCodec.DecodeError.INVALID_BASE_LUT, decodeErr("kamera://r1?n=a&b="))
        assertEquals(RecipeQrCodec.DecodeError.INVALID_BASE_LUT, decodeErr("kamera://r1?n=a&b=%20cc"))
        assertEquals(RecipeQrCodec.DecodeError.INVALID_BASE_LUT, decodeErr("kamera://r1?n=a&b=cc%0A"))
        val tooLongB = "a".repeat(65)
        assertEquals(RecipeQrCodec.DecodeError.INVALID_BASE_LUT, decodeErr("kamera://r1?n=a&b=$tooLongB"))
        val ok64 = "a".repeat(64)
        assertEquals(ok64, decodeOk("kamera://r1?n=a&b=$ok64").baseLutId)
        assertNull(RecipeQrCodec.encodeOrNull(RecipeQrCodec.RecipeQrPayload(name = "n", baseLutId = "")))
    }

    @Test
    fun randomizedCanonicalIdempotenceAndPhysicalRangeProperty() {
        val rng = java.util.Random(20261229L)
        val chars = listOf("夜", "a", " ", "_", "🌧", "&", "?", "=", "%", "+", "#")
        repeat(300) { iter ->
            fun rf() = (rng.nextFloat() * 4f - 2f) // deliberately exceeds [-1,1] to exercise clamping
            val name = buildString {
                val len = 1 + rng.nextInt(12)
                repeat(len) { append(chars[rng.nextInt(chars.size)]) }
            }.trim().ifEmpty { "名$iter" }
            val base = if (rng.nextBoolean()) "custom_lut_${iter % 7}" else null
            val p = RecipeQrCodec.RecipeQrPayload(
                name = name,
                baseLutId = base,
                temperature = rf(), tint = rf(), contrast = rf(), highlights = rf(),
                shadows = rf(), saturation = rf(), fade = rf(), grain = rf(),
                recommendedIntensity = rng.nextFloat() * 3f - 1f,
            )
            val u1 = RecipeQrCodec.encode(p)
            val decoded = decodeOk(u1)
            assertTrue(decoded.recommendedIntensity in 0f..1f)
            assertTrue(decoded.fade in 0f..1f)
            assertTrue(decoded.grain in 0f..1f)
            assertTrue(decoded.temperature in -1f..1f)
            val u2 = RecipeQrCodec.encode(decoded)
            assertEquals(u1, u2)
            assertEquals(decoded, decodeOk(u2))
            // Full ColorRecipe JSON persistence round trip must not alter any field (id prefix, name, baseLutId, 8 params).
            val stored = ColorRecipe.fromJson(decoded.toColorRecipe().toJson())!!
            assertEquals(decoded.name, stored.name)
            assertEquals(decoded.baseLutId, stored.baseLutId)
            assertEquals(decoded.temperature, stored.temperature, 0f)
            assertEquals(decoded.tint, stored.tint, 0f)
            assertEquals(decoded.contrast, stored.contrast, 0f)
            assertEquals(decoded.highlights, stored.highlights, 0f)
            assertEquals(decoded.shadows, stored.shadows, 0f)
            assertEquals(decoded.saturation, stored.saturation, 0f)
            assertEquals(decoded.fade, stored.fade, 0f)
            assertEquals(decoded.grain, stored.grain, 0f)
        }
    }
}
