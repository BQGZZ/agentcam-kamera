package fam.agentcam.kamera.core.capture

import android.content.ContentResolver
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ColorSpace
import android.location.Location
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.util.Log
import androidx.exifinterface.media.ExifInterface
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.io.OutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.roundToInt

/**
 * Lightweight EXIF metadata preserved when writing developed sRGB JPGs via Scoped Storage.
 */
data class CaptureExifMetadata(
    val make: String? = null,
    val model: String? = null,
    val dateTakenMs: Long = System.currentTimeMillis(),
    val focalLengthMm: Float? = null,
    val equivalentFocal35Mm: Int? = null,
    val fNumber: Float? = null,
    val exposureTimeSec: Double? = null,
    val iso: Int? = null,
    val location: Location? = null,
    val software: String = "AgentKamera",
)

/**
 * Stacked capture card grouping a photo's sRGB JPG and companion DNG negative as one UI unit
 * (Axiom #2: avoids duplicate cards or flat-looking DNG previews during in-person review).
 */
data class StackedCaptureItem(
    val stem: String,
    val jpgUri: Uri?,
    val dngUri: Uri?,
    val dateTakenMs: Long,
    val displayName: String,
    val sessionId: String? = null,
    val isSessionBest: Boolean = false,
    val overallRankScore: Float = 0f,
    val activeLookId: String? = null,
) {
    val previewUri: Uri?
        get() = jpgUri ?: dngUri

    val hasDng: Boolean
        get() = dngUri != null
}

/**
 * Zero-permission Scoped Storage MediaStore capture and review repository.
 *
 * Writes JPG and DNG atomically using MediaStore IS_PENDING=1 -> 0 (P0 Red Line #1)
 * and queries only this app's own media entries without READ_MEDIA_IMAGES or
 * MANAGE_EXTERNAL_STORAGE.
 */
object ScopedMediaCaptureStore {
    private const val TAG = "ScopedMediaCaptureStore"
    private const val RELATIVE_DIR = "Pictures/Kamera"
    private val stemSequence = AtomicInteger(0)

    fun newCaptureStem(nowMs: Long = System.currentTimeMillis()): String {
        val sdf = SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US)
        val seq = (stemSequence.getAndIncrement() and 0x3FF).toString().padStart(3, '0')
        return "KAM_${sdf.format(Date(nowMs))}_$seq"
    }

    suspend fun saveJpegBytesAtomically(
        context: Context,
        stem: String,
        jpegBytes: ByteArray,
    ): Uri? = withContext(Dispatchers.IO) {
        saveAtomically(
            resolver = context.contentResolver,
            displayName = "$stem.jpg",
            mimeType = "image/jpeg",
        ) { out -> out.write(jpegBytes) }
    }

    suspend fun publishStagedFileAtomically(
        context: Context,
        stagedFile: File,
        displayName: String,
        mimeType: String,
    ): Uri? = withContext(Dispatchers.IO) {
        if (!stagedFile.isFile || stagedFile.length() <= 0L) return@withContext null
        saveAtomically(
            resolver = context.contentResolver,
            displayName = displayName,
            mimeType = mimeType,
        ) { out ->
            FileInputStream(stagedFile).use { input -> input.copyTo(out) }
        }
    }

    suspend fun saveBitmapAsSrgbJpegAtomically(
        context: Context,
        stem: String,
        bitmap: Bitmap,
        quality: Int = 95,
        location: Location? = null,
        exifMetadata: CaptureExifMetadata? = null,
        enforceSrgb: Boolean = true,
    ): Uri? = withContext(Dispatchers.IO) {
        val tempFile = File(context.cacheDir, "export_${stem}_${System.nanoTime()}.jpg")
        val srgbBitmap = if (enforceSrgb && bitmap.colorSpace != null &&
            bitmap.colorSpace != ColorSpace.get(ColorSpace.Named.SRGB)
        ) {
            runCatching {
                Bitmap.createBitmap(
                    bitmap.width,
                    bitmap.height,
                    Bitmap.Config.ARGB_8888,
                    true,
                    ColorSpace.get(ColorSpace.Named.SRGB),
                ).also { dst ->
                    Canvas(dst).drawBitmap(bitmap, 0f, 0f, null)
                }
            }.getOrNull()
        } else {
            null
        }
        val toCompress = srgbBitmap ?: bitmap
        try {
            tempFile.outputStream().use { out ->
                toCompress.compress(Bitmap.CompressFormat.JPEG, quality.coerceIn(75, 100), out)
                out.flush()
            }
            val effectiveLoc = exifMetadata?.location ?: location
            if (exifMetadata != null || effectiveLoc != null) {
                runCatching {
                    val exif = ExifInterface(tempFile.absolutePath)
                    exifMetadata?.let { meta ->
                        if (!meta.make.isNullOrBlank()) exif.setAttribute(ExifInterface.TAG_MAKE, meta.make)
                        if (!meta.model.isNullOrBlank()) exif.setAttribute(ExifInterface.TAG_MODEL, meta.model)
                        if (meta.software.isNotBlank()) exif.setAttribute(ExifInterface.TAG_SOFTWARE, meta.software)
                        val exifDate = SimpleDateFormat("yyyy:MM:dd HH:mm:ss", Locale.US)
                            .format(Date(meta.dateTakenMs))
                        exif.setAttribute(ExifInterface.TAG_DATETIME, exifDate)
                        exif.setAttribute(ExifInterface.TAG_DATETIME_ORIGINAL, exifDate)
                        exif.setAttribute(ExifInterface.TAG_DATETIME_DIGITIZED, exifDate)
                        meta.focalLengthMm?.takeIf { it.isFinite() && it > 0f }?.let { fl ->
                            exif.setAttribute(
                                ExifInterface.TAG_FOCAL_LENGTH,
                                "${(fl * 100f).roundToInt()}/100",
                            )
                        }
                        meta.equivalentFocal35Mm?.takeIf { it > 0 }?.let { eq ->
                            exif.setAttribute(ExifInterface.TAG_FOCAL_LENGTH_IN_35MM_FILM, eq.toString())
                        }
                        meta.fNumber?.takeIf { it.isFinite() && it > 0f }?.let { fn ->
                            exif.setAttribute(ExifInterface.TAG_F_NUMBER, "${(fn * 100f).roundToInt()}/100")
                        }
                        meta.exposureTimeSec?.takeIf { it.isFinite() && it > 0.0 }?.let { et ->
                            exif.setAttribute(ExifInterface.TAG_EXPOSURE_TIME, et.toString())
                        }
                        meta.iso?.takeIf { it > 0 }?.let { isoVal ->
                            exif.setAttribute(ExifInterface.TAG_PHOTOGRAPHIC_SENSITIVITY, isoVal.toString())
                        }
                    }
                    effectiveLoc?.let { exif.setGpsInfo(it) }
                    exif.saveAttributes()
                }
            }
            publishStagedFileAtomically(
                context = context,
                stagedFile = tempFile,
                displayName = "$stem.jpg",
                mimeType = "image/jpeg",
            )
        } finally {
            srgbBitmap?.recycle()
            runCatching { tempFile.delete() }
        }
    }

    suspend fun saveDngAtomically(
        context: Context,
        stem: String,
        writer: (OutputStream) -> Unit,
    ): Uri? = withContext(Dispatchers.IO) {
        saveAtomically(
            resolver = context.contentResolver,
            displayName = "$stem.dng",
            mimeType = "image/x-adobe-dng",
            writer = writer,
        )
    }

    private fun saveAtomically(
        resolver: ContentResolver,
        displayName: String,
        mimeType: String,
        writer: (OutputStream) -> Unit,
    ): Uri? {
        val collection = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        } else {
            MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        }

        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, displayName)
            put(MediaStore.Images.Media.MIME_TYPE, mimeType)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                put(MediaStore.Images.Media.RELATIVE_PATH, RELATIVE_DIR)
                put(MediaStore.Images.Media.IS_PENDING, 1)
            }
        }

        val uri = resolver.insert(collection, values) ?: return null
        return try {
            resolver.openOutputStream(uri)?.use(writer)
                ?: throw IllegalStateException("Unable to open MediaStore output stream for $displayName")
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val publish = ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }
                resolver.update(uri, publish, null, null)
            }
            uri
        } catch (t: Throwable) {
            Log.e(TAG, "Atomic MediaStore write failed for $displayName; rolling back", t)
            runCatching { resolver.delete(uri, null, null) }
            null
        }
    }

    suspend fun listOwnStackedCaptures(
        context: Context,
        limit: Int = 150,
    ): List<StackedCaptureItem> = withContext(Dispatchers.IO) {
        val collection = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        } else {
            MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        }
        val projection = arrayOf(
            MediaStore.Images.Media._ID,
            MediaStore.Images.Media.DISPLAY_NAME,
            MediaStore.Images.Media.MIME_TYPE,
            MediaStore.Images.Media.DATE_ADDED,
        )
        val selection = "${MediaStore.Images.Media.RELATIVE_PATH} LIKE ?"
        val selectionArgs = arrayOf("${Environment.DIRECTORY_PICTURES}/Kamera%")
        val sortOrder = "${MediaStore.Images.Media.DATE_ADDED} DESC"

        val grouped = LinkedHashMap<String, StackedCaptureItem>()
        try {
            context.contentResolver.query(
                collection,
                projection,
                selection,
                selectionArgs,
                sortOrder,
            )?.use { cursor ->
                val idCol = cursor.getColumnIndexOrThrow(MediaStore.Images.Media._ID)
                val nameCol = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.DISPLAY_NAME)
                val mimeCol = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.MIME_TYPE)
                val dateCol = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.DATE_ADDED)

                while (cursor.moveToNext() && grouped.size < limit) {
                    val id = cursor.getLong(idCol)
                    val name = cursor.getString(nameCol) ?: continue
                    val mime = cursor.getString(mimeCol) ?: ""
                    val dateMs = cursor.getLong(dateCol) * 1000L
                    val uri = ContentUris.withAppendedId(collection, id)
                    val stem = name.substringBeforeLast('.')
                    val isDng = name.endsWith(".dng", ignoreCase = true) ||
                        mime.contains("dng", ignoreCase = true)
                    val existing = grouped[stem]
                    grouped[stem] = if (existing == null) {
                        StackedCaptureItem(
                            stem = stem,
                            jpgUri = if (isDng) null else uri,
                            dngUri = if (isDng) uri else null,
                            dateTakenMs = dateMs,
                            displayName = name,
                        )
                    } else {
                        existing.copy(
                            jpgUri = if (!isDng) uri else existing.jpgUri,
                            dngUri = if (isDng) uri else existing.dngUri,
                        )
                    }
                }
            }
        } catch (t: Throwable) {
            Log.e(TAG, "Failed querying app-owned MediaStore captures", t)
        }
        grouped.values.toList()
    }

    /** Copies a DNG content URI to an app cache file so Adobe DNG SDK can open it by path. */
    suspend fun stageDngToCache(context: Context, dngUri: Uri): File? = withContext(Dispatchers.IO) {
        try {
            val cacheDir = File(context.cacheDir, "dng_stage").apply { mkdirs() }
            val seq = stemSequence.getAndIncrement() and 0x3FF
            val outFile = File(cacheDir, "stage_${System.currentTimeMillis()}_$seq.dng")
            context.contentResolver.openInputStream(dngUri)?.use { input ->
                outFile.outputStream().use { output -> input.copyTo(output) }
            } ?: return@withContext null
            outFile
        } catch (t: Throwable) {
            Log.e(TAG, "Failed staging DNG URI to cache", t)
            null
        }
    }

    /** Deletes leftover temporary staged DNG copies older than [maxAgeMs] from cacheDir/dng_stage. */
    fun sweepStaleDngStageCache(context: Context, maxAgeMs: Long = 10L * 60L * 1000L): Int {
        val dir = File(context.cacheDir, "dng_stage")
        if (!dir.isDirectory) return 0
        val cutoff = System.currentTimeMillis() - maxAgeMs
        var removed = 0
        dir.listFiles().orEmpty().forEach { file ->
            if (file.isFile && file.lastModified() < cutoff && file.delete()) {
                removed++
            }
        }
        return removed
    }
}
