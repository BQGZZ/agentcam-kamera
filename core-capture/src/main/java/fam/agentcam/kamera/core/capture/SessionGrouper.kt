package fam.agentcam.kamera.core.capture

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Pure Kotlin deterministic Session grouping & BlazeFace best-shot selection logic.
 */
object SessionGrouper {

    /** Consecutive shots within 90 seconds automatically group into one Session (场次). */
    const val DEFAULT_SESSION_GAP_MS: Long = 90_000L

    fun resolveOrCreateSession(
        latestSession: SessionEntity?,
        captureTimeMs: Long,
        sessionGapMs: Long = DEFAULT_SESSION_GAP_MS,
    ): SessionEntity {
        if (latestSession != null && (captureTimeMs - latestSession.endedAtMs) in 0L..sessionGapMs) {
            return latestSession.copy(endedAtMs = maxOf(latestSession.endedAtMs, captureTimeMs))
        }
        val idFmt = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US)
        val titleFmt = SimpleDateFormat("MM-dd HH:mm", Locale.getDefault())
        return SessionEntity(
            sessionId = "SES_${idFmt.format(Date(captureTimeMs))}",
            startedAtMs = captureTimeMs,
            endedAtMs = captureTimeMs,
            title = "${titleFmt.format(Date(captureTimeMs))} 场次",
            shotCount = 0,
            bestShotStem = null,
            coverUri = null,
        )
    }

    /**
     * Picks the best shot inside a session using BlazeFace open-eye + sharpness rank score.
     * Falls back to newest capture when scores tie.
     */
    fun pickBestShot(captures: List<CaptureEntity>): CaptureEntity? {
        if (captures.isEmpty()) return null
        return captures.maxWithOrNull(
            compareBy<CaptureEntity>(
                { it.overallRankScore },
                { it.openEyeScore },
                { it.sharpnessScore },
                { it.capturedAtMs },
            )
        )
    }

    fun summarizeSession(session: SessionEntity, captures: List<CaptureEntity>): SessionEntity {
        val published = captures.filter { it.status == CaptureStatus.PUBLISHED }.ifEmpty { captures }
        val best = pickBestShot(published)
        val minTs = published.minOfOrNull { it.capturedAtMs } ?: session.startedAtMs
        val maxTs = published.maxOfOrNull { it.capturedAtMs } ?: session.endedAtMs
        return session.copy(
            startedAtMs = minOf(session.startedAtMs, minTs),
            endedAtMs = maxOf(session.endedAtMs, maxTs),
            shotCount = published.size,
            bestShotStem = best?.stem,
            coverUri = best?.jpgUri ?: best?.dngUri ?: session.coverUri,
        )
    }
}
