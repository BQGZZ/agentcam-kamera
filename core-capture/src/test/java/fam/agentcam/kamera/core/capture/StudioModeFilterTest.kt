// SPDX-FileCopyrightText: 2026 AgentKamera Contributors
// SPDX-License-Identifier: Apache-2.0

package fam.agentcam.kamera.core.capture

import java.nio.charset.StandardCharsets
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StudioModeFilterTest {

    private data class FakeItem(val id: String, val origin: StudioCaptureOrigin)

    /** Simulates AndroidX ExifInterface setAttribute(getBytes(ASCII)) -> getAttribute(UNDEFINED branch). */
    private fun simulateAndroidxWriteThenRead(attributeValue: String): String {
        val diskBytes = attributeValue.toByteArray(StandardCharsets.US_ASCII) // ExifAttribute.createUndefined(value.getBytes(ASCII))
        val header = byteArrayOf(0x41, 0x53, 0x43, 0x49, 0x49, 0, 0, 0)
        var index = 0
        if (diskBytes.size >= header.size && header.indices.all { diskBytes[it] == header[it] }) {
            index = header.size
        }
        val sb = StringBuilder()
        while (index < diskBytes.size) {
            val ch = diskBytes[index].toInt() and 0xFF
            if (ch == 0) break
            sb.append(if (ch >= 32) ch.toChar() else '?')
            index++
        }
        return sb.toString()
    }

    @Test
    fun androidxRoundTripProducesExactTokenWithStandardHeaderAndNoLeftoverASCIIWord() {
        val forSnap = StudioModeTagCodec.writeTagForAndroidxSetAttribute(null, StudioCaptureOrigin.SNAP)
        assertEquals("ASCII\u0000\u0000\u0000KAMERA_MODE:v1:SNAP\u0000", forSnap)
        val readBack = simulateAndroidxWriteThenRead(forSnap!!)
        assertEquals("KAMERA_MODE:v1:SNAP", readBack)
        assertEquals(StudioCaptureOrigin.SNAP, StudioModeTagCodec.readOriginFromUserComment(readBack))

        val forPro = StudioModeTagCodec.writeTagForAndroidxSetAttribute(readBack, StudioCaptureOrigin.PRO)
        val readPro = simulateAndroidxWriteThenRead(forPro!!)
        assertEquals("KAMERA_MODE:v1:PRO", readPro)
        assertEquals(StudioCaptureOrigin.PRO, StudioModeTagCodec.readOriginFromUserComment(readPro))
    }

    @Test
    fun unknownOriginNeverWritesAndLeavesExistingCommentUntouched() {
        val existing = "untouched user note KAMERA_MODE:v1:SNAP"
        assertNull(StudioModeTagCodec.writeTagForAndroidxSetAttribute(existing, StudioCaptureOrigin.UNKNOWN))
        assertNull(StudioModeTagCodec.tokenFor(StudioCaptureOrigin.UNKNOWN))
        assertNull(StudioModeTagCodec.encodeExifBytes(StudioCaptureOrigin.UNKNOWN))
        assertEquals(existing, StudioModeTagCodec.mergeIntoUserComment(existing, StudioCaptureOrigin.UNKNOWN))
        assertEquals("", StudioModeTagCodec.mergeIntoUserComment(null, StudioCaptureOrigin.UNKNOWN))
    }

    @Test
    fun existingCommentIsPreservedAndSwitchingModeDoesNotDuplicateTags() {
        val snapMerged = StudioModeTagCodec.mergeIntoUserComment("night shot", StudioCaptureOrigin.SNAP)
        assertEquals("night shot KAMERA_MODE:v1:SNAP", snapMerged)
        val proMerged = StudioModeTagCodec.mergeIntoUserComment(snapMerged, StudioCaptureOrigin.PRO)
        assertEquals("night shot KAMERA_MODE:v1:PRO", proMerged)
        assertEquals(StudioCaptureOrigin.PRO, StudioModeTagCodec.readOriginFromUserComment(proMerged))
        // Idempotent re-applying same tag yields identical string.
        assertEquals(proMerged, StudioModeTagCodec.mergeIntoUserComment(proMerged, StudioCaptureOrigin.PRO))
        // Pipe-separated note cleaned nicely.
        val fromPipe = StudioModeTagCodec.mergeIntoUserComment("note | KAMERA_MODE:v1:SNAP", StudioCaptureOrigin.PRO)
        assertEquals("note KAMERA_MODE:v1:PRO", fromPipe)
        assertEquals(StudioCaptureOrigin.PRO, StudioModeTagCodec.readOriginFromUserComment(fromPipe))
    }

    @Test
    fun untaggedExternalLookalikeFutureVersionAndAmbiguousInputsAllMapToUnknown() {
        assertEquals(StudioCaptureOrigin.UNKNOWN, StudioModeTagCodec.readOriginFromUserComment(null))
        assertEquals(StudioCaptureOrigin.UNKNOWN, StudioModeTagCodec.readOriginFromUserComment(""))
        assertEquals(StudioCaptureOrigin.UNKNOWN, StudioModeTagCodec.readOriginFromUserComment("Taken on phone"))
        assertEquals(StudioCaptureOrigin.UNKNOWN, StudioModeTagCodec.readOriginFromUserComment("MYKAMERA_MODE:v1:SNAP"))
        assertEquals(StudioCaptureOrigin.UNKNOWN, StudioModeTagCodec.readOriginFromUserComment("KAMERA_MODE:v1:SNAPX"))
        assertEquals(StudioCaptureOrigin.UNKNOWN, StudioModeTagCodec.readOriginFromUserComment("kamera_mode:v1:snap"))
        assertEquals(StudioCaptureOrigin.UNKNOWN, StudioModeTagCodec.readOriginFromUserComment("KAMERA_MODE:v2:SNAP"))
        assertEquals(StudioCaptureOrigin.UNKNOWN, StudioModeTagCodec.readOriginFromUserComment("KAMERA_MODE:v1:MACRO"))
        assertEquals(
            StudioCaptureOrigin.UNKNOWN,
            StudioModeTagCodec.readOriginFromUserComment("KAMERA_MODE:v1:SNAP KAMERA_MODE:v1:PRO"),
        )
        // Repeated identical token is unambiguous.
        assertEquals(
            StudioCaptureOrigin.SNAP,
            StudioModeTagCodec.readOriginFromUserComment("KAMERA_MODE:v1:SNAP KAMERA_MODE:v1:SNAP"),
        )
    }

    @Test
    fun rawExifBytesAsciiUndefinedAndUnicodeVariantsDecodeCorrectly() {
        val snapBytes = StudioModeTagCodec.encodeExifBytes(StudioCaptureOrigin.SNAP)!!
        assertEquals("KAMERA_MODE:v1:SNAP", String(snapBytes.copyOfRange(8, snapBytes.size - 1), StandardCharsets.US_ASCII))
        assertEquals(StudioCaptureOrigin.SNAP, StudioModeTagCodec.decodeExifBytes(snapBytes))

        // Trailing garbage padding AFTER NUL terminator is tolerated (common camera behavior).
        val padded = snapBytes + byteArrayOf(0x20, 0x20)
        assertEquals(StudioCaptureOrigin.SNAP, StudioModeTagCodec.decodeExifBytes(padded))

        // 8x NUL undefined header + ASCII token
        val undef = ByteArray(8) + "KAMERA_MODE:v1:PRO".toByteArray(StandardCharsets.US_ASCII) + byteArrayOf(0)
        assertEquals(StudioCaptureOrigin.PRO, StudioModeTagCodec.decodeExifBytes(undef))

        // UNICODE header BE / LE / BOM-LE variants
        fun utf16Bytes(be: Boolean): ByteArray {
            val cs = if (be) StandardCharsets.UTF_16BE else StandardCharsets.UTF_16LE
            val h = byteArrayOf(0x55, 0x4E, 0x49, 0x43, 0x4F, 0x44, 0x45, 0)
            return h + "KAMERA_MODE:v1:SNAP".toByteArray(cs) + byteArrayOf(0, 0)
        }
        assertEquals(StudioCaptureOrigin.SNAP, StudioModeTagCodec.decodeExifBytes(utf16Bytes(true), tiffByteOrderBigEndian = true))
        assertEquals(StudioCaptureOrigin.SNAP, StudioModeTagCodec.decodeExifBytes(utf16Bytes(false), tiffByteOrderBigEndian = false))

        val bomLe = byteArrayOf(0x55, 0x4E, 0x49, 0x43, 0x4F, 0x44, 0x45, 0, 0xFF.toByte(), 0xFE.toByte()) +
            "KAMERA_MODE:v1:PRO".toByteArray(StandardCharsets.UTF_16LE)
        assertEquals(StudioCaptureOrigin.PRO, StudioModeTagCodec.decodeExifBytes(bomLe, tiffByteOrderBigEndian = true))

        // Malformed odd-length Unicode payload -> UNKNOWN, never crash
        assertEquals(
            StudioCaptureOrigin.UNKNOWN,
            StudioModeTagCodec.decodeExifBytes(byteArrayOf(0x55, 0x4E, 0x49, 0x43, 0x4F, 0x44, 0x45, 0, 0x4B, 0x00, 0x41)),
        )
        // Headerless raw token bytes
        assertEquals(StudioCaptureOrigin.SNAP, StudioModeTagCodec.decodeExifBytes("KAMERA_MODE:v1:SNAP".toByteArray(StandardCharsets.US_ASCII)))
        // Bytes after first NUL terminator must be ignored identically by byte decoder and AndroidX string reader.
        val nulThenOther = snapBytes + "KAMERA_MODE:v1:PRO".toByteArray(StandardCharsets.US_ASCII) + byteArrayOf(0)
        val androidXString = simulateAndroidxWriteThenRead(
            "ASCII\u0000\u0000\u0000" + String(nulThenOther.copyOfRange(8, nulThenOther.size), StandardCharsets.ISO_8859_1),
        )
        assertEquals(StudioCaptureOrigin.SNAP, StudioModeTagCodec.decodeExifBytes(nulThenOther))
        assertEquals(StudioCaptureOrigin.SNAP, StudioModeTagCodec.readOriginFromUserComment(androidXString))
        // JIS header (JIS\0 + four NULs) is never scanned as ASCII even if ASCII bytes follow inside JIS stream.
        val jisLike = byteArrayOf(0x4A, 0x49, 0x53, 0, 0, 0, 0, 0) + "KAMERA_MODE:v1:PRO".toByteArray(StandardCharsets.US_ASCII)
        assertEquals(StudioCaptureOrigin.UNKNOWN, StudioModeTagCodec.decodeExifBytes(jisLike))
        assertEquals(StudioCaptureOrigin.UNKNOWN, StudioModeTagCodec.decodeExifBytes(null))
        assertEquals(StudioCaptureOrigin.UNKNOWN, StudioModeTagCodec.decodeExifBytes(ByteArray(0)))
        assertEquals(StudioCaptureOrigin.SNAP, StudioModeTagCodec.fromKameraMode(fam.agentcam.kamera.core.settings.KameraMode.SNAP))
    }

    @Test
    fun tagNeverContainsGpsOrPrivacyFieldsOrBrandingNoise() {
        for (origin in listOf(StudioCaptureOrigin.SNAP, StudioCaptureOrigin.PRO)) {
            val tag = StudioModeTagCodec.tokenFor(origin)!!
            assertTrue(tag == "KAMERA_MODE:v1:SNAP" || tag == "KAMERA_MODE:v1:PRO")
            val lower = tag.lowercase()
            for (forbidden in listOf("gps", "lat", "lng", "time", "serial", "key", "note", "model")) {
                assertFalse("Tag leaked $forbidden", lower.contains(forbidden))
            }
        }
    }

    @Test
    fun filterSemanticsKeepUnknownOnlyUnderAllAndCountsConsistent() {
        val items = listOf(
            FakeItem("hist1", StudioCaptureOrigin.UNKNOWN),   // historical untagged
            FakeItem("s1", StudioCaptureOrigin.SNAP),
            FakeItem("p1", StudioCaptureOrigin.PRO),
            FakeItem("share_in1", StudioCaptureOrigin.UNKNOWN), // ACTION_SEND external import
            FakeItem("s2", StudioCaptureOrigin.SNAP),
            FakeItem("bad_tag", StudioCaptureOrigin.UNKNOWN),   // corrupt/conflicting tag
        )
        val all = StudioModeFilterLogic.filter(items, StudioModeFilter.ALL) { it.origin }
        val snap = StudioModeFilterLogic.filter(items, StudioModeFilter.SNAP) { it.origin }
        val pro = StudioModeFilterLogic.filter(items, StudioModeFilter.PRO) { it.origin }

        assertEquals(items, all)
        assertEquals(listOf("s1", "s2"), snap.map { it.id })
        assertEquals(listOf("p1"), pro.map { it.id })
        assertFalse(snap.any { it.origin == StudioCaptureOrigin.UNKNOWN })
        assertFalse(pro.any { it.origin == StudioCaptureOrigin.UNKNOWN })

        val counts = StudioModeFilterLogic.countByFilter(items) { it.origin }
        assertEquals(StudioFilterCounts(all = 6, snap = 2, pro = 1, unknown = 3), counts)
        assertEquals(6, counts.total)
        assertEquals(6, counts.countFor(StudioModeFilter.ALL))
        assertEquals(2, counts.countFor(StudioModeFilter.SNAP))
        assertEquals(1, counts.countFor(StudioModeFilter.PRO))
        assertEquals(counts.all, counts.snap + counts.pro + counts.unknown)

        // Empty list invariants.
        val emptyCounts = StudioModeFilterLogic.countByFilter(emptyList<FakeItem>()) { it.origin }
        assertEquals(StudioFilterCounts(0, 0, 0, 0), emptyCounts)
        assertTrue(StudioModeFilterLogic.filter(emptyList<FakeItem>(), StudioModeFilter.ALL) { it.origin }.isEmpty())
    }

    @Test
    fun fromExifBytesEndToEndMatchesFromAndroidxStringEndToEnd() {
        val origin = StudioCaptureOrigin.PRO
        val exifBytes = StudioModeTagCodec.encodeExifBytes(origin)!!
        // AndroidX getAttribute on these raw bytes strips ASCII header and cuts at trailing NUL -> pure token.
        val viaAndroidx = simulateAndroidxWriteThenRead("ASCII\u0000\u0000\u0000KAMERA_MODE:v1:PRO\u0000")
        assertEquals(StudioCaptureOrigin.PRO, StudioModeTagCodec.readOriginFromUserComment(viaAndroidx))
        assertEquals(StudioCaptureOrigin.PRO, StudioModeTagCodec.decodeExifBytes(exifBytes))
        assertEquals(StudioCaptureOrigin.PRO, StudioModeTagCodec.readOriginFromUserComment(String(exifBytes.copyOfRange(8, exifBytes.size - 1))))
    }
}
