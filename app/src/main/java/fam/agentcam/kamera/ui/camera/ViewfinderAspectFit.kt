package fam.agentcam.kamera.ui.camera

/**
 * Pure JVM fit-center math shared by the GPU viewfinder quad, composition grid overlay and tap-to-focus mapping.
 * Zero Android imports so exact alignment between drawn quad and guide overlays is verified by unit tests.
 */
object ViewfinderAspectFit {

    data class FitRect(
        val left: Float,
        val top: Float,
        val width: Float,
        val height: Float,
        val scaleX: Float,
        val scaleY: Float,
    )

    /**
     * Computes the largest axis-aligned rectangle of aspect ratio [contentAspect] (width/height in display
     * coordinates, e.g. 3/4 = 0.75 for 4:3 portrait) that fits entirely inside [viewWidth] x [viewHeight].
     * The rectangle is centered, and scaleX / scaleY map [-1, 1] NDC quad vertices onto that exact box.
     */
    fun fitCenter(viewWidth: Float, viewHeight: Float, contentAspect: Float): FitRect {
        require(viewWidth.isFinite() && viewWidth > 0f) { "viewWidth must be finite and > 0" }
        require(viewHeight.isFinite() && viewHeight > 0f) { "viewHeight must be finite and > 0" }
        require(contentAspect.isFinite() && contentAspect > 0f) { "contentAspect must be finite and > 0" }

        val width = minOf(viewWidth, viewHeight * contentAspect)
        val height = minOf(viewHeight, viewWidth / contentAspect)
        val left = (viewWidth - width) * 0.5f
        val top = (viewHeight - height) * 0.5f
        return FitRect(
            left = left,
            top = top,
            width = width,
            height = height,
            scaleX = width / viewWidth,
            scaleY = height / viewHeight,
        )
    }

    /**
     * Converts a tap at screen coordinates ([x], [y]) into normalized [0, 1] coordinates inside [box]
     * (clamped to edges when the user taps in the letterbox/pillarbox margin).
     */
    fun toNormalizedInBox(x: Float, y: Float, box: FitRect): Pair<Float, Float> {
        require(box.width > 0f && box.height > 0f && box.width.isFinite() && box.height.isFinite()) {
            "box dimensions must be finite and > 0"
        }
        val nx = ((x - box.left) / box.width).coerceIn(0f, 1f)
        val ny = ((y - box.top) / box.height).coerceIn(0f, 1f)
        return Pair(nx, ny)
    }
}
