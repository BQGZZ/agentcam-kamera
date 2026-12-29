package fam.agentcam.kamera.raw

import android.graphics.Bitmap
import fam.agentcam.kamera.core.color.LiveColorPipelineProcessor
import fam.agentcam.kamera.core.color.LiveColorPipelineState
import fam.agentcam.kamera.core.color.TrilinearLutTable

/**
 * Zero-Java-heap-copy native OpenMP color baker wired into [LiveColorPipelineProcessor.nativeBaker].
 *
 * Uses `AndroidBitmap_lockPixels` directly on RGBA_8888 buffers to eliminate the 48 MB JVM
 * `IntArray` copy and single-threaded pixel loop that previously caused ~4.5–5.2 s bake stalls
 * on 12 MP companion JPEGs. Falls back cleanly to Kotlin whenever native loading or pixel locking
 * is unavailable (e.g., non-ARGB_8888 bitmaps or host JVM unit tests).
 */
object NativeColorBaker {

    val isNativeAvailable: Boolean = runCatching {
        System.loadLibrary("my-native-lib")
    }.isSuccess

    /** Registers the native baker on [LiveColorPipelineProcessor] if `my-native-lib` loaded. */
    fun install() {
        if (isNativeAvailable) {
            LiveColorPipelineProcessor.nativeBaker = ::bakeBitmapOrNull
        }
    }

    /**
     * Bakes [state] + optional [lutTable] into a fresh ARGB_8888 [Bitmap] via native OpenMP,
     * returning `null` on any unsupported format or native failure so the caller falls back
     * safely to the Kotlin reference path.
     */
    fun bakeBitmapOrNull(
        source: Bitmap,
        lutTable: TrilinearLutTable?,
        state: LiveColorPipelineState,
    ): Bitmap? {
        if (!isNativeAvailable) return null
        if (source.isRecycled || source.width <= 0 || source.height <= 0) return null
        if (source.config != Bitmap.Config.ARGB_8888) return null

        val outBitmap = Bitmap.createBitmap(source.width, source.height, Bitmap.Config.ARGB_8888)
        val hasAlpha = source.hasAlpha()
        val premultiplied = hasAlpha && source.isPremultiplied
        outBitmap.setHasAlpha(hasAlpha)
        if (hasAlpha) {
            outBitmap.isPremultiplied = premultiplied
        }

        val mix = state.effectiveMix()
        val recipe = state.recipe?.takeIf { !it.isIdentity() }
        val grainStrength = (recipe?.grain ?: 0f) * mix

        val ok = runCatching {
            bakeBitmapNative(
                srcBitmap = source,
                dstBitmap = outBitmap,
                mix = mix,
                lutRgb = lutTable?.rgbData,
                lutSize = lutTable?.size ?: 0,
                hasRecipe = recipe != null,
                temperature = recipe?.temperature ?: 0f,
                tint = recipe?.tint ?: 0f,
                contrast = recipe?.contrast ?: 0f,
                highlights = recipe?.highlights ?: 0f,
                shadows = recipe?.shadows ?: 0f,
                saturation = recipe?.saturation ?: 0f,
                fade = recipe?.fade ?: 0f,
                grainStrength = grainStrength,
                premultipliedAlpha = premultiplied,
            )
        }.getOrDefault(false)

        if (!ok) {
            outBitmap.recycle()
            return null
        }
        return outBitmap
    }

    private external fun bakeBitmapNative(
        srcBitmap: Bitmap,
        dstBitmap: Bitmap,
        mix: Float,
        lutRgb: FloatArray?,
        lutSize: Int,
        hasRecipe: Boolean,
        temperature: Float,
        tint: Float,
        contrast: Float,
        highlights: Float,
        shadows: Float,
        saturation: Float,
        fade: Float,
        grainStrength: Float,
        premultipliedAlpha: Boolean,
    ): Boolean
}
