#define _GNU_SOURCE
#include <jni.h>
#include <stdint.h>

extern int32_t road_map(const double *, int32_t, int32_t, int32_t, int32_t, int32_t *, size_t);
extern int32_t road_gather(const uint8_t *, size_t, const int32_t *, uint8_t *, size_t);
extern void road_legacy(const uint8_t *, const uint8_t *, float *);
extern void road_normalize(const uint8_t *, const uint8_t *, float *);
extern void road_preview(const uint8_t *, uint8_t *);

#define PLANE (128 * 256)
#define FRAME (6 * PLANE)
#define JNI(name) JNIEXPORT void JNICALL Java_dev_droidopenpilot_vision_Pixels_##name

static void invalid(JNIEnv *env) {
  jclass cls = (*env)->FindClass(env, "java/lang/IllegalArgumentException");
  if (cls) (*env)->ThrowNew(env, cls, "Invalid vision buffer");
}

JNI(images)(JNIEnv *env, jclass cls, jbyteArray older, jbyteArray current, jobject input, jboolean legacy) {
  (void)cls;
  if (!input || !older || !current) return invalid(env);
  float *out = (*env)->GetDirectBufferAddress(env, input);
  if (!out || (uintptr_t)out % _Alignof(float) != 0 ||
      (*env)->GetDirectBufferCapacity(env, input) < (legacy ? 12 : 24) * PLANE ||
      (*env)->GetArrayLength(env, older) != (legacy ? 1 : 2) * FRAME || (*env)->GetArrayLength(env, current) != 2 * FRAME) {
    invalid(env);
    return;
  }
  const uint8_t *a = (uint8_t *)(*env)->GetByteArrayElements(env, older, NULL);
  if (!a) return;
  const uint8_t *b = (uint8_t *)(*env)->GetByteArrayElements(env, current, NULL);
  if (b) {
    if (legacy) road_legacy(a, b, out);
    else road_normalize(a, b, out);
    (*env)->ReleaseByteArrayElements(env, current, (jbyte *)b, JNI_ABORT);
  }
  (*env)->ReleaseByteArrayElements(env, older, (jbyte *)a, JNI_ABORT);
}

JNI(project)(JNIEnv *env, jclass cls, jdoubleArray lens, jint width, jint height,
             jint row, jint pixel, jobject indices) {
  (void)cls;
  if (!lens || !indices || (*env)->GetArrayLength(env, lens) != 34) return invalid(env);
  jdouble p[34];
  (*env)->GetDoubleArrayRegion(env, lens, 0, 34, p);
  if ((*env)->ExceptionCheck(env)) return;
  int32_t *dst = (*env)->GetDirectBufferAddress(env, indices);
  jlong bytes = (*env)->GetDirectBufferCapacity(env, indices);
  if (!dst || (uintptr_t)dst % _Alignof(int32_t) || (bytes != 4*PLANE && bytes != 16*PLANE) ||
      !road_map(p, width, height, row, pixel, dst, (size_t)bytes / sizeof(*dst))) invalid(env);
}

JNI(gather)(JNIEnv *env, jclass cls, jobject plane, jint position, jint remaining,
            jobject indices, jbyteArray output, jint start) {
  (void)cls;
  if (!plane || !indices || !output) return invalid(env);
  const jbyte *src = (*env)->GetDirectBufferAddress(env, plane);
  const int32_t *map = (*env)->GetDirectBufferAddress(env, indices);
  jlong bytes = (*env)->GetDirectBufferCapacity(env, indices);
  jlong n = bytes / (jlong)sizeof(*map);
  if (!map || (uintptr_t)map % _Alignof(int32_t) || bytes <= 0 || bytes % sizeof(*map) != 0 ||
      !src || position < 0 || remaining < 0 || (jlong)position + remaining > (*env)->GetDirectBufferCapacity(env, plane) ||
      start < 0 || (jlong)start + n > (*env)->GetArrayLength(env, output)) {
    invalid(env);
    return;
  }
  jbyte *dst = (*env)->GetPrimitiveArrayCritical(env, output, NULL);
  int ok = 1;
  if (dst) {
    ok = road_gather((const uint8_t *)src + position, (size_t)remaining, map,
                     (uint8_t *)dst + start, (size_t)n);
    (*env)->ReleasePrimitiveArrayCritical(env, output, dst, 0);
  }
  if (!ok) invalid(env);
}

typedef struct {
  const uint8_t *src;
  size_t len;
  int32_t row, pixel;
} RoadPlane;
extern int32_t road_recording(const RoadPlane *, int32_t, int32_t, uint32_t *, int32_t, int32_t, size_t);

JNI(recording)(JNIEnv *env, jclass cls, jobject y, jint ry, jint py, jobject u, jint ru, jint pu,
               jobject v, jint rv, jint pv, jint w, jint h, jintArray pixels, jint cols, jint rows) {
  (void)cls;
  if (!y || !u || !v || !pixels) return invalid(env);
  RoadPlane planes[3] = {{NULL, 0, ry, py}, {NULL, 0, ru, pu}, {NULL, 0, rv, pv}};
  jobject buffers[3] = {y, u, v};
  for (int i = 0; i < 3; ++i) {
    jlong n = (*env)->GetDirectBufferCapacity(env, buffers[i]);
    if (n <= 0) return invalid(env);
    planes[i].src = (*env)->GetDirectBufferAddress(env, buffers[i]);
    planes[i].len = (size_t)n;
  }
  jsize n = (*env)->GetArrayLength(env, pixels);
  jint *dst = (*env)->GetPrimitiveArrayCritical(env, pixels, NULL);
  if (!dst) return;
  int32_t ok = road_recording(planes, w, h, (uint32_t *)dst, cols, rows, (size_t)n);
  (*env)->ReleasePrimitiveArrayCritical(env, pixels, dst, ok ? 0 : JNI_ABORT);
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
