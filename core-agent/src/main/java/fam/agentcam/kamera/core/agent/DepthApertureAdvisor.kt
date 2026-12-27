package fam.agentcam.kamera.core.agent

import kotlin.math.abs

data class DepthApertureRecommendation(
    val subjectDepthNorm: Float,
    val backgroundSeparation: Float,
    val isCloseUpOrMultiPlane: Boolean,
    val recommendedAperture: Float?,
    val reasonZh: String,
)

/**
 * L2b Depth-Anything-3-Small depth staging & Nubia Z70U 35mm physical variable aperture advisor.
 *
 * Uses normalized relative depth maps (0 = near / 1 = far OR vice versa via [isNearSmaller])
 * plus detected face count and subject ROI to choose the sharpest optical aperture among the
 * device's available physical stops (e.g., f/1.59, f/2.0, f/2.8, f/4.0 on Z70U 35mm).
 */
object DepthApertureAdvisor {

    fun advise(
        depthGrid: FloatArray,
        width: Int,
        height: Int,
        availableApertures: List<Float>,
        faces: List<DetectedFaceBox>,
        meanLuma: Float,
    ): DepthApertureRecommendation {
        val sortedStops = availableApertures.filter { it > 0f }.distinct().sorted()
        if (depthGrid.size < width * height || width < 4 || height < 4) {
            return DepthApertureRecommendation(
                subjectDepthNorm = 0.5f,
                backgroundSeparation = 0f,
                isCloseUpOrMultiPlane = false,
                recommendedAperture = null,
                reasonZh = "深度图未就绪",
            )
        }

        // Normalize depth grid to [0, 1] where 0 = closest and 1 = farthest (DA3 DEPTH output)
        var dMin = Float.POSITIVE_INFINITY
        var dMax = Float.NEGATIVE_INFINITY
        for (v in depthGrid) {
            if (v.isFinite()) {
                if (v < dMin) dMin = v
                if (v > dMax) dMax = v
            }
        }
        val span = (dMax - dMin).coerceAtLeast(1e-4f)

        val primaryFace = FaceFrameQualityScorer.pickPrimaryFace(faces)
        val roiL = primaryFace?.left ?: 0.35f
        val roiT = primaryFace?.top ?: 0.35f
        val roiR = primaryFace?.right ?: 0.65f
        val roiB = primaryFace?.bottom ?: 0.65f

        var fgSum = 0f
        var fgCount = 0
        var bgSum = 0f
        var bgCount = 0

        for (y in 0 until height) {
            val ny = (y + 0.5f) / height
            val row = y * width
            for (x in 0 until width) {
                val nx = (x + 0.5f) / width
                val norm = ((depthGrid[row + x] - dMin) / span).coerceIn(0f, 1f)
                if (nx in roiL..roiR && ny in roiT..roiB) {
                    fgSum += norm
                    fgCount++
                } else {
                    bgSum += norm
                    bgCount++
                }
            }
        }

        val fgMean = if (fgCount > 0) fgSum / fgCount else 0.5f
        val bgMean = if (bgCount > 0) bgSum / bgCount else 0.5f
        val separation = abs(bgMean - fgMean).coerceIn(0f, 1f)

        // Check multi-person depth spread (if 2+ faces sit on different depth planes, stop down!)
        var multiFaceDepthSpread = 0f
        if (faces.size >= 2) {
            val faceDepths = faces.map { f ->
                val cx = (f.centerX * width).toInt().coerceIn(0, width - 1)
                val cy = (f.centerY * height).toInt().coerceIn(0, height - 1)
                ((depthGrid[cy * width + cx] - dMin) / span).coerceIn(0f, 1f)
            }
            multiFaceDepthSpread = (faceDepths.maxOrNull() ?: 0f) - (faceDepths.minOrNull() ?: 0f)
        }

        if (sortedStops.size <= 1) {
            return DepthApertureRecommendation(
                subjectDepthNorm = fgMean,
                backgroundSeparation = separation,
                isCloseUpOrMultiPlane = multiFaceDepthSpread > 0.14f,
                recommendedAperture = sortedStops.firstOrNull(),
                reasonZh = if (separation > 0.22f) "主体层次分明" else "平场景深",
            )
        }

        val widest = sortedStops.first()
        val narrowest = sortedStops.last()

        val (targetStop, reason) = when {
            // Very dark scene: prioritize light gathering
            meanLuma < 0.24f -> widest to "暗光大光圈进光 f/${formatAperture(widest)}"
            // Multi-person / multi-plane faces: stop down to f/2.8 so both faces stay crisp
            faces.size >= 2 && multiFaceDepthSpread > 0.12f -> {
                val stop = pickNearest(sortedStops, 2.8f)
                stop to "多人纵深合焦 f/${formatAperture(stop)}"
            }
            // Single portrait with clear background separation: wide aperture for natural optical bokeh
            faces.size == 1 && separation >= 0.18f -> {
                val stop = pickNearest(sortedStops, 1.59f)
                stop to "人像光学虚化 f/${formatAperture(stop)}"
            }
            // Close-up macro/tabletop object with steep depth gradient: f/2.8 prevents paper-thin focus plane
            faces.isEmpty() && separation >= 0.34f -> {
                val stop = pickNearest(sortedStops, 2.8f)
                stop to "近距景深加厚 f/${formatAperture(stop)}"
            }
            // Flat landscape / architecture: stop down to f/4.0 for edge-to-edge sharpness
            faces.isEmpty() && separation < 0.12f && meanLuma > 0.42f -> {
                narrowest to "风光全域锐利 f/${formatAperture(narrowest)}"
            }
            else -> {
                val stop = pickNearest(sortedStops, 2.0f)
                stop to "平衡锐度 f/${formatAperture(stop)}"
            }
        }

        return DepthApertureRecommendation(
            subjectDepthNorm = fgMean,
            backgroundSeparation = separation,
            isCloseUpOrMultiPlane = multiFaceDepthSpread > 0.12f || separation >= 0.34f,
            recommendedAperture = targetStop,
            reasonZh = reason,
        )
    }

    private fun pickNearest(stops: List<Float>, ideal: Float): Float =
        stops.minByOrNull { abs(it - ideal) } ?: stops.first()

    private fun formatAperture(f: Float): String =
        if (abs(f - f.toInt()) < 0.05f) "${f.toInt()}.0" else String.format(java.util.Locale.US, "%.2f", f).trimEnd('0').trimEnd('.')
}
