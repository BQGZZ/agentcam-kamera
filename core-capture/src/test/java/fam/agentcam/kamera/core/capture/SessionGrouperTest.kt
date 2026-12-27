package fam.agentcam.kamera.core.capture

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class SessionGrouperTest {

    @Test
    fun groupsCapturesWithinGapAndSplitsAcrossLongGap() {
        val t0 = 1_700_000_000_000L
        val s1 = SessionGrouper.resolveOrCreateSession(null, t0)
        val s1Same = SessionGrouper.resolveOrCreateSession(s1, t0 + 25_000L)
        assertEquals(s1.sessionId, s1Same.sessionId)
        assertEquals(t0 + 25_000L, s1Same.endedAtMs)

        val s2New = SessionGrouper.resolveOrCreateSession(s1Same, t0 + 180_000L)
        assertNotEquals(s1.sessionId, s2New.sessionId)
    }

    @Test
    fun selectsHighestRankedOpenEyeShotAsSessionBest() {
        val session = SessionEntity("SES_1", 1000L, 2000L, "测试场次")
        val shots = listOf(
            CaptureEntity(
                stem = "KAM_1",
                sessionId = "SES_1",
                capturedAtMs = 1000L,
                jpgUri = "content://1",
                overallRankScore = 0.42f,
                openEyeScore = 0.2f,
                status = CaptureStatus.PUBLISHED,
            ),
            CaptureEntity(
                stem = "KAM_2",
                sessionId = "SES_1",
                capturedAtMs = 1500L,
                jpgUri = "content://2",
                overallRankScore = 0.89f,
                openEyeScore = 0.91f,
                status = CaptureStatus.PUBLISHED,
            ),
            CaptureEntity(
                stem = "KAM_3",
                sessionId = "SES_1",
                capturedAtMs = 2000L,
                jpgUri = "content://3",
                overallRankScore = 0.65f,
                openEyeScore = 0.70f,
                status = CaptureStatus.PUBLISHED,
            ),
        )
        val summary = SessionGrouper.summarizeSession(session, shots)
        assertEquals(3, summary.shotCount)
        assertEquals("KAM_2", summary.bestShotStem)
        assertEquals("content://2", summary.coverUri)
    }

    @Test
    fun newCaptureStemProducesUniqueNamesWithinSameMillisecond() {
        val fixedMs = 1_700_000_000_123L
        val stems = (0 until 20).map { ScopedMediaCaptureStore.newCaptureStem(fixedMs) }
        assertEquals(20, stems.toSet().size)
    }
}
