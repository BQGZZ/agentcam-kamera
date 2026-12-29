// SPDX-FileCopyrightText: 2026 AgentKamera Contributors
// SPDX-License-Identifier: Apache-2.0

#include "color_bake_core.h"

#include <android/bitmap.h>
#include <jni.h>

#include <cstdint>

namespace {

class ScopedBitmapLock {
 public:
  ScopedBitmapLock(JNIEnv* env, jobject bitmap) : env_(env), bitmap_(bitmap) {
    if (env_ != nullptr && bitmap_ != nullptr) {
      if (AndroidBitmap_lockPixels(env_, bitmap_, &pixels_) ==
              ANDROID_BITMAP_RESULT_SUCCESS &&
          pixels_ != nullptr) {
        locked_ = true;
      } else {
        pixels_ = nullptr;
      }
    }
  }

  ~ScopedBitmapLock() {
    if (locked_) {
      AndroidBitmap_unlockPixels(env_, bitmap_);
    }
  }

  ScopedBitmapLock(const ScopedBitmapLock&) = delete;
  ScopedBitmapLock& operator=(const ScopedBitmapLock&) = delete;

  bool isLocked() const { return locked_; }
  void* pixels() const { return pixels_; }

 private:
  JNIEnv* env_;
  jobject bitmap_;
  void* pixels_ = nullptr;
  bool locked_ = false;
};

class ScopedFloatArrayRead {
 public:
  ScopedFloatArrayRead(JNIEnv* env, jfloatArray array)
      : env_(env), array_(array) {
    if (env_ != nullptr && array_ != nullptr) {
      data_ = env_->GetFloatArrayElements(array_, nullptr);
    }
  }

  ~ScopedFloatArrayRead() {
    if (data_ != nullptr) {
      env_->ReleaseFloatArrayElements(array_, data_, JNI_ABORT);
    }
  }

  ScopedFloatArrayRead(const ScopedFloatArrayRead&) = delete;
  ScopedFloatArrayRead& operator=(const ScopedFloatArrayRead&) = delete;

  const float* data() const { return data_; }

 private:
  JNIEnv* env_;
  jfloatArray array_;
  jfloat* data_ = nullptr;
};

}  // namespace

extern "C" JNIEXPORT jboolean JNICALL
Java_fam_agentcam_kamera_raw_NativeColorBaker_bakeBitmapNative(
    JNIEnv* env,
    jobject /* thiz */,
    jobject srcBitmap,
    jobject dstBitmap,
    jfloat mix,
    jfloatArray lutRgb,
    jint lutSize,
    jboolean hasRecipe,
    jfloat temperature,
    jfloat tint,
    jfloat contrast,
    jfloat highlights,
    jfloat shadows,
    jfloat saturation,
    jfloat fade,
    jfloat grainStrength,
    jboolean premultipliedAlpha) {
  if (env == nullptr || srcBitmap == nullptr || dstBitmap == nullptr) {
    return JNI_FALSE;
  }

  AndroidBitmapInfo srcInfo{};
  AndroidBitmapInfo dstInfo{};
  if (AndroidBitmap_getInfo(env, srcBitmap, &srcInfo) !=
          ANDROID_BITMAP_RESULT_SUCCESS ||
      AndroidBitmap_getInfo(env, dstBitmap, &dstInfo) !=
          ANDROID_BITMAP_RESULT_SUCCESS) {
    return JNI_FALSE;
  }

  if (srcInfo.format != ANDROID_BITMAP_FORMAT_RGBA_8888 ||
      dstInfo.format != ANDROID_BITMAP_FORMAT_RGBA_8888 ||
      srcInfo.width == 0 || srcInfo.height == 0 ||
      srcInfo.width != dstInfo.width || srcInfo.height != dstInfo.height) {
    return JNI_FALSE;
  }

  if (lutRgb != nullptr) {
    if (lutSize < 2 || lutSize > 256) {
      return JNI_FALSE;
    }
    const jlong expectedLen =
        static_cast<jlong>(lutSize) * lutSize * lutSize * 3;
    if (static_cast<jlong>(env->GetArrayLength(lutRgb)) != expectedLen) {
      return JNI_FALSE;
    }
  } else if (lutSize != 0) {
    return JNI_FALSE;
  }

  ScopedBitmapLock srcLock(env, srcBitmap);
  if (!srcLock.isLocked()) {
    return JNI_FALSE;
  }
  ScopedBitmapLock dstLock(env, dstBitmap);
  if (!dstLock.isLocked()) {
    return JNI_FALSE;
  }

  ScopedFloatArrayRead lutRead(env, lutRgb);
  if (lutRgb != nullptr && lutRead.data() == nullptr) {
    return JNI_FALSE;
  }

  kamera::color::ColorBakeParams params{};
  params.mix = mix;
  params.lut_rgb = lutRead.data();
  params.lut_size = lutRgb != nullptr ? static_cast<int>(lutSize) : 0;
  params.has_recipe = (hasRecipe == JNI_TRUE);
  params.temperature = temperature;
  params.tint = tint;
  params.contrast = contrast;
  params.highlights = highlights;
  params.shadows = shadows;
  params.saturation = saturation;
  params.fade = fade;
  params.grain_strength = grainStrength;
  params.premultiplied_alpha = (premultipliedAlpha == JNI_TRUE);

  const bool ok = kamera::color::bakeRgba8888(
      static_cast<const uint8_t*>(srcLock.pixels()),
      static_cast<int>(srcInfo.width),
      static_cast<int>(srcInfo.height),
      static_cast<size_t>(srcInfo.stride),
      static_cast<uint8_t*>(dstLock.pixels()),
      static_cast<size_t>(dstInfo.stride),
      params);

  return ok ? JNI_TRUE : JNI_FALSE;
}
