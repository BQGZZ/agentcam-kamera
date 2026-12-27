package fam.agentcam.kamera.core.agent

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** Normalized face detection DTO decoupled from Android RectF / TFLite classes for pure JVM testing. */
data class DetectedFaceBox(
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
    val confidence: Float,
    /** Normalized eye points: (rightEyeX, rightEyeY, leftEyeX, leftEyeY). */
    val rightEyeX: Float? = null,
    val rightEyeY: Float? = null,
    val leftEyeX: Float? = null,
    val leftEyeY: Float? = null,
) {
    val width: Float get() = max(0f, right - left)
    val height: Float get() = max(0f, bottom - top)
    val area: Float get() = width * height
    val centerX: Float get() = (left + right) * 0.5f
    val centerY: Float get() = (top + bottom) * 0.5f

    /** Priority AF point favors the midpoint between both eyes when keypoints are available. */
    fun eyeFocusPoint(): Pair<Float, Float> {
        val rx = rightEyeX
        val ry = rightEyeY
        val lx = leftEyeX
        val ly = leftEyeY
        return if (rx != null && ry != null && lx != null && ly != null) {
            ((rx + lx) * 0.5f).coerceIn(0.05f, 0.95f) to ((ry + ly) * 0.5f).coerceIn(0.05f, 0.95f)
        } else {
            centerX.coerceIn(0.05f, 0.95f) to (top + height * 0.36f).coerceIn(0.05f, 0.95f)
        }
    }
}

data class FrameQualityMetrics(
    val sharpnessScore: Float,
    val faceScore: Float,
    val openEyeScore: Float,
    val overallRankScore: Float,
    val primaryFace: DetectedFaceBox?,
)

/**
 * L2a BlazeFace-backed priority focus selector & Studio burst/session best-frame ranker.
 *
 * Computes Laplacian-variance sharpness plus eye-region contrast/open-eye heuristic around
 * BlazeFace eye keypoints so Studio automatically bubbles the sharpest, open-eyed frame to top.
 */
object FaceFrameQualityScorer {

    /** Picks the primary subject face balancing area, detection confidence, and center proximity. */
    fun pickPrimaryFace(faces: List<DetectedFaceBox>): DetectedFaceBox? {
        if (faces.isEmpty()) return null
        return faces.maxByOrNull { face ->
            val dx = face.centerX - 0.5f
            val dy = face.centerY - 0.5f
            val centerWeight = (1f - (dx * dx + dy * dy) * 1.4f).coerceIn(0.3f, 1f)
            face.area * face.confidence * centerWeight
        }
    }

    /**
     * Scores a grayscale luma grid [luma] (values 0..255, size = width * height) along with
     * BlazeFace detections to produce Studio session ranking scores.
     */
    fun scoreFrame(
        luma: ByteArray,
        width: Int,
        height: Int,
        faces: List<DetectedFaceBox>,
    ): FrameQualityMetrics {
        if (width < 4 || height < 4 || luma.size < width * height) {
            return FrameQualityMetrics(0f, 0f, 0f, 0f, null)
        }
        val primary = pickPrimaryFace(faces)
        val globalSharpness = computeLaplacianSharpness(luma, width, height, 1, 1, width - 2, height - 2)

        if (primary == null) {
            return FrameQualityMetrics(
                sharpnessScore = globalSharpness,
                faceScore = 0f,
                openEyeScore = 0f,
                overallRankScore = globalSharpness,
                primaryFace = null,
            )
        }

        val x0 = (primary.left * width).toInt().coerceIn(1, width - 3)
        val y0 = (primary.top * height).toInt().coerceIn(1, height - 3)
        val x1 = (primary.right * width).toInt().coerceIn(x0 + 1, width - 2)
        val y1 = (primary.bottom * height).toInt().coerceIn(y0 + 1, height - 2)
        val faceSharpness = computeLaplacianSharpness(luma, width, height, x0, y0, x1, y1)

        val openEye = computeOpenEyeContrastScore(luma, width, height, primary)
        val faceScore = (primary.confidence * 0.6f + min(1f, primary.area * 8f) * 0.4f).coerceIn(0f, 1f)

        // Weighted Studio rank: eye sharpness + open-eye contrast dominate portrait burst selection
        val overall = (faceSharpness * 0.45f + openEye * 0.35f + faceScore * 0.15f + globalSharpness * 0.05f)
            .coerceIn(0f, 1f)

        return FrameQualityMetrics(
            sharpnessScore = max(faceSharpness, globalSharpness * 0.7f),
            faceScore = faceScore,
            openEyeScore = openEye,
            overallRankScore = overall,
            primaryFace = primary,
        )
    }

    private fun computeLaplacianSharpness(
        luma: ByteArray,
        width: Int,
        height: Int,
        x0: Int,
        y0: Int,
        x1: Int,
        y1: Int,
    ): Float {
        var sumSq = 0.0
        var count = 0
        val step = if ((x1 - x0) * (y1 - y0) > 20_000) 2 else 1
        var y = y0.coerceAtLeast(1)
        val maxY = min(y1, height - 2)
        val maxX = min(x1, width - 2)
        while (y <= maxY) {
            val row = y * width
            var x = x0.coerceAtLeast(1)
            while (x <= maxX) {
                val c = luma[row + x].toInt() and 0xFF
                val lap = 4 * c -
                    (luma[row + x - 1].toInt() and 0xFF) -
                    (luma[row + x + 1].toInt() and 0xFF) -
                    (luma[row - width + x].toInt() and 0xFF) -
                    (luma[row + width + x].toInt() and 0xFF)
                sumSq += lap.toDouble() * lap.toDouble()
                count++
                x += step
            }
            y += step
        }
        if (count == 0) return 0f
        val rms = kotlin.math.sqrt(sumSq / count)
        return (rms / 42.0).toFloat().coerceIn(0f, 1f)
    }

    /**
     * Open eyes exhibit stronger local vertical intensity contrast (dark iris/pupil against brighter
     * sclera and catchlight) than closed eyelids. Evaluates both eye keypoints when present.
     */
    private fun computeOpenEyeContrastScore(
        luma: ByteArray,
        width: Int,
        height: Int,
        face: DetectedFaceBox,
    ): Float {
        val eyeRadius = max(2, (face.width * width * 0.09f).toInt())
        val eyePoints = buildList {
            if (face.rightEyeX != null && face.rightEyeY != null) add(face.rightEyeX to face.rightEyeY)
            if (face.leftEyeX != null && face.leftEyeY != null) add(face.leftEyeX to face.leftEyeY)
        }.ifEmpty {
            listOf(
                (face.left + face.width * 0.33f) to (face.top + face.height * 0.36f),
                (face.left + face.width * 0.67f) to (face.top + face.height * 0.36f),
            )
        }

        var scoreSum = 0f
        for ((ex, ey) in eyePoints) {
            val cx = (ex * width).toInt().coerceIn(eyeRadius + 1, width - eyeRadius - 2)
            val cy = (ey * height).toInt().coerceIn(eyeRadius + 1, height - eyeRadius - 2)
            var minVal = 255
            var maxVal = 0
            var gradSum = 0
            var gradCount = 0
            for (dy in -eyeRadius..eyeRadius) {
                val row = (cy + dy) * width
                for (dx in -eyeRadius..eyeRadius) {
                    val v = luma[row + cx + dx].toInt() and 0xFF
                    if (v < minVal) minVal = v
                    if (v > maxVal) maxVal = v
                    val vBelow = luma[row + width + cx + dx].toInt() and 0xFF
                    gradSum += abs(v - vBelow)
                    gradCount++
                }
            }
            val dynamicRange = (maxVal - minVal) / 140f
            val verticalEdge = if (gradCount > 0) (gradSum.toFloat() / gradCount) / 28f else 0f
            scoreSum += (dynamicRange * 0.55f + verticalEdge * 0.45f).coerceIn(0f, 1f)
        }
        return (scoreSum / eyePoints.size).coerceIn(0f, 1f)
    }
}
