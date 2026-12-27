// SPDX-FileCopyrightText: 2026 AgentKamera Contributors
// SPDX-License-Identifier: Apache-2.0

#include <android/log.h>
#include <jni.h>

#include <algorithm>
#include <cmath>
#include <cstdint>
#include <vector>

#define LOG_TAG "RawDevelopNative"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)

namespace {

inline float clampf(float v, float lo, float hi) {
    if (!std::isfinite(v)) return lo;
    return (v < lo) ? lo : ((v > hi) ? hi : v);
}

inline float linearToSrgb(float c) {
    const float v = clampf(c, 0.0f, 1.0f);
    if (v <= 0.0031308f) return 12.92f * v;
    return 1.055f * std::pow(v, 1.0f / 2.4f) - 0.055f;
}

inline void pbrNeutralToneMap(float &r, float &g, float &b) {
    constexpr float startCompression = 0.8f - 0.04f;
    constexpr float desaturation = 0.15f;

    r = std::max(0.0f, r);
    g = std::max(0.0f, g);
    b = std::max(0.0f, b);

    const float x = std::min(r, std::min(g, b));
    const float offset = (x < 0.08f) ? (x - 6.25f * x * x) : 0.04f;
    r -= offset;
    g -= offset;
    b -= offset;

    const float peak = std::max(r, std::max(g, b));
    if (peak < startCompression) {
        r = clampf(r, 0.0f, 1.0f);
        g = clampf(g, 0.0f, 1.0f);
        b = clampf(b, 0.0f, 1.0f);
        return;
    }

    constexpr float d = 1.0f - startCompression;
    const float newPeak = 1.0f - (d * d) / (peak + d - startCompression);
    const float scale = newPeak / peak;
    r *= scale;
    g *= scale;
    b *= scale;

    const float desat = 1.0f - 1.0f / (desaturation * (peak - newPeak) + 1.0f);
    r = clampf(r + (newPeak - r) * desat, 0.0f, 1.0f);
    g = clampf(g + (newPeak - g) * desat, 0.0f, 1.0f);
    b = clampf(b + (newPeak - b) * desat, 0.0f, 1.0f);
}

struct BayerOffsets {
    int rOff;
    int g1Off;
    int g2Off;
    int bOff;
};

inline BayerOffsets makeBayerOffsets(int cfaPattern, int srcW) {
    switch (cfaPattern & 3) {
        case 0: return {0, 1, srcW, srcW + 1};         // RGGB
        case 1: return {1, 0, srcW + 1, srcW};         // GRBG
        case 2: return {srcW, 0, srcW + 1, 1};         // GBRG
        default: return {srcW + 1, 1, srcW, 0};        // BGGR
    }
}

inline void sampleSourceRgbBilinear(
    const uint16_t *src, int srcW, int srcH, int samplesPerPixel,
    const BayerOffsets &bo, float invWhite,
    float fx, float fy, float &outR, float &outG, float &outB
) {
    const float cx = clampf(fx, 0.0f, static_cast<float>(srcW - 2));
    const float cy = clampf(fy, 0.0f, static_cast<float>(srcH - 2));
    if (samplesPerPixel >= 3) {
        const int x0 = static_cast<int>(cx);
        const int y0 = static_cast<int>(cy);
        const float tx = cx - static_cast<float>(x0);
        const float ty = cy - static_cast<float>(y0);
        const int x1 = x0 + 1;
        const int y1 = y0 + 1;

        const size_t i00 = (static_cast<size_t>(y0) * srcW + x0) * 3;
        const size_t i10 = (static_cast<size_t>(y0) * srcW + x1) * 3;
        const size_t i01 = (static_cast<size_t>(y1) * srcW + x0) * 3;
        const size_t i11 = (static_cast<size_t>(y1) * srcW + x1) * 3;

        const float w00 = (1.0f - tx) * (1.0f - ty);
        const float w10 = tx * (1.0f - ty);
        const float w01 = (1.0f - tx) * ty;
        const float w11 = tx * ty;

        outR = (w00 * src[i00] + w10 * src[i10] + w01 * src[i01] + w11 * src[i11]) * invWhite;
        outG = (w00 * src[i00 + 1] + w10 * src[i10 + 1] + w01 * src[i01 + 1] + w11 * src[i11 + 1]) * invWhite;
        outB = (w00 * src[i00 + 2] + w10 * src[i10 + 2] + w01 * src[i01 + 2] + w11 * src[i11 + 2]) * invWhite;
    } else {
        // Bilinear over 2x2 Bayer quads
        const float qx = clampf(cx * 0.5f, 0.0f, static_cast<float>((srcW / 2) - 2));
        const float qy = clampf(cy * 0.5f, 0.0f, static_cast<float>((srcH / 2) - 2));
        const int bx0 = static_cast<int>(qx) * 2;
        const int by0 = static_cast<int>(qy) * 2;
        const float tx = qx - std::floor(qx);
        const float ty = qy - std::floor(qy);

        auto readQuad = [&](int qbx, int qby, float &r, float &g, float &b) {
            const size_t base = static_cast<size_t>(qby) * srcW + qbx;
            r = static_cast<float>(src[base + bo.rOff]);
            g = 0.5f * (static_cast<float>(src[base + bo.g1Off]) + static_cast<float>(src[base + bo.g2Off]));
            b = static_cast<float>(src[base + bo.bOff]);
        };

        float r00, g00, b00, r10, g10, b10, r01, g01, b01, r11, g11, b11;
        readQuad(bx0, by0, r00, g00, b00);
        readQuad(bx0 + 2, by0, r10, g10, b10);
        readQuad(bx0, by0 + 2, r01, g01, b01);
        readQuad(bx0 + 2, by0 + 2, r11, g11, b11);

        const float w00 = (1.0f - tx) * (1.0f - ty);
        const float w10 = tx * (1.0f - ty);
        const float w01 = (1.0f - tx) * ty;
        const float w11 = tx * ty;

        outR = (w00 * r00 + w10 * r10 + w01 * r01 + w11 * r11) * invWhite;
        outG = (w00 * g00 + w10 * g10 + w01 * g01 + w11 * g11) * invWhite;
        outB = (w00 * b00 + w10 * b10 + w01 * b01 + w11 * b11) * invWhite;
    }
}

struct BrownConradyModel {
    float fx, fy, cx, cy, s;
    float k1, k2, k3, p1, p2;

    inline void mapUndistortedToDistorted(float uOut, float vOut, float &uSrc, float &vSrc) const {
        const float yu = (vOut - cy) / fy;
        const float xu = (uOut - cx - s * yu) / fx;
        const float r2 = xu * xu + yu * yu;
        const float r4 = r2 * r2;
        const float r6 = r4 * r2;
        const float dr = 1.0f + k1 * r2 + k2 * r4 + k3 * r6;
        const float xd = xu * dr + 2.0f * p1 * xu * yu + p2 * (r2 + 2.0f * xu * xu);
        const float yd = yu * dr + p1 * (r2 + 2.0f * yu * yu) + 2.0f * p2 * xu * yu;
        uSrc = fx * xd + s * yd + cx;
        vSrc = fy * yd + cy;
    }
};

inline float sampleLocalLinearLuma(const std::vector<float> &linRgb, int w, int h, float fx, float fy) {
    const int cx = std::max(0, std::min(w - 1, static_cast<int>(fx + 0.5f)));
    const int cy = std::max(0, std::min(h - 1, static_cast<int>(fy + 0.5f)));
    float sum = 0.0f;
    int cnt = 0;
    for (int dy = -2; dy <= 2; ++dy) {
        const int y = std::max(0, std::min(h - 1, cy + dy));
        const size_t row = static_cast<size_t>(y) * w;
        for (int dx = -2; dx <= 2; ++dx) {
            const int x = std::max(0, std::min(w - 1, cx + dx));
            const size_t idx = (row + x) * 3;
            sum += 0.2126f * linRgb[idx] + 0.7152f * linRgb[idx + 1] + 0.0722f * linRgb[idx + 2];
            ++cnt;
        }
    }
    return (cnt > 0) ? (sum / static_cast<float>(cnt)) : 0.0f;
}

inline void sampleLinearRgbBilinear(
    const std::vector<float> &src, int w, int h,
    float fx, float fy, float &outR, float &outG, float &outB
) {
    const float cx = clampf(fx, 0.0f, static_cast<float>(w - 1));
    const float cy = clampf(fy, 0.0f, static_cast<float>(h - 1));
    const int x0 = std::min(w - 1, static_cast<int>(cx));
    const int y0 = std::min(h - 1, static_cast<int>(cy));
    const int x1 = std::min(w - 1, x0 + 1);
    const int y1 = std::min(h - 1, y0 + 1);
    const float tx = cx - static_cast<float>(x0);
    const float ty = cy - static_cast<float>(y0);

    const float w00 = (1.0f - tx) * (1.0f - ty);
    const float w10 = tx * (1.0f - ty);
    const float w01 = (1.0f - tx) * ty;
    const float w11 = tx * ty;

    const size_t i00 = (static_cast<size_t>(y0) * w + x0) * 3;
    const size_t i10 = (static_cast<size_t>(y0) * w + x1) * 3;
    const size_t i01 = (static_cast<size_t>(y1) * w + x0) * 3;
    const size_t i11 = (static_cast<size_t>(y1) * w + x1) * 3;

    outR = w00 * src[i00] + w10 * src[i10] + w01 * src[i01] + w11 * src[i11];
    outG = w00 * src[i00 + 1] + w10 * src[i10 + 1] + w01 * src[i01 + 1] + w11 * src[i11 + 1];
    outB = w00 * src[i00 + 2] + w10 * src[i10 + 2] + w01 * src[i01 + 2] + w11 * src[i11 + 2];
}

}  // namespace

extern "C" JNIEXPORT jintArray JNICALL
Java_fam_agentcam_kamera_raw_RawDemosaicProcessor_developRawToArgbNative(
    JNIEnv *env,
    jobject /* this */,
    jobject rawDataBuffer,
    jint srcW,
    jint srcH,
    jint samplesPerPixel,
    jint cfaPattern,
    jfloat whiteLevel,
    jint cropL,
    jint cropT,
    jint cropW,
    jint cropH,
    jfloatArray ccmArr,
    jfloatArray cameraWhiteArr,
    jfloat exposureScale,
    jfloatArray noiseProfileArr,
    jint iso,
    jboolean usePbrNeutral,
    jint denoiseLevel,
    jboolean applyOpticalFix,
    jboolean allowDeadCornerCrop,
    jfloatArray lensDistortionArr,
    jfloatArray lensIntrinsicArr,
    jint preW,
    jint preH,
    jint actL,
    jint actT,
    jint actR,
    jint actB,
    jint maxEdge,
    jintArray outDimsArr
) {
    if (!rawDataBuffer || !ccmArr || !cameraWhiteArr || !outDimsArr) return nullptr;
    if (srcW < 4 || srcH < 4 || cropW < 4 || cropH < 4) return nullptr;
    if (cropL < 0 || cropT < 0 ||
        static_cast<int64_t>(cropL) + cropW > srcW ||
        static_cast<int64_t>(cropT) + cropH > srcH) {
        return nullptr;
    }
    if (env->GetArrayLength(ccmArr) < 9 || env->GetArrayLength(cameraWhiteArr) < 3 ||
        env->GetArrayLength(outDimsArr) < 2) {
        return nullptr;
    }

    auto *srcPtr = static_cast<const uint16_t *>(env->GetDirectBufferAddress(rawDataBuffer));
    const jlong bufBytes = env->GetDirectBufferCapacity(rawDataBuffer);
    const size_t minNeeded = static_cast<size_t>(srcW) * static_cast<size_t>(srcH) *
                             static_cast<size_t>(samplesPerPixel >= 3 ? 3 : 1) * sizeof(uint16_t);
    if (!srcPtr || bufBytes < static_cast<jlong>(minNeeded)) {
        return nullptr;
    }

    float ccm[9];
    float cw[3];
    env->GetFloatArrayRegion(ccmArr, 0, 9, ccm);
    env->GetFloatArrayRegion(cameraWhiteArr, 0, 3, cw);

    const float cwR = (std::isfinite(cw[0]) && cw[0] > 1e-4f) ? cw[0] : 1.0f;
    const float cwG = (std::isfinite(cw[1]) && cw[1] > 1e-4f) ? cw[1] : 1.0f;
    const float cwB = (std::isfinite(cw[2]) && cw[2] > 1e-4f) ? cw[2] : 1.0f;
    const float invWhite = 1.0f / std::max(1.0f, whiteLevel);
    const float safeExp = clampf(exposureScale, 0.125f, 8.0f);
    const int safeMaxEdge = std::max(256, maxEdge);
    const int safeSamples = (samplesPerPixel >= 3) ? 3 : 1;
    const BayerOffsets bo = makeBayerOffsets(cfaPattern, srcW);

    // Check valid Camera2 Brown-Conrady distortion model
    bool useDistortionWarp = false;
    BrownConradyModel model{};
    if (applyOpticalFix && lensDistortionArr && lensIntrinsicArr &&
        preW > 0 && preH > 0 &&
        env->GetArrayLength(lensDistortionArr) >= 5 &&
        env->GetArrayLength(lensIntrinsicArr) >= 5) {
        float dist[5];
        float intr[5];
        env->GetFloatArrayRegion(lensDistortionArr, 0, 5, dist);
        env->GetFloatArrayRegion(lensIntrinsicArr, 0, 5, intr);
        const bool hasDist = (std::fabs(dist[0]) > 1e-6f) || (std::fabs(dist[1]) > 1e-6f) ||
                             (std::fabs(dist[2]) > 1e-6f) || (std::fabs(dist[3]) > 1e-6f) ||
                             (std::fabs(dist[4]) > 1e-6f);
        if (hasDist && intr[0] > 1.0f && intr[1] > 1.0f) {
            const float sxScale = static_cast<float>(srcW) / static_cast<float>(preW);
            const float syScale = static_cast<float>(srcH) / static_cast<float>(preH);
            model.fx = intr[0] * sxScale;
            model.fy = intr[1] * syScale;
            model.cx = intr[2] * sxScale;
            model.cy = intr[3] * syScale;
            model.s = intr[4] * sxScale;
            model.k1 = dist[0];
            model.k2 = dist[1];
            model.k3 = dist[2];
            model.p1 = dist[3];
            model.p2 = dist[4];
            useDistortionWarp = true;
        }
    }

    int rawStep = std::max(1, std::max(cropW, cropH) / safeMaxEdge);
    if (safeSamples == 1) {
        rawStep = std::max(2, (rawStep + 1) & ~1);
    }
    int outW = std::max(1, cropW / rawStep);
    int outH = std::max(1, cropH / rawStep);

    // Stage 1 + Stage 2: Optical Rectilinear Dewarp (or Exact Area Box Binning) + CameraToPCS
    std::vector<float> linRgb;

    if (useDistortionWarp) {
        float roiL = static_cast<float>(cropL);
        float roiT = static_cast<float>(cropT);
        float roiR = static_cast<float>(cropL + cropW);
        float roiB = static_cast<float>(cropT + cropH);

        if (actR > actL && actB > actT && preW > 0 && preH > 0 &&
            (actL > 0 || actT > 0 || actR < preW || actB < preH)) {
            const float sxScale = static_cast<float>(srcW) / static_cast<float>(preW);
            const float syScale = static_cast<float>(srcH) / static_cast<float>(preH);
            roiL = clampf(actL * sxScale, 0.0f, static_cast<float>(srcW - 4));
            roiT = clampf(actT * syScale, 0.0f, static_cast<float>(srcH - 4));
            roiR = clampf(actR * sxScale, roiL + 4.0f, static_cast<float>(srcW));
            roiB = clampf(actB * syScale, roiT + 4.0f, static_cast<float>(srcH));
        }

        const float roiW = roiR - roiL;
        const float roiH = roiB - roiT;
        const float roiCx = 0.5f * (roiL + roiR);
        const float roiCy = 0.5f * (roiT + roiB);

        auto fitsInside = [&](float zoom) -> bool {
            for (int edge = 0; edge < 4; ++edge) {
                for (int k = 0; k < 4; ++k) {
                    const float t = static_cast<float>(k) / 4.0f;
                    float u, v;
                    if (edge == 0) { u = roiL + t * roiW; v = roiT; }
                    else if (edge == 1) { u = roiR; v = roiT + t * roiH; }
                    else if (edge == 2) { u = roiR - t * roiW; v = roiB; }
                    else { u = roiL; v = roiB - t * roiH; }
                    const float uIn = roiCx + (u - roiCx) / zoom;
                    const float vIn = roiCy + (v - roiCy) / zoom;
                    float us, vs;
                    model.mapUndistortedToDistorted(uIn, vIn, us, vs);
                    if (!std::isfinite(us) || !std::isfinite(vs) ||
                        us < 1.0f || vs < 1.0f ||
                        us > static_cast<float>(srcW - 2) ||
                        vs > static_cast<float>(srcH - 2)) {
                        return false;
                    }
                }
            }
            return true;
        };

        float fitZoom = 1.0f;
        if (!fitsInside(1.0f)) {
            float lo = 1.0f, hi = 1.45f;
            for (int iter = 0; iter < 12; ++iter) {
                const float mid = 0.5f * (lo + hi);
                if (fitsInside(mid)) hi = mid; else lo = mid;
            }
            fitZoom = hi;
        }

        const float scaleDown = std::min(1.0f, static_cast<float>(safeMaxEdge) / std::max(roiW, roiH));
        outW = std::max(1, static_cast<int>(std::lround(roiW * scaleDown)));
        outH = std::max(1, static_cast<int>(std::lround(roiH * scaleDown)));
        const float stepX = roiW / static_cast<float>(outW);
        const float stepY = roiH / static_cast<float>(outH);
        linRgb.assign(static_cast<size_t>(outW) * outH * 3, 0.0f);

        LOGI("Applying Brown-Conrady dewarp fitZoom=%.3f -> %dx%d", fitZoom, outW, outH);

        #pragma omp parallel for schedule(static)
        for (int oy = 0; oy < outH; ++oy) {
            const float baseV = roiT + (oy + 0.5f) * stepY;
            for (int ox = 0; ox < outW; ++ox) {
                const float baseU = roiL + (ox + 0.5f) * stepX;
                // 2x2 super-sampled bilinear footprint for clean anti-aliased dewarp + lower noise
                float rAcc = 0.0f, gAcc = 0.0f, bAcc = 0.0f;
                constexpr float offs[2] = {-0.25f, 0.25f};
                for (float syOff : offs) {
                    const float vIn = roiCy + ((baseV + syOff * stepY) - roiCy) / fitZoom;
                    for (float sxOff : offs) {
                        const float uIn = roiCx + ((baseU + sxOff * stepX) - roiCx) / fitZoom;
                        float us, vs;
                        model.mapUndistortedToDistorted(uIn, vIn, us, vs);
                        float sr, sg, sb;
                        sampleSourceRgbBilinear(srcPtr, srcW, srcH, safeSamples, bo, invWhite, us, vs, sr, sg, sb);
                        rAcc += sr;
                        gAcc += sg;
                        bAcc += sb;
                    }
                }
                const float camR = std::min(rAcc * 0.25f, cwR);
                const float camG = std::min(gAcc * 0.25f, cwG);
                const float camB = std::min(bAcc * 0.25f, cwB);
                const size_t dst = (static_cast<size_t>(oy) * outW + ox) * 3;
                linRgb[dst]     = std::max(0.0f, (ccm[0] * camR + ccm[1] * camG + ccm[2] * camB) * safeExp);
                linRgb[dst + 1] = std::max(0.0f, (ccm[3] * camR + ccm[4] * camG + ccm[5] * camB) * safeExp);
                linRgb[dst + 2] = std::max(0.0f, (ccm[6] * camR + ccm[7] * camG + ccm[8] * camB) * safeExp);
            }
        }
    } else {
        // Exact Area/Box Averaging: uses 100% of sensor pixels inside every output bin (+6dB SNR vs point skip!)
        linRgb.assign(static_cast<size_t>(outW) * outH * 3, 0.0f);
        #pragma omp parallel for schedule(static)
        for (int oy = 0; oy < outH; ++oy) {
            const int y0 = std::max(0, cropT + oy * rawStep);
            const int y1 = std::min(srcH, y0 + rawStep);
            for (int ox = 0; ox < outW; ++ox) {
                const int x0 = std::max(0, cropL + ox * rawStep);
                const int x1 = std::min(srcW, x0 + rawStep);
                float rAcc = 0.0f, gAcc = 0.0f, bAcc = 0.0f;
                int count = 0;

                if (safeSamples >= 3) {
                    for (int sy = y0; sy < y1; ++sy) {
                        const size_t rowBase = static_cast<size_t>(sy) * srcW;
                        for (int sx = x0; sx < x1; ++sx) {
                            const size_t idx = (rowBase + sx) * 3;
                            rAcc += static_cast<float>(srcPtr[idx]);
                            gAcc += static_cast<float>(srcPtr[idx + 1]);
                            bAcc += static_cast<float>(srcPtr[idx + 2]);
                            ++count;
                        }
                    }
                } else {
                    const int ay0 = y0 & ~1;
                    const int ax0 = x0 & ~1;
                    const int ay1 = std::min(srcH - 1, y1);
                    const int ax1 = std::min(srcW - 1, x1);
                    for (int sy = ay0; sy < ay1; sy += 2) {
                        const size_t rowBase = static_cast<size_t>(sy) * srcW;
                        for (int sx = ax0; sx < ax1; sx += 2) {
                            const size_t base = rowBase + sx;
                            rAcc += static_cast<float>(srcPtr[base + bo.rOff]);
                            gAcc += 0.5f * (static_cast<float>(srcPtr[base + bo.g1Off]) +
                                            static_cast<float>(srcPtr[base + bo.g2Off]));
                            bAcc += static_cast<float>(srcPtr[base + bo.bOff]);
                            ++count;
                        }
                    }
                }

                if (count > 0) {
                    const float norm = invWhite / static_cast<float>(count);
                    const float camR = std::min(rAcc * norm, cwR);
                    const float camG = std::min(gAcc * norm, cwG);
                    const float camB = std::min(bAcc * norm, cwB);
                    const size_t dst = (static_cast<size_t>(oy) * outW + ox) * 3;
                    linRgb[dst]     = std::max(0.0f, (ccm[0] * camR + ccm[1] * camG + ccm[2] * camB) * safeExp);
                    linRgb[dst + 1] = std::max(0.0f, (ccm[3] * camR + ccm[4] * camG + ccm[5] * camB) * safeExp);
                    linRgb[dst + 2] = std::max(0.0f, (ccm[6] * camR + ccm[7] * camG + ccm[8] * camB) * safeExp);
                }
            }
        }
    }

    // Stage 3: 3x3 Hot-Pixel / Impulse Suppressor in Linear RGB
    if (denoiseLevel > 0 && outW >= 4 && outH >= 4) {
        std::vector<float> cleanLin = linRgb;
        #pragma omp parallel for schedule(static)
        for (int y = 1; y < outH - 1; ++y) {
            for (int x = 1; x < outW - 1; ++x) {
                const size_t cIdx = (static_cast<size_t>(y) * outW + x) * 3;
                for (int ch = 0; ch < 3; ++ch) {
                    float minN = 1e9f, maxN = -1e9f, sumN = 0.0f;
                    for (int dy = -1; dy <= 1; ++dy) {
                        for (int dx = -1; dx <= 1; ++dx) {
                            if (dx == 0 && dy == 0) continue;
                            const float nv = linRgb[(static_cast<size_t>(y + dy) * outW + (x + dx)) * 3 + ch];
                            if (nv < minN) minN = nv;
                            if (nv > maxN) maxN = nv;
                            sumN += nv;
                        }
                    }
                    const float cv = linRgb[cIdx + ch];
                    if (cv > maxN * 1.45f + 0.015f || cv < minN * 0.55f - 0.01f) {
                        cleanLin[cIdx + ch] = sumN * 0.125f;
                    }
                }
            }
        }
        linRgb.swap(cleanLin);
    }

    // Stage 4: Symmetric 4-Diagonal Optical Image-Circle Dead-Corner Guard (ultra-wide only)
    bool croppedOpticalCircle = false;
    float appliedCropScale = 1.0f;
    if (applyOpticalFix && allowDeadCornerCrop && outW >= 64 && outH >= 64) {
        constexpr int NUM_STEPS = 26;  // t = 0.48 .. 0.98 step 0.02
        const float cx = outW * 0.5f;
        const float cy = outH * 0.5f;
        const float halfW = outW * 0.5f - 2.0f;
        const float halfH = outH * 0.5f - 2.0f;
        const int dxDir[4] = {-1, 1, -1, 1};
        const int dyDir[4] = {-1, -1, 1, 1};

        float prof[4][NUM_STEPS];
        float midLuma[4];
        float cornerLuma[4];
        float ratio[4];
        int brightestQ = 0;
        int veryDarkCount = 0;

        for (int q = 0; q < 4; ++q) {
            for (int k = 0; k < NUM_STEPS; ++k) {
                const float t = 0.48f + k * 0.02f;
                const float px = cx + dxDir[q] * halfW * t;
                const float py = cy + dyDir[q] * halfH * t;
                prof[q][k] = sampleLocalLinearLuma(linRgb, outW, outH, px, py);
            }
            std::vector<float> midVals(prof[q], prof[q] + 11);  // t in [0.48, 0.68]
            std::sort(midVals.begin(), midVals.end());
            midLuma[q] = midVals[5];
            if (midLuma[q] > midLuma[brightestQ]) brightestQ = q;

            float cMin = prof[q][NUM_STEPS - 5];
            for (int k = NUM_STEPS - 4; k < NUM_STEPS; ++k) {
                cMin = std::min(cMin, prof[q][k]);
            }
            cornerLuma[q] = cMin;
            ratio[q] = cornerLuma[q] / std::max(midLuma[q], 1e-4f);
            if (ratio[q] < 0.14f) ++veryDarkCount;
        }

        const bool allFourDrop =
            (ratio[0] < 0.38f && cornerLuma[0] < 0.020f) &&
            (ratio[1] < 0.38f && cornerLuma[1] < 0.020f) &&
            (ratio[2] < 0.38f && cornerLuma[2] < 0.020f) &&
            (ratio[3] < 0.38f && cornerLuma[3] < 0.020f);

        if (allFourDrop && (veryDarkCount >= 2 || ratio[brightestQ] < 0.14f)) {
            float minCleanT = 0.95f;
            int validQ = 0;
            for (int q = 0; q < 4; ++q) {
                if (midLuma[q] < 0.015f) continue;
                ++validQ;
                const float thr = 0.50f * midLuma[q];
                for (int k = 10; k < NUM_STEPS; ++k) {  // t = 0.68 .. 0.98
                    if (prof[q][k] < thr) {
                        const float t = 0.48f + k * 0.02f;
                        minCleanT = std::min(minCleanT, t - 0.03f);
                        break;
                    }
                }
            }
            if (validQ == 0) {
                for (int q = 0; q < 4; ++q) {
                    const float thr = 0.50f * std::max(midLuma[q], 1e-4f);
                    for (int k = 10; k < NUM_STEPS; ++k) {
                        if (prof[q][k] < thr) {
                            const float t = 0.48f + k * 0.02f;
                            minCleanT = std::min(minCleanT, t - 0.03f);
                            break;
                        }
                    }
                }
            }
            appliedCropScale = clampf(minCleanT, 0.73f, 0.95f);
            croppedOpticalCircle = true;

            std::vector<float> resampled(static_cast<size_t>(outW) * outH * 3, 0.0f);
            const float invHalfW = 1.0f / std::max(1.0f, outW * 0.5f);
            const float invHalfH = 1.0f / std::max(1.0f, outH * 0.5f);

            #pragma omp parallel for schedule(static)
            for (int oy = 0; oy < outH; ++oy) {
                const float ny = (oy + 0.5f - cy) * invHalfH;
                const float sy = cy + (oy + 0.5f - cy) * appliedCropScale;
                for (int ox = 0; ox < outW; ++ox) {
                    const float nx = (ox + 0.5f - cx) * invHalfW;
                    const float sx = cx + (ox + 0.5f - cx) * appliedCropScale;
                    float r, g, b;
                    sampleLinearRgbBilinear(linRgb, outW, outH, sx, sy, r, g, b);
                    // Gentle capped radial vignette compensation (<= 1.22x so shadows stay clean)
                    const float rNorm = clampf(std::sqrt((nx * nx + ny * ny) * 0.5f), 0.0f, 1.0f);
                    const float r4 = rNorm * rNorm * rNorm * rNorm;
                    const float vigGain = std::min(1.22f, 1.0f + 0.22f * r4);
                    const size_t dst = (static_cast<size_t>(oy) * outW + ox) * 3;
                    resampled[dst]     = r * vigGain;
                    resampled[dst + 1] = g * vigGain;
                    resampled[dst + 2] = b * vigGain;
                }
            }
            linRgb.swap(resampled);
            LOGI("Optical dead-corner guard triggered: cropScale=%.3f ratios=[%.2f,%.2f,%.2f,%.2f]",
                 appliedCropScale, ratio[0], ratio[1], ratio[2], ratio[3]);
        }
    }

    // Stage 5: Khronos PBR Neutral Tone Mapping -> sRGB -> BT.709 YCbCr
    const size_t pixelCount = static_cast<size_t>(outW) * outH;
    std::vector<float> yBuf(pixelCount);
    std::vector<float> cbBuf(pixelCount);
    std::vector<float> crBuf(pixelCount);

    #pragma omp parallel for schedule(static)
    for (int i = 0; i < static_cast<int>(pixelCount); ++i) {
        const size_t idx = static_cast<size_t>(i) * 3;
        float r = linRgb[idx];
        float g = linRgb[idx + 1];
        float b = linRgb[idx + 2];
        if (usePbrNeutral) {
            pbrNeutralToneMap(r, g, b);
        }
        r = linearToSrgb(r);
        g = linearToSrgb(g);
        b = linearToSrgb(b);

        yBuf[i]  =  0.2126f * r + 0.7152f * g + 0.0722f * b;
        cbBuf[i] = -0.114572f * r - 0.385428f * g + 0.500000f * b;
        crBuf[i] =  0.500000f * r - 0.454153f * g - 0.045847f * b;
    }
    // Release linear RGB working buffer (~70 MB at 2800px) before Stage 6 allocates denoise buffers.
    std::vector<float>().swap(linRgb);

    // Stage 6: NoiseProfile + ISO-Calibrated Separable Cross-Bilateral Denoise + Noise-Cored Micro-Sharpen
    if (denoiseLevel > 0 && outW >= 8 && outH >= 8) {
        float sigmaBase = 0.0f;
        if (noiseProfileArr) {
            const jsize npLen = env->GetArrayLength(noiseProfileArr);
            if (npLen >= 2) {
                float np[8] = {0.0f};
                const jsize readLen = std::min<jsize>(npLen, 8);
                env->GetFloatArrayRegion(noiseProfileArr, 0, readLen, np);
                float sumS = 0.0f, sumO = 0.0f;
                int chCnt = 0;
                for (int i = 0; i + 1 < readLen; i += 2) {
                    if (std::isfinite(np[i]) && np[i] >= 0.0f && std::isfinite(np[i + 1]) && np[i + 1] >= 0.0f) {
                        sumS += np[i];
                        sumO += np[i + 1];
                        ++chCnt;
                    }
                }
                if (chCnt > 0 && (sumS > 1e-8f || sumO > 1e-8f)) {
                    const float avgS = sumS / static_cast<float>(chCnt);
                    const float avgO = sumO / static_cast<float>(chCnt);
                    const float binDiv = useDistortionWarp ? 1.5f : std::max(1.0f, static_cast<float>(rawStep * rawStep));
                    const float linVar = (avgS * 0.18f + avgO) * (safeExp * safeExp) / binDiv;
                    sigmaBase = 2.2f * std::sqrt(std::max(0.0f, linVar));
                }
            }
        }
        if (sigmaBase <= 1e-4f) {
            const float effIso = static_cast<float>(std::max(100, iso));
            sigmaBase = 0.004f + 0.016f * std::sqrt(effIso / 800.0f);
            if (!useDistortionWarp && rawStep > 1) {
                sigmaBase /= std::sqrt(static_cast<float>(rawStep));
            }
        }
        sigmaBase = clampf(sigmaBase, 0.004f, 0.065f);

        const float strength = (denoiseLevel == 1) ? 0.65f : 1.0f;
        const int chromaR = (denoiseLevel == 1) ? 3 : 4;
        const int lumaR = (denoiseLevel == 1) ? 1 : 2;
        const float sigmaC = sigmaBase * strength * 2.8f;
        const float inv2SigmaC2 = 1.0f / (2.0f * sigmaC * sigmaC + 1e-8f);
        constexpr float sigmaEdgeY = 0.065f;
        constexpr float inv2SigmaEdgeY2 = 1.0f / (2.0f * sigmaEdgeY * sigmaEdgeY);

        // 6a. Chroma (Cb, Cr) 2-pass separable cross-bilateral guided by Y
        std::vector<float> cbTmp(pixelCount), crTmp(pixelCount);
        const float chromaSpatialDenom = 2.0f * (chromaR * 0.65f) * (chromaR * 0.65f) + 1e-6f;
        float cSpat[5];
        for (int k = 0; k <= chromaR; ++k) {
            cSpat[k] = std::exp(-(static_cast<float>(k * k)) / chromaSpatialDenom);
        }

        // Horizontal chroma pass
        #pragma omp parallel for schedule(static)
        for (int y = 0; y < outH; ++y) {
            const size_t row = static_cast<size_t>(y) * outW;
            for (int x = 0; x < outW; ++x) {
                const float y0 = yBuf[row + x];
                const float cb0 = cbBuf[row + x];
                const float cr0 = crBuf[row + x];
                float wSum = 1.0f, cbSum = cb0, crSum = cr0;
                for (int dx = -chromaR; dx <= chromaR; ++dx) {
                    if (dx == 0) continue;
                    const int nx = std::max(0, std::min(outW - 1, x + dx));
                    const float dy = yBuf[row + nx] - y0;
                    const float dcb = cbBuf[row + nx] - cb0;
                    const float dcr = crBuf[row + nx] - cr0;
                    const float w = cSpat[std::abs(dx)] *
                                    std::exp(-(dy * dy) * inv2SigmaEdgeY2 - (dcb * dcb + dcr * dcr) * inv2SigmaC2);
                    wSum += w;
                    cbSum += w * cbBuf[row + nx];
                    crSum += w * crBuf[row + nx];
                }
                cbTmp[row + x] = cbSum / wSum;
                crTmp[row + x] = crSum / wSum;
            }
        }
        // Vertical chroma pass
        #pragma omp parallel for schedule(static)
        for (int y = 0; y < outH; ++y) {
            const size_t row = static_cast<size_t>(y) * outW;
            for (int x = 0; x < outW; ++x) {
                const float y0 = yBuf[row + x];
                const float cb0 = cbTmp[row + x];
                const float cr0 = crTmp[row + x];
                float wSum = 1.0f, cbSum = cb0, crSum = cr0;
                for (int dy = -chromaR; dy <= chromaR; ++dy) {
                    if (dy == 0) continue;
                    const int ny = std::max(0, std::min(outH - 1, y + dy));
                    const size_t idx = static_cast<size_t>(ny) * outW + x;
                    const float dY = yBuf[idx] - y0;
                    const float dcb = cbTmp[idx] - cb0;
                    const float dcr = crTmp[idx] - cr0;
                    const float w = cSpat[std::abs(dy)] *
                                    std::exp(-(dY * dY) * inv2SigmaEdgeY2 - (dcb * dcb + dcr * dcr) * inv2SigmaC2);
                    wSum += w;
                    cbSum += w * cbTmp[idx];
                    crSum += w * crTmp[idx];
                }
                cbBuf[row + x] = cbSum / wSum;
                crBuf[row + x] = crSum / wSum;
            }
        }

        // 6b. Luma (Y) 2-pass separable shadow-adaptive bilateral filter
        std::vector<float> yTmp(pixelCount), yOut(pixelCount);
        const float lumaSpatialDenom = 2.0f * (lumaR * 0.75f) * (lumaR * 0.75f) + 1e-6f;
        float ySpat[3];
        for (int k = 0; k <= lumaR; ++k) {
            ySpat[k] = std::exp(-(static_cast<float>(k * k)) / lumaSpatialDenom);
        }

        #pragma omp parallel for schedule(static)
        for (int y = 0; y < outH; ++y) {
            const size_t row = static_cast<size_t>(y) * outW;
            for (int x = 0; x < outW; ++x) {
                const float y0 = yBuf[row + x];
                const float sigY = sigmaBase * strength * (0.75f + 0.85f * (1.0f - y0));
                const float inv2SigY2 = 1.0f / (2.0f * sigY * sigY + 1e-8f);
                float wSum = 1.0f, ySum = y0;
                for (int dx = -lumaR; dx <= lumaR; ++dx) {
                    if (dx == 0) continue;
                    const int nx = std::max(0, std::min(outW - 1, x + dx));
                    const float nv = yBuf[row + nx];
                    const float d = nv - y0;
                    const float w = ySpat[std::abs(dx)] * std::exp(-(d * d) * inv2SigY2);
                    wSum += w;
                    ySum += w * nv;
                }
                yTmp[row + x] = ySum / wSum;
            }
        }
        #pragma omp parallel for schedule(static)
        for (int y = 0; y < outH; ++y) {
            const size_t row = static_cast<size_t>(y) * outW;
            for (int x = 0; x < outW; ++x) {
                const float y0 = yTmp[row + x];
                const float sigY = sigmaBase * strength * (0.75f + 0.85f * (1.0f - y0));
                const float inv2SigY2 = 1.0f / (2.0f * sigY * sigY + 1e-8f);
                float wSum = 1.0f, ySum = y0;
                for (int dy = -lumaR; dy <= lumaR; ++dy) {
                    if (dy == 0) continue;
                    const int ny = std::max(0, std::min(outH - 1, y + dy));
                    const float nv = yTmp[static_cast<size_t>(ny) * outW + x];
                    const float d = nv - y0;
                    const float w = ySpat[std::abs(dy)] * std::exp(-(d * d) * inv2SigY2);
                    wSum += w;
                    ySum += w * nv;
                }
                yOut[row + x] = ySum / wSum;
            }
        }

        // 6c. Noise-cored 3x3 unsharp micro-sharpen (crisp edges, zero noise boost)
        const float thresh = sigmaBase * 1.6f;
        yBuf = yOut;
        #pragma omp parallel for schedule(static)
        for (int y = 1; y < outH - 1; ++y) {
            const size_t row = static_cast<size_t>(y) * outW;
            for (int x = 1; x < outW - 1; ++x) {
                const float c = yOut[row + x];
                const float blur = (
                    yOut[row - outW + x - 1] + yOut[row - outW + x] * 2.0f + yOut[row - outW + x + 1] +
                    yOut[row + x - 1] * 2.0f + c * 4.0f + yOut[row + x + 1] * 2.0f +
                    yOut[row + outW + x - 1] + yOut[row + outW + x] * 2.0f + yOut[row + outW + x + 1]
                ) * (1.0f / 16.0f);
                const float d = c - blur;
                const float ad = std::fabs(d);
                if (ad > thresh) {
                    const float corr = (d > 0.0f ? 1.0f : -1.0f) * (ad - thresh) * 0.22f;
                    yBuf[row + x] = clampf(c + corr, 0.0f, 1.0f);
                }
            }
        }
        LOGI("Denoise level=%d iso=%d sigmaBase=%.4f dewarp=%d circleCrop=%d(%.2f) out=%dx%d",
             denoiseLevel, iso, sigmaBase, useDistortionWarp ? 1 : 0,
             croppedOpticalCircle ? 1 : 0, appliedCropScale, outW, outH);
    }

    // Pack BT.709 YCbCr -> ARGB_8888
    std::vector<jint> argb(pixelCount);
    #pragma omp parallel for schedule(static)
    for (int i = 0; i < static_cast<int>(pixelCount); ++i) {
        const float y = yBuf[i];
        const float cb = cbBuf[i];
        const float cr = crBuf[i];
        const int r = static_cast<int>(clampf(y + 1.5748f * cr, 0.0f, 1.0f) * 255.0f + 0.5f);
        const int g = static_cast<int>(clampf(y - 0.187324f * cb - 0.468124f * cr, 0.0f, 1.0f) * 255.0f + 0.5f);
        const int b = static_cast<int>(clampf(y + 1.8556f * cb, 0.0f, 1.0f) * 255.0f + 0.5f);
        argb[i] = static_cast<jint>((0xFFu << 24) | (static_cast<uint32_t>(r) << 16) |
                                    (static_cast<uint32_t>(g) << 8) | static_cast<uint32_t>(b));
    }

    jint outDims[2] = {outW, outH};
    env->SetIntArrayRegion(outDimsArr, 0, 2, outDims);

    jintArray result = env->NewIntArray(static_cast<jsize>(pixelCount));
    if (!result) return nullptr;
    env->SetIntArrayRegion(result, 0, static_cast<jsize>(pixelCount), argb.data());
    return result;
}
