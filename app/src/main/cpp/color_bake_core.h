// SPDX-FileCopyrightText: 2026 AgentKamera Contributors
// SPDX-License-Identifier: Apache-2.0

#ifndef KAMERA_COLOR_BAKE_CORE_H
#define KAMERA_COLOR_BAKE_CORE_H

#include <cstddef>
#include <cstdint>

namespace kamera::color {

/**
 * Pure C++17 parameters matching LiveColorPipelineProcessor.bakeBitmap + ColorRecipe.applyToSrgb.
 * Zero Android/JNI dependencies so host parity & sanitizer tests run directly against this core.
 */
struct ColorBakeParams {
  // Effective blend mix computed by LiveColorPipelineState.effectiveMix() in [0, 1].
  float mix = 0.0f;

  // Optional 3D LUT in packed RGB float order [0, 1], length = lut_size^3 * 3,
  // indexed as ((b * lut_size + g) * lut_size + r) * 3.
  const float* lut_rgb = nullptr;
  int lut_size = 0;

  // Optional ColorRecipe parameters (applied after LUT, blended by mix).
  bool has_recipe = false;
  float temperature = 0.0f;
  float tint = 0.0f;
  float contrast = 0.0f;
  float highlights = 0.0f;
  float shadows = 0.0f;
  float saturation = 0.0f;
  float fade = 0.0f;

  // Pre-scaled grain strength = (recipe?.grain ?: 0f) * mix.
  float grain_strength = 0.0f;

  // When true and a pixel has alpha in (0, 255), unpremultiply before grading
  // and re-premultiply after so output matches Bitmap.getPixels / setPixels.
  bool premultiplied_alpha = false;
};

/**
 * Bakes optional 3D LUT, ColorRecipe, and film grain from src_rgba into dst_rgba
 * (Android ANDROID_BITMAP_FORMAT_RGBA_8888 layout: byte order [R, G, B, A]).
 *
 * Returns false on invalid dimensions, strides, non-finite parameters, invalid LUT size,
 * or unsafe partial buffer overlap (exact in-place src_rgba == dst_rgba with matching
 * strides is allowed).
 */
bool bakeRgba8888(
    const uint8_t* src_rgba,
    int width,
    int height,
    size_t src_stride_bytes,
    uint8_t* dst_rgba,
    size_t dst_stride_bytes,
    const ColorBakeParams& params);

}  // namespace kamera::color

#endif  // KAMERA_COLOR_BAKE_CORE_H
