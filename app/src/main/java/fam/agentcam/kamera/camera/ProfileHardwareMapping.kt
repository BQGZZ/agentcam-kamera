// SPDX-FileCopyrightText: 2026 AgentKamera Contributors
// SPDX-License-Identifier: Apache-2.0

package fam.agentcam.kamera.camera

import fam.agentcam.kamera.core.settings.MeteringHint

/**
 * Pure mapping policy from declarative shooting-profile hints to concrete controller metering
 * modes and legacy RAW shutter override behavior.
 *
 * Kept independent of Camera2 classes so mappings are directly verifiable by JVM unit tests.
 */
object ProfileHardwareMapping {

    /**
     * Legacy rawMinShutterSpeedNs value written by shooting profiles.
     *
     * Always 0L: in Camera2Controller that field is read only by RAW still-capture requests
     * (never by preview or JPG capture), and its historical formula snapped exposure time
     * *toward* the configured duration in both directions. Writing a profile's shutterFloorNs
     * there could slow down an already-safe shutter. Dynamic anti-blur exposure ceilings belong
     * to the host policy (ShutterSpeedFloorPolicy), not a static shooting profile field.
     */
    const val PROFILE_LEGACY_RAW_SHUTTER_OVERRIDE_NS: Long = 0L

    /**
     * Maps declarative metering hints to MeteringMode values that exist on Camera2Controller:
     * - HIGHLIGHT_PROTECT -> HIGHLIGHT_PRIORITY (tracks bright highlight regions, instead of the
     *   previous 6% center SPOT region which could meter a dark center and blow out highlights).
     * - CENTER -> CENTER_WEIGHTED.
     * - MATRIX -> SYSTEM_DEFAULT (HAL default metering and clears custom AE regions, restoring
     *   the controller's initial default meteringMode).
     * - FACE_PRIORITY -> CENTER_WEIGHTED (honest interim approximation until face-region AE
     *   rectangles are wired; previously it fell through to uniform full-frame AVERAGE).
     */
    fun meteringModeForHint(hint: MeteringHint): MeteringMode = when (hint) {
        MeteringHint.HIGHLIGHT_PROTECT -> MeteringMode.HIGHLIGHT_PRIORITY
        MeteringHint.CENTER -> MeteringMode.CENTER_WEIGHTED
        MeteringHint.MATRIX -> MeteringMode.SYSTEM_DEFAULT
        MeteringHint.FACE_PRIORITY -> MeteringMode.CENTER_WEIGHTED
    }
}
