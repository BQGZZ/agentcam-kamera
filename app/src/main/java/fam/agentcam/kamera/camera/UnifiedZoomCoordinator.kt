package fam.agentcam.kamera.camera

import kotlin.math.abs
import kotlin.math.roundToInt

/** Quick-tap focal anchor along the unified continuous rear zoom rail. */
data class UnifiedFocalAnchor(
    val unifiedZoom: Float,
    val label: String,
    val focalLength35mm: Int?,
    val isOpticalNative: Boolean,
)

enum class UnifiedZoomStrategy(val labelZh: String) {
    /** Single Camera2 LOGICAL_MULTI_CAMERA session; HAL handles internal optical handoff/fusion via CONTROL_ZOOM_RATIO. */
    LOGICAL_SINGLE_SESSION("融合变焦"),
    /** Unified zoom rail with automatic background physical-sensor handoff (used for native per-sensor RAW or OEM-restricted logical ranges). */
    SEAMLESS_AUTO_HANDOFF("自动无感切镜"),
}

data class UnifiedZoomResolution(
    val targetCamera: CameraInfo,
    val localZoomRatio: Float,
    val unifiedZoomRatio: Float,
    val requiresCameraSwitch: Boolean,
    val strategy: UnifiedZoomStrategy,
)

/**
 * Unifies all rear lenses (e.g., Nubia Z70 Ultra 18mm / 35mm / 85mm) into a single continuous
 * zoom coordinate space normalized to the main rear camera (1.0x).
 *
 * - Prefers single-session Camera2 LOGICAL_MULTI_CAMERA (`CONTROL_ZOOM_RATIO`) whenever the logical
 *   main camera exposes the target range and native single-sensor RAW is not forcing physical handoff.
 * - Falls back transparently to automatic sensor handoff with hysteresis so the user only sees one
 *   continuous focal-length rail and pinch-to-zoom gesture rather than disconnected camera switches.
 */
object UnifiedZoomCoordinator {

    private const val HYSTERESIS_BAND = 0.06f
    private const val MAX_UNIFIED_ZOOM_CAP = 15f

    fun mainRearCamera(cameras: List<CameraInfo>): CameraInfo? {
        val rear = rearPhysicalCameras(cameras)
        return rear.firstOrNull { it.lensType == LensType.BACK_MAIN }
            ?: rear.minByOrNull { abs(it.intrinsicZoomRatio - 1f) }
    }

    fun rearPhysicalCameras(cameras: List<CameraInfo>): List<CameraInfo> {
        return cameras
            .filter { it.lensType != LensType.FRONT && !it.isVirtualIszLens }
            .sortedBy { it.intrinsicZoomRatio }
    }

    /** Whether the rear main camera can span multiple optical focal lengths inside one logical Camera2 session. */
    fun supportsLogicalSingleSession(mainCamera: CameraInfo?, rearCameras: List<CameraInfo>): Boolean {
        if (mainCamera == null) return false
        val hasWideViaLogical = mainCamera.minZoom < 0.92f
        val hasMultiPhysicalChildren = mainCamera.physicalCameraIds.size > 1
        val hasOnlySingleRearLens = rearCameras.size <= 1
        return hasWideViaLogical || hasMultiPhysicalChildren || hasOnlySingleRearLens
    }

    fun computeUnifiedRange(cameras: List<CameraInfo>): ClosedFloatingPointRange<Float> {
        val rear = rearPhysicalCameras(cameras)
        if (rear.isEmpty()) return 1f..4f
        val main = mainRearCamera(cameras)
        val minFromPhysical = rear.minOf { it.intrinsicZoomRatio.coerceAtLeast(0.4f) }
        val minFromLogical = main?.minZoom?.coerceAtLeast(0.4f) ?: 1f
        val minUnified = minOf(minFromPhysical, minFromLogical).coerceAtMost(1f)

        val maxFromPhysical = rear.maxOf { (it.intrinsicZoomRatio * it.maxZoom).coerceAtLeast(it.intrinsicZoomRatio) }
        val maxFromLogical = main?.maxZoom ?: 4f
        val maxUnified = maxOf(maxFromPhysical, maxFromLogical).coerceIn(2f, MAX_UNIFIED_ZOOM_CAP)
        return minUnified..maxUnified
    }

    fun buildFocalAnchors(cameras: List<CameraInfo>): List<UnifiedFocalAnchor> {
        val rear = rearPhysicalCameras(cameras)
        val main = mainRearCamera(cameras) ?: return emptyList()
        val mainMm = main.focalLength35mmEquivalent.takeIf { it > 1f }
        val range = computeUnifiedRange(cameras)

        val rawAnchors = mutableListOf<UnifiedFocalAnchor>()

        // 1. Add every distinct optical rear lens (e.g., 18mm, 35mm, 85mm)
        rear.forEach { cam ->
            val z = cam.intrinsicZoomRatio.coerceIn(range.start, range.endInclusive)
            val mm = cam.focalLength35mmEquivalent.takeIf { it > 1f }?.roundToInt()
                ?: mainMm?.let { (it * z).roundToInt() }
            rawAnchors += UnifiedFocalAnchor(
                unifiedZoom = z,
                label = mm?.let { "${it}mm" } ?: formatZoomLabel(z),
                focalLength35mm = mm,
                isOpticalNative = true,
            )
        }

        // 2. If logical main supports <1x ultra-wide without a separate physical entry, expose it too
        if (main.minZoom < 0.85f && rawAnchors.none { it.unifiedZoom < 0.85f }) {
            val z = main.minZoom
            val mm = mainMm?.let { (it * z).roundToInt() }
            rawAnchors += UnifiedFocalAnchor(
                unifiedZoom = z,
                label = mm?.let { "${it}mm" } ?: formatZoomLabel(z),
                focalLength35mm = mm,
                isOpticalNative = true,
            )
        }

        // 3. Add a useful 2x crop anchor between main (1x) and tele (if tele > 2.2x or absent)
        if (2.0f <= range.endInclusive && rawAnchors.none { abs(it.unifiedZoom - 2.0f) < 0.25f }) {
            val mm = mainMm?.let { (it * 2.0f).roundToInt() }
            rawAnchors += UnifiedFocalAnchor(
                unifiedZoom = 2.0f,
                label = mm?.let { "${it}mm" } ?: "2x",
                focalLength35mm = mm,
                isOpticalNative = false,
            )
        }

        // 4. Add a 2x-tele reach anchor (e.g. 170mm on 85mm tele, or 5x on 24mm main) if within range
        val longestOptical = rawAnchors.filter { it.isOpticalNative }.maxOfOrNull { it.unifiedZoom } ?: 1f
        val reachZoom = (longestOptical * 2f).coerceAtMost(range.endInclusive)
        if (reachZoom >= longestOptical * 1.6f && rawAnchors.none { abs(it.unifiedZoom - reachZoom) < 0.4f }) {
            val mm = mainMm?.let { (it * reachZoom).roundToInt() }
            rawAnchors += UnifiedFocalAnchor(
                unifiedZoom = reachZoom,
                label = mm?.let { "${it}mm" } ?: formatZoomLabel(reachZoom),
                focalLength35mm = mm,
                isOpticalNative = false,
            )
        }

        // Deduplicate anchors that are very close in zoom ratio, preferring optical natives
        val sorted = rawAnchors.sortedBy { it.unifiedZoom }
        val deduped = mutableListOf<UnifiedFocalAnchor>()
        for (anchor in sorted) {
            val last = deduped.lastOrNull()
            if (last != null && abs(anchor.unifiedZoom - last.unifiedZoom) < 0.12f) {
                if (anchor.isOpticalNative && !last.isOpticalNative) {
                    deduped[deduped.lastIndex] = anchor
                }
            } else {
                deduped += anchor
            }
        }
        return deduped
    }

    /**
     * Resolves [requestedUnifiedZoom] to the target [CameraInfo] and local [Camera2Controller.setZoomRatio] value.
     */
    fun resolveTarget(
        requestedUnifiedZoom: Float,
        cameras: List<CameraInfo>,
        currentCamera: CameraInfo?,
        preferSingleLogicalSession: Boolean,
        bypassHysteresis: Boolean = false,
    ): UnifiedZoomResolution? {
        val rear = rearPhysicalCameras(cameras)
        val main = mainRearCamera(cameras) ?: currentCamera ?: return null
        val range = computeUnifiedRange(cameras)
        val clampedUnified = requestedUnifiedZoom.coerceIn(range.start, range.endInclusive)

        // Fast path: stay inside the single logical multi-camera session whenever HAL covers the target range.
        val logicalCoversTarget = supportsLogicalSingleSession(main, rear) &&
            clampedUnified >= main.minZoom - 0.01f &&
            clampedUnified <= main.maxZoom + 0.01f
        if (preferSingleLogicalSession && logicalCoversTarget) {
            val localZoom = clampedUnified.coerceIn(main.minZoom, main.maxZoom)
            return UnifiedZoomResolution(
                targetCamera = main,
                localZoomRatio = localZoom,
                unifiedZoomRatio = clampedUnified,
                requiresCameraSwitch = currentCamera?.cameraId != main.cameraId,
                strategy = UnifiedZoomStrategy.LOGICAL_SINGLE_SESSION,
            )
        }

        // Seamless automatic multi-sensor handoff: choose the highest-intrinsic optical lens <= clampedUnified
        // (with hysteresis around boundaries to avoid flicker during pinch gestures).
        val chosen = chooseOptimalPhysicalLens(
            unifiedZoom = clampedUnified,
            rearCameras = rear,
            currentCamera = currentCamera,
            bypassHysteresis = bypassHysteresis,
        ) ?: main

        val localZoom = (clampedUnified / chosen.intrinsicZoomRatio.coerceAtLeast(0.1f))
            .coerceIn(chosen.minZoom, chosen.maxZoom)

        return UnifiedZoomResolution(
            targetCamera = chosen,
            localZoomRatio = localZoom,
            unifiedZoomRatio = clampedUnified,
            requiresCameraSwitch = currentCamera?.cameraId != chosen.cameraId,
            strategy = if (rear.size <= 1) {
                UnifiedZoomStrategy.LOGICAL_SINGLE_SESSION
            } else {
                UnifiedZoomStrategy.SEAMLESS_AUTO_HANDOFF
            },
        )
    }

    private fun chooseOptimalPhysicalLens(
        unifiedZoom: Float,
        rearCameras: List<CameraInfo>,
        currentCamera: CameraInfo?,
        bypassHysteresis: Boolean = false,
    ): CameraInfo? {
        if (rearCameras.isEmpty()) return currentCamera
        val eligible = rearCameras.filter { !it.isVirtualIszLens }.sortedBy { it.intrinsicZoomRatio }
        if (eligible.size == 1) return eligible.first()

        // Find the ideal lens whose intrinsic zoom is closest without exceeding unifiedZoom
        // (with a tiny tolerance so tapping a 0.5x or 2.4x anchor lands squarely on its optical sensor).
        var ideal = eligible.first()
        for (cam in eligible) {
            if (unifiedZoom >= cam.intrinsicZoomRatio - 0.04f) {
                ideal = cam
            }
        }

        // Apply hysteresis only during continuous pinch gestures; explicit focal anchor taps and
        // macro exits (bypassHysteresis=true) must always land directly on the target optical lens.
        if (!bypassHysteresis) {
            val current = currentCamera?.takeIf { cur -> eligible.any { it.cameraId == cur.cameraId } }
            if (current != null && current.cameraId != ideal.cameraId) {
                val boundary = maxOf(current.intrinsicZoomRatio, ideal.intrinsicZoomRatio)
                val currentCanCover = unifiedZoom >= current.intrinsicZoomRatio * current.minZoom &&
                    unifiedZoom <= current.intrinsicZoomRatio * current.maxZoom
                if (currentCanCover && abs(unifiedZoom - boundary) < HYSTERESIS_BAND) {
                    return current
                }
            }
        }
        return ideal
    }

    fun computeEquivalentFocalMm(
        unifiedZoom: Float,
        cameras: List<CameraInfo>,
        activeCamera: CameraInfo?,
    ): Int? {
        if (activeCamera?.lensType == LensType.FRONT) {
            return activeCamera.focalLength35mmEquivalent.takeIf { it > 1f }?.roundToInt()
        }
        val mainMm = mainRearCamera(cameras)?.focalLength35mmEquivalent?.takeIf { it > 1f }
            ?: activeCamera?.focalLength35mmEquivalent?.takeIf { it > 1f }
            ?: return null
        return (mainMm * unifiedZoom).roundToInt().coerceAtLeast(10)
    }

    fun formatZoomLabel(zoom: Float): String {
        val rounded = (zoom * 10f).roundToInt() / 10f
        return if (abs(rounded - rounded.roundToInt()) < 0.05f) {
            "${rounded.roundToInt()}x"
        } else {
            "${rounded}x"
        }
    }
}
