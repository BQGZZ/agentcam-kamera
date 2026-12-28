package fam.agentcam.kamera.camera

/**
 * Deterministic Bayer pyramid and tile-grid planner for HDR+ Lite alignment (ROADMAP ALG-01, 0.3.0-alpha).
 *
 * Pure JVM, no Android types. Coordinate contract for later GLSL/C++ ports:
 * - Raw Bayer sensor has 2x2 CFA cells (e.g. RGGB). Only complete 2x2 CFA blocks are used for the
 *   base alignment plane: planeSize = (bayerSize / 2), so any odd trailing Bayer row/column is cropped
 *   and reported explicitly (croppedRightBayerPx / croppedBottomBayerPx in 0..1).
 * - Pyramid level `l` (`0 <= l < levels`) downsamples the base alignment plane by `2^l` (integer floor).
 *   Cumulative downsample from Bayer coordinates is `downsampleFromBayer = 2^(l+1)`.
 * - Every tile origin on alignment plane `originAlign` maps to Bayer coordinate
 *   `originBayer = originAlign * downsampleFromBayer`. Because `downsampleFromBayer` is a multiple of 2,
 *   `originBayer % 2 == 0` ALWAYS holds: every tile starts on an exact 2x2 Bayer CFA boundary at every
 *   pyramid level (no half-CFA phase shift).
 * - Tile origins are integer multiples of `stride` clamped to `[0, planeSize - tileSize]` with the last
 *   origin forced to `planeSize - tileSize`. Consequently adjacent origins never leave uncovered gaps
 *   (`nextOrigin - prevOrigin <= tileSize`), every tile has exact `tileWidth`/`tileHeight` within plane
 *   bounds, and the last tile ends flush with the plane edge.
 */
object BayerTileGridPlanner {

    data class PyramidLevelPlan(
        val level: Int,
        val downsampleFromBayer: Int,
        val planeWidth: Int,
        val planeHeight: Int,
        val tileWidth: Int,
        val tileHeight: Int,
        val stride: Int,
        val cols: Int,
        val rows: Int,
        val originsX: List<Int>,
        val originsY: List<Int>,
        val validBayerWidth: Int,
        val validBayerHeight: Int,
        val croppedRightBayerPx: Int,
        val croppedBottomBayerPx: Int,
    ) {
        fun originBayerX(col: Int): Int {
            require(col in 0 until cols) { "col out of range" }
            return originsX[col] * downsampleFromBayer
        }

        fun originBayerY(row: Int): Int {
            require(row in 0 until rows) { "row out of range" }
            return originsY[row] * downsampleFromBayer
        }

        /** Returns [xBayer, yBayer, widthBayer, heightBayer] — pure IntArray so JVM tests need no android.graphics.Rect. */
        fun tileRectBayer(col: Int, row: Int): IntArray = intArrayOf(
            originBayerX(col),
            originBayerY(row),
            tileWidth * downsampleFromBayer,
            tileHeight * downsampleFromBayer,
        )

        fun totalTiles(): Int = cols * rows
    }

    /** Returns [validBayerWidth, validBayerHeight, croppedRightBayerPx, croppedBottomBayerPx]. */
    fun bayerAlignedBase(bayerWidth: Int, bayerHeight: Int): IntArray {
        require(bayerWidth >= 2 && bayerHeight >= 2) { "Bayer dimensions must be >= 2 to contain a 2x2 CFA cell" }
        val validW = (bayerWidth / 2) * 2
        val validH = (bayerHeight / 2) * 2
        return intArrayOf(validW, validH, bayerWidth - validW, bayerHeight - validH)
    }

    /** Axis origin positions covering [0, planeLength) with tiles of `tileSize` and hop `stride`. */
    fun axisOrigins(planeLength: Int, tileSize: Int, stride: Int): List<Int> {
        require(planeLength >= 1) { "planeLength must be >= 1" }
        require(tileSize >= 1) { "tileSize must be >= 1" }
        require(stride >= 1 && (stride <= tileSize || planeLength <= tileSize)) { "stride must be >= 1 and <= tileSize when multiple tiles are needed" }

        val effectiveTile = minOf(tileSize, planeLength)
        val maxOrigin = planeLength - effectiveTile
        val list = ArrayList<Int>()
        var pos = 0
        while (true) {
            list.add(pos)
            if (maxOrigin - pos < stride) break
            pos += stride
        }
        if (list.last() < maxOrigin) list.add(maxOrigin)
        return list
    }

    fun planPyramid(
        bayerWidth: Int,
        bayerHeight: Int,
        tileSize: Int = 32,
        stride: Int = (tileSize / 2).coerceAtLeast(1),
        requestedLevels: Int = 4,
    ): List<PyramidLevelPlan> {
        require(requestedLevels in 1..16) { "requestedLevels must be in 1..16" }
        require(stride >= 1 && stride <= tileSize) { "stride must be in 1..tileSize" }
        val base = bayerAlignedBase(bayerWidth, bayerHeight)
        val validW = base[0]
        val validH = base[1]
        val baseAlignW = bayerWidth / 2
        val baseAlignH = bayerHeight / 2
        val levels = ArrayList<PyramidLevelPlan>()

        for (level in 0 until requestedLevels) {
            val div = 1 shl level
            val planeW = baseAlignW / div
            val planeH = baseAlignH / div
            if (planeW == 0 || planeH == 0) break

            val downsample = 2 * div // Bayer pixels per alignment-plane pixel at this level
            val effTileW = minOf(tileSize, planeW)
            val effTileH = minOf(tileSize, planeH)
            val xs = axisOrigins(planeW, effTileW, stride)
            val ys = axisOrigins(planeH, effTileH, stride)

            levels.add(
                PyramidLevelPlan(
                    level = level,
                    downsampleFromBayer = downsample,
                    planeWidth = planeW,
                    planeHeight = planeH,
                    tileWidth = effTileW,
                    tileHeight = effTileH,
                    stride = stride,
                    cols = xs.size,
                    rows = ys.size,
                    originsX = xs,
                    originsY = ys,
                    validBayerWidth = validW,
                    validBayerHeight = validH,
                    croppedRightBayerPx = bayerWidth - validW,
                    croppedBottomBayerPx = bayerHeight - validH,
                )
            )
        }
        return levels
    }
}
