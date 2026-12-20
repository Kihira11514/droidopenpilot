#define _GNU_SOURCE
#include <jni.h>
#include <stdint.h>

#define PLANE (128 * 256)
#define FRAME (6 * PLANE)
#define JNI(name) JNIEXPORT void JNICALL Java_dev_droidopenpilot_vision_Pixels_##name

static void invalid(JNIEnv *env) {
  jclass cls = (*env)->FindClass(env, "java/lang/IllegalArgumentException");
  if (cls) (*env)->ThrowNew(env, cls, "Invalid vision buffer");
}

JNI(normalize)(JNIEnv *env, jclass cls, jbyteArray older, jbyteArray current, jobject input) {
  (void)cls;
  float *out = (*env)->GetDirectBufferAddress(env, input);
  if (!out || (*env)->GetDirectBufferCapacity(env, input) < 24 * PLANE ||
      (*env)->GetArrayLength(env, older) != 2 * FRAME || (*env)->GetArrayLength(env, current) != 2 * FRAME) {
    invalid(env);
    return;
  }
  const uint8_t *a = (uint8_t *)(*env)->GetByteArrayElements(env, older, NULL);
  if (!a) return;
  const uint8_t *b = (uint8_t *)(*env)->GetByteArrayElements(env, current, NULL);
  if (b) {
    // 24 channels in NHWC: main[t-4,t], wide[t-4,t], six planes per view.
    for (int p = 0; p < PLANE; ++p) {
      for (int lens = 0; lens < 2; ++lens) {
        for (int k = 0; k < 6; ++k) {
          int off = p + lens * FRAME + k * PLANE;
          out[k] = (a[off] - 127.5f) * (1.f / 63.75f);
          out[6+k] = (b[off] - 127.5f) * (1.f / 63.75f);
        }
        out += 12;
      }
    }
    (*env)->ReleaseByteArrayElements(env, current, (jbyte *)b, JNI_ABORT);
  }
  (*env)->ReleaseByteArrayElements(env, older, (jbyte *)a, JNI_ABORT);
}

JNI(gather)(JNIEnv *env, jclass cls, jobject plane, jint position, jint remaining,
            jintArray indices, jbyteArray output, jint start) {
  (void)cls;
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
    src += position;
    for (int i = 0; i < n; ++i) {
      if ((unsigned)map[i] >= (unsigned)remaining) { ok = 0; break; }
      dst[start+i] = src[map[i]];
    }
    (*env)->ReleasePrimitiveArrayCritical(env, output, dst, 0);
  }
  (*env)->ReleaseIntArrayElements(env, indices, map, JNI_ABORT);
  if (!ok) invalid(env);
}

static inline int clip(int v) { return v < 0 ? 0 : (v > 255 ? 255 : v); }

JNI(preview)(JNIEnv *env, jclass cls, jbyteArray frame, jint base, jintArray pixels) {
  (void)cls;
  if (base < 0 || (jlong)base + FRAME > (*env)->GetArrayLength(env, frame) ||
      (*env)->GetArrayLength(env, pixels) < 4 * PLANE) {
    invalid(env);
    return;
  }
  jbyte *data = (*env)->GetByteArrayElements(env, frame, NULL);
  if (!data) return;
  const uint8_t *f = (const uint8_t *)data + base;
  jint *dst = (*env)->GetPrimitiveArrayCritical(env, pixels, NULL);
  if (dst) {
    for (int i = 0; i < PLANE; ++i) {
      int u = f[4*PLANE+i] - 128, v = f[5*PLANE+i] - 128;
      int off = (i/256)*1024 + 2*(i%256);
      for (int k = 0; k < 4; ++k) {
        int y = 298 * (f[k*PLANE+i] - 16) + 128;
        dst[off + (k&1)*512 + (k>>1)] = (jint)(0xff000000u |
          (clip((y+409*v)>>8)<<16) | (clip((y-100*u-208*v)>>8)<<8) | clip((y+516*u)>>8));
      }
    }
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
