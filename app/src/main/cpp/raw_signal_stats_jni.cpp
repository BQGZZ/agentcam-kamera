#include <cmath>
#include <jni.h>

extern "C" JNIEXPORT jboolean JNICALL
Java_com_hinnka_mycamera_raw_DngProfileGainTableValidation_validateGainsNative(
    JNIEnv* env, jobject /* thiz */, jfloatArray gains, jfloat minimum,
    jfloat maximum) {
  if (gains == nullptr || !std::isfinite(minimum) ||
      !std::isfinite(maximum) || maximum < minimum) {
    return JNI_FALSE;
  }
  const jsize count = env->GetArrayLength(gains);
  if (count <= 0) {
    return JNI_FALSE;
  }
  jboolean copied = JNI_FALSE;
  jfloat* const values = env->GetFloatArrayElements(gains, &copied);
  if (values == nullptr) {
    return JNI_FALSE;
  }

  int invalid = 0;
#pragma omp parallel for reduction(| : invalid) schedule(static) if (count >= 16384)
  for (jsize index = 0; index < count; ++index) {
    const float value = values[index];
    if (!std::isfinite(value) || value < minimum || value > maximum) {
      invalid = 1;
    }
  }
  env->ReleaseFloatArrayElements(gains, values, JNI_ABORT);
  return invalid == 0 ? JNI_TRUE : JNI_FALSE;
}
