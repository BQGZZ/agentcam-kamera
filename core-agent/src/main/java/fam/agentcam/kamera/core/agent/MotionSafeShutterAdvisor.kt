package fam.agentcam.kamera.core.agent

import kotlin.math.roundToInt
import kotlin.math.sqrt

data class MotionSafeShutterAdvice(
    val angularSpeedRadPerSec: Float,
    val safeMinShutterNs: Long,
    val blurRiskDetected: Boolean,
    val labelZh: String,
)

/**
 * L1 (<1ms, zero-model) deterministic handheld motion-safe shutter reflex.
 *
 * Uses live gyroscope angular speed + 35mm-equivalent focal length (18mm / 35mm / 85mm+ on Z70U)
 * with optical image stabilization (OIS) headroom to compute a blur-safe minimum shutter speed.
 */
object MotionSafeShutterAdvisor {

    fun evaluate(
        gyroX: Float,
        gyroY: Float,
        gyroZ: Float,
        equivalentFocalMm: Int,
        currentShutterNs: Long,
        hasOis: Boolean = true,
    ): MotionSafeShutterAdvice {
        val omega = sqrt(gyroX * gyroX + gyroY * gyroY + gyroZ * gyroZ)
        val focal = equivalentFocalMm.coerceIn(14, 400).toFloat()

        // Reciprocal rule with OIS (~1.5 stops steadier when hands are calm) and motion escalation
        val oisFactor = if (hasOis) 0.55f else 1.0f
        val motionMultiplier = when {
            omega < 0.08f -> 1.0f
            omega < 0.25f -> 1.5f
            omega < 0.60f -> 2.4f
            else -> 3.5f
        }
        val targetReciprocal = (focal * oisFactor * motionMultiplier).coerceIn(15f, 1000f)
        val safeShutterNs = (1_000_000_000.0 / targetReciprocal).toLong()
        val blurRisk = currentShutterNs > 0L && currentShutterNs > (safeShutterNs * 1.35f).toLong()

        val denom = (1_000_000_000.0 / safeShutterNs).roundToInt().coerceAtLeast(1)
        val label = if (blurRisk) {
            "防抖快门 1/${denom}s"
        } else {
            "手持稳定 · 1/${denom}s+"
        }
        return MotionSafeShutterAdvice(
            angularSpeedRadPerSec = omega,
            safeMinShutterNs = safeShutterNs,
            blurRiskDetected = blurRisk,
            labelZh = label,
        )
    }
}
