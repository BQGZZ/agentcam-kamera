package fam.agentcam.kamera.lut

import fam.agentcam.kamera.model.ColorRecipeParams

/** Placeholder channels for clean photo-only Camera2Controller decoupling. */
class SharedEisRgbFrameChannel {
    fun clear() = Unit
}

data class VideoColorEffectLayer(
    val lutConfig: LutConfig? = null,
    val colorRecipe: ColorRecipeParams? = ColorRecipeParams.DEFAULT,
)
