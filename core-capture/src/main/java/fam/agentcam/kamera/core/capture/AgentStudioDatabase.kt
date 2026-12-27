package fam.agentcam.kamera.core.capture

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import kotlinx.coroutines.flow.Flow

object CaptureStatus {
    const val STAGED = "STAGED"
    const val PUBLISHED = "PUBLISHED"
    const val FAILED = "FAILED"
}

object EditVersionKind {
    const val REDEVELOP = "REDEVELOP"
    const val BRIGHT_SOCIAL = "BRIGHT_SOCIAL"
}

/**
 * Axiom #1: Minimal creative unit is a Session (场次), auto-grouping bursts and same-scene shots.
 */
@Entity(tableName = "sessions")
data class SessionEntity(
    @PrimaryKey val sessionId: String,
    val startedAtMs: Long,
    val endedAtMs: Long,
    val title: String,
    val shotCount: Int = 0,
    val bestShotStem: String? = null,
    val coverUri: String? = null,
)

/**
 * Single atomic capture record stacking companion JPG + DNG negative + BlazeFace quality scores
 * + crash-safe staging paths for ReliableCapturePipeline recovery.
 */
@Entity(
    tableName = "captures",
    indices = [
        Index(value = ["sessionId", "capturedAtMs"]),
        Index(value = ["status"]),
    ],
)
data class CaptureEntity(
    @PrimaryKey val stem: String,
    val sessionId: String,
    val capturedAtMs: Long,
    val jpgUri: String? = null,
    val dngUri: String? = null,
    val activeLookId: String? = null,
    val lookIntensity: Float = 1f,
    val recipeJson: String? = null,
    val sharpnessScore: Float = 0f,
    val faceScore: Float = 0f,
    val openEyeScore: Float = 0f,
    val overallRankScore: Float = 0f,
    val isSessionBest: Boolean = false,
    val focalMm: Int? = null,
    val aperture: Float? = null,
    val iso: Int? = null,
    val shutterNs: Long? = null,
    val status: String = CaptureStatus.STAGED,
    val stagedJpgPath: String? = null,
    val stagedDngPath: String? = null,
)

/** Non-destructive post-capture derivative version linked to a read-only capture stem. */
@Entity(
    tableName = "edit_versions",
    foreignKeys = [
        ForeignKey(
            entity = CaptureEntity::class,
            parentColumns = ["stem"],
            childColumns = ["captureStem"],
            onDelete = ForeignKey.CASCADE,
        )
    ],
    indices = [Index(value = ["captureStem", "createdAtMs"])],
)
data class EditVersionEntity(
    @PrimaryKey val versionId: String,
    val captureStem: String,
    val createdAtMs: Long,
    val kind: String,
    val lookId: String? = null,
    val lookIntensity: Float = 1f,
    val recipeJson: String? = null,
    val outputUri: String,
)

@Dao
interface StudioDao {
    @Query("SELECT * FROM sessions ORDER BY endedAtMs DESC LIMIT :limit")
    fun observeSessions(limit: Int = 80): Flow<List<SessionEntity>>

    @Query("SELECT * FROM sessions ORDER BY endedAtMs DESC LIMIT 1")
    suspend fun getLatestSession(): SessionEntity?

    @Query("SELECT * FROM sessions WHERE sessionId = :sessionId LIMIT 1")
    suspend fun getSessionById(sessionId: String): SessionEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertSession(session: SessionEntity)

    @Query("SELECT * FROM captures WHERE sessionId = :sessionId ORDER BY isSessionBest DESC, overallRankScore DESC, capturedAtMs DESC")
    fun observeSessionCaptures(sessionId: String): Flow<List<CaptureEntity>>

    @Query("SELECT * FROM captures WHERE sessionId = :sessionId ORDER BY capturedAtMs DESC")
    suspend fun getSessionCapturesOnce(sessionId: String): List<CaptureEntity>

    @Query("SELECT * FROM captures WHERE status = 'PUBLISHED' ORDER BY capturedAtMs DESC LIMIT :limit")
    fun observePublishedCaptures(limit: Int = 150): Flow<List<CaptureEntity>>

    @Query("SELECT * FROM captures WHERE stem = :stem LIMIT 1")
    suspend fun getCaptureByStem(stem: String): CaptureEntity?

    @Query("SELECT * FROM captures WHERE status = :status ORDER BY capturedAtMs ASC")
    suspend fun getCapturesByStatus(status: String): List<CaptureEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertCapture(capture: CaptureEntity)

    @Query("UPDATE captures SET isSessionBest = CASE WHEN stem = :bestStem THEN 1 ELSE 0 END WHERE sessionId = :sessionId")
    suspend fun markSessionBest(sessionId: String, bestStem: String)

    @Query("SELECT * FROM edit_versions WHERE captureStem = :captureStem ORDER BY createdAtMs DESC")
    fun observeEditVersions(captureStem: String): Flow<List<EditVersionEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertEditVersion(version: EditVersionEntity)
}

/**
 * Milestone 0B Cut #3: Brand-new standalone Room v1 database (`agent_studio.db`),
 * completely free of upstream's legacy v57 migration baggage.
 */
@Database(
    entities = [
        SessionEntity::class,
        CaptureEntity::class,
        EditVersionEntity::class,
    ],
    version = 1,
    exportSchema = false,
)
abstract class AgentStudioDatabase : RoomDatabase() {
    abstract fun studioDao(): StudioDao

    companion object {
        const val DB_NAME = "agent_studio.db"

        @Volatile
        private var instance: AgentStudioDatabase? = null

        fun getInstance(context: Context): AgentStudioDatabase {
            return instance ?: synchronized(this) {
                instance ?: Room.databaseBuilder(
                    context.applicationContext,
                    AgentStudioDatabase::class.java,
                    DB_NAME,
                ).build().also { instance = it }
            }
        }
    }
}
