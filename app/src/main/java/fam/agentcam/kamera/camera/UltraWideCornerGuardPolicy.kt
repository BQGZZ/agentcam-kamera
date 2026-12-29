package fam.agentcam.kamera.camera

/**
 * Pure-JVM policy determining whether a standalone ultra-wide physical lens requires a centered
 * hardware crop floor to exclude optical image-circle dead corners when the Camera2 HAL does not
 * advertise any active distortion-correction mode.
 *
 * Measured on Nubia Z70 Ultra (`cam=2`, activeArray `4000x3000`, `DistortionCorrection modes=[]`):
 * diagonal pitch-black image-circle vignetting extends ~10-11% inward from each corner, requiring
 * `>= 1.28x` centered crop (`1.30x` with dark-penumbra margin -> `~3077x2308` clean rectangular
 * frame, `~16.7mm` eq35 FOV) so live preview, tap-to-focus metering, and captured companion JPG
 * stay 100% WYSIWYG without dark corners, while RAW DNG stays untouched full sensor array.
 */
internal object UltraWideCornerGuardPolicy {
    /** Default centered crop zoom floor excluding optical dead corners + dark penumbra rim. */
    const val DEFAULT_SAFE_ZOOM_FLOOR: Float = 1.30f

    /** `CameraMetadata.DISTORTION_CORRECTION_MODE_OFF` (0) kept as raw Int for pure-JVM tests. */
    const val DISTORTION_MODE_OFF: Int = 0

    /**
     * Resolves the effective hardware zoom ratio for Camera2 `SCALER_CROP_REGION` /
     * `CONTROL_ZOOM_RATIO`. Leaves [requestedZoomRatio] untouched when:
     * - [opticalFixEnabled] is false (user explicitly turned off optical fix in Settings),
     * - [lensType] is not [LensType.BACK_ULTRA_WIDE],
     * - HAL already advertises an active distortion-correction mode (`FAST` / `HIGH_QUALITY`), or
     * - [requestedZoomRatio] is already at or above the safe floor.
     */
    fun resolveEffectiveHardwareZoom(
        requestedZoomRatio: Float,
        lensType: LensType?,
        opticalFixEnabled: Boolean,
        availableDistortionModes: IntArray,
        minSupportedZoom: Float = 1.0f,
        maxSupportedZoom: Float = 1.0f,
        safeZoomFloor: Float = DEFAULT_SAFE_ZOOM_FLOOR,
    ): Float {
        val safeRequested = if (requestedZoomRatio.isFinite()) requestedZoomRatio else 1.0f
        if (!opticalFixEnabled || lensType != LensType.BACK_ULTRA_WIDE) {
            return safeRequested
        }
        val hasActiveHardwareDistortionCorrection = availableDistortionModes.any {
            it != DISTORTION_MODE_OFF
        }
        if (hasActiveHardwareDistortionCorrection) {
            return safeRequested
        }
        if (!maxSupportedZoom.isFinite() || maxSupportedZoom <= 1.0f) {
            return safeRequested
        }
        val clampedMin = if (minSupportedZoom.isFinite()) minSupportedZoom else 1.0f
        val safeFloor = if (safeZoomFloor.isFinite()) safeZoomFloor else DEFAULT_SAFE_ZOOM_FLOOR
        val clampedFloor = safeFloor.coerceIn(clampedMin, maxSupportedZoom)
        return maxOf(safeRequested, clampedFloor)
    }
}
