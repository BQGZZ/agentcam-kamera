package fam.agentcam.kamera.core.capture

import android.content.Context
import android.net.Uri
import android.util.Log
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Milestone 0B Cut #3: Crash-safe Staging + shortService + WorkManager + MediaStore IS_PENDING
 * capture persistence pipeline (P0 Red Line #1: zero dropped photos).
 */
class ReliableCapturePipeline(private val context: Context) {

    private val appContext = context.applicationContext
    private val db = AgentStudioDatabase.getInstance(appContext)
    private val dao = db.studioDao()

    fun stagingDirFor(stem: String): File =
        File(File(appContext.filesDir, STAGING_ROOT), stem).apply { mkdirs() }

    /**
     * Step 1 (Crash-Safe Commit): Records a STAGED capture in `agent_studio.db` immediately after
     * writing raw/jpeg bytes to app-private staging, so a sudden process death can never lose the photo.
     */
    suspend fun recordStagedCapture(
        stem: String,
        capturedAtMs: Long,
        stagedJpgFile: File?,
        stagedDngFile: File?,
        activeLookId: String?,
        lookIntensity: Float,
        recipeJson: String?,
        focalMm: Int?,
        aperture: Float?,
        iso: Int?,
        shutterNs: Long?,
    ): CaptureEntity = withContext(Dispatchers.IO) {
        val latest = dao.getLatestSession()
        val session = SessionGrouper.resolveOrCreateSession(latest, capturedAtMs)
        dao.upsertSession(session)

        val entity = CaptureEntity(
            stem = stem,
            sessionId = session.sessionId,
            capturedAtMs = capturedAtMs,
            activeLookId = activeLookId,
            lookIntensity = lookIntensity,
            recipeJson = recipeJson,
            focalMm = focalMm,
            aperture = aperture,
            iso = iso,
            shutterNs = shutterNs,
            status = CaptureStatus.STAGED,
            stagedJpgPath = stagedJpgFile?.absolutePath,
            stagedDngPath = stagedDngFile?.absolutePath,
        )
        dao.upsertCapture(entity)
        entity
    }

    /** Records published DNG URI immediately after Phase 2 so a Phase-3 crash never duplicates the DNG. */
    suspend fun recordPublishedDngUri(stem: String, dngUri: Uri) = withContext(Dispatchers.IO) {
        val existing = dao.getCaptureByStem(stem) ?: return@withContext
        dao.upsertCapture(existing.copy(dngUri = dngUri.toString()))
    }

    /**
     * Step 2: Publishes staged files atomically via MediaStore IS_PENDING=1->0, records BlazeFace
     * quality scores, recomputes session best-shot crown, and cleans up staging files.
     */
    suspend fun finalizeAndPublish(
        stem: String,
        publishedJpgUri: Uri?,
        publishedDngUri: Uri?,
        sharpnessScore: Float = 0f,
        faceScore: Float = 0f,
        openEyeScore: Float = 0f,
        overallRankScore: Float = 0f,
    ): CaptureEntity? = withContext(Dispatchers.IO) {
        val existing = dao.getCaptureByStem(stem) ?: return@withContext null
        val ok = publishedJpgUri != null || publishedDngUri != null
        val updated = existing.copy(
            jpgUri = publishedJpgUri?.toString() ?: existing.jpgUri,
            dngUri = publishedDngUri?.toString() ?: existing.dngUri,
            sharpnessScore = sharpnessScore,
            faceScore = faceScore,
            openEyeScore = openEyeScore,
            overallRankScore = overallRankScore,
            status = if (ok) CaptureStatus.PUBLISHED else CaptureStatus.FAILED,
            stagedJpgPath = if (ok) null else existing.stagedJpgPath,
            stagedDngPath = if (ok) null else existing.stagedDngPath,
        )
        dao.upsertCapture(updated)

        if (ok) {
            runCatching { stagingDirFor(stem).deleteRecursively() }
        }

        recomputeSessionSummary(updated.sessionId)
        updated
    }

    suspend fun recomputeSessionSummary(sessionId: String) = withContext(Dispatchers.IO) {
        val session = dao.getSessionById(sessionId) ?: return@withContext
        val captures = dao.getSessionCapturesOnce(sessionId)
        val summarized = SessionGrouper.summarizeSession(session, captures)
        dao.upsertSession(summarized)
        summarized.bestShotStem?.let { best ->
            dao.markSessionBest(sessionId, best)
        }
    }

    /** Recovers any STAGED captures left behind by an OS kill or crash without duplicating already-published files. */
    suspend fun recoverPendingStagedCaptures(): Int = withContext(Dispatchers.IO) {
        val pending = dao.getCapturesByStatus(CaptureStatus.STAGED)
        var recovered = 0
        for (item in pending) {
            val existingJpgUri = item.jpgUri?.takeIf { it.isNotBlank() }?.let(Uri::parse)
            val existingDngUri = item.dngUri?.takeIf { it.isNotBlank() }?.let(Uri::parse)
            val jpgFile = item.stagedJpgPath?.let(::File)?.takeIf { it.isFile && it.length() > 0L }
            val dngFile = item.stagedDngPath?.let(::File)?.takeIf { it.isFile && it.length() > 0L }
            if (existingJpgUri == null && existingDngUri == null && jpgFile == null && dngFile == null) {
                dao.upsertCapture(item.copy(status = CaptureStatus.FAILED))
                continue
            }
            val jpgUri = existingJpgUri ?: jpgFile?.let {
                ScopedMediaCaptureStore.publishStagedFileAtomically(appContext, it, "${item.stem}.jpg", "image/jpeg")
            }
            val dngUri = existingDngUri ?: dngFile?.let {
                ScopedMediaCaptureStore.publishStagedFileAtomically(appContext, it, "${item.stem}.dng", "image/x-adobe-dng")
            }
            if (jpgUri != null || dngUri != null) {
                finalizeAndPublish(
                    stem = item.stem,
                    publishedJpgUri = jpgUri,
                    publishedDngUri = dngUri,
                    sharpnessScore = item.sharpnessScore,
                    faceScore = item.faceScore,
                    openEyeScore = item.openEyeScore,
                    overallRankScore = item.overallRankScore,
                )
                recovered++
            }
        }
        recovered
    }

    companion object {
        const val STAGING_ROOT = "capture_staging"
    }
}

/**
 * WorkManager crash-recovery worker invoked at app startup and on shortService timeout.
 */
class CaptureRecoveryWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        return try {
            val recovered = ReliableCapturePipeline(applicationContext).recoverPendingStagedCaptures()
            if (recovered > 0) {
                Log.i(TAG, "Recovered and atomically published $recovered staged capture(s)")
            }
            Result.success()
        } catch (t: Throwable) {
            Log.e(TAG, "Staged capture recovery failed; retrying", t)
            Result.retry()
        }
    }

    companion object {
        private const val TAG = "CaptureRecoveryWorker"
        private const val UNIQUE_WORK_NAME = "kamera_capture_recovery"

        fun enqueue(context: Context) {
            runCatching {
                val request = OneTimeWorkRequestBuilder<CaptureRecoveryWorker>().build()
                WorkManager.getInstance(context.applicationContext)
                    .enqueueUniqueWork(UNIQUE_WORK_NAME, ExistingWorkPolicy.KEEP, request)
            }
        }
    }
}
