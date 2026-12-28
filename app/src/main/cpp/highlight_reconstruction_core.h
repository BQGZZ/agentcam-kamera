// SPDX-FileCopyrightText: 2026 AgentKamera Contributors
// SPDX-License-Identifier: Apache-2.0

#pragma once

#include <cstddef>
#include <cstdint>
#include <vector>

/**
 * Standalone zero-dependency C++17 chroma-preserving highlight reconstruction core (ROADMAP ALG-04).
 *
 * Clean-room port of core-color HighlightReconstruction.kt mathematical contract (Issue #12 / golden
 * vectors v1). Zero Android, JNI, NDK or third-party includes; compile with any C++17 compiler and
 * `-ffp-contract=off` for strict JVM-like non-FMA float rounding.
 *
 * Input model:
 * - Interleaved linear Camera RGB `[R0,G0,B0, ...]` of exact size width*height*3.
 * - `input` is NEVER mutated; caller receives freshly written output.
 * - Unsaturated channels are left bit-identical to input; unsaturated pixels are bit-identical.
 *
 * Integration boundary (AGENT_CHARTER §6): this module is intentionally NOT added to CMakeLists.txt
 * or called from raw_develop_native.cpp yet — it must later be called after Bayer merge and BEFORE CCM
 * on clean linear RGB (linRgb inside raw_develop_native.cpp is after CCM, where direct injection would
 * tint colors). Also verify C++ symbol hygiene before adding to my-native-lib.
 */
namespace kamera::color {

struct HighlightReconstructionConfig {
    int32_t searchRadius = 3;
    int32_t minSamples = 4;
    float maxRecoveryGain = 8.0f;
    float neutralBlendStart = 1.02f;
    float neutralBlendFull = 1.25f;
    float ratioEpsilon = 1e-4f;
};

/** Returns true iff config matches HighlightReconstruction.Config.init constraints. */
bool isValidHighlightConfig(const HighlightReconstructionConfig& config) noexcept;

/** Scalar saturation predicate shared with reference: value >= whiteThreshold (note >=, not >). */
bool isHighlightClipped(float value, float whiteThreshold) noexcept;

/** Hermite smoothstep: 0 for x <= edge0, 1 for x >= edge1. */
float highlightSmoothstep(float edge0, float edge1, float x) noexcept;

/**
 * Combines candidate missing-channel estimates by median floored by currentValue and capped at
 * clipWhiteChannel * maxRecoveryGain (floor applied after cap semantics per Kotlin: max(cur, min(med, cap))).
 * Throws std::invalid_argument when candidates==nullptr or candidateCount==0.
 */
float combineHighlightChannelEstimates(
    float currentValue,
    float clipWhiteChannel,
    const float* candidates,
    std::size_t candidateCount,
    float maxRecoveryGain
);

/**
 * Writes reconstructed RGB into caller-provided output buffer without mutating input.
 * Validates ALL inputs/config/capacities BEFORE writing any element of output:
 * throws std::invalid_argument on invalid args (including ANY overlap between [input, input+inputCount)
 * and [output, output+outputCapacity) — in-place calls would corrupt later neighbor window statistics
 * because reference math always samples the untouched original image), and std::out_of_range when
 * outputCapacity < inputCount.
 * Allocates scratch once before the pixel loop, sized to the clamped window (never huge).
 */
void reconstructHighlightInto(
    const float* input,
    std::size_t inputCount,
    int32_t width,
    int32_t height,
    const float* clipWhite,
    std::size_t clipWhiteCount,
    float* output,
    std::size_t outputCapacity,
    const HighlightReconstructionConfig& config = HighlightReconstructionConfig{}
);

/**
 * Value-returning convenience wrapper returning a new vector of size width*height*3.
 * Never mutates [input]. Throws std::invalid_argument on invalid dimensions/data/config.
 */
std::vector<float> reconstructHighlight(
    const std::vector<float>& input,
    int32_t width,
    int32_t height,
    const std::vector<float>& clipWhite,
    const HighlightReconstructionConfig& config = HighlightReconstructionConfig{}
);

} // namespace kamera::color
