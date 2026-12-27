package fam.agentcam.kamera.camera

import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraMetadata
import fam.agentcam.kamera.core.capture.CameraHardwareGateway
import fam.agentcam.kamera.core.capture.HardwareCameraReadout
import fam.agentcam.kamera.core.capture.KameraFlashMode
import fam.agentcam.kamera.core.settings.HardwareProfile
import fam.agentcam.kamera.core.settings.MeteringHint
import kotlin.math.roundToInt

/**
 * Milestone 0B Cut #1: Concrete CameraHardwareGateway adapter wrapping the 11.4K-line
 * Camera2Controller behind a clean, testable contract.
 */
class Camera2HardwareGateway(
    val controller: Camera2Controller,
) : CameraHardwareGateway {

    override fun initialize() {
        controller.initialize()
        controller.setRawPreviewStream(RawPreviewStream.YUV)
    }

    override fun openCamera(surfaceTexture: SurfaceTexture) {
        controller.setRawPreviewStream(RawPreviewStream.YUV)
        controller.openCamera(surfaceTexture)
    }

    override fun closeCamera() {
        controller.closeCamera()
    }

    override fun release() {
        controller.release()
    }

    override fun setUseRaw(enabled: Boolean, reconfigureIfNeeded: Boolean) {
        controller.setUseRaw(enabled, reconfigureCaptureOutputIfNeeded = reconfigureIfNeeded)
    }

    override fun setFlashMode(mode: KameraFlashMode) {
        controller.setFlashMode(mode.hardwareCode)
    }

    override fun setPhotoAwbLock(locked: Boolean) {
        controller.setPhotoAwbLock(locked)
    }

    override fun setLocation(latitude: Double?, longitude: Double?) {
        controller.setLocation(latitude, longitude)
    }

    override fun setExposureCompensation(steps: Int) {
        controller.setExposureCompensation(steps)
    }

    override fun setIso(iso: Int) {
        controller.setIsoAuto(false)
        controller.setIso(iso)
    }

    override fun setIsoAuto(auto: Boolean) {
        controller.setIsoAuto(auto)
    }

    override fun setShutterSpeed(ns: Long) {
        controller.setShutterSpeedAuto(false)
        controller.setShutterSpeed(ns)
    }

    override fun setShutterSpeedAuto(auto: Boolean) {
        controller.setShutterSpeedAuto(auto)
    }

    override fun setMinShutterSpeedFloorNs(ns: Long) {
        controller.setRawMinShutterSpeedNs(ns.coerceAtLeast(0L))
    }

    override fun setAwbKelvin(kelvin: Int) {
        controller.setAwbTemperature(kelvin)
    }

    override fun setAwbAuto() {
        controller.setAwbMode(CameraMetadata.CONTROL_AWB_MODE_AUTO)
    }

    override fun setPhysicalAperture(aperture: Float) {
        controller.setPhysicalAperture(aperture)
    }

    override fun setPhysicalApertureAuto(auto: Boolean) {
        controller.setPhysicalApertureAuto(auto)
    }

    override fun setAutoFocus(auto: Boolean) {
        controller.setAutoFocus(auto)
    }

    override fun setFocusDistance(distance: Float) {
        controller.setAutoFocus(false)
        controller.setFocusDistance(distance)
    }

    override fun focusOnPoint(x: Float, y: Float, viewWidth: Int, viewHeight: Int) {
        controller.focusOnPoint(x, y, viewWidth, viewHeight)
    }

    override fun focusOnNormalizedPoint(nx: Float, ny: Float) {
        controller.focusOnNormalizedPoint(nx, ny, FocusPointSource.MANUAL)
    }

    override fun applyHardwareProfileBounds(profile: HardwareProfile) {
        val st = controller.state.value
        val step = st.getExposureCompensationStep().coerceAtLeast(0.1f)
        val evRange = st.getExposureCompensationRange()
        val evSteps = (profile.exposureBiasEv / step).roundToInt()
            .coerceIn(evRange.lower, evRange.upper)
        controller.setExposureCompensation(evSteps)

        if (profile.manualIso != null) {
            setIso(profile.manualIso!!)
        } else {
            controller.setIsoAuto(true)
        }

        if (profile.manualShutterNs != null) {
            setShutterSpeed(profile.manualShutterNs!!)
        } else {
            controller.setShutterSpeedAuto(true)
        }

        controller.setRawMinShutterSpeedNs(profile.shutterFloorNs ?: 0L)

        if (profile.manualWbKelvin != null) {
            controller.setAwbTemperature(profile.manualWbKelvin!!)
        } else {
            controller.setAwbMode(CameraMetadata.CONTROL_AWB_MODE_AUTO)
        }

        val availableStops = st.availableApertures
        if (availableStops.size > 1) {
            val targetF = profile.targetAperture
            if (targetF != null) {
                val nearest = availableStops.minByOrNull { kotlin.math.abs(it - targetF) } ?: targetF
                controller.setPhysicalAperture(nearest)
            } else {
                controller.setPhysicalApertureAuto(true)
            }
        }

        val metering = when (profile.meteringHint) {
            MeteringHint.CENTER -> MeteringMode.CENTER_WEIGHTED
            MeteringHint.HIGHLIGHT_PROTECT -> MeteringMode.SPOT
            MeteringHint.MATRIX, MeteringHint.FACE_PRIORITY -> MeteringMode.AVERAGE
        }
        controller.setMeteringMode(metering)
    }

    override fun setZoomRatio(ratio: Float) {
        controller.setZoomRatio(ratio)
    }

    override fun switchToCameraId(cameraId: String) {
        controller.switchToCameraId(cameraId)
    }

    override fun switchFrontBack() {
        controller.switchCamera()
    }

    fun toReadout(state: CameraState = controller.state.value): HardwareCameraReadout {
        val active = state.getCurrentCameraInfo()
        val evRange = state.getExposureCompensationRange()
        val flash = when (state.flashMode) {
            KameraFlashMode.ON.hardwareCode -> KameraFlashMode.ON
            KameraFlashMode.TORCH.hardwareCode -> KameraFlashMode.TORCH
            else -> KameraFlashMode.OFF
        }
        return HardwareCameraReadout(
            activeCameraId = state.currentCameraId,
            isFrontCamera = active?.lensType == LensType.FRONT,
            isPreviewActive = state.isPreviewActive,
            previewWidth = state.currentPreviewSize.width,
            previewHeight = state.currentPreviewSize.height,
            zoomRatio = state.zoomRatio,
            iso = state.iso,
            isIsoAuto = state.isIsoAuto,
            isoMin = active?.isoRange?.lower ?: 50,
            isoMax = active?.isoRange?.upper ?: 6400,
            shutterSpeedNs = state.shutterSpeed,
            isShutterAuto = state.isShutterSpeedAuto,
            shutterMinNs = active?.exposureTimeRange?.lower ?: 100_000L,
            shutterMaxNs = active?.exposureTimeRange?.upper ?: 1_000_000_000L,
            exposureCompensation = state.exposureCompensation,
            exposureCompMin = evRange.lower,
            exposureCompMax = evRange.upper,
            exposureCompStep = state.getExposureCompensationStep(),
            isAwbAuto = state.awbMode != CameraMetadata.CONTROL_AWB_MODE_OFF,
            awbKelvin = state.actualAwbTemperature ?: state.awbTemperature,
            isAwbLocked = controller.isPhotoAwbLocked(),
            availableApertures = state.availableApertures,
            currentAperture = state.physicalAperture ?: state.availableApertures.firstOrNull() ?: 0f,
            isApertureAuto = state.isApertureAuto,
            isAutoFocus = state.isAutoFocus,
            focusDistance = state.focusDistance,
            minFocusDistance = active?.minimumFocusDistance ?: 0f,
            flashMode = flash,
            hasFlashUnit = if (state.isPreviewActive) controller.isFlashAvailable() else (active?.lensType != LensType.FRONT),
        )
    }
}
