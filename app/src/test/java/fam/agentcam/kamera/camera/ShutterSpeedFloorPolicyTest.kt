package fam.agentcam.kamera.camera

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ShutterSpeedFloorPolicyTest {

    @Test
    fun fasterShutterInDaylightIsNeverSlowedDown() {
        // AE chose 2ms (1/500s) in bright daylight; floor is 1/125s (8ms) -> MUST stay 2ms untouched!
        val (iso, dur) = ShutterSpeedFloorPolicy.applyExposureTimeCeiling(
            baseIso = 100, baseExposureTimeNs = 2_000_000L, maxExposureDurationNs = 8_000_000L,
            isoLower = 50, isoUpper = 6400, exposureLowerNs = 100_000L, exposureUpperNs = 1_000_000_000L,
        )
        assertEquals(100, iso)
        assertEquals(2_000_000L, dur)
    }

    @Test
    fun slowShutterIsShortenedToCeilingWithEquivalentIsoBoost() {
        // Dark scene: AE chose 50ms (1/20s) at ISO 400; ceiling 10ms (1/100s) -> shorten to 10ms, ISO x5 = 2000.
        val (iso, dur) = ShutterSpeedFloorPolicy.applyExposureTimeCeiling(
            baseIso = 400, baseExposureTimeNs = 50_000_000L, maxExposureDurationNs = 10_000_000L,
            isoLower = 50, isoUpper = 6400, exposureLowerNs = 100_000L, exposureUpperNs = 1_000_000_000L,
        )
        assertEquals(10_000_000L, dur)
        assertEquals(2000, iso)
    }

    @Test
    fun extremeLowLightHitsIsoCeilingAndStillShortensExposureNeverSlowsDown() {
        val (iso, dur) = ShutterSpeedFloorPolicy.applyExposureTimeCeiling(
            baseIso = 640, baseExposureTimeNs = 200_000_000L, maxExposureDurationNs = 10_000_000L,
            isoLower = 50, isoUpper = 800, exposureLowerNs = 100_000L, exposureUpperNs = 1_000_000_000L,
        )
        assertEquals(800, iso)
        assertTrue("duration must be shortened below base 200ms, got $dur", dur < 200_000_000L)
        assertTrue("duration must respect limit as much as possible (>= limit), got $dur", dur >= 10_000_000L)
        assertTrue(iso.toDouble() * dur >= 0.95 * 640.0 * 200_000_000L)
    }

    @Test
    fun outOfRangeBaseExposureNeverExceedsHardwareExpMax() {
        // base=100ms exceeds hardware expMax=8ms; limit=4ms; ISO hits 200 ceiling -> duration must stay <= 8ms
        val (iso, dur) = ShutterSpeedFloorPolicy.applyExposureTimeCeiling(
            baseIso = 100, baseExposureTimeNs = 100_000_000L, maxExposureDurationNs = 4_000_000L,
            isoLower = 50, isoUpper = 200, exposureLowerNs = 1_000_000L, exposureUpperNs = 8_000_000L,
        )
        assertEquals(200, iso)
        assertTrue("duration must not exceed hardware expMax 8ms, got $dur", dur <= 8_000_000L)
        assertTrue("duration must not exceed limit..expMax lower bound, got $dur", dur >= 4_000_000L)
        assertTrue("duration must still be faster than base 100ms", dur < 100_000_000L)

        // Already at max ISO with oversized base exposure -> clamps to expMax exactly
        val (iso2, dur2) = ShutterSpeedFloorPolicy.applyExposureTimeCeiling(
            baseIso = 6400, baseExposureTimeNs = 100_000_000L, maxExposureDurationNs = 4_000_000L,
            isoLower = 50, isoUpper = 6400, exposureLowerNs = 1_000_000L, exposureUpperNs = 8_000_000L,
        )
        assertEquals(6400, iso2)
        assertEquals(8_000_000L, dur2)
    }

    @Test
    fun zeroOrNegativeCeilingDisablesConstraint() {
        val origIso = 250
        val origNs = 80_000_000L
        assertEquals(Pair(origIso, origNs), ShutterSpeedFloorPolicy.applyExposureTimeCeiling(
            origIso, origNs, 0L, 50, 6400, 100_000L, 1_000_000_000L,
        ))
        assertEquals(Pair(origIso, origNs), ShutterSpeedFloorPolicy.applyExposureTimeCeiling(
            origIso, origNs, -5L, 50, 6400, 100_000L, 1_000_000_000L,
        ))
    }

    @Test
    fun ceilingOutsideHardwareRangeIsClampedAndBoundsNormalized() {
        val (iso, dur) = ShutterSpeedFloorPolicy.applyExposureTimeCeiling(
            baseIso = 100, baseExposureTimeNs = 100_000_000L, maxExposureDurationNs = 1_000_000L,
            isoLower = 6400, isoUpper = 100, exposureLowerNs = 10_000_000L, exposureUpperNs = 5_000_000L,
        )
        assertEquals(5_000_000L, dur)
        assertTrue("iso should stay within [100, 6400], got $iso", iso in 100..6400)
    }
}
