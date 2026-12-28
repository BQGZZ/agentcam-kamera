package fam.agentcam.kamera.camera

import kotlin.math.roundToInt
import kotlin.math.roundToLong

/**
 * Pure JVM anti-blur exposure-time ceiling policy ("最低快门速度" / minimum shutter speed floor).
 *
 * Physical unit clarification:
 * Shutter speed (1/N s) and exposure duration (time in nanoseconds) are reciprocals. A minimum
 * shutter speed of 1/125s (8_000_000 ns) means exposure duration must be AT MOST 8ms
 * (`baseExposureTimeNs <= maxExposureDurationNs`). Faster shutter speeds (smaller duration ns)
 * already satisfy the floor and must NEVER be slowed down.
 *
 * Zero Android dependencies so every branch is verified by local and CI JVM unit tests.
 */
object ShutterSpeedFloorPolicy {

    /**
     * Applies an exposure-time ceiling while preserving scene brightness (exposure product ~ ISO * time).
     *
     * @param maxExposureDurationNs longest allowed exposure duration in ns; `<= 0L` disables the ceiling.
     * @return adjusted `Pair(iso, exposureTimeNs)`; unchanged pair when ceiling is disabled or already met.
     */
    fun applyExposureTimeCeiling(
        baseIso: Int,
        baseExposureTimeNs: Long,
        maxExposureDurationNs: Long,
        isoLower: Int,
        isoUpper: Int,
        exposureLowerNs: Long,
        exposureUpperNs: Long,
    ): Pair<Int, Long> {
        if (maxExposureDurationNs <= 0L) return Pair(baseIso, baseExposureTimeNs)
        if (baseIso <= 0 || baseExposureTimeNs <= 0L) return Pair(baseIso, baseExposureTimeNs)

        val iMin = minOf(isoLower, isoUpper).coerceAtLeast(1)
        val iMax = maxOf(isoLower, isoUpper).coerceAtLeast(iMin)
        val expMin = minOf(exposureLowerNs, exposureUpperNs).coerceAtLeast(1L)
        val expMax = maxOf(exposureLowerNs, exposureUpperNs).coerceAtLeast(expMin)

        val limitNs = maxExposureDurationNs.coerceIn(expMin, expMax)
        // Already fast enough (exposure duration <= ceiling) -> never slow down a fast shutter!
        if (baseExposureTimeNs <= limitNs) return Pair(baseIso, baseExposureTimeNs)

        val clampedBaseIso = baseIso.coerceIn(iMin, iMax)
        val exposureProduct = clampedBaseIso.toDouble() * baseExposureTimeNs.toDouble()
        val requiredIso = (exposureProduct / limitNs.toDouble()).roundToInt()

        if (requiredIso in iMin..iMax) {
            // Can reach exact ceiling duration with equivalent brightness by raising ISO.
            return Pair(requiredIso.coerceIn(iMin, iMax), limitNs)
        }

        // ISO upper bound reached: shorten exposure time as far as max ISO allows (still strictly faster
        // than baseExposureTimeNs, never underexpose beyond physical sensor limit). Result must never
        // exceed hardware expMax even when caller passed an out-of-envelope baseExposureTimeNs.
        val shortestAtMaxIso = (exposureProduct / iMax.toDouble()).roundToLong()
            .coerceIn(limitNs, minOf(baseExposureTimeNs, expMax))
        return Pair(iMax, shortestAtMaxIso)
    }
}
