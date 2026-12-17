#include <jni.h>
extern void shape(float, float, float *, float *);
JNIEXPORT void JNICALL Java_BenchKt_nativeShape(JNIEnv *env, jclass type, jfloat phase,
    jfloat radius, jfloatArray x, jfloatArray y) {
    jfloat px[161], py[161];
    shape(phase, radius, px, py);
    (*env)->SetFloatArrayRegion(env, x, 0, 161, px);
    (*env)->SetFloatArrayRegion(env, y, 0, 161, py);
}
