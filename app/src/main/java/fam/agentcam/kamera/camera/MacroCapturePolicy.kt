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

    // ==================== MACRO SESSION LIFECYCLE / MODE GUARD (#61) ====================

    /** Android-free lifecycle signal so the session guard is deterministic on pure JVM tests. */
    enum class MacroLifecycleSignal { ON_RESUME, ON_PAUSE, ON_STOP }

    /**
     * Single source of truth for one traditional macro assist session.
     *
     * [active] records macro intent; [foreground] records whether the hosting screen is resumed.
     * UI selection, MacroAssistBar visibility and preview peaking override must all read
     * [isMacroSessionEngaged] rather than mixing local booleans with pipeline state.
     */
    data class MacroSessionState(
        val active: Boolean = false,
        val macroPeakingOn: Boolean = true,
        val foreground: Boolean = true,
    )

    fun initialMacroSessionState(foreground: Boolean = true): MacroSessionState =
        MacroSessionState(foreground = foreground)

    fun engageMacroSession(
        current: MacroSessionState,
        isFrontCamera: Boolean,
        macroShortcutAvailable: Boolean,
    ): MacroSessionState {
        if (!current.foreground || isFrontCamera || !macroShortcutAvailable) {
            return exitMacroSession(current)
        }
        return MacroSessionState(active = true, macroPeakingOn = true, foreground = true)
    }

    /** Clean exit restores the user's untouched global peaking preference via effectivePeakingEnabled. */
    fun exitMacroSession(current: MacroSessionState): MacroSessionState =
        current.copy(active = false, macroPeakingOn = true)

    fun toggleMacroPeaking(current: MacroSessionState): MacroSessionState =
        if (current.active && current.foreground) {
            current.copy(macroPeakingOn = !current.macroPeakingOn)
        } else {
            current
        }

    /** ON_PAUSE / ON_STOP suspend macro override; ON_RESUME makes macro UI and peaking resume together. */
    fun onMacroLifecycleSignal(
        current: MacroSessionState,
        signal: MacroLifecycleSignal,
    ): MacroSessionState = when (signal) {
        MacroLifecycleSignal.ON_RESUME -> current.copy(foreground = true)
        MacroLifecycleSignal.ON_PAUSE, MacroLifecycleSignal.ON_STOP ->
            current.copy(foreground = false)
    }

    /** Switching SNAP <-> PRO cleanly exits macro so Pro dials and MacroAssistBar never stack or fight. */
    fun onMacroModeChanged(
        current: MacroSessionState,
        modeChanged: Boolean,
    ): MacroSessionState = if (modeChanged) exitMacroSession(current) else current

    /** Clears stale macro intent if front camera is selected or the macro-capable lens disappears. */
    fun reconcileMacroSession(
        current: MacroSessionState,
        isFrontCamera: Boolean,
        macroShortcutAvailable: Boolean,
    ): MacroSessionState =
        if (current.active && (isFrontCamera || !macroShortcutAvailable)) {
            exitMacroSession(current)
        } else {
            current
        }

    /** Only predicate allowed for macro pill selected state, MacroAssistBar and peaking override. */
    fun isMacroSessionEngaged(
        state: MacroSessionState,
        isFrontCamera: Boolean,
        macroShortcutAvailable: Boolean,
    ): Boolean = state.active && state.foreground && !isFrontCamera && macroShortcutAvailable
}
