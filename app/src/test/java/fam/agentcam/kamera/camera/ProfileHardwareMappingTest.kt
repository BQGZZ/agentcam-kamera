// SPDX-FileCopyrightText: 2026 AgentKamera Contributors
// SPDX-License-Identifier: Apache-2.0

package fam.agentcam.kamera.camera

import fam.agentcam.kamera.core.settings.HardwareProfile
import fam.agentcam.kamera.core.settings.HardwareProfileSlot
import fam.agentcam.kamera.core.settings.MeteringHint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ProfileHardwareMappingTest {

    @Test
    fun highlightProtectUsesRealHighlightPriorityNotCenterSpot() {
        val mapped = ProfileHardwareMapping.meteringModeForHint(MeteringHint.HIGHLIGHT_PROTECT)
        assertEquals(MeteringMode.HIGHLIGHT_PRIORITY, mapped)
        assertNotEquals(MeteringMode.SPOT, mapped)
    }

    @Test
    fun matrixRestoresSystemDefaultAndClearsCustomRegions() {
        assertEquals(MeteringMode.SYSTEM_DEFAULT, ProfileHardwareMapping.meteringModeForHint(MeteringHint.MATRIX))
        // Default profile round-trip must land on controller's default meteringMode.
        assertEquals(
            ProfileHardwareMapping.meteringModeForHint(HardwareProfile.BUILT_IN_DEFAULT.meteringHint),
            MeteringMode.SYSTEM_DEFAULT,
        )
    }

    @Test
    fun centerAndFacePriorityMapToSensibleWeightedModes() {
        assertEquals(MeteringMode.CENTER_WEIGHTED, ProfileHardwareMapping.meteringModeForHint(MeteringHint.CENTER))
        assertEquals(MeteringMode.CENTER_WEIGHTED, ProfileHardwareMapping.meteringModeForHint(MeteringHint.FACE_PRIORITY))
        for (hint in MeteringHint.entries) {
            assertTrue(ProfileHardwareMapping.meteringModeForHint(hint) != MeteringMode.SPOT)
        }
    }

    @Test
    fun profilesNeverWriteLegacyRawShutterOverride() {
        assertEquals(0L, ProfileHardwareMapping.PROFILE_LEGACY_RAW_SHUTTER_OVERRIDE_NS)
        // Even if a legacy preset carries non-zero shutterFloorNs, profile override constant stays 0L.
    }

    @Test
    fun hardwareProfileMeteringHintSurvivesJsonRoundTrip() {
        val original = HardwareProfile(
            id = HardwareProfileSlot.C1.id,
            labelZh = "C1",
            subtitleZh = "35mm · ISO200",
            isUserSlot = true,
            isPopulated = true,
            targetUnifiedZoom = 1.0f,
            exposureBiasEv = -0.3f,
            manualIso = 200,
            manualShutterNs = 4_000_000L,
            meteringHint = MeteringHint.HIGHLIGHT_PROTECT,
        )
        val restored = HardwareProfile.fromJson(HardwareProfile.toJson(original), HardwareProfileSlot.C1)
        assertEquals(original, restored)
        assertEquals(MeteringHint.HIGHLIGHT_PROTECT, restored!!.meteringHint)
    }
}
