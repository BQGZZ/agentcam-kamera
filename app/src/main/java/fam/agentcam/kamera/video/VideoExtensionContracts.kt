package fam.agentcam.kamera.video

import android.content.Context
import android.graphics.Bitmap
import android.hardware.camera2.CameraCharacteristics
import android.net.Uri
import android.util.Size
import android.view.Surface
import fam.agentcam.kamera.color.TransferCurve
import fam.agentcam.kamera.lut.SharedEisRgbFrameChannel
import fam.agentcam.kamera.lut.VideoColorEffectLayer
import fam.agentcam.kamera.raw.ColorSpace
import fam.agentcam.kamera.stabilization.RealtimeStabilizationCoordinator
import fam.agentcam.kamera.stabilization.StabilizationImageReader

/**
 * V1 is strictly photo-only (per architecture baseline).
 * Video capture contracts are retained as zero-Media3, no-op extension slots
 * until a future milestone implements video capture.
 */
const val VIDEO_AUDIO_INPUT_AUTO: String = "auto"

enum class CaptureMode {
    PHOTO,
    PORTRAIT,
    VIDEO;

    val isPhoto: Boolean
        get() = this != VIDEO
}

enum class VideoAspectRatio(val ratioWidth: Int, val ratioHeight: Int) {
    RATIO_16_9(16, 9),
    RATIO_4_3(4, 3),
    OPEN_GATE(4, 3);

    fun getPortraitAspectRatio(openGatePortraitAspectRatio: Float? = null): Float =
        if (this == OPEN_GATE && openGatePortraitAspectRatio != null) {
            openGatePortraitAspectRatio
        } else {
            ratioHeight.toFloat() / ratioWidth.toFloat()
        }
}

enum class VideoResolutionPreset(val width: Int, val height: Int, val label: String) {
    FHD_1080P(1920, 1080, "1080p"),
    UHD_4K(3840, 2160, "4K"),
    MAX(3840, 2160, "MAX");

    val displayName: String get() = label
}

enum class VideoFpsPreset(val fps: Int) {
    FPS_30(30),
    FPS_60(60),
}

enum class VideoBitratePreset(val bitrateMbps: Int) {
    STANDARD(20),
    HIGH(50),
}

enum class VideoCodec(val mimeType: String) {
    H264("video/avc"),
    H265("video/hevc"),
}

enum class VideoStabilizationMode {
    OFF,
    OIS,
    EIS,
    ENHANCED,
}

enum class VideoInputMode(val displayName: String) {
    OES("OES"),
    YUV("YUV");

    fun allowsOppoSuperStabilization(): Boolean = false

    fun resolveNoiseReduction(level: Int): Int = level
}

enum class VideoLogProfile {
    OFF;

    val isEnabled: Boolean get() = false

    fun matchesLut(
        @Suppress("UNUSED_PARAMETER") curve: TransferCurve?,
        @Suppress("UNUSED_PARAMETER") colorSpace: ColorSpace?,
    ): Boolean = true
}

enum class VideoLogLutMode {
    NONE,
    MONITOR_ONLY,
}

enum class VideoRecordingPath {
    MEDIA_STORE,
}

data class VideoConfig(
    val resolution: VideoResolutionPreset = VideoResolutionPreset.FHD_1080P,
    val fps: VideoFpsPreset = VideoFpsPreset.FPS_30,
    val bitrate: VideoBitratePreset = VideoBitratePreset.STANDARD,
    val codec: VideoCodec = VideoCodec.H265,
    val aspectRatio: VideoAspectRatio = VideoAspectRatio.RATIO_16_9,
    val stabilizationMode: VideoStabilizationMode = VideoStabilizationMode.OFF,
    val enhancedStabilizationStrength: Float = 0f,
    val enhancedStabilizationLookahead: Int = 0,
    val inputMode: VideoInputMode = VideoInputMode.OES,
    val logProfile: VideoLogProfile = VideoLogProfile.OFF,
    val logLutMode: VideoLogLutMode = VideoLogLutMode.NONE,
    val recordingPath: VideoRecordingPath = VideoRecordingPath.MEDIA_STORE,
    val recordingTreeUri: String? = null,
    val audioInputId: String = VIDEO_AUDIO_INPUT_AUTO,
    val torchEnabled: Boolean = false,
    val lensLockEnabled: Boolean = false,
    val whiteBalanceLockEnabled: Boolean = false,
) {
    val effectiveInputMode: VideoInputMode get() = inputMode

    fun shouldLockLens(
        @Suppress("UNUSED_PARAMETER") captureMode: CaptureMode = CaptureMode.PHOTO,
        @Suppress("UNUSED_PARAMETER") isRecording: Boolean = false,
    ): Boolean = lensLockEnabled && captureMode == CaptureMode.VIDEO && isRecording

    fun shouldLockWhiteBalance(
        @Suppress("UNUSED_PARAMETER") captureMode: CaptureMode = CaptureMode.PHOTO,
        @Suppress("UNUSED_PARAMETER") isRecording: Boolean = false,
    ): Boolean = whiteBalanceLockEnabled && captureMode == CaptureMode.VIDEO && isRecording

    fun resolveOutputSize(
        @Suppress("UNUSED_PARAMETER") openGatePortraitAspectRatio: Float? = null,
        cameraInputSize: Size = Size(resolution.width, resolution.height),
    ): Size = cameraInputSize
}

data class VideoCapabilities(
    val availableResolutions: List<VideoResolutionPreset> = emptyList(),
    val availableFps: List<VideoFpsPreset> = emptyList(),
    val availableStabilizationModes: List<VideoStabilizationMode> = listOf(VideoStabilizationMode.OFF),
    val availableLogProfiles: List<VideoLogProfile> = listOf(VideoLogProfile.OFF),
    val supportsOpenGate: Boolean = false,
    val supportsTorch: Boolean = false,
    val openGatePortraitAspectRatio: Float? = null,
    val cameraInputSizesByResolution: Map<VideoResolutionPreset, Size> = emptyMap(),
    val enhancedStabilizationInputSizesByResolution: Map<VideoResolutionPreset, Size> = emptyMap(),
)

data class VideoRecordingState(
    val isRecording: Boolean = false,
    val isPaused: Boolean = false,
    val isProcessing: Boolean = false,
    val elapsedMs: Long = 0L,
) {
    fun shouldAttachCameraInput(): Boolean = isRecording && !isPaused
}

data class VideoPipelineSettings(
    val inputMode: VideoInputMode = VideoInputMode.OES,
    val stabilizationMode: VideoStabilizationMode = VideoStabilizationMode.OFF,
    val noiseReduction: Int = 0,
    val edge: Int = 0,
    val oppoSuperStabilization: Boolean = false,
)

data class VideoEncoderColorRequest(
    val logProfile: VideoLogProfile = VideoLogProfile.OFF,
    val hasActiveLut: Boolean = false,
)

data class VideoFrameSnapshot(
    val bitmap: Bitmap,
    val timestampNs: Long = 0L,
)

data class VideoCapabilitiesSnapshot(
    val config: VideoConfig,
    val capabilities: VideoCapabilities = VideoCapabilities(),
    val previewSize: Size = Size(1920, 1080),
    val videoSize: Size = Size(1920, 1080),
)

object VideoCapabilitiesResolver {
    fun resolve(
        characteristics: CameraCharacteristics,
        requestedConfig: VideoConfig,
        algorithmicStabilizationSupported: Boolean = false,
    ): VideoCapabilitiesSnapshot = VideoCapabilitiesSnapshot(
        config = requestedConfig.copy(stabilizationMode = VideoStabilizationMode.OFF),
    )
}

fun resolveSurfaceTextureVideoOrientationDegrees(
    deviceRotationDegrees: Int,
    calibrationOffsetDegrees: Int = 0,
): Int = ((deviceRotationDegrees + calibrationOffsetDegrees) % 360 + 360) % 360

/** No-op V1 video recorder extension slot (zero Media3 dependency). */
class VideoRecorder(
    @Suppress("UNUSED_PARAMETER") context: Context,
    @Suppress("UNUSED_PARAMETER") stabilizationCoordinator: RealtimeStabilizationCoordinator,
    @Suppress("UNUSED_PARAMETER") sharedEisRgbFrames: SharedEisRgbFrameChannel,
) {
    val acceptsYuvFrames: Boolean = false
    val cameraInputSurface: Surface? = null

    fun isRecording(): Boolean = false
    fun onCameraInputStarted(): Boolean = false
    fun setPreferredAudioInputId(audioInputId: String) = Unit
    fun submitYuvFrame(image: StabilizationImageReader.AcquiredImage) {
        image.close()
    }
    fun requestFrameSnapshot(onCaptured: (VideoFrameSnapshot) -> Unit): Boolean = false

    fun startRecording(
        size: Size,
        cameraInputSize: Size,
        fps: Int,
        bitrateMbps: Int,
        codecMime: String,
        colorConfig: VideoEncoderColorRequest,
        colorLayers: List<VideoColorEffectLayer>,
        cameraTimestampSource: Int,
        sensorOrientationDegrees: Int,
        orientationHintDegrees: Int,
        isFrameOpticallyInverted: (Long) -> Boolean,
        flipEncodedFrame: Boolean,
        inputMode: VideoInputMode,
        enhancedStabilization: Boolean,
        enhancedStabilizationStrength: Float,
        enhancedStabilizationLookahead: Int,
        recordingPath: VideoRecordingPath,
        recordingTreeUri: String?,
        onError: (String) -> Unit,
        onSaved: (Uri?) -> Unit,
    ): Boolean {
        onError("Video recording is disabled in V1 photo-only baseline.")
        return false
    }

    fun pauseRecording() = Unit
    fun resumeRecording() = Unit
    fun stopRecording() = Unit
    fun forceStop() = Unit
    fun release() = Unit
}
