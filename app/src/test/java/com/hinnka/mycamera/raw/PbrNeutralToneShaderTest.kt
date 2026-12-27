package com.hinnka.mycamera.raw

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PbrNeutralToneShaderTest {

    @Test
    fun preservesNeutralGreyAndCompressesHighlightsSmoothly() {
        val black = PbrNeutralToneShader.apply(0f, 0f, 0f)
        assertEquals(0f, black[0], 1e-5f)
        assertEquals(0f, black[1], 1e-5f)
        assertEquals(0f, black[2], 1e-5f)

        val mid = PbrNeutralToneShader.apply(0.5f, 0.5f, 0.5f)
        assertEquals(mid[0], mid[1], 1e-5f)
        assertEquals(mid[1], mid[2], 1e-5f)
        assertTrue(mid[0] in 0.4f..0.5f)

        val hdr = PbrNeutralToneShader.apply(5.0f, 5.0f, 5.0f)
        assertTrue(hdr[0] in 0.8f..1.0f)
        assertEquals(hdr[0], hdr[1], 1e-5f)
        assertEquals(hdr[1], hdr[2], 1e-5f)
    }

    @Test
    fun clampsNegativeInputsSafely() {
        val neg = PbrNeutralToneShader.apply(-1f, -0.2f, 0.2f)
        assertTrue(neg.all { it in 0f..1f })
    }
}
