package fam.agentcam.kamera.camera

import java.util.Locale
import kotlin.math.abs

/**
 * Pure-JVM policy for the traditional (non-host) macro shortcut (#59).
 *
 * Traditional direct-control path only: no agent/host state machine calls and no legacy
 * CameraDiscovery classification mutations. Uses a dedicated macro lens when one exists,
 * otherwise falls back to the closest-focusing ultra-wide lens with near-focus capability.
 */
object MacroCapturePolicy {

    const val DEFAULT_MF_STEP_DIOPTERS: Float = 0.5f
    /** Ultra-wide fallback must focus at or closer than 10cm (>=10 diopters) to qualify as macro. */
    const val MIN_UW_MACRO_FOCUS_DIOPTERS: Float = 10f

    data class LensCandidate(
        val cameraId: String,
        val isBackFacing: Boolean,
        val isUltraWide: Boolean,
        val isMacroType: Boolean,
        val intrinsicZoomRatio: Float,
        val minimumFocusDistance: Float,
    )

    data class MacroTarget(
        val cameraId: String,
        val unifiedZoom: Float,
        val isUltraWideFallback: Boolean,
        val minFocusDiopters: Float,
    )

    fun selectMacroTarget(candidates: List<LensCandidate>): MacroTarget? {
        val rear = candidates.filter { it.isBackFacing }

        val dedicated = rear.filter { it.isMacroType }
            .sortedWith(
                compareByDescending<LensCandidate> { it.minimumFocusDistance }
                    .thenBy { abs(it.intrinsicZoomRatio - 1f) }
                    .thenBy { it.cameraId },
            )
            .firstOrNull()
        if (dedicated != null) {
            return MacroTarget(
                cameraId = dedicated.cameraId,
                unifiedZoom = dedicated.intrinsicZoomRatio.coerceAtLeast(0.1f),
                isUltraWideFallback = false,
                minFocusDiopters = dedicated.minimumFocusDistance,
            )
        }

        val closeFocusUltraWide = rear
            .filter {
                it.isUltraWide &&
                    it.minimumFocusDistance.isFinite() &&
                    it.minimumFocusDistance >= MIN_UW_MACRO_FOCUS_DIOPTERS
            }
            .sortedWith(
                compareByDescending<LensCandidate> { it.minimumFocusDistance }
                    .thenBy { it.intrinsicZoomRatio }
                    .thenBy { it.cameraId },
            )
            .firstOrNull() ?: return null

        return MacroTarget(
            cameraId = closeFocusUltraWide.cameraId,
            unifiedZoom = closeFocusUltraWide.intrinsicZoomRatio.coerceAtLeast(0.1f),
            isUltraWideFallback = true,
            minFocusDiopters = closeFocusUltraWide.minimumFocusDistance,
        )
    }

    fun shouldShowMacroShortcut(candidates: List<LensCandidate>, isFrontCamera: Boolean): Boolean =
        !isFrontCamera && selectMacroTarget(candidates) != null

    /** Macro session overrides peaking temporarily; exiting restores user preference untouched. */
    fun effectivePeakingEnabled(
        macroActive: Boolean,
        macroPeakingOn: Boolean,
        userPeakingEnabled: Boolean,
    ): Boolean = if (macroActive) macroPeakingOn else userPeakingEnabled

    /** Zoom to restore on exiting macro via the macro pill (main optical anchor closest to 1.0x). */
    fun selectMacroExitZoom(opticalUnifiedZooms: List<Float>): Float? {
        val finite = opticalUnifiedZooms.filter { it.isFinite() && it > 0f }
        if (finite.isEmpty()) return null
        val withinBand = finite.filter { abs(it - 1f) < 0.2f }
        val pool = if (withinBand.isNotEmpty()) withinBand else finite
        return pool.minByOrNull { abs(it - 1f) }
    }

    fun stepFocusDistance(
        currentDiopters: Float,
        deltaDiopters: Float,
        maxFocusDiopters: Float,
    ): Float {
        val hi = if (maxFocusDiopters.isFinite()) maxFocusDiopters.coerceAtLeast(0f) else 0f
        val base = if (currentDiopters.isFinite()) currentDiopters.coerceIn(0f, hi) else 0f
        val delta = if (deltaDiopters.isFinite()) deltaDiopters else 0f
        return (base + delta).coerceIn(0f, hi)
    }

    fun focusDistanceCmText(diopters: Float): String {
        if (!diopters.isFinite() || diopters <= 0.05f) return "∞"
        val cm = 100.0 / diopters.toDouble()
        return if (cm >= 99.95) {
            String.format(Locale.US, "%.1fm", cm / 100.0)
        } else {
            String.format(Locale.US, "%.1fcm", cm)
        }
    }
}
