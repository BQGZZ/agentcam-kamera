// SPDX-FileCopyrightText: 2026 AgentKamera Contributors
// SPDX-License-Identifier: Apache-2.0

#include "color_bake_core.h"

#include <algorithm>
#include <cmath>
#include <cstring>
#include <limits>

namespace kamera::color {

namespace {

constexpr int kMaxLutSize = 256;
constexpr uint64_t kMaxPixelCount = 268435456ULL;  // 256 MP sanity bound
#if defined(_OPENMP)
constexpr int64_t kOpenMpMinPixels = 16384;
#endif

inline float clamp01(float v) {
  if (!(v > 0.0f)) return 0.0f;
  if (v >= 1.0f) return 1.0f;
  return v;
}

inline uint8_t quantizeChannel(float v, float scale) {
  const float scaled = clamp01(v) * scale + 0.5f;
  const int rounded = static_cast<int>(scaled);
  if (rounded <= 0) return 0;
  if (rounded >= 255) return 255;
  return static_cast<uint8_t>(rounded);
}

inline bool isValidParams(const ColorBakeParams& params) {
  if (!std::isfinite(params.mix) || !std::isfinite(params.grain_strength)) {
    return false;
  }
  if (params.lut_rgb != nullptr) {
    if (params.lut_size < 2 || params.lut_size > kMaxLutSize) {
      return false;
    }
  } else if (params.lut_size != 0) {
    return false;
  }
  if (params.has_recipe) {
    if (!std::isfinite(params.temperature) ||
        !std::isfinite(params.tint) ||
        !std::isfinite(params.contrast) ||
        !std::isfinite(params.highlights) ||
        !std::isfinite(params.shadows) ||
        !std::isfinite(params.saturation) ||
        !std::isfinite(params.fade)) {
      return false;
    }
  }
  return true;
}

inline bool checkBufferGeometry(
    const uint8_t* src_rgba,
    int width,
    int height,
    size_t src_stride_bytes,
    uint8_t* dst_rgba,
    size_t dst_stride_bytes) {
  if (src_rgba == nullptr || dst_rgba == nullptr || width <= 0 || height <= 0) {
    return false;
  }
  const uint64_t pixel_count =
      static_cast<uint64_t>(width) * static_cast<uint64_t>(height);
  if (pixel_count == 0 || pixel_count > kMaxPixelCount) {
    return false;
  }
  const size_t row_bytes = static_cast<size_t>(width) * 4u;
  if (src_stride_bytes < row_bytes || dst_stride_bytes < row_bytes) {
    return false;
  }
  const size_t h_minus_1 = static_cast<size_t>(height) - 1u;
  if (h_minus_1 > 0u) {
    const size_t max_size = std::numeric_limits<size_t>::max();
    if (src_stride_bytes > (max_size - row_bytes) / h_minus_1 ||
        dst_stride_bytes > (max_size - row_bytes) / h_minus_1) {
      return false;
    }
  }
  const size_t src_span = h_minus_1 * src_stride_bytes + row_bytes;
  const size_t dst_span = h_minus_1 * dst_stride_bytes + row_bytes;

  if (src_rgba == dst_rgba) {
    return src_stride_bytes == dst_stride_bytes;
  }
  const uintptr_t s0 = reinterpret_cast<uintptr_t>(src_rgba);
  const uintptr_t d0 = reinterpret_cast<uintptr_t>(dst_rgba);
  if (s0 > std::numeric_limits<uintptr_t>::max() - src_span ||
      d0 > std::numeric_limits<uintptr_t>::max() - dst_span) {
    return false;
  }
  if (s0 < d0 + dst_span && d0 < s0 + src_span) {
    return false;
  }
  return true;
}

}  // namespace

bool bakeRgba8888(
    const uint8_t* src_rgba,
    int width,
    int height,
    size_t src_stride_bytes,
    uint8_t* dst_rgba,
    size_t dst_stride_bytes,
    const ColorBakeParams& params) {
  if (!checkBufferGeometry(
          src_rgba, width, height, src_stride_bytes, dst_rgba, dst_stride_bytes) ||
      !isValidParams(params)) {
    return false;
  }

#if defined(_OPENMP)
  const int64_t pixel_count =
      static_cast<int64_t>(width) * static_cast<int64_t>(height);
#endif
  const float mix = clamp01(params.mix);
  const bool apply_lut =
      (params.lut_rgb != nullptr && params.lut_size >= 2 && mix > 0.001f);
  const bool apply_recipe = (params.has_recipe && mix > 0.001f);
  const bool apply_grain = (params.grain_strength > 0.005f);

  if (!apply_lut && !apply_recipe && !apply_grain) {
    if (src_rgba == dst_rgba) {
      return true;
    }
    const size_t row_bytes = static_cast<size_t>(width) * 4u;
#if defined(_OPENMP)
#pragma omp parallel for schedule(static) if (pixel_count >= kOpenMpMinPixels)
#endif
    for (int y = 0; y < height; ++y) {
      std::memcpy(
          dst_rgba + static_cast<size_t>(y) * dst_stride_bytes,
          src_rgba + static_cast<size_t>(y) * src_stride_bytes,
          row_bytes);
    }
    return true;
  }

  constexpr float kInv255 = 1.0f / 255.0f;

  // LUT constants
  const float* const lut = params.lut_rgb;
  const int lut_s = params.lut_size;
  const int lut_max_idx = lut_s - 1;
  const float lut_max_f = static_cast<float>(lut_max_idx);
  const int lut_s2 = lut_s * lut_s;

  // Recipe constants (matching ColorRecipe.applyToSrgb)
  const float temp_shift = params.temperature * 0.11f;
  const float tint_rb_shift = params.tint * 0.06f;
  const float tint_g_shift = params.tint * 0.08f;
  const float shadows_k = params.shadows * 0.22f;
  const float highlights_k = params.highlights * 0.22f;
  const float c_factor = 1.0f + params.contrast * 0.55f;
  const float sat_factor = std::max(0.0f, 1.0f + params.saturation);
  const bool apply_fade = params.fade > 0.001f;
  const float fade_lift = params.fade * 0.14f;
  const float fade_scale = 1.0f - fade_lift * 0.65f;

  // Grain constant
  const float grain_scale = 0.14f * params.grain_strength;
  const bool premul = params.premultiplied_alpha;

#if defined(_OPENMP)
#pragma omp parallel for schedule(static) if (pixel_count >= kOpenMpMinPixels)
#endif
  for (int y = 0; y < height; ++y) {
    const uint8_t* const src_row =
        src_rgba + static_cast<size_t>(y) * src_stride_bytes;
    uint8_t* const dst_row =
        dst_rgba + static_cast<size_t>(y) * dst_stride_bytes;
    const double y_phase = static_cast<double>(y) * 78.233;

    for (int x = 0; x < width; ++x) {
      const size_t px_off = static_cast<size_t>(x) * 4u;
      const uint8_t a_u8 = src_row[px_off + 3u];

      float r;
      float g;
      float b;
      if (!premul || a_u8 == 255u) {
        r = static_cast<float>(src_row[px_off + 0u]) * kInv255;
        g = static_cast<float>(src_row[px_off + 1u]) * kInv255;
        b = static_cast<float>(src_row[px_off + 2u]) * kInv255;
      } else if (a_u8 == 0u) {
        dst_row[px_off + 0u] = 0u;
        dst_row[px_off + 1u] = 0u;
        dst_row[px_off + 2u] = 0u;
        dst_row[px_off + 3u] = 0u;
        continue;
      } else {
        const float inv_a = 1.0f / static_cast<float>(a_u8);
        r = clamp01(static_cast<float>(src_row[px_off + 0u]) * inv_a);
        g = clamp01(static_cast<float>(src_row[px_off + 1u]) * inv_a);
        b = clamp01(static_cast<float>(src_row[px_off + 2u]) * inv_a);
      }

      if (apply_lut) {
        const float rf = clamp01(r) * lut_max_f;
        const float gf = clamp01(g) * lut_max_f;
        const float bf = clamp01(b) * lut_max_f;

        const int r0 = std::clamp(static_cast<int>(std::floor(rf)), 0, lut_max_idx);
        const int g0 = std::clamp(static_cast<int>(std::floor(gf)), 0, lut_max_idx);
        const int b0 = std::clamp(static_cast<int>(std::floor(bf)), 0, lut_max_idx);
        const int r1 = std::min(r0 + 1, lut_max_idx);
        const int g1 = std::min(g0 + 1, lut_max_idx);
        const int b1 = std::min(b0 + 1, lut_max_idx);

        const float dr = rf - static_cast<float>(r0);
        const float dg = gf - static_cast<float>(g0);
        const float db = bf - static_cast<float>(b0);

        const size_t i000 = static_cast<size_t>((b0 * lut_s2 + g0 * lut_s + r0) * 3);
        const size_t i100 = static_cast<size_t>((b0 * lut_s2 + g0 * lut_s + r1) * 3);
        const size_t i010 = static_cast<size_t>((b0 * lut_s2 + g1 * lut_s + r0) * 3);
        const size_t i110 = static_cast<size_t>((b0 * lut_s2 + g1 * lut_s + r1) * 3);
        const size_t i001 = static_cast<size_t>((b1 * lut_s2 + g0 * lut_s + r0) * 3);
        const size_t i101 = static_cast<size_t>((b1 * lut_s2 + g0 * lut_s + r1) * 3);
        const size_t i011 = static_cast<size_t>((b1 * lut_s2 + g1 * lut_s + r0) * 3);
        const size_t i111 = static_cast<size_t>((b1 * lut_s2 + g1 * lut_s + r1) * 3);

        float lut_out[3];
        for (int c = 0; c < 3; ++c) {
          const float c00 = lut[i000 + c] + (lut[i100 + c] - lut[i000 + c]) * dr;
          const float c10 = lut[i010 + c] + (lut[i110 + c] - lut[i010 + c]) * dr;
          const float c01 = lut[i001 + c] + (lut[i101 + c] - lut[i001 + c]) * dr;
          const float c11 = lut[i011 + c] + (lut[i111 + c] - lut[i011 + c]) * dr;
          const float c0 = c00 + (c10 - c00) * dg;
          const float c1 = c01 + (c11 - c01) * dg;
          lut_out[c] = clamp01(c0 + (c1 - c0) * db);
        }
        r = r + (lut_out[0] - r) * mix;
        g = g + (lut_out[1] - g) * mix;
        b = b + (lut_out[2] - b) * mix;
      }

      if (apply_recipe) {
        float rc = clamp01(r);
        float gc = clamp01(g);
        float bc = clamp01(b);

        // 1. White-balance temperature & tint
        rc = clamp01(rc + temp_shift + tint_rb_shift);
        gc = clamp01(gc - tint_g_shift);
        bc = clamp01(bc - temp_shift + tint_rb_shift);

        // 2. Highlights & Shadows tonal shaping
        const float luma = 0.2126f * rc + 0.7152f * gc + 0.0722f * bc;
        const float one_minus_luma = 1.0f - luma;
        const float tone_delta =
            shadows_k * (one_minus_luma * one_minus_luma) +
            highlights_k * (luma * luma);
        rc = clamp01(rc + tone_delta);
        gc = clamp01(gc + tone_delta);
        bc = clamp01(bc + tone_delta);

        // 3. Contrast around perceptual pivot 0.5
        rc = clamp01((rc - 0.5f) * c_factor + 0.5f);
        gc = clamp01((gc - 0.5f) * c_factor + 0.5f);
        bc = clamp01((bc - 0.5f) * c_factor + 0.5f);

        // 4. Saturation
        const float luma2 = 0.2126f * rc + 0.7152f * gc + 0.0722f * bc;
        rc = clamp01(luma2 + (rc - luma2) * sat_factor);
        gc = clamp01(luma2 + (gc - luma2) * sat_factor);
        bc = clamp01(luma2 + (bc - luma2) * sat_factor);

        // 5. Film matte fade
        if (apply_fade) {
          rc = clamp01(fade_lift + rc * fade_scale);
          gc = clamp01(fade_lift + gc * fade_scale);
          bc = clamp01(fade_lift + bc * fade_scale);
        }

        r = r + (rc - r) * mix;
        g = g + (gc - g) * mix;
        b = b + (bc - b) * mix;
      }

      if (apply_grain) {
        const double phase = static_cast<double>(x) * 12.9898 + y_phase;
        const float seed = static_cast<float>(std::sin(phase)) * 43758.547f;
        const float noise = ((seed - std::floor(seed)) - 0.5f) * grain_scale;
        r = clamp01(r + noise);
        g = clamp01(g + noise);
        b = clamp01(b + noise);
      }

      const float out_scale =
          (!premul || a_u8 == 255u) ? 255.0f : static_cast<float>(a_u8);
      dst_row[px_off + 0u] = quantizeChannel(r, out_scale);
      dst_row[px_off + 1u] = quantizeChannel(g, out_scale);
      dst_row[px_off + 2u] = quantizeChannel(b, out_scale);
      dst_row[px_off + 3u] = a_u8;
    }
  }

  return true;
}

}  // namespace kamera::color
