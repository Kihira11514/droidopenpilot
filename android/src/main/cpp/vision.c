#define _GNU_SOURCE
#include <jni.h>
#include <stdint.h>

extern int32_t road_gather(const uint8_t *, size_t, const int32_t *, uint8_t *, size_t);
extern void road_normalize(const uint8_t *, const uint8_t *, float *);
extern void road_preview(const uint8_t *, uint8_t *);

#define PLANE (128 * 256)
#define FRAME (6 * PLANE)
#define JNI(name) JNIEXPORT void JNICALL Java_dev_droidopenpilot_vision_Pixels_##name

static void invalid(JNIEnv *env) {
  jclass cls = (*env)->FindClass(env, "java/lang/IllegalArgumentException");
  if (cls) (*env)->ThrowNew(env, cls, "Invalid vision buffer");
}

JNI(normalize)(JNIEnv *env, jclass cls, jbyteArray older, jbyteArray current, jobject input) {
  (void)cls;
  if (!input || !older || !current) return invalid(env);
  float *out = (*env)->GetDirectBufferAddress(env, input);
  if (!out || (uintptr_t)out % _Alignof(float) != 0 || (*env)->GetDirectBufferCapacity(env, input) < 24 * PLANE ||
      (*env)->GetArrayLength(env, older) != 2 * FRAME || (*env)->GetArrayLength(env, current) != 2 * FRAME) {
    invalid(env);
    return;
  }
  const uint8_t *a = (uint8_t *)(*env)->GetByteArrayElements(env, older, NULL);
  if (!a) return;
  const uint8_t *b = (uint8_t *)(*env)->GetByteArrayElements(env, current, NULL);
  if (b) {
    road_normalize(a, b, out);
    (*env)->ReleaseByteArrayElements(env, current, (jbyte *)b, JNI_ABORT);
  }
  (*env)->ReleaseByteArrayElements(env, older, (jbyte *)a, JNI_ABORT);
}

JNI(gather)(JNIEnv *env, jclass cls, jobject plane, jint position, jint remaining,
            jintArray indices, jbyteArray output, jint start) {
  (void)cls;
  if (!plane || !indices || !output) return invalid(env);
  const jbyte *src = (*env)->GetDirectBufferAddress(env, plane);
  const int n = (*env)->GetArrayLength(env, indices);
  if (!src || position < 0 || remaining < 0 || (jlong)position + remaining > (*env)->GetDirectBufferCapacity(env, plane) ||
      start < 0 || (jlong)start + n > (*env)->GetArrayLength(env, output)) {
    invalid(env);
    return;
  }
  jint *map = (*env)->GetIntArrayElements(env, indices, NULL);
  if (!map) return;
  jbyte *dst = (*env)->GetPrimitiveArrayCritical(env, output, NULL);
  int ok = 1;
  if (dst) {
    ok = road_gather((const uint8_t *)src + position, (size_t)remaining, map,
                     (uint8_t *)dst + start, (size_t)n);
    (*env)->ReleasePrimitiveArrayCritical(env, output, dst, 0);
  }
  (*env)->ReleaseIntArrayElements(env, indices, map, JNI_ABORT);
  if (!ok) invalid(env);
}

JNI(preview)(JNIEnv *env, jclass cls, jbyteArray frame, jint base, jintArray pixels) {
  (void)cls;
  if (!frame || !pixels || base < 0 || (jlong)base + FRAME > (*env)->GetArrayLength(env, frame) ||
      (*env)->GetArrayLength(env, pixels) < 4 * PLANE) {
    invalid(env);
    return;
  }
  jbyte *data = (*env)->GetByteArrayElements(env, frame, NULL);
  if (!data) return;
  const uint8_t *f = (const uint8_t *)data + base;
  jint *dst = (*env)->GetPrimitiveArrayCritical(env, pixels, NULL);
  if (dst) {
    road_preview(f, (uint8_t *)dst);
    (*env)->ReleasePrimitiveArrayCritical(env, pixels, dst, 0);
  }
  (*env)->ReleaseByteArrayElements(env, frame, data, JNI_ABORT);
}

#include <sched.h>
JNI(preferPerformanceCores)(JNIEnv *env, jclass cls) {
  (void)env;
  (void)cls;
  cpu_set_t set;
  if (sched_getaffinity(0, sizeof(set), &set) != 0) return;
  for (int i = 0; i < 6; ++i) CPU_CLR(i, &set);
  if (CPU_COUNT(&set)) sched_setaffinity(0, sizeof(set), &set);
}
