package fam.agentcam.kamera.stabilization

import android.content.Context
import android.graphics.ImageFormat
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.CaptureResult
import android.media.Image
import android.media.ImageReader
import android.os.Handler
import android.view.Surface
import java.util.concurrent.atomic.AtomicInteger

const val DEFAULT_VIDEO_STABILIZATION_LOOKAHEAD: Int = 0
const val STABILIZATION_IMAGE_READER_MAX_IMAGES: Int = 4

fun normalizeStabilizationStrength(strength: Float): Float = strength.coerceIn(0f, 1f)
fun normalizeStabilizationLookahead(lookaheadFrames: Int): Int = lookaheadFrames.coerceAtLeast(0)

enum class StabilizationUseCase {
    PHOTO_PREVIEW,
    VIDEO,
}

data class ExternalLensStabilizationConfig(
    val invertedCameraIds: Set<String> = emptySet(),
) {
    fun isInvertedFor(cameraId: String?): Boolean = cameraId != null && cameraId in invertedCameraIds
}

/** Reference-counted ImageReader wrapper for low-res YUV preview frames. */
class StabilizationImageReader(
    val width: Int,
    val height: Int,
    format: Int = ImageFormat.YUV_420_888,
    maxImages: Int = STABILIZATION_IMAGE_READER_MAX_IMAGES,
) : AutoCloseable {

    private val reader: ImageReader = ImageReader.newInstance(width, height, format, maxImages)
    val surface: Surface get() = reader.surface

    class AcquiredImage(
        val owner: StabilizationImageReader,
        val image: Image,
    ) : AutoCloseable {
        val timestampNs: Long get() = image.timestamp
        val width: Int get() = image.width
        val height: Int get() = image.height
        private val refCount = AtomicInteger(1)

        fun retain(): AcquiredImage {
            refCount.incrementAndGet()
            return this
        }

        override fun close() {
            if (refCount.decrementAndGet() == 0) {
                runCatching { image.close() }
            }
        }
    }

    fun setOnImageAvailableListener(
        handler: Handler?,
        listener: ((StabilizationImageReader) -> Unit)?,
    ) {
        if (listener == null) {
            reader.setOnImageAvailableListener(null, handler)
        } else {
            reader.setOnImageAvailableListener({ listener(this) }, handler)
        }
    }

    fun acquireNextImage(): AcquiredImage? =
        reader.acquireNextImage()?.let { AcquiredImage(this, it) }

    fun acquireLatestImage(): AcquiredImage? =
        reader.acquireLatestImage()?.let { AcquiredImage(this, it) }

    override fun close() {
        runCatching { reader.close() }
    }
}

/** Clean-room stabilization coordinator stub (zero MGC EIS native code). */
class RealtimeStabilizationCoordinator(@Suppress("UNUSED_PARAMETER") context: Context) {
    var onEnhancedStabilizationUnavailable: (() -> Unit)? = null
    var externalLensStabilizationConfig: ExternalLensStabilizationConfig = ExternalLensStabilizationConfig()
        private set

    val isCurrentCameraSupported: Boolean = false
    val shouldRequestOisSamples: Boolean = false

    fun setExternalLensStabilizationConfig(config: ExternalLensStabilizationConfig) {
        externalLensStabilizationConfig = config
    }

    fun isCameraSupported(@Suppress("UNUSED_PARAMETER") characteristics: CameraCharacteristics): Boolean = false

    fun configureCamera(
        @Suppress("UNUSED_PARAMETER") cameraId: String,
        @Suppress("UNUSED_PARAMETER") characteristics: CameraCharacteristics,
        @Suppress("UNUSED_PARAMETER") timingCharacteristics: CameraCharacteristics? = null,
    ) = Unit

    fun discardStabilizationImages(@Suppress("UNUSED_PARAMETER") reader: StabilizationImageReader) = Unit

    fun submitCaptureResult(
        @Suppress("UNUSED_PARAMETER") result: CaptureResult,
        @Suppress("UNUSED_PARAMETER") request: CaptureRequest,
        @Suppress("UNUSED_PARAMETER") cameraId: String,
        @Suppress("UNUSED_PARAMETER") physicalResult: CaptureResult? = null,
        @Suppress("UNUSED_PARAMETER") externalLens: ExternalLensStabilizationConfig = externalLensStabilizationConfig,
        @Suppress("UNUSED_PARAMETER") captureRequestGeneration: Long = 0L,
    ) = Unit

    fun submitStabilizationImage(image: StabilizationImageReader.AcquiredImage) {
        image.close()
    }

    companion object {
        const val STABILIZATION_IMAGE_READER_MAX_IMAGES: Int = 4
    }
}
