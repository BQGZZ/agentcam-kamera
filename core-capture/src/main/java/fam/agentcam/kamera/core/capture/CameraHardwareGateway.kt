package fam.agentcam.kamera.core.capture

import android.graphics.SurfaceTexture
import fam.agentcam.kamera.core.settings.HardwareProfile

/** Flash options exposed in the top "快捷" drawer. */
enum class KameraFlashMode(val hardwareCode: Int, val labelZh: String) {
    OFF(0, "关闭"),
    ON(1, "闪光"),
    TORCH(2, "常亮"),
    ;

    fun next(): KameraFlashMode = when (this) {
        OFF -> ON
        ON -> TORCH
        TORCH -> OFF
    }
}

/** Self-timer options exposed in the top "快捷" drawer (no video time-lapse in V1). */
enum class KameraTimerMode(val seconds: Int, val labelZh: String) {
    OFF(0, "关"),
    THREE_SEC(3, "3s"),
    TEN_SEC(10, "10s"),
    ;

    fun next(): KameraTimerMode = when (this) {
        OFF -> THREE_SEC
        THREE_SEC -> TEN_SEC
        TEN_SEC -> OFF
    }
}

/** Immutable hardware parameter readout emitted by CameraHardwareGateway at throttled 5-10Hz. */
data class HardwareCameraReadout(
    val activeCameraId: String = "",
    val isFrontCamera: Boolean = false,
    val isPreviewActive: Boolean = false,
    val previewWidth: Int = 1440,
    val previewHeight: Int = 1080,
    val zoomRatio: Float = 1f,
    val iso: Int = 100,
    val isIsoAuto: Boolean = true,
    val isoMin: Int = 50,
    val isoMax: Int = 6400,
    val shutterSpeedNs: Long = 0L,
    val isShutterAuto: Boolean = true,
    val shutterMinNs: Long = 100_000L,
    val shutterMaxNs: Long = 1_000_000_000L,
    val exposureCompensation: Int = 0,
    val exposureCompMin: Int = -12,
    val exposureCompMax: Int = 12,
    val exposureCompStep: Float = 1f / 3f,
    val isAwbAuto: Boolean = true,
    val awbKelvin: Int = 5200,
    val isAwbLocked: Boolean = false,
    val availableApertures: List<Float> = emptyList(),
    val currentAperture: Float = 0f,
    val isApertureAuto: Boolean = true,
    val isAutoFocus: Boolean = true,
    val focusDistance: Float = 0f,
    val minFocusDistance: Float = 0f,
    val flashMode: KameraFlashMode = KameraFlashMode.OFF,
    val hasFlashUnit: Boolean = true,
)

/**
 * Milestone 0B Cut #1: Clean hardware gateway interface decoupling all UI, ViewModel, and Agent
 * layers from the 11.4K-line Camera2Controller implementation.
 */
interface CameraHardwareGateway {
    fun initialize()
    fun openCamera(surfaceTexture: SurfaceTexture)
    fun closeCamera()
    fun release()

    fun setUseRaw(enabled: Boolean, reconfigureIfNeeded: Boolean = true)
    fun setFlashMode(mode: KameraFlashMode)
    fun setPhotoAwbLock(locked: Boolean)
    fun setLocation(latitude: Double?, longitude: Double?)

    // Exposure / Optics / Focus manual controls
    fun setExposureCompensation(steps: Int)
    fun setIso(iso: Int)
    fun setIsoAuto(auto: Boolean)
    fun setShutterSpeed(ns: Long)
    fun setShutterSpeedAuto(auto: Boolean)
    fun setMinShutterSpeedFloorNs(ns: Long)
    fun setAwbKelvin(kelvin: Int)
    fun setAwbAuto()
    fun setPhysicalAperture(aperture: Float)
    fun setPhysicalApertureAuto(auto: Boolean)
    fun setAutoFocus(auto: Boolean)
    fun setFocusDistance(distance: Float)
    fun focusOnPoint(x: Float, y: Float, viewWidth: Int, viewHeight: Int)
    fun focusOnNormalizedPoint(nx: Float, ny: Float)
    fun applyHardwareProfileBounds(profile: HardwareProfile)

    // Zoom & sensor handoff
    fun setZoomRatio(ratio: Float)
    fun switchToCameraId(cameraId: String)
    fun switchFrontBack()
}
