// SPDX-FileCopyrightText: 2026 AgentKamera Contributors
// SPDX-License-Identifier: Apache-2.0
//
// Host C++17 parity, edge-case, and OpenMP determinism test for color_bake_core.cpp.

#include "../../main/cpp/color_bake_core.h"

#include <algorithm>
#include <cmath>
#include <cstdint>
#include <cstdio>
#include <cstdlib>
#include <limits>
#include <vector>

namespace {

using kamera::color::ColorBakeParams;
using kamera::color::bakeRgba8888;

int g_failures = 0;

void expectTrue(bool cond, const char* msg) {
  if (!cond) {
    std::fprintf(stderr, "FAIL: %s\n", msg);
    ++g_failures;
  }
}

void expectEqU8(uint8_t actual, uint8_t expected, const char* msg) {
  if (actual != expected) {
    std::fprintf(stderr, "FAIL: %s (actual=%u expected=%u)\n", msg,
                 static_cast<unsigned>(actual),
                 static_cast<unsigned>(expected));
    ++g_failures;
  }
}

float refClamp01(float v) {
  if (v < 0.0f) return 0.0f;
  if (v > 1.0f) return 1.0f;
  return v;
}

// Independent reference implementation transcribed directly from
// LiveColorPipelineHook.kt + ColorRecipe.kt for bit-exact parity verification.
void referenceBakePixel(
    uint8_t r_u8,
    uint8_t g_u8,
    uint8_t b_u8,
    uint8_t a_u8,
    int x,
    int y,
    const ColorBakeParams& p,
    uint8_t out_rgba[4]) {
  const float mix = refClamp01(p.mix);
  const bool apply_lut = (p.lut_rgb != nullptr && p.lut_size >= 2 && mix > 0.001f);
  const bool apply_recipe = (p.has_recipe && mix > 0.001f);
  const bool apply_grain = (p.grain_strength > 0.005f);

  if (!apply_lut && !apply_recipe && !apply_grain) {
    out_rgba[0] = r_u8;
    out_rgba[1] = g_u8;
    out_rgba[2] = b_u8;
    out_rgba[3] = a_u8;
    return;
  }

  if (p.premultiplied_alpha && a_u8 == 0) {
    out_rgba[0] = 0;
    out_rgba[1] = 0;
    out_rgba[2] = 0;
    out_rgba[3] = 0;
    return;
  }

  float r, g, b;
  if (!p.premultiplied_alpha || a_u8 == 255) {
    r = r_u8 * (1.0f / 255.0f);
    g = g_u8 * (1.0f / 255.0f);
    b = b_u8 * (1.0f / 255.0f);
  } else {
    const float inv_a = 1.0f / static_cast<float>(a_u8);
    r = refClamp01(r_u8 * inv_a);
    g = refClamp01(g_u8 * inv_a);
    b = refClamp01(b_u8 * inv_a);
  }

  if (apply_lut) {
    const int s = p.lut_size;
    const int max_idx = s - 1;
    const float rf = refClamp01(r) * max_idx;
    const float gf = refClamp01(g) * max_idx;
    const float bf = refClamp01(b) * max_idx;
    const int r0 = std::clamp(static_cast<int>(std::floor(rf)), 0, max_idx);
    const int g0 = std::clamp(static_cast<int>(std::floor(gf)), 0, max_idx);
    const int b0 = std::clamp(static_cast<int>(std::floor(bf)), 0, max_idx);
    const int r1 = std::min(r0 + 1, max_idx);
    const int g1 = std::min(g0 + 1, max_idx);
    const int b1 = std::min(b0 + 1, max_idx);
    const float dr = rf - r0;
    const float dg = gf - g0;
    const float db = bf - b0;
    const int s2 = s * s;
    const int i000 = (b0 * s2 + g0 * s + r0) * 3;
    const int i100 = (b0 * s2 + g0 * s + r1) * 3;
    const int i010 = (b0 * s2 + g1 * s + r0) * 3;
    const int i110 = (b0 * s2 + g1 * s + r1) * 3;
    const int i001 = (b1 * s2 + g0 * s + r0) * 3;
    const int i101 = (b1 * s2 + g0 * s + r1) * 3;
    const int i011 = (b1 * s2 + g1 * s + r0) * 3;
    const int i111 = (b1 * s2 + g1 * s + r1) * 3;
    float tmp[3];
    for (int c = 0; c < 3; ++c) {
      const float c00 = p.lut_rgb[i000 + c] + (p.lut_rgb[i100 + c] - p.lut_rgb[i000 + c]) * dr;
      const float c10 = p.lut_rgb[i010 + c] + (p.lut_rgb[i110 + c] - p.lut_rgb[i010 + c]) * dr;
      const float c01 = p.lut_rgb[i001 + c] + (p.lut_rgb[i101 + c] - p.lut_rgb[i001 + c]) * dr;
      const float c11 = p.lut_rgb[i011 + c] + (p.lut_rgb[i111 + c] - p.lut_rgb[i011 + c]) * dr;
      const float c0 = c00 + (c10 - c00) * dg;
      const float c1 = c01 + (c11 - c01) * dg;
      tmp[c] = refClamp01(c0 + (c1 - c0) * db);
    }
    r = r + (tmp[0] - r) * mix;
    g = g + (tmp[1] - g) * mix;
    b = b + (tmp[2] - b) * mix;
  }

  if (apply_recipe) {
    float rc = refClamp01(r);
    float gc = refClamp01(g);
    float bc = refClamp01(b);

    rc = refClamp01(rc + p.temperature * 0.11f + p.tint * 0.06f);
    gc = refClamp01(gc - p.tint * 0.08f);
    bc = refClamp01(bc - p.temperature * 0.11f + p.tint * 0.06f);

    const float luma = 0.2126f * rc + 0.7152f * gc + 0.0722f * bc;
    const float tone_delta =
        p.shadows * 0.22f * (1.0f - luma) * (1.0f - luma) +
        p.highlights * 0.22f * luma * luma;
    rc = refClamp01(rc + tone_delta);
    gc = refClamp01(gc + tone_delta);
    bc = refClamp01(bc + tone_delta);

    const float cf = 1.0f + p.contrast * 0.55f;
    rc = refClamp01((rc - 0.5f) * cf + 0.5f);
    gc = refClamp01((gc - 0.5f) * cf + 0.5f);
    bc = refClamp01((bc - 0.5f) * cf + 0.5f);

    const float luma2 = 0.2126f * rc + 0.7152f * gc + 0.0722f * bc;
    const float sf = std::max(0.0f, 1.0f + p.saturation);
    rc = refClamp01(luma2 + (rc - luma2) * sf);
    gc = refClamp01(luma2 + (gc - luma2) * sf);
    bc = refClamp01(luma2 + (bc - luma2) * sf);

    if (p.fade > 0.001f) {
      const float lift = p.fade * 0.14f;
      rc = refClamp01(lift + rc * (1.0f - lift * 0.65f));
      gc = refClamp01(lift + gc * (1.0f - lift * 0.65f));
      bc = refClamp01(lift + bc * (1.0f - lift * 0.65f));
    }

    r = r + (rc - r) * mix;
    g = g + (gc - g) * mix;
    b = b + (bc - b) * mix;
  }

  if (apply_grain) {
    const float seed =
        static_cast<float>(std::sin(x * 12.9898 + y * 78.233)) * 43758.547f;
    const float noise = ((seed - std::floor(seed)) - 0.5f) * 0.14f * p.grain_strength;
    r = refClamp01(r + noise);
    g = refClamp01(g + noise);
    b = refClamp01(b + noise);
  }

  const float scale = (!p.premultiplied_alpha || a_u8 == 255) ? 255.0f : static_cast<float>(a_u8);
  out_rgba[0] = static_cast<uint8_t>(std::clamp(static_cast<int>(r * scale + 0.5f), 0, 255));
  out_rgba[1] = static_cast<uint8_t>(std::clamp(static_cast<int>(g * scale + 0.5f), 0, 255));
  out_rgba[2] = static_cast<uint8_t>(std::clamp(static_cast<int>(b * scale + 0.5f), 0, 255));
  out_rgba[3] = a_u8;
}

std::vector<float> buildSyntheticFilmLut(int size) {
  std::vector<float> lut(static_cast<size_t>(size) * size * size * 3u);
  const float inv = 1.0f / static_cast<float>(size - 1);
  size_t idx = 0;
  for (int b = 0; b < size; ++b) {
    const float bf = b * inv;
    for (int g = 0; g < size; ++g) {
      const float gf = g * inv;
      for (int r = 0; r < size; ++r) {
        const float rf = r * inv;
        // Non-linear warm highlights + teal shadows film-like transform
        lut[idx++] = refClamp01(0.03f + 0.92f * std::pow(rf, 0.92f) + 0.04f * gf);
        lut[idx++] = refClamp01(0.02f + 0.94f * std::pow(gf, 1.02f) + 0.02f * bf);
        lut[idx++] = refClamp01(0.04f + 0.88f * std::pow(bf, 1.08f) - 0.03f * rf);
      }
    }
  }
  return lut;
}

void testNoOpAndStridePadding() {
  const int w = 7;
  const int h = 5;
  const size_t src_stride = static_cast<size_t>(w) * 4u + 12u;
  const size_t dst_stride = static_cast<size_t>(w) * 4u + 20u;
  std::vector<uint8_t> src(h * src_stride, 0xAAu);
  std::vector<uint8_t> dst(h * dst_stride, 0x55u);

  for (int y = 0; y < h; ++y) {
    for (int x = 0; x < w; ++x) {
      uint8_t* p = &src[y * src_stride + x * 4];
      p[0] = static_cast<uint8_t>((x * 37 + y * 13) & 0xFF);
      p[1] = static_cast<uint8_t>((x * 19 + y * 41) & 0xFF);
      p[2] = static_cast<uint8_t>((x * 53 + y * 7) & 0xFF);
      p[3] = static_cast<uint8_t>(200 + (x + y) % 56);
    }
  }

  ColorBakeParams params{};
  params.mix = 1.0f;  // No LUT, no recipe, no grain => pure fast copy
  expectTrue(bakeRgba8888(src.data(), w, h, src_stride, dst.data(), dst_stride, params),
             "no-op copy with stride padding succeeds");

  for (int y = 0; y < h; ++y) {
    for (int x = 0; x < w * 4; ++x) {
      expectEqU8(dst[y * dst_stride + x], src[y * src_stride + x], "no-op pixel mismatch");
    }
    for (size_t pad = static_cast<size_t>(w) * 4u; pad < dst_stride; ++pad) {
      expectEqU8(dst[y * dst_stride + pad], 0x55u, "dst stride padding was overwritten");
    }
  }

  // Exact in-place no-op should also succeed
  expectTrue(bakeRgba8888(src.data(), w, h, src_stride, src.data(), src_stride, params),
             "in-place no-op succeeds");
}

void testLutRecipeGrainAndOpenMpParity() {
  const int w = 256;
  const int h = 256;  // 65,536 px > kOpenMpMinPixels (16,384)
  const size_t stride = static_cast<size_t>(w) * 4u + 16u;
  std::vector<uint8_t> src(h * stride, 0xCCu);
  std::vector<uint8_t> dst1(h * stride, 0x33u);
  std::vector<uint8_t> dst2(h * stride, 0x77u);

  for (int y = 0; y < h; ++y) {
    for (int x = 0; x < w; ++x) {
      uint8_t* p = &src[y * stride + x * 4];
      p[0] = static_cast<uint8_t>(x);
      p[1] = static_cast<uint8_t>(y);
      p[2] = static_cast<uint8_t>((x * 3 + y * 5) & 0xFF);
      p[3] = 255u;
    }
  }

  const auto lut = buildSyntheticFilmLut(17);
  ColorBakeParams params{};
  params.mix = 0.85f * 0.80f;  // intensity=1.0, softAttenuation=0.4, preserveWeirdLight=true
  params.lut_rgb = lut.data();
  params.lut_size = 17;
  params.has_recipe = true;
  params.temperature = 0.25f;
  params.tint = -0.10f;
  params.contrast = 0.30f;
  params.highlights = -0.20f;
  params.shadows = 0.15f;
  params.saturation = -0.10f;
  params.fade = 0.20f;
  params.grain_strength = 0.18f * params.mix;
  params.premultiplied_alpha = false;

  expectTrue(bakeRgba8888(src.data(), w, h, stride, dst1.data(), stride, params),
             "full LUT+Recipe+Grain OpenMP pass 1 succeeds");
  expectTrue(bakeRgba8888(src.data(), w, h, stride, dst2.data(), stride, params),
             "full LUT+Recipe+Grain OpenMP pass 2 succeeds");

  int max_diff = 0;
  for (int y = 0; y < h; ++y) {
    for (int x = 0; x < w; ++x) {
      const size_t off = y * stride + x * 4;
      uint8_t expected[4];
      referenceBakePixel(src[off], src[off + 1], src[off + 2], src[off + 3], x, y, params, expected);
      for (int c = 0; c < 4; ++c) {
        expectEqU8(dst1[off + c], dst2[off + c], "OpenMP determinism mismatch");
        const int diff = std::abs(static_cast<int>(dst1[off + c]) - static_cast<int>(expected[c]));
        if (diff > max_diff) max_diff = diff;
      }
    }
    for (size_t pad = static_cast<size_t>(w) * 4u; pad < stride; ++pad) {
      expectEqU8(dst1[y * stride + pad], 0x33u, "dst1 padding overwritten");
    }
  }
  expectTrue(max_diff == 0, "full LUT+Recipe+Grain bit-exact parity with Kotlin reference");
}

void testPremultipliedAndUnpremultipliedAlpha() {
  const int w = 4;
  const int h = 2;
  const size_t stride = static_cast<size_t>(w) * 4u;
  // Premultiplied pixels: (a=0, a=128, a=255, a=64)
  std::vector<uint8_t> src = {
      0,   0,   0,   0,
      64,  32,  96,  128,
      200, 120, 60,  255,
      32,  48,  16,  64,
      10,  20,  30,  255,
      0,   0,   0,   255,
      255, 255, 255, 255,
      50,  50,  50,  100,
  };
  std::vector<uint8_t> dst(src.size(), 0);

  ColorBakeParams params{};
  params.mix = 1.0f;
  params.has_recipe = true;
  params.temperature = 0.2f;
  params.contrast = 0.2f;
  params.fade = 0.1f;
  params.premultiplied_alpha = true;

  expectTrue(bakeRgba8888(src.data(), w, h, stride, dst.data(), stride, params),
             "premultiplied alpha pass succeeds");

  for (int y = 0; y < h; ++y) {
    for (int x = 0; x < w; ++x) {
      const size_t off = y * stride + x * 4;
      uint8_t expected[4];
      referenceBakePixel(src[off], src[off + 1], src[off + 2], src[off + 3], x, y, params, expected);
      for (int c = 0; c < 4; ++c) {
        expectEqU8(dst[off + c], expected[c], "premultiplied alpha pixel mismatch");
      }
      // Premultiplied invariant: RGB <= A
      expectTrue(dst[off + 0] <= dst[off + 3] &&
                 dst[off + 1] <= dst[off + 3] &&
                 dst[off + 2] <= dst[off + 3],
                 "premultiplied RGB must stay <= A");
    }
  }
}

void testSharedCrossLanguageGoldenVector() {
  // Exact 4x1 RGBA vector also verified in LiveColorPipelineBakerTest.kt (Kotlin JVM).
  // Size-2 LUT inverting R/B slightly + full 8-param recipe + grain + mix=0.68.
  const std::vector<float> lut = {
      0.05f, 0.05f, 0.10f,  0.90f, 0.10f, 0.15f,
      0.08f, 0.92f, 0.12f,  0.95f, 0.95f, 0.20f,
      0.10f, 0.08f, 0.88f,  0.92f, 0.14f, 0.90f,
      0.12f, 0.90f, 0.92f,  0.98f, 0.98f, 0.96f,
  };
  const std::vector<uint8_t> src = {
      30,  60,  90,  255,
      140, 110, 80,  255,
      220, 200, 180, 255,
      50,  180, 120, 200,
  };
  std::vector<uint8_t> dst(src.size(), 0);

  ColorBakeParams params{};
  params.mix = 0.68f;
  params.lut_rgb = lut.data();
  params.lut_size = 2;
  params.has_recipe = true;
  params.temperature = 0.25f;
  params.tint = -0.10f;
  params.contrast = 0.30f;
  params.highlights = -0.20f;
  params.shadows = 0.15f;
  params.saturation = -0.10f;
  params.fade = 0.20f;
  params.grain_strength = 0.18f * 0.68f;
  params.premultiplied_alpha = false;

  expectTrue(bakeRgba8888(src.data(), 4, 1, 16, dst.data(), 16, params),
             "cross-language golden vector succeeds");

  // Cross-language golden ARGB values also verified in LiveColorPipelineBakerTest.kt (Kotlin JVM)
  const uint32_t expected_argb[4] = {
      0xFF294159u, 0xFF94785Au, 0xFFE0CCB3u, 0xC843B47Au,
  };
  for (int x = 0; x < 4; ++x) {
    const uint32_t actual_argb =
        (static_cast<uint32_t>(dst[x * 4 + 3]) << 24) |
        (static_cast<uint32_t>(dst[x * 4 + 0]) << 16) |
        (static_cast<uint32_t>(dst[x * 4 + 1]) << 8) |
        static_cast<uint32_t>(dst[x * 4 + 2]);
    expectTrue(actual_argb == expected_argb[x], "cross-language golden ARGB exact match");
    uint8_t expected[4];
    referenceBakePixel(src[x * 4], src[x * 4 + 1], src[x * 4 + 2], src[x * 4 + 3],
                       x, 0, params, expected);
    for (int c = 0; c < 4; ++c) {
      expectEqU8(dst[x * 4 + c], expected[c], "golden vector mismatch");
    }
  }
}

void testInvalidInputsRejected() {
  std::vector<uint8_t> buf(64, 0);
  ColorBakeParams ok{};
  ok.mix = 1.0f;

  expectTrue(!bakeRgba8888(nullptr, 2, 2, 8, buf.data(), 8, ok), "null src rejected");
  expectTrue(!bakeRgba8888(buf.data(), 2, 2, 8, nullptr, 8, ok), "null dst rejected");
  expectTrue(!bakeRgba8888(buf.data(), 0, 2, 8, buf.data(), 8, ok), "zero width rejected");
  expectTrue(!bakeRgba8888(buf.data(), 2, -1, 8, buf.data(), 8, ok), "negative height rejected");
  expectTrue(!bakeRgba8888(buf.data(), 2, 2, 4, buf.data(), 8, ok), "undersized src stride rejected");
  expectTrue(!bakeRgba8888(buf.data(), 2, 2, 8, buf.data(), 4, ok), "undersized dst stride rejected");
  // Partial overlap: dst starts 4 bytes after src
  expectTrue(!bakeRgba8888(buf.data(), 2, 2, 8, buf.data() + 4, 8, ok), "partial overlap rejected");
  // Same buffer with mismatched strides
  expectTrue(!bakeRgba8888(buf.data(), 2, 2, 8, buf.data(), 12, ok), "in-place mismatched stride rejected");

  ColorBakeParams bad_nan = ok;
  bad_nan.mix = std::numeric_limits<float>::quiet_NaN();
  expectTrue(!bakeRgba8888(buf.data(), 2, 2, 8, buf.data() + 32, 8, bad_nan), "NaN mix rejected");

  ColorBakeParams bad_recipe = ok;
  bad_recipe.has_recipe = true;
  bad_recipe.contrast = std::numeric_limits<float>::infinity();
  expectTrue(!bakeRgba8888(buf.data(), 2, 2, 8, buf.data() + 32, 8, bad_recipe), "Inf recipe rejected");

  float dummy_lut[24] = {};
  ColorBakeParams bad_lut_small = ok;
  bad_lut_small.lut_rgb = dummy_lut;
  bad_lut_small.lut_size = 1;
  expectTrue(!bakeRgba8888(buf.data(), 2, 2, 8, buf.data() + 32, 8, bad_lut_small), "lut_size=1 rejected");

  ColorBakeParams bad_lut_null = ok;
  bad_lut_null.lut_rgb = nullptr;
  bad_lut_null.lut_size = 17;
  expectTrue(!bakeRgba8888(buf.data(), 2, 2, 8, buf.data() + 32, 8, bad_lut_null), "null lut with size>0 rejected");
}

}  // namespace

int main() {
  testNoOpAndStridePadding();
  testLutRecipeGrainAndOpenMpParity();
  testPremultipliedAndUnpremultipliedAlpha();
  testSharedCrossLanguageGoldenVector();
  testInvalidInputsRejected();

  if (g_failures != 0) {
    std::fprintf(stderr, "color_bake_parity_test FAILED (%d failures)\n", g_failures);
    return EXIT_FAILURE;
  }
  std::printf("color_bake_parity_test PASSED (all 5 suites)\n");
  return EXIT_SUCCESS;
}
