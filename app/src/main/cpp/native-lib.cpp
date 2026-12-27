/**
 * native-lib.cpp
 *
 * Clean-room Apache-2.0 JNI interface using Adobe DNG SDK (standard DNG),
 * libjpeg-turbo, and libultrahdr. Zero LibRaw / GPL / MGC dependencies.
 */
#include <algorithm>
#include <android/bitmap.h>
#include <GLES3/gl31.h>
#include <array>
#include <arm_neon.h>
#include <cmath>
#include <chrono>
#include <cstdlib>
#include <cstring>
#include <exception>
#include <jni.h>
#include <limits>
#include <omp.h>
#include <string>
#include <turbojpeg.h>
#include <vector>

#include "common.h"
#include "dng_bottlenecks.h"
#include "dng_camera_profile.h"
#include "dng_color_spec.h"
#include "dng_exif.h"
#include "dng_file_stream.h"
#include "dng_host.h"
#include "dng_image.h"
#include "dng_info.h"
#include "dng_linearization_info.h"
#include "dng_lossless_jpeg.h"
#include "dng_memory.h"
#include "dng_memory_stream.h"
#include "dng_mosaic_info.h"
#include "dng_negative.h"
#include "dng_pixel_buffer.h"
#include "dng_sdk_limits.h"
#include "dng_tag_codes.h"
#include "dng_tag_types.h"
#include "dng_tag_values.h"
#include "math_utils.h"

#ifndef LOG_TAG
#define LOG_TAG "kamera-native"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)
#endif

namespace {

struct Matrix3x3 {
  float m[9];

  Matrix3x3() {
    for (int i = 0; i < 9; i++) m[i] = 0.0f;
  }

  static Matrix3x3 identity() {
    Matrix3x3 res;
    res.m[0] = res.m[4] = res.m[8] = 1.0f;
    return res;
  }

  Matrix3x3 multiply(const Matrix3x3 &other) const {
    Matrix3x3 res;
    for (int i = 0; i < 3; i++) {
      for (int j = 0; j < 3; j++) {
        res.m[i * 3 + j] = m[i * 3 + 0] * other.m[0 * 3 + j] +
                           m[i * 3 + 1] * other.m[1 * 3 + j] +
                           m[i * 3 + 2] * other.m[2 * 3 + j];
      }
    }
    return res;
  }

  Matrix3x3 invert() const {
    float det = m[0] * (m[4] * m[8] - m[5] * m[7]) -
                m[1] * (m[3] * m[8] - m[5] * m[6]) +
                m[2] * (m[3] * m[7] - m[4] * m[6]);
    if (std::abs(det) < 1e-12f) return identity();
    float invDet = 1.0f / det;
    Matrix3x3 res;
    res.m[0] = (m[4] * m[8] - m[5] * m[7]) * invDet;
    res.m[1] = (m[2] * m[7] - m[1] * m[8]) * invDet;
    res.m[2] = (m[1] * m[5] - m[2] * m[4]) * invDet;
    res.m[3] = (m[5] * m[6] - m[3] * m[8]) * invDet;
    res.m[4] = (m[0] * m[8] - m[2] * m[6]) * invDet;
    res.m[5] = (m[2] * m[3] - m[0] * m[5]) * invDet;
    res.m[6] = (m[3] * m[7] - m[4] * m[6]) * invDet;
    res.m[7] = (m[1] * m[6] - m[0] * m[7]) * invDet;
    res.m[8] = (m[0] * m[4] - m[1] * m[3]) * invDet;
    return res;
  }
};

static Matrix3x3 dngMatrixToMatrix3x3(const dng_matrix &dm) {
  if (dm.Rows() != 3 || dm.Cols() != 3) return Matrix3x3::identity();
  Matrix3x3 out;
  for (int r = 0; r < 3; ++r) {
    for (int c = 0; c < 3; ++c) {
      out.m[r * 3 + c] = static_cast<float>(dm[r][c]);
    }
  }
  return out;
}

static bool hasValid3x3(const dng_matrix &dm) {
  if (dm.Rows() != 3 || dm.Cols() != 3) return false;
  double sum = 0.0;
  for (int r = 0; r < 3; ++r) {
    for (int c = 0; c < 3; ++c) {
      if (!std::isfinite(dm[r][c])) return false;
      sum += std::abs(dm[r][c]);
    }
  }
  return sum > 1e-4;
}

static Matrix3x3 computeXYZD50ToGamut(float xr, float yr, float xg, float yg,
                                      float xb, float yb, float xw, float yw) {
  Matrix3x3 mS;
  mS.m[0] = xr / yr;
  mS.m[1] = xg / yg;
  mS.m[2] = xb / yb;
  mS.m[3] = 1.0f;
  mS.m[4] = 1.0f;
  mS.m[5] = 1.0f;
  mS.m[6] = (1.0f - xr - yr) / yr;
  mS.m[7] = (1.0f - xg - yg) / yg;
  mS.m[8] = (1.0f - xb - yb) / yb;

  Matrix3x3 invS = mS.invert();
  float Xw = xw / yw, Yw = 1.0f, Zw = (1.0f - xw - yw) / yw;
  float sR = invS.m[0] * Xw + invS.m[1] * Yw + invS.m[2] * Zw;
  float sG = invS.m[3] * Xw + invS.m[4] * Yw + invS.m[5] * Zw;
  float sB = invS.m[6] * Xw + invS.m[7] * Yw + invS.m[8] * Zw;

  Matrix3x3 gamutToXYZNative;
  gamutToXYZNative.m[0] = mS.m[0] * sR;
  gamutToXYZNative.m[1] = mS.m[1] * sG;
  gamutToXYZNative.m[2] = mS.m[2] * sB;
  gamutToXYZNative.m[3] = mS.m[3] * sR;
  gamutToXYZNative.m[4] = mS.m[4] * sG;
  gamutToXYZNative.m[5] = mS.m[5] * sB;
  gamutToXYZNative.m[6] = mS.m[6] * sR;
  gamutToXYZNative.m[7] = mS.m[7] * sG;
  gamutToXYZNative.m[8] = mS.m[8] * sB;

  const float BRADFORD_D65_TO_D50[9] = {
      1.0478112f,  0.0228866f, -0.0501270f,
      0.0295424f,  0.9904844f, -0.0170491f,
      -0.0092345f, 0.0150436f,  0.7521316f};
  Matrix3x3 bMat;
  for (int i = 0; i < 9; i++) bMat.m[i] = BRADFORD_D65_TO_D50[i];

  const bool isD50WhitePoint =
      std::abs(xw - 0.3457f) < 0.002f && std::abs(yw - 0.3585f) < 0.002f;
  Matrix3x3 gamutToXYZD50 =
      isD50WhitePoint ? gamutToXYZNative : bMat.multiply(gamutToXYZNative);
  return gamutToXYZD50.invert();
}

static jfloatArray matrixToJava(JNIEnv *env, const Matrix3x3 &matrix) {
  jfloatArray result = env->NewFloatArray(9);
  if (result) env->SetFloatArrayRegion(result, 0, 9, matrix.m);
  return result;
}

static jobject createRawCameraCalibration(
    JNIEnv *env, bool hasColor1, const Matrix3x3 &colorMatrix1,
    bool hasColor2, const Matrix3x3 &colorMatrix2, int illuminant1,
    int illuminant2, bool hasAnalogBalance,
    const std::array<float, 3> &analogBalance, bool hasCalibration1,
    const Matrix3x3 &cameraCalibration1, bool hasCalibration2,
    const Matrix3x3 &cameraCalibration2, bool hasForward1,
    const Matrix3x3 &forwardMatrix1, bool hasForward2,
    const Matrix3x3 &forwardMatrix2) {
  if (!hasColor1 && !hasColor2 && !hasForward1 && !hasForward2) {
    return nullptr;
  }

  jclass calibrationClass =
      env->FindClass("com/hinnka/mycamera/raw/RawCameraCalibration");
  if (!calibrationClass) return nullptr;
  jmethodID constructor = env->GetMethodID(
      calibrationClass, "<init>", "([F[FII[F[F[F[F[F)V");
  if (!constructor) {
    env->DeleteLocalRef(calibrationClass);
    return nullptr;
  }

  jfloatArray color1 = hasColor1 ? matrixToJava(env, colorMatrix1) : nullptr;
  jfloatArray color2 = hasColor2 ? matrixToJava(env, colorMatrix2) : nullptr;
  jfloatArray forward1 = hasForward1 ? matrixToJava(env, forwardMatrix1) : nullptr;
  jfloatArray forward2 = hasForward2 ? matrixToJava(env, forwardMatrix2) : nullptr;
  jfloatArray analog = nullptr;
  if (hasAnalogBalance) {
    analog = env->NewFloatArray(3);
    if (analog) env->SetFloatArrayRegion(analog, 0, 3, analogBalance.data());
  }
  jfloatArray calibration1 =
      hasCalibration1 ? matrixToJava(env, cameraCalibration1) : nullptr;
  jfloatArray calibration2 =
      hasCalibration2 ? matrixToJava(env, cameraCalibration2) : nullptr;

  jobject result = env->NewObject(
      calibrationClass, constructor, color1, color2, illuminant1, illuminant2,
      analog, calibration1, calibration2, forward1, forward2);

  if (color1) env->DeleteLocalRef(color1);
  if (color2) env->DeleteLocalRef(color2);
  if (forward1) env->DeleteLocalRef(forward1);
  if (forward2) env->DeleteLocalRef(forward2);
  if (analog) env->DeleteLocalRef(analog);
  if (calibration1) env->DeleteLocalRef(calibration1);
  if (calibration2) env->DeleteLocalRef(calibration2);
  env->DeleteLocalRef(calibrationClass);
  return result;
}

static int tiffOrientationToRotationDegrees(uint32 tiffOrient) {
  switch (tiffOrient) {
    case 6: return 90;
    case 3: return 180;
    case 8: return 270;
    default: return 0;
  }
}

static int mapDngCfaPattern(const dng_mosaic_info *mosaic) {
  if (!mosaic || !mosaic->IsColorFilterArray()) return 0;
  const uint8 c00 = mosaic->fCFAPattern[0][0];
  const uint8 c01 = mosaic->fCFAPattern[0][1];
  const uint8 c10 = mosaic->fCFAPattern[1][0];
  const uint8 c11 = mosaic->fCFAPattern[1][1];
  // DNG CFA color codes: 0=Red, 1=Green, 2=Blue
  if (c00 == 0 && c01 == 1 && c10 == 1 && c11 == 2) return 0; // RGGB
  if (c00 == 1 && c01 == 0 && c10 == 2 && c11 == 1) return 1; // GRBG
  if (c00 == 1 && c01 == 2 && c10 == 0 && c11 == 1) return 2; // GBRG
  if (c00 == 2 && c01 == 1 && c10 == 1 && c11 == 0) return 3; // BGGR
  return 0;
}

} // namespace

extern "C" {

JNIEXPORT jboolean JNICALL
Java_com_hinnka_mycamera_utils_YuvProcessor_processToFile(
    JNIEnv *env, jobject /* this */, jobject yBuffer, jobject uBuffer,
    jobject vBuffer, jint width, jint height, jint yRowStride, jint uvRowStride,
    jint uvPixelStride, jint rotation, jint format, jstring outputPath) {
  const char *path = env->GetStringUTFChars(outputPath, nullptr);

  auto *yData = static_cast<uint8_t *>(env->GetDirectBufferAddress(yBuffer));
  auto *uData = static_cast<uint8_t *>(env->GetDirectBufferAddress(uBuffer));
  auto *vData = static_cast<uint8_t *>(env->GetDirectBufferAddress(vBuffer));

  if (yData == nullptr || uData == nullptr || vData == nullptr) {
    LOGE("Failed to get buffer addresses");
    env->ReleaseStringUTFChars(outputPath, path);
    return JNI_FALSE;
  }

  bool isP010 = (format == 0x36);
  int rotatedWidth = (rotation == 90 || rotation == 270) ? height : width;
  int rotatedHeight = (rotation == 90 || rotation == 270) ? width : height;

  std::vector<uint8_t> yDest(rotatedWidth * rotatedHeight);
  std::vector<uint8_t> uDest((rotatedWidth / 2) * (rotatedHeight / 2));
  std::vector<uint8_t> vDest((rotatedWidth / 2) * (rotatedHeight / 2));

#pragma omp parallel for num_threads(4)
  for (int y = 0; y < rotatedHeight; y++) {
    for (int x = 0; x < rotatedWidth; x++) {
      int sx, sy;
      if (rotation == 90) {
        sx = y;
        sy = height - 1 - x;
      } else if (rotation == 180) {
        sx = width - 1 - x;
        sy = height - 1 - y;
      } else if (rotation == 270) {
        sx = width - 1 - y;
        sy = x;
      } else {
        sx = x;
        sy = y;
      }
      if (isP010) {
        yDest[y * rotatedWidth + x] =
            readValue<uint16_t>(yData + sy * yRowStride + sx * 2, false) >> 8;
      } else {
        yDest[y * rotatedWidth + x] = yData[sy * yRowStride + sx];
      }
    }
  }

#pragma omp parallel for num_threads(4)
  for (int y = 0; y < rotatedHeight / 2; y++) {
    for (int x = 0; x < rotatedWidth / 2; x++) {
      int rx = x * 2;
      int ry = y * 2;
      int sx, sy;
      if (rotation == 90) {
        sx = ry;
        sy = height - 1 - rx;
      } else if (rotation == 180) {
        sx = width - 1 - rx;
        sy = height - 1 - ry;
      } else if (rotation == 270) {
        sx = width - 1 - ry;
        sy = rx;
      } else {
        sx = rx;
        sy = ry;
      }
      int uv_sx = sx / 2;
      int uv_sy = sy / 2;
      if (isP010) {
        uDest[y * (rotatedWidth / 2) + x] =
            readValue<uint16_t>(
                uData + uv_sy * uvRowStride + uv_sx * uvPixelStride, false) >> 8;
        vDest[y * (rotatedWidth / 2) + x] =
            readValue<uint16_t>(
                vData + uv_sy * uvRowStride + uv_sx * uvPixelStride, false) >> 8;
      } else {
        uDest[y * (rotatedWidth / 2) + x] =
            uData[uv_sy * uvRowStride + uv_sx * uvPixelStride];
        vDest[y * (rotatedWidth / 2) + x] =
            vData[uv_sy * uvRowStride + uv_sx * uvPixelStride];
      }
    }
  }

  tjhandle tjInstance = tj3Init(TJINIT_COMPRESS);
  if (!tjInstance) {
    LOGE("Failed to init turbojpeg: %s", tj3GetErrorStr(nullptr));
    env->ReleaseStringUTFChars(outputPath, path);
    return JNI_FALSE;
  }

  tj3Set(tjInstance, TJPARAM_QUALITY, 90);
  tj3Set(tjInstance, TJPARAM_SUBSAMP, TJSAMP_420);

  const unsigned char *srcPlanes[3] = {yDest.data(), uDest.data(), vDest.data()};
  int strides[3] = {rotatedWidth, rotatedWidth / 2, rotatedWidth / 2};

  unsigned char *jpegBuf = nullptr;
  size_t jpegSize = 0;

  if (tj3CompressFromYUVPlanes8(tjInstance, srcPlanes, rotatedWidth, strides,
                                rotatedHeight, &jpegBuf, &jpegSize) < 0) {
    LOGE("Failed to compress turbojpeg: %s", tj3GetErrorStr(tjInstance));
    tj3Destroy(tjInstance);
    env->ReleaseStringUTFChars(outputPath, path);
    return JNI_FALSE;
  }

  FILE *file = fopen(path, "wb");
  if (!file) {
    LOGE("Failed to open file for writing: %s", path);
    tj3Free(jpegBuf);
    tj3Destroy(tjInstance);
    env->ReleaseStringUTFChars(outputPath, path);
    return JNI_FALSE;
  }
  fwrite(jpegBuf, 1, jpegSize, file);
  fclose(file);

  tj3Free(jpegBuf);
  tj3Destroy(tjInstance);
  env->ReleaseStringUTFChars(outputPath, path);
  return JNI_TRUE;
}

JNIEXPORT void JNICALL
Java_com_hinnka_mycamera_utils_YuvProcessor_processToBitmap(
    JNIEnv *env, jobject /* this */, jobject yBuffer, jobject uBuffer,
    jobject vBuffer, jint width, jint height, jint yRowStride, jint uvRowStride,
    jint uvPixelStride, jint rotation, jint targetWR, jint targetHR,
    jint format, jobject outBitmap8) {
  void *bitmapPixels;
  if (AndroidBitmap_lockPixels(env, outBitmap8, &bitmapPixels) < 0) {
    LOGE("Failed to lock bitmap pixels");
    return;
  }
  auto *ptr8 = static_cast<uint32_t *>(bitmapPixels);

  AndroidBitmapInfo info;
  AndroidBitmap_getInfo(env, outBitmap8, &info);

  auto *yData = static_cast<uint8_t *>(env->GetDirectBufferAddress(yBuffer));
  auto *uData = static_cast<uint8_t *>(env->GetDirectBufferAddress(uBuffer));
  auto *vData = static_cast<uint8_t *>(env->GetDirectBufferAddress(vBuffer));

  if (yData == nullptr || uData == nullptr || vData == nullptr) {
    LOGE("Failed to get buffer addresses");
    AndroidBitmap_unlockPixels(env, outBitmap8);
    return;
  }

  bool isP010 = (format == 0x36);
  int rotatedWidth = (rotation == 90 || rotation == 270) ? height : width;
  int rotatedHeight = (rotation == 90 || rotation == 270) ? width : height;

  bool currentIsLandscape = (rotatedWidth >= rotatedHeight);
  int tw, th;
  if (currentIsLandscape) {
    tw = (targetWR >= targetHR) ? targetWR : targetHR;
    th = (targetWR >= targetHR) ? targetHR : targetWR;
  } else {
    tw = (targetWR >= targetHR) ? targetHR : targetWR;
    th = (targetWR >= targetHR) ? targetWR : targetHR;
  }

  int finalWidth, finalHeight;
  if ((long long)rotatedWidth * th > (long long)tw * rotatedHeight) {
    finalHeight = (rotatedHeight / 2) * 2;
    finalWidth = (int)(((long long)finalHeight * tw / th) / 2) * 2;
  } else {
    finalWidth = (rotatedWidth / 2) * 2;
    finalHeight = (int)(((long long)finalWidth * th / tw) / 2) * 2;
  }

  finalWidth = std::min(finalWidth, (int)info.width);
  finalHeight = std::min(finalHeight, (int)info.height);

  int cropX = ((rotatedWidth - finalWidth) / 4) * 2;
  int cropY = ((rotatedHeight - finalHeight) / 4) * 2;
  int stride = info.stride / 4;

#pragma omp parallel for num_threads(4)
  for (int y = 0; y < finalHeight; y++) {
    for (int x = 0; x < finalWidth; x++) {
      int rx = x + cropX;
      int ry = y + cropY;
      int sx, sy;
      if (rotation == 90) {
        sx = ry;
        sy = height - 1 - rx;
      } else if (rotation == 180) {
        sx = width - 1 - rx;
        sy = height - 1 - ry;
      } else if (rotation == 270) {
        sx = width - 1 - ry;
        sy = rx;
      } else {
        sx = rx;
        sy = ry;
      }

      float Y_val, U_val, V_val;
      if (isP010) {
        Y_val = (float)readValue<uint16_t>(yData + sy * yRowStride + sx * 2, false) / 65535.0f;
        int uv_sx = sx / 2;
        int uv_sy = sy / 2;
        U_val = (static_cast<float>(readValue<uint16_t>(
                     uData + uv_sy * uvRowStride + uv_sx * uvPixelStride, false)) -
                 32768.0f) / 65535.0f;
        V_val = (static_cast<float>(readValue<uint16_t>(
                     vData + uv_sy * uvRowStride + uv_sx * uvPixelStride, false)) -
                 32768.0f) / 65535.0f;
      } else {
        Y_val = (float)yData[sy * yRowStride + sx] / 255.0f;
        int uv_sx = sx / 2;
        int uv_sy = sy / 2;
        U_val = (static_cast<float>(uData[uv_sy * uvRowStride + uv_sx * uvPixelStride]) - 128.0f) / 255.0f;
        V_val = (static_cast<float>(vData[uv_sy * uvRowStride + uv_sx * uvPixelStride]) - 128.0f) / 255.0f;
      }

      float R, G, B;
      if (isP010) {
        R = Y_val + 1.4746f * V_val;
        G = Y_val - 0.16455f * U_val - 0.57135f * V_val;
        B = Y_val + 1.8814f * U_val;
      } else {
        R = Y_val + 1.402f * V_val;
        G = Y_val - 0.344136f * U_val - 0.714136f * V_val;
        B = Y_val + 1.772f * U_val;
      }

      uint32_t r8 = static_cast<uint32_t>(std::max(0.0f, std::min(1.0f, R)) * 255.0f);
      uint32_t g8 = static_cast<uint32_t>(std::max(0.0f, std::min(1.0f, G)) * 255.0f);
      uint32_t b8 = static_cast<uint32_t>(std::max(0.0f, std::min(1.0f, B)) * 255.0f);
      ptr8[y * stride + x] = (255u << 24) | (b8 << 16) | (g8 << 8) | r8;
    }
  }

  AndroidBitmap_unlockPixels(env, outBitmap8);
}

/**
 * Standard DNG reader backed exclusively by Adobe DNG SDK (Stage 1 + Stage 2
 * linearization, active-area crop, black/white normalization, OpcodeList2 GainMap,
 * and DNG ColorSpec matrices). Replaces LibRaw with zero Copyleft obligations.
 */
JNIEXPORT jobject JNICALL
Java_com_hinnka_mycamera_raw_RawDemosaicProcessor_processDngNative(
    JNIEnv *env, jobject /* this */, jstring filePath, jfloat xr, jfloat yr,
    jfloat xg, jfloat yg, jfloat xb, jfloat yb, jfloat xw, jfloat yw,
    jboolean /* embeddedCalibrationOnly */, jint /* colorCalibrationMode */) {
  const char *path = env->GetStringUTFChars(filePath, nullptr);
  if (path == nullptr) {
    LOGE("processDngNative: null file path");
    return nullptr;
  }

  try {
    dng_host host;
    dng_file_stream stream(path);
    dng_info info;
    info.Parse(host, stream);
    info.PostParse(host);

    if (!info.IsValidDNG()) {
      LOGE("processDngNative: not a valid standard DNG file: %s", path);
      env->ReleaseStringUTFChars(filePath, path);
      return nullptr;
    }

    AutoPtr<dng_negative> negative(host.Make_dng_negative());
    negative->Parse(host, stream, info);
    negative->PostParse(host, stream, info);
    negative->ReadStage1Image(host, stream, info);
    negative->ReadOpcodeLists(host, stream, info);
    negative->SynchronizeMetadata();
    negative->BuildStage2Image(host);

    // Run full Adobe DNG SDK Stage 3 pipeline: applies OpcodeList2 (GainMap Lens Shading Correction),
    // Adobe high-quality Bayer demosaicing, and OpcodeList3 (WarpRectilinear / FixVignetteRadial).
    bool builtStage3 = false;
    try {
      negative->BuildStage3Image(host);
      builtStage3 = (negative->Stage3Image() != nullptr);
    } catch (const dng_exception &stage3Ex) {
      LOGE("processDngNative: BuildStage3Image failed (code=%d), falling back to Stage2",
           static_cast<int>(stage3Ex.ErrorCode()));
    }

    const dng_image *image = builtStage3 ? negative->Stage3Image() : negative->Stage2Image();
    if (!image) {
      image = negative->Stage1Image();
    }
    if (!image) {
      LOGE("processDngNative: failed to decode DNG image: %s", path);
      env->ReleaseStringUTFChars(filePath, path);
      return nullptr;
    }

    const dng_rect bounds = image->Bounds();
    const int width = static_cast<int>(bounds.W());
    const int height = static_cast<int>(bounds.H());
    const int samplesPerPixel = (image->Planes() >= 3) ? 3 : 1;
    const int rowStride = width * samplesPerPixel * static_cast<int>(sizeof(uint16_t));
    const size_t totalBytes = static_cast<size_t>(rowStride) * static_cast<size_t>(height);

    void *rawPtr = malloc(totalBytes);
    if (!rawPtr) {
      LOGE("processDngNative: failed to allocate %zu bytes", totalBytes);
      env->ReleaseStringUTFChars(filePath, path);
      return nullptr;
    }

    const size_t sampleCount = static_cast<size_t>(width) * static_cast<size_t>(height) *
                               static_cast<size_t>(samplesPerPixel);
    auto *out16 = static_cast<uint16_t *>(rawPtr);
    if (image->PixelType() == ttFloat) {
      std::vector<float> floatBuf(sampleCount);
      dng_pixel_buffer pixelBuffer(bounds, 0, static_cast<uint32>(samplesPerPixel),
                                   ttFloat, pcInterleaved, floatBuf.data());
      image->Get(pixelBuffer);
      const float blackNorm = builtStage3
                                  ? (static_cast<float>(negative->Stage3BlackLevel()) / 65535.0f)
                                  : 0.0f;
      const float invSpan = (1.0f - blackNorm > 1e-5f) ? (65535.0f / (1.0f - blackNorm)) : 65535.0f;
      for (size_t i = 0; i < sampleCount; ++i) {
        const float v = std::max(0.0f, floatBuf[i] - blackNorm) * invSpan;
        out16[i] = static_cast<uint16_t>(std::min(65535.0f, v + 0.5f));
      }
    } else {
      dng_pixel_buffer pixelBuffer(bounds, 0, static_cast<uint32>(samplesPerPixel),
                                   ttShort, pcInterleaved, rawPtr);
      image->Get(pixelBuffer);
      const uint16_t black16 = builtStage3 ? negative->Stage3BlackLevel() : 0;
      if (black16 > 0 && black16 < 65535) {
        const float scale = 65535.0f / static_cast<float>(65535 - black16);
        for (size_t i = 0; i < sampleCount; ++i) {
          const int shifted = static_cast<int>(out16[i]) - static_cast<int>(black16);
          out16[i] = (shifted <= 0)
                         ? 0
                         : static_cast<uint16_t>(std::min(65535.0f, shifted * scale + 0.5f));
        }
      }
    }

    jobject rawDataBuffer = env->NewDirectByteBuffer(rawPtr, static_cast<jlong>(totalBytes));
    if (!rawDataBuffer) {
      free(rawPtr);
      env->ReleaseStringUTFChars(filePath, path);
      return nullptr;
    }

    const dng_camera_profile *profile =
        (negative->ProfileCount() > 0) ? &negative->ProfileByIndex(0) : nullptr;
    dng_color_spec colorSpec(*negative, profile);

    dng_xy_coord whiteXY = D50_xy_coord();
    bool hasAsShotWhiteXy = false;
    float wb[4] = {1.0f, 1.0f, 1.0f, 1.0f};
    if (negative->HasCameraNeutral() && negative->CameraNeutral().Count() >= 3) {
      const dng_vector &neutral = negative->CameraNeutral();
      whiteXY = colorSpec.NeutralToXY(neutral);
      colorSpec.SetWhiteXY(whiteXY);
      const float g = (neutral[1] > 1e-6) ? static_cast<float>(neutral[1]) : 1.0f;
      wb[0] = (neutral[0] > 1e-6) ? (g / static_cast<float>(neutral[0])) : 1.0f;
      wb[1] = 1.0f;
      wb[2] = 1.0f;
      wb[3] = (neutral[2] > 1e-6) ? (g / static_cast<float>(neutral[2])) : 1.0f;
    } else if (negative->HasCameraWhiteXY()) {
      whiteXY = negative->CameraWhiteXY();
      hasAsShotWhiteXy = true;
      colorSpec.SetWhiteXY(whiteXY);
      const dng_vector &cw = colorSpec.CameraWhite();
      if (cw.Count() >= 3 && cw[1] > 1e-6) {
        wb[0] = (cw[0] > 1e-6) ? static_cast<float>(cw[1] / cw[0]) : 1.0f;
        wb[1] = 1.0f;
        wb[2] = 1.0f;
        wb[3] = (cw[2] > 1e-6) ? static_cast<float>(cw[1] / cw[2]) : 1.0f;
      }
    } else {
      colorSpec.SetWhiteXY(whiteXY);
    }

    Matrix3x3 targetTransform = computeXYZD50ToGamut(xr, yr, xg, yg, xb, yb, xw, yw);
    Matrix3x3 camToXyz = dngMatrixToMatrix3x3(colorSpec.CameraToPCS());
    Matrix3x3 finalCCM = targetTransform.multiply(camToXyz);

    const dng_vector &cw = colorSpec.CameraWhite();
    float cameraWhiteVals[3] = {
        (cw.Count() >= 3) ? static_cast<float>(cw[0]) : 1.0f,
        (cw.Count() >= 3) ? static_cast<float>(cw[1]) : 1.0f,
        (cw.Count() >= 3) ? static_cast<float>(cw[2]) : 1.0f,
    };
    float whitePointXyVals[2] = {
        static_cast<float>(colorSpec.WhiteXY().x),
        static_cast<float>(colorSpec.WhiteXY().y),
    };

    bool hasColor1 = profile && hasValid3x3(profile->ColorMatrix1());
    bool hasColor2 = profile && hasValid3x3(profile->ColorMatrix2());
    bool hasForward1 = profile && hasValid3x3(profile->ForwardMatrix1());
    bool hasForward2 = profile && hasValid3x3(profile->ForwardMatrix2());
    Matrix3x3 cm1 = hasColor1 ? dngMatrixToMatrix3x3(profile->ColorMatrix1()) : Matrix3x3::identity();
    Matrix3x3 cm2 = hasColor2 ? dngMatrixToMatrix3x3(profile->ColorMatrix2()) : Matrix3x3::identity();
    Matrix3x3 fm1 = hasForward1 ? dngMatrixToMatrix3x3(profile->ForwardMatrix1()) : Matrix3x3::identity();
    Matrix3x3 fm2 = hasForward2 ? dngMatrixToMatrix3x3(profile->ForwardMatrix2()) : Matrix3x3::identity();
    int illum1 = profile ? static_cast<int>(profile->CalibrationIlluminant1()) : 0;
    int illum2 = profile ? static_cast<int>(profile->CalibrationIlluminant2()) : 0;
    std::array<float, 3> analogBalance = {
        static_cast<float>(negative->AnalogBalance(0)),
        static_cast<float>(negative->AnalogBalance(1)),
        static_cast<float>(negative->AnalogBalance(2)),
    };
    bool hasAnalogBalance =
        std::abs(analogBalance[0] - 1.0f) > 1e-4f ||
        std::abs(analogBalance[1] - 1.0f) > 1e-4f ||
        std::abs(analogBalance[2] - 1.0f) > 1e-4f;
    bool hasCal1 = hasValid3x3(negative->CameraCalibration1());
    bool hasCal2 = hasValid3x3(negative->CameraCalibration2());
    Matrix3x3 cal1 = hasCal1 ? dngMatrixToMatrix3x3(negative->CameraCalibration1()) : Matrix3x3::identity();
    Matrix3x3 cal2 = hasCal2 ? dngMatrixToMatrix3x3(negative->CameraCalibration2()) : Matrix3x3::identity();

    jobject rawCameraCalibration = createRawCameraCalibration(
        env, hasColor1, cm1, hasColor2, cm2, illum1, illum2,
        hasAnalogBalance, analogBalance, hasCal1, cal1, hasCal2, cal2,
        hasForward1, fm1, hasForward2, fm2);

    const dng_exif *exif = negative->GetExif();
    std::string makeStr = (exif && exif->fMake.NotEmpty()) ? exif->fMake.Get() : "";
    std::string modelStr = (exif && exif->fModel.NotEmpty())
                               ? exif->fModel.Get()
                               : (negative->ModelName().NotEmpty() ? negative->ModelName().Get() : "");

    const int cfaPattern = (samplesPerPixel == 1)
                               ? mapDngCfaPattern(negative->GetMosaicInfo())
                               : 0;
    const int rotation = tiffOrientationToRotationDegrees(negative->BaseOrientation().GetTIFF());
    const double stage3Gain = builtStage3 ? negative->Stage3Gain() : 1.0;
    const float stage3GainEv =
        (stage3Gain > 1e-6 && std::isfinite(stage3Gain))
            ? static_cast<float>(std::log2(stage3Gain))
            : 0.0f;
    const float baselineExposure = static_cast<float>(negative->BaselineExposure()) + stage3GainEv;
    const float shadowScale = static_cast<float>(negative->ShadowScale());
    const float exposureBias =
        (exif && exif->fExposureBiasValue.IsValid())
            ? static_cast<float>(exif->fExposureBiasValue.As_real64())
            : 0.0f;
    const int iso = (exif && exif->fISOSpeedRatings[0] > 0)
                        ? static_cast<int>(exif->fISOSpeedRatings[0])
                        : 100;
    const jlong shutterSpeedLong =
        (exif && exif->fExposureTime.IsValid())
            ? static_cast<jlong>(exif->fExposureTime.As_real64() * 1e9)
            : 0L;
    const float aperture =
        (exif && exif->fFNumber.IsValid())
            ? static_cast<float>(exif->fFNumber.As_real64())
            : 0.0f;

    // Stage 2 image is already linearized & black/white normalized to [0, 65535].
    const float blackLevels[4] = {0.0f, 0.0f, 0.0f, 0.0f};
    const float preMul[4] = {wb[0], wb[1], wb[2], wb[3]};
    const float whiteLevel = 65535.0f;

    jfloatArray blackLevelArray = env->NewFloatArray(4);
    env->SetFloatArrayRegion(blackLevelArray, 0, 4, blackLevels);
    jfloatArray preMulArray = env->NewFloatArray(4);
    env->SetFloatArrayRegion(preMulArray, 0, 4, preMul);
    jfloatArray wbArray = env->NewFloatArray(4);
    env->SetFloatArrayRegion(wbArray, 0, 4, wb);
    jfloatArray colorMatrixArray = env->NewFloatArray(9);
    env->SetFloatArrayRegion(colorMatrixArray, 0, 9, finalCCM.m);
    jfloatArray cameraWhiteArray = env->NewFloatArray(3);
    env->SetFloatArrayRegion(cameraWhiteArray, 0, 3, cameraWhiteVals);
    jfloatArray whitePointXyArray = env->NewFloatArray(2);
    env->SetFloatArrayRegion(whitePointXyArray, 0, 2, whitePointXyVals);
    jstring cameraMake = env->NewStringUTF(makeStr.c_str());
    jstring cameraModel = env->NewStringUTF(modelStr.c_str());

    jintArray activeArray = env->NewIntArray(4);
    jint aa[4] = {0, 0, width, height};
    env->SetIntArrayRegion(activeArray, 0, 4, aa);

    jintArray defaultCropArray = nullptr;
    if (negative->DefaultCropSizeH().IsValid() && negative->DefaultCropSizeV().IsValid()) {
      int cl = static_cast<int>(std::lround(negative->DefaultCropOriginH().As_real64()));
      int ct = static_cast<int>(std::lround(negative->DefaultCropOriginV().As_real64()));
      int cwCrop = static_cast<int>(std::lround(negative->DefaultCropSizeH().As_real64()));
      int chCrop = static_cast<int>(std::lround(negative->DefaultCropSizeV().As_real64()));
      if (cwCrop > 0 && chCrop > 0 && cl >= 0 && ct >= 0 &&
          cl + cwCrop <= width && ct + chCrop <= height) {
        defaultCropArray = env->NewIntArray(4);
        jint dc[4] = {cl, ct, cl + cwCrop, ct + chCrop};
        env->SetIntArrayRegion(defaultCropArray, 0, 4, dc);
      }
    }

    jfloatArray noiseProfileArray = nullptr;
    const dng_noise_profile &np = negative->NoiseProfile();
    if (np.IsValid() && np.NumFunctions() > 0) {
      float npVals[8] = {0.0f};
      const uint32 n = std::min<uint32>(np.NumFunctions(), 4);
      for (uint32 i = 0; i < n; ++i) {
        npVals[i * 2] = static_cast<float>(np.NoiseFunction(i).Scale());
        npVals[i * 2 + 1] = static_cast<float>(np.NoiseFunction(i).Offset());
      }
      noiseProfileArray = env->NewFloatArray(8);
      env->SetFloatArrayRegion(noiseProfileArray, 0, 8, npVals);
    }

    jclass dngDataClass = env->FindClass("com/hinnka/mycamera/raw/DngRawData");
    jmethodID constructor = env->GetMethodID(
        dngDataClass, "<init>",
        "(Ljava/nio/ByteBuffer;IIIIF[F[F[F[F[F[FLjava/lang/String;Ljava/lang/String;IIFF[FII[FFIJF[I[I[F[F[ILandroid/graphics/Bitmap;Lcom/hinnka/mycamera/raw/RawCameraCalibration;ZZ)V");

    jobject dngData = env->NewObject(
        dngDataClass, constructor, rawDataBuffer, width, height, rowStride,
        samplesPerPixel, whiteLevel, blackLevelArray, preMulArray, wbArray,
        colorMatrixArray, cameraWhiteArray, whitePointXyArray, cameraMake,
        cameraModel, cfaPattern, rotation, baselineExposure, shadowScale,
        nullptr, 0, 0, nullptr, exposureBias, iso, shutterSpeedLong, aperture,
        activeArray, defaultCropArray, noiseProfileArray, nullptr, nullptr,
        nullptr, rawCameraCalibration, static_cast<jboolean>(hasAsShotWhiteXy),
        JNI_FALSE);

    env->ReleaseStringUTFChars(filePath, path);
    return dngData;
  } catch (const dng_exception &e) {
    LOGE("processDngNative: Adobe DNG SDK error code=%d for %s",
         static_cast<int>(e.ErrorCode()), path);
    env->ReleaseStringUTFChars(filePath, path);
    return nullptr;
  } catch (const std::exception &e) {
    LOGE("processDngNative: exception: %s", e.what());
    env->ReleaseStringUTFChars(filePath, path);
    return nullptr;
  } catch (...) {
    LOGE("processDngNative: unknown exception for %s", path);
    env->ReleaseStringUTFChars(filePath, path);
    return nullptr;
  }
}

JNIEXPORT void JNICALL Java_com_hinnka_mycamera_raw_DngRawData_freeNativeBuffer(
    JNIEnv *env, jobject /* this */, jobject rawDataBuffer) {
  if (rawDataBuffer == nullptr) return;
  void *nativePtr = env->GetDirectBufferAddress(rawDataBuffer);
  if (nativePtr != nullptr) {
    free(nativePtr);
  }
}

JNIEXPORT void JNICALL
Java_com_hinnka_mycamera_ml_AiDenoiser_readTileNative(
    JNIEnv *env, jobject, jobject bitmap, jint x, jint y, jint size,
    jfloatArray outArray) {
  if (size <= 0 || env->GetArrayLength(outArray) != size * size * 3) {
    LOGE("AI denoise readTile: invalid tile buffer");
    return;
  }
  AndroidBitmapInfo info;
  void *pixels = nullptr;
  if (AndroidBitmap_getInfo(env, bitmap, &info) < 0 ||
      info.format != ANDROID_BITMAP_FORMAT_RGBA_8888 ||
      AndroidBitmap_lockPixels(env, bitmap, &pixels) < 0) {
    LOGE("AI denoise readTile: failed to lock RGBA_8888 bitmap");
    return;
  }
  auto *out = static_cast<float *>(env->GetPrimitiveArrayCritical(outArray, nullptr));
  if (out != nullptr) {
    const int width = static_cast<int>(info.width);
    const int height = static_cast<int>(info.height);
    const int stride = static_cast<int>(info.stride / 4);
    const auto *src = static_cast<const uint32_t *>(pixels);
    constexpr float kInv255 = 1.0f / 255.0f;
#pragma omp parallel for num_threads(8)
    for (int ty = 0; ty < size; ++ty) {
      const int sy = std::clamp(y + ty, 0, height - 1);
      const uint32_t *row = src + sy * stride;
      float *o = out + ty * size * 3;
      for (int tx = 0; tx < size; ++tx) {
        const uint32_t pixel = row[std::clamp(x + tx, 0, width - 1)];
        o[tx * 3 + 0] = static_cast<float>(pixel & 0xFF) * kInv255;
        o[tx * 3 + 1] = static_cast<float>((pixel >> 8) & 0xFF) * kInv255;
        o[tx * 3 + 2] = static_cast<float>((pixel >> 16) & 0xFF) * kInv255;
      }
    }
    env->ReleasePrimitiveArrayCritical(outArray, out, 0);
  }
  AndroidBitmap_unlockPixels(env, bitmap);
}

JNIEXPORT void JNICALL
Java_com_hinnka_mycamera_ml_AiDenoiser_writeTileNative(
    JNIEnv *env, jobject, jfloatArray tileArray, jobject dstBitmap, jint x,
    jint y, jint size, jint blendLeftEnd, jint blendTopEnd) {
  if (size <= 0 || env->GetArrayLength(tileArray) != size * size * 3) {
    LOGE("AI denoise writeTile: invalid tile buffer");
    return;
  }
  AndroidBitmapInfo info;
  void *pixels = nullptr;
  if (AndroidBitmap_getInfo(env, dstBitmap, &info) < 0 ||
      info.format != ANDROID_BITMAP_FORMAT_RGBA_8888 ||
      AndroidBitmap_lockPixels(env, dstBitmap, &pixels) < 0) {
    LOGE("AI denoise writeTile: failed to lock destination bitmap");
    return;
  }
  const auto *tile = static_cast<const float *>(env->GetPrimitiveArrayCritical(tileArray, nullptr));
  if (tile != nullptr) {
    const int x1 = std::min(x + size, static_cast<int>(info.width));
    const int y1 = std::min(y + size, static_cast<int>(info.height));
    const int stride = static_cast<int>(info.stride / 4);
    auto *dst = static_cast<uint32_t *>(pixels);
    auto ramp = [](int p, int start, int end) {
      if (p >= end) return 1.0f;
      const float t = (static_cast<float>(p - start) + 0.5f) / static_cast<float>(end - start);
      return t * t * (3.0f - 2.0f * t);
    };
#pragma omp parallel for num_threads(8)
    for (int py = y; py < y1; ++py) {
      const float wy = ramp(py, y, blendTopEnd);
      const float *trow = tile + (py - y) * size * 3;
      uint32_t *drow = dst + py * stride;
      for (int px = x; px < x1; ++px) {
        const float w = wy * ramp(px, x, blendLeftEnd);
        const float *t = trow + (px - x) * 3;
        const uint32_t d = drow[px];
        uint32_t packed = 0xFF000000u;
        for (int c = 0; c < 3; ++c) {
          float v = std::clamp(t[c], 0.0f, 1.0f) * 255.0f;
          if (w < 1.0f) {
            const float prev = static_cast<float>((d >> (8 * c)) & 0xFF);
            v = prev + (v - prev) * w;
          }
          const auto q = static_cast<uint32_t>(std::clamp(v + 0.5f, 0.0f, 255.0f));
          packed |= q << (8 * c);
        }
        drow[px] = packed;
      }
    }
    env->ReleasePrimitiveArrayCritical(tileArray, const_cast<float *>(tile), JNI_ABORT);
  }
  AndroidBitmap_unlockPixels(env, dstBitmap);
}

JNIEXPORT jobject JNICALL
Java_com_hinnka_mycamera_utils_DirectBufferAllocator_allocateNative(
    JNIEnv *env, jobject, jlong capacity) {
  void *ptr = malloc(capacity);
  if (!ptr) {
    LOGE("Failed to allocate %lld bytes", (long long)capacity);
    return nullptr;
  }
  return env->NewDirectByteBuffer(ptr, capacity);
}

JNIEXPORT jboolean JNICALL
Java_com_hinnka_mycamera_utils_DirectBufferPixelPacker_unpackRgba16TileToRgb16(
    JNIEnv *env, jobject, jobject sourceBuffer, jint sourceWidth,
    jint sourceHeight, jobject destinationBuffer, jint destinationWidth,
    jint destinationHeight, jint destinationLeft, jint destinationTop) {
  if (!sourceBuffer || !destinationBuffer || sourceWidth <= 0 ||
      sourceHeight <= 0 || destinationWidth <= 0 || destinationHeight <= 0 ||
      destinationLeft < 0 || destinationTop < 0 ||
      static_cast<int64_t>(destinationLeft) + sourceWidth > destinationWidth ||
      static_cast<int64_t>(destinationTop) + sourceHeight > destinationHeight) {
    return JNI_FALSE;
  }
  auto *source = static_cast<const uint16_t *>(env->GetDirectBufferAddress(sourceBuffer));
  auto *destination = static_cast<uint16_t *>(env->GetDirectBufferAddress(destinationBuffer));
  const int64_t sourceRequiredBytes =
      static_cast<int64_t>(sourceWidth) * sourceHeight * 4 * sizeof(uint16_t);
  const int64_t destinationRequiredBytes =
      static_cast<int64_t>(destinationWidth) * destinationHeight * 3 * sizeof(uint16_t);
  if (!source || !destination ||
      env->GetDirectBufferCapacity(sourceBuffer) < sourceRequiredBytes ||
      env->GetDirectBufferCapacity(destinationBuffer) < destinationRequiredBytes) {
    return JNI_FALSE;
  }
  for (int y = 0; y < sourceHeight; ++y) {
    const uint16_t *sourceRow = source + static_cast<size_t>(y) * sourceWidth * 4;
    uint16_t *destinationRow =
        destination +
        (static_cast<size_t>(destinationTop + y) * destinationWidth + destinationLeft) * 3;
    int x = 0;
    for (; x + 8 <= sourceWidth; x += 8) {
      const uint16x8x4_t rgba = vld4q_u16(sourceRow + x * 4);
      uint16x8x3_t rgb;
      rgb.val[0] = rgba.val[0];
      rgb.val[1] = rgba.val[1];
      rgb.val[2] = rgba.val[2];
      vst3q_u16(destinationRow + x * 3, rgb);
    }
    for (; x < sourceWidth; ++x) {
      destinationRow[x * 3] = sourceRow[x * 4];
      destinationRow[x * 3 + 1] = sourceRow[x * 4 + 1];
      destinationRow[x * 3 + 2] = sourceRow[x * 4 + 2];
    }
  }
  return JNI_TRUE;
}

JNIEXPORT jboolean JNICALL
Java_com_hinnka_mycamera_utils_DirectBufferPixelPacker_packRgba16fToRgb16(
    JNIEnv *env, jobject, jobject sourceBuffer, jint width, jint height,
    jobject destinationBuffer) {
  if (!sourceBuffer || !destinationBuffer || width <= 0 || height <= 0) {
    return JNI_FALSE;
  }
  const auto *source = static_cast<const uint16_t *>(env->GetDirectBufferAddress(sourceBuffer));
  auto *destination = static_cast<uint16_t *>(env->GetDirectBufferAddress(destinationBuffer));
  const int64_t pixelCount = static_cast<int64_t>(width) * height;
  if (!source || !destination ||
      env->GetDirectBufferCapacity(sourceBuffer) < pixelCount * 4 * static_cast<int64_t>(sizeof(uint16_t)) ||
      env->GetDirectBufferCapacity(destinationBuffer) < pixelCount * 3 * static_cast<int64_t>(sizeof(uint16_t))) {
    return JNI_FALSE;
  }
  for (int64_t pixel = 0; pixel < pixelCount; ++pixel) {
    for (int channel = 0; channel < 3; ++channel) {
      _Float16 half = {};
      const uint16_t bits = source[pixel * 4 + channel];
      static_assert(sizeof(half) == sizeof(bits));
      std::memcpy(&half, &bits, sizeof(bits));
      const float normalized = std::clamp(static_cast<float>(half), 0.0f, 1.0f);
      destination[pixel * 3 + channel] = static_cast<uint16_t>(std::lround(normalized * 65535.0f));
    }
  }
  return JNI_TRUE;
}

JNIEXPORT jboolean JNICALL
Java_com_hinnka_mycamera_processor_GlesPixelBufferTransfer_uploadRgba16fPboToTexture(
    JNIEnv *, jobject, jint pixelBufferObject, jint textureId, jint width, jint height) {
  if (pixelBufferObject <= 0 || textureId <= 0 || width <= 0 || height <= 0) {
    return JNI_FALSE;
  }
  glBindTexture(GL_TEXTURE_2D, static_cast<GLuint>(textureId));
  glBindBuffer(GL_PIXEL_UNPACK_BUFFER, static_cast<GLuint>(pixelBufferObject));
  glPixelStorei(GL_UNPACK_ALIGNMENT, 8);
  glTexSubImage2D(GL_TEXTURE_2D, 0, 0, 0, width, height, GL_RGBA, GL_HALF_FLOAT, nullptr);
  const GLenum error = glGetError();
  glPixelStorei(GL_UNPACK_ALIGNMENT, 1);
  glBindBuffer(GL_PIXEL_UNPACK_BUFFER, 0);
  glBindTexture(GL_TEXTURE_2D, 0);
  return error == GL_NO_ERROR ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jbyteArray JNICALL
Java_com_hinnka_mycamera_utils_SuperResolutionDngWriter_encodeLosslessJpegNative(
    JNIEnv *env, jobject, jobject rawBuffer, jint width, jint height,
    jint samplesPerPixel, jint bitsPerSample, jint rowStep, jint colStep) {
  if (!rawBuffer || width <= 0 || height <= 0 || samplesPerPixel <= 0 ||
      samplesPerPixel > 4 || bitsPerSample <= 0 || bitsPerSample > 16 ||
      rowStep <= 0 || colStep <= 0) {
    return nullptr;
  }
  void *rawPtr = env->GetDirectBufferAddress(rawBuffer);
  jlong capacity = env->GetDirectBufferCapacity(rawBuffer);
  const jlong requiredBytes =
      static_cast<jlong>(height - 1) * rowStep * 2 +
      static_cast<jlong>(width - 1) * colStep * 2 +
      static_cast<jlong>(samplesPerPixel) * 2;
  if (!rawPtr || capacity < requiredBytes) return nullptr;

  try {
    dng_memory_stream stream(gDefaultDNGMemoryAllocator);
    DoEncodeLosslessJPEG(reinterpret_cast<const uint16 *>(rawPtr),
                         static_cast<uint32>(height),
                         static_cast<uint32>(width),
                         static_cast<uint32>(samplesPerPixel),
                         static_cast<uint32>(bitsPerSample),
                         static_cast<int32>(rowStep),
                         static_cast<int32>(colStep),
                         stream);
    AutoPtr<dng_memory_block> block(stream.AsMemoryBlock(gDefaultDNGMemoryAllocator));
    if (!block.Get() || block->LogicalSize() == 0 ||
        block->LogicalSize() > static_cast<uint32>(std::numeric_limits<jsize>::max())) {
      return nullptr;
    }
    auto size = static_cast<jsize>(block->LogicalSize());
    jbyteArray result = env->NewByteArray(size);
    if (!result) return nullptr;
    env->SetByteArrayRegion(result, 0, size,
                            reinterpret_cast<const jbyte *>(block->Buffer()));
    return result;
  } catch (...) {
    return nullptr;
  }
}

JNIEXPORT void JNICALL
Java_com_hinnka_mycamera_utils_DirectBufferAllocator_freeNative(
    JNIEnv *env, jobject, jobject buffer) {
  if (!buffer) return;
  void *ptr = env->GetDirectBufferAddress(buffer);
  if (ptr) free(ptr);
}

} // extern "C"
