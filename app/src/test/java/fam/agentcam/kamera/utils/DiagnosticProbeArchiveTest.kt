package fam.agentcam.kamera.utils

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class DiagnosticProbeArchiveTest {

    @Before
    fun setUp() {
        DiagnosticProbeArchive.clearForTests()
    }

    @After
    fun tearDown() {
        DiagnosticProbeArchive.clearForTests()
    }

    @Test
    fun emptyArchiveProducesEmptySectionAndNoSnapshotFlag() {
        assertFalse(DiagnosticProbeArchive.hasAnySnapshot())
        assertEquals("", DiagnosticProbeArchive.formatExportSection())
        assertTrue(DiagnosticProbeArchive.snapshotLines().isEmpty())
    }

    @Test
    fun snapshotLinesHaveDeterministicOrderAndCompatiblePLogPrefixes() {
        DiagnosticProbeArchive.recordAppLocale("lockedTag=zh-CN, locales=[zh_CN]")
        DiagnosticProbeArchive.recordLensSummary("recorded=2, candidates=12")
        DiagnosticProbeArchive.recordLensMetadata("3", "{\"cam\":\"3\"}")
        DiagnosticProbeArchive.recordLensMetadata("0", "{\"cam\":\"0\"}")
        DiagnosticProbeArchive.recordLensMetadata("2", "{\"cam\":\"2\"}")
        DiagnosticProbeArchive.recordApertureProbe("2", "{\"open\":\"2\"}")
        DiagnosticProbeArchive.recordApertureProbe("0", "{\"open\":\"0\"}")
        DiagnosticProbeArchive.recordFailure("lensBuild", "IllegalStateException: bad array")
        DiagnosticProbeArchive.recordFailure("aperture:3", "RuntimeException: vendor read")

        val lines = DiagnosticProbeArchive.snapshotLines()
        assertEquals(9, lines.size)
        assertEquals("I/AppLocale: lockedTag=zh-CN, locales=[zh_CN]", lines[0])
        assertEquals("I/LensProbeSummary: recorded=2, candidates=12", lines[1])
        assertEquals("I/LensProbe: {\"cam\":\"0\"}", lines[2])
        assertEquals("I/LensProbe: {\"cam\":\"2\"}", lines[3])
        assertEquals("I/LensProbe: {\"cam\":\"3\"}", lines[4])
        assertEquals("I/ApertureProbe: {\"open\":\"0\"}", lines[5])
        assertEquals("I/ApertureProbe: {\"open\":\"2\"}", lines[6])
        assertEquals("W/ProbeDiag: [aperture:3] RuntimeException: vendor read", lines[7])
        assertEquals("W/ProbeDiag: [lensBuild] IllegalStateException: bad array", lines[8])

        val section = DiagnosticProbeArchive.formatExportSection()
        assertTrue(section.endsWith("\n"))
        assertTrue(section.contains("持久探针快照"))
        assertEquals(11, section.trimEnd('\n').lines().size)
    }

    @Test
    fun repeatedWritesForSameKeyKeepOnlyLatestValue() {
        DiagnosticProbeArchive.recordAppLocale("first")
        DiagnosticProbeArchive.recordAppLocale("second")
        DiagnosticProbeArchive.recordLensMetadata("2", "{\"v\":1}")
        DiagnosticProbeArchive.recordLensMetadata("2", "{\"v\":2}")
        DiagnosticProbeArchive.recordApertureProbe("0", "{\"a\":1}")
        DiagnosticProbeArchive.recordApertureProbe("0", "{\"a\":2}")
        DiagnosticProbeArchive.recordFailure("aperture:0", "boom1")
        DiagnosticProbeArchive.recordFailure("aperture:0", "boom2")

        val lines = DiagnosticProbeArchive.snapshotLines()
        assertEquals(4, lines.size)
        assertEquals("I/AppLocale: second", lines[0])
        assertEquals("I/LensProbe: {\"v\":2}", lines[1])
        assertEquals("I/ApertureProbe: {\"a\":2}", lines[2])
        assertEquals("W/ProbeDiag: [aperture:0] boom2", lines[3])
    }

    @Test
    fun lensAndApertureMapsEvictEldestBeyondCapacity() {
        for (i in 0 until DiagnosticProbeArchive.MAX_LENS_SNAPSHOTS + 3) {
            DiagnosticProbeArchive.recordLensMetadata("cam_$i", "{\"i\":$i}")
        }
        for (i in 0 until DiagnosticProbeArchive.MAX_APERTURE_SNAPSHOTS + 2) {
            DiagnosticProbeArchive.recordApertureProbe("cam_$i", "{\"a\":$i}")
        }
        for (i in 0 until DiagnosticProbeArchive.MAX_FAILURE_RECORDS + 4) {
            DiagnosticProbeArchive.recordFailure("scope_$i", "fail $i")
        }

        val lines = DiagnosticProbeArchive.snapshotLines()
        assertEquals(
            DiagnosticProbeArchive.MAX_LENS_SNAPSHOTS +
                DiagnosticProbeArchive.MAX_APERTURE_SNAPSHOTS +
                DiagnosticProbeArchive.MAX_FAILURE_RECORDS,
            lines.size,
        )
        assertFalse(lines.any { it.contains("cam_0\"") })
        assertTrue(lines.any { it.contains("\"i\":18") })
        assertFalse(lines.any { it.contains("W/ProbeDiag: [scope_0]") })
        assertTrue(lines.any { it.contains("W/ProbeDiag: [scope_19]") })
    }

    @Test
    fun oversizedJsonIsRejectedAsWholeAndRecordedAsFailureInsteadOfTruncatedJson() {
        val huge = "{" + "x".repeat(DiagnosticProbeArchive.MAX_SNAPSHOT_CHARS) + "}"
        DiagnosticProbeArchive.recordLensMetadata("2", huge)
        DiagnosticProbeArchive.recordApertureProbe("0", huge)

        val lines = DiagnosticProbeArchive.snapshotLines()
        assertEquals(2, lines.size)
        assertTrue(lines.all { it.startsWith("W/ProbeDiag: ") })
        assertFalse(lines.any { it.startsWith("I/LensProbe:") || it.startsWith("I/ApertureProbe:") })
        assertFalse(DiagnosticProbeArchive.formatExportSection().contains("xxxxx"))
    }

    @Test
    fun failureAndSummaryTextAreControlStrippedSingleLineAndLengthBounded() {
        DiagnosticProbeArchive.recordFailure("bad\u0000scope", "line1\nline2\r\n\u0000${"abc".repeat(200)}")
        DiagnosticProbeArchive.recordAppLocale("first\nsecond\u0000third")

        val lines = DiagnosticProbeArchive.snapshotLines()
        assertEquals(2, lines.size)
        lines.forEach { line ->
            assertFalse(line.contains('\u0000'))
            assertFalse(line.contains('\n'))
            assertFalse(line.contains('\r'))
        }
        assertEquals("I/AppLocale: first second third", lines[0])
        assertTrue(lines[1].length <= DiagnosticProbeArchive.MAX_FAILURE_DETAIL_CHARS + 32)
        assertTrue(lines[1].startsWith("W/ProbeDiag: [bad scope] "))
    }

    @Test
    fun snapshotsSurviveSimulatedPLogQueueClearAndRemainGreppable() {
        DiagnosticProbeArchive.recordAppLocale("lockedTag=zh-CN")
        DiagnosticProbeArchive.recordLensMetadata("2", "{\"minFocusDiopters\":40.0}")
        DiagnosticProbeArchive.recordApertureProbe("0", "{\"candidates\":[\"z\"]}")

        // Simulate PLog ring queue with entries, then simulate PLog.clearLogs() wiping only the queue.
        val queue = mutableListOf("I/AppLocale: lockedTag=zh-CN", "I/LensProbe: {\"minFocusDiopters\":40.0}")
        queue.clear()
        val queueText = if (queue.isEmpty()) "暂无日志记录" else queue.joinToString("\n")

        assertEquals("暂无日志记录", queueText)
        assertTrue(DiagnosticProbeArchive.hasAnySnapshot())
        val exported = queueText + "\n\n" + DiagnosticProbeArchive.formatExportSection()
        assertTrue(exported.contains("I/AppLocale: lockedTag=zh-CN"))
        assertTrue(exported.contains("I/LensProbe: {\"minFocusDiopters\":40.0}"))
        assertTrue(exported.contains("I/ApertureProbe: {\"candidates\":[\"z\"]}"))
    }

    @Test
    fun vendorKeySnapshotsPersistInOrderAndRejectOversizedPayloads() {
        DiagnosticProbeArchive.recordApertureProbe("0", "{\"a\":1}")
        DiagnosticProbeArchive.recordVendorKeys("4", "{\"cameraId\":\"4\",\"totalVendorKeys\":12}")
        DiagnosticProbeArchive.recordVendorKeys("0", "{\"cameraId\":\"0\",\"totalVendorKeys\":8}")
        DiagnosticProbeArchive.recordFailure("probe", "minor")

        val lines = DiagnosticProbeArchive.snapshotLines()
        assertEquals(4, lines.size)
        assertEquals("I/ApertureProbe: {\"a\":1}", lines[0])
        assertEquals("I/VendorKeys: {\"cameraId\":\"0\",\"totalVendorKeys\":8}", lines[1])
        assertEquals("I/VendorKeys: {\"cameraId\":\"4\",\"totalVendorKeys\":12}", lines[2])
        assertEquals("W/ProbeDiag: [probe] minor", lines[3])

        val oversized = "{" + "v".repeat(DiagnosticProbeArchive.MAX_SNAPSHOT_CHARS) + "}"
        DiagnosticProbeArchive.recordVendorKeys("2", oversized)
        assertTrue(DiagnosticProbeArchive.snapshotLines().any { it.startsWith("W/ProbeDiag: [vendorKeysSize:2]") })
    }
}
