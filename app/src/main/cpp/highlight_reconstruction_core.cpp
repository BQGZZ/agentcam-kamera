// SPDX-FileCopyrightText: 2026 AgentKamera Contributors
// SPDX-License-Identifier: Apache-2.0

#include "highlight_reconstruction_core.h"

#include <algorithm>
#include <cmath>
#include <cstring>
#include <limits>
#include <stdexcept>

namespace kamera::color {
namespace {

bool isFinitePositive(float v) noexcept {
    return std::isfinite(v) && v > 0.0f;
}

float medianSortedInPlace(std::vector<float>& values, std::size_t count) {
    // Sort only the populated prefix; values.size() >= count is guaranteed by caller.
    std::sort(values.begin(), values.begin() + static_cast<std::ptrdiff_t>(count));
    if ((count % 2u) == 1u) {
        return values[count / 2u];
    }
    return (values[count / 2u - 1u] + values[count / 2u]) * 0.5f;
}

void validateCommonInputs(
    const float* input,
    std::size_t inputCount,
    int32_t width,
    int32_t height,
    const float* clipWhite,
    std::size_t clipWhiteCount,
    const HighlightReconstructionConfig& config
) {
    if (width <= 0 || height <= 0) {
        throw std::invalid_argument("width and height must be positive");
    }
    if (input == nullptr) {
        throw std::invalid_argument("input pointer must not be null");
    }
    if (clipWhite == nullptr || clipWhiteCount != 3u) {
        throw std::invalid_argument("clipWhite must contain exactly 3 channel thresholds");
    }
    // 64-bit size check avoids overflow on width*height*3.
    const std::uint64_t expectedSize = static_cast<std::uint64_t>(width) *
                                       static_cast<std::uint64_t>(height) * 3ULL;
    if (expectedSize != static_cast<std::uint64_t>(inputCount)) {
        throw std::invalid_argument("input size does not match width*height*3");
    }
    for (int c = 0; c < 3; ++c) {
        if (!isFinitePositive(clipWhite[c])) {
            throw std::invalid_argument("clipWhite[c] must be finite and > 0");
        }
    }
    for (std::size_t i = 0; i < inputCount; ++i) {
        if (!std::isfinite(input[i])) {
            throw std::invalid_argument("input contains non-finite value");
        }
    }
    if (!isValidHighlightConfig(config)) {
        throw std::invalid_argument("invalid HighlightReconstructionConfig");
    }
}

} // namespace

bool isValidHighlightConfig(const HighlightReconstructionConfig& config) noexcept {
    return config.searchRadius >= 1 &&
           config.minSamples >= 1 &&
           isFinitePositive(config.maxRecoveryGain) &&
           std::isfinite(config.neutralBlendStart) &&
           std::isfinite(config.neutralBlendFull) &&
           config.neutralBlendStart >= 0.0f &&
           config.neutralBlendStart < config.neutralBlendFull &&
           isFinitePositive(config.ratioEpsilon);
}

bool isHighlightClipped(float value, float whiteThreshold) noexcept {
    return value >= whiteThreshold;
}

float highlightSmoothstep(float edge0, float edge1, float x) noexcept {
    if (x <= edge0) return 0.0f;
    if (x >= edge1) return 1.0f;
    const float t = (x - edge0) / (edge1 - edge0);
    return t * t * (3.0f - 2.0f * t);
}

float combineHighlightChannelEstimates(
    float currentValue,
    float clipWhiteChannel,
    const float* candidates,
    std::size_t candidateCount,
    float maxRecoveryGain
) {
    if (candidates == nullptr || candidateCount == 0u) {
        throw std::invalid_argument("candidates must not be empty");
    }
    std::vector<float> sorted(candidates, candidates + candidateCount);
    const float median = medianSortedInPlace(sorted, candidateCount);
    const float cap = clipWhiteChannel * maxRecoveryGain;
    return std::fmax(currentValue, std::fmin(median, cap));
}

void reconstructHighlightInto(
    const float* input,
    std::size_t inputCount,
    int32_t width,
    int32_t height,
    const float* clipWhite,
    std::size_t clipWhiteCount,
    float* output,
    std::size_t outputCapacity,
    const HighlightReconstructionConfig& config
) {
    validateCommonInputs(input, inputCount, width, height, clipWhite, clipWhiteCount, config);
    if (output == nullptr) {
        throw std::invalid_argument("output pointer must not be null");
    }
    if (outputCapacity < inputCount) {
        throw std::out_of_range("outputCapacity smaller than inputCount");
    }
    // Reject overlapping ranges (including in-place) BEFORE touching output: window statistics
    // must read the pristine original image, exactly like HighlightReconstruction.kt reading `input`.
    const std::uintptr_t inAddr = reinterpret_cast<std::uintptr_t>(input);
    const std::uintptr_t outAddr = reinterpret_cast<std::uintptr_t>(output);
    const std::uintptr_t spanBytes = static_cast<std::uintptr_t>(inputCount) * sizeof(float);
    if (inAddr < outAddr + spanBytes && outAddr < inAddr + spanBytes) {
        throw std::invalid_argument("input and output ranges must not overlap");
    }

    // Copy once; unsaturated pixels and unsaturated channels keep exact input bits via this copy.
    std::memcpy(output, input, inputCount * sizeof(float));

    const std::uint64_t pixelCount64 = static_cast<std::uint64_t>(width) * static_cast<std::uint64_t>(height);
    const std::size_t pixelCount = static_cast<std::size_t>(pixelCount64);

    // Scratch capacity bounded by actual clamped window size (never huge even for huge searchRadius).
    const std::int64_t radius64 = static_cast<std::int64_t>(config.searchRadius);
    const std::int64_t spanX64 = std::min<std::int64_t>(static_cast<std::int64_t>(width), 2 * radius64 + 1);
    const std::int64_t spanY64 = std::min<std::int64_t>(static_cast<std::int64_t>(height), 2 * radius64 + 1);
    const std::size_t maxWindowSamples = static_cast<std::size_t>(spanX64 * spanY64);
    std::vector<float> ratioScratch(maxWindowSamples);
    std::vector<float> sortedScratch(maxWindowSamples);
    std::vector<float> candidatesScratch(3);
    int refs[3];

    for (std::size_t p = 0; p < pixelCount; ++p) {
        const std::size_t base = p * 3u;
        const float r = input[base];
        const float g = input[base + 1u];
        const float b = input[base + 2u];

        const bool satR = isHighlightClipped(r, clipWhite[0]);
        const bool satG = isHighlightClipped(g, clipWhite[1]);
        const bool satB = isHighlightClipped(b, clipWhite[2]);
        const int satCount = (satR ? 1 : 0) + (satG ? 1 : 0) + (satB ? 1 : 0);
        if (satCount == 0) {
            continue; // exact bit-for-bit copy already in output
        }

        if (satCount == 3) {
            const float n0 = r / clipWhite[0];
            const float n1 = g / clipWhite[1];
            const float n2 = b / clipWhite[2];
            const float minNorm = std::fmin(std::fmin(n0, n1), n2);
            const float t = highlightSmoothstep(config.neutralBlendStart, config.neutralBlendFull, minNorm);
            if (t > 0.0f) {
                const float level = (n0 + n1 + n2) / 3.0f;
                const float invT = 1.0f - t;
                output[base] = r * invT + (level * clipWhite[0]) * t;
                output[base + 1u] = g * invT + (level * clipWhite[1]) * t;
                output[base + 2u] = b * invT + (level * clipWhite[2]) * t;
            }
            continue;
        }

        const int64_t x = static_cast<int64_t>(p % static_cast<std::size_t>(width));
        const int64_t y = static_cast<int64_t>(p / static_cast<std::size_t>(width));
        const int64_t x0 = std::max<std::int64_t>(0, x - radius64);
        const int64_t x1 = std::min<std::int64_t>(static_cast<std::int64_t>(width) - 1, x + radius64);
        const int64_t y0 = std::max<std::int64_t>(0, y - radius64);
        const int64_t y1 = std::min<std::int64_t>(static_cast<std::int64_t>(height) - 1, y + radius64);

        const float center[3] = {r, g, b};
        int refCount = 0;
        for (int c = 0; c < 3; ++c) {
            if (!isHighlightClipped(center[c], clipWhite[c])) {
                refs[refCount++] = c;
            }
        }

        for (int m = 0; m < 3; ++m) {
            if (!isHighlightClipped(center[m], clipWhite[m])) continue;

            std::size_t candidateCount = 0;
            for (int ri = 0; ri < refCount; ++ri) {
                const int k = refs[ri];
                std::size_t sampleCount = 0;
                for (int64_t ny = y0; ny <= y1; ++ny) {
                    for (int64_t nx = x0; nx <= x1; ++nx) {
                        if (nx == x && ny == y) continue;
                        const std::size_t nBase = (static_cast<std::size_t>(ny) * static_cast<std::size_t>(width) +
                                                   static_cast<std::size_t>(nx)) * 3u;
                        const float nm = input[nBase + static_cast<std::size_t>(m)];
                        const float nk = input[nBase + static_cast<std::size_t>(k)];
                        if (isHighlightClipped(nm, clipWhite[m]) || isHighlightClipped(nk, clipWhite[k])) continue;
                        if (nk <= config.ratioEpsilon) continue;
                        ratioScratch[sampleCount++] = nm / nk;
                    }
                }

                if (sampleCount >= static_cast<std::size_t>(config.minSamples)) {
                    // Use a fresh prefix sort into sortedScratch to avoid touching ratioScratch.
                    std::memcpy(sortedScratch.data(), ratioScratch.data(), sampleCount * sizeof(float));
                    std::sort(sortedScratch.begin(), sortedScratch.begin() + static_cast<std::ptrdiff_t>(sampleCount));
                    const float medianRatio = ((sampleCount % 2u) == 1u)
                        ? sortedScratch[sampleCount / 2u]
                        : (sortedScratch[sampleCount / 2u - 1u] + sortedScratch[sampleCount / 2u]) * 0.5f;
                    const float est = medianRatio * center[k];
                    if (std::isfinite(est)) {
                        candidatesScratch[candidateCount++] = est;
                    }
                }
            }

            if (candidateCount > 0u) {
                // Sort candidate estimates in place via a local vector-free small selection:
                // refCount <= 2 so candidateCount <= 2 (at most two unsaturated reference channels!).
                float candVals[2] = {candidatesScratch[0], candidatesScratch[0]};
                if (candidateCount >= 2u) candVals[1] = candidatesScratch[1];
                if (candidateCount == 1u) {
                    const float median = candVals[0];
                    const float cap = clipWhite[m] * config.maxRecoveryGain;
                    output[base + static_cast<std::size_t>(m)] = std::fmax(center[m], std::fmin(median, cap));
                } else {
                    const float a = candVals[0];
                    const float bVal = candVals[1];
                    const float median = (std::fmin(a, bVal) + std::fmax(a, bVal)) * 0.5f;
                    const float cap = clipWhite[m] * config.maxRecoveryGain;
                    output[base + static_cast<std::size_t>(m)] = std::fmax(center[m], std::fmin(median, cap));
                }
            } else {
                float minNormKnown = std::numeric_limits<float>::max();
                for (int ri = 0; ri < refCount; ++ri) {
                    const int k = refs[ri];
                    const float norm = std::fmax(center[k] / clipWhite[k], 0.0f);
                    if (norm < minNormKnown) minNormKnown = norm;
                }
                const float fallbackEst = std::fmin(clipWhite[m] * minNormKnown, clipWhite[m] * config.maxRecoveryGain);
                output[base + static_cast<std::size_t>(m)] = std::fmax(center[m], fallbackEst);
            }
        }
    }
}

std::vector<float> reconstructHighlight(
    const std::vector<float>& input,
    int32_t width,
    int32_t height,
    const std::vector<float>& clipWhite,
    const HighlightReconstructionConfig& config
) {
    const std::uint64_t expected = static_cast<std::uint64_t>(width > 0 ? width : 0) *
                                   static_cast<std::uint64_t>(height > 0 ? height : 0) * 3ULL;
    if (width <= 0 || height <= 0 || expected != input.size() || clipWhite.size() != 3u) {
        throw std::invalid_argument("invalid vector dimensions");
    }
    std::vector<float> out(input.size());
    reconstructHighlightInto(
        input.data(), input.size(), width, height,
        clipWhite.data(), clipWhite.size(), out.data(), out.size(), config
    );
    return out;
}

} // namespace kamera::color
