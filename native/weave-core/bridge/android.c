#include <jni.h>
#include "weave_lab.h"

JNIEXPORT jint JNICALL Java_WeaveProbe_apply(JNIEnv *env, jclass cls, jbyteArray input) {
    if (!input) return -1;
    jsize n = (*env)->GetArrayLength(env, input);
    jbyte *bytes = (*env)->GetByteArrayElements(env, input, NULL);
    if (!bytes) return -1;
    int32_t result = weave_lab_apply((const uint8_t *)bytes, (size_t)n);
    (*env)->ReleaseByteArrayElements(env, input, bytes, JNI_ABORT);
    return result;
}

JNIEXPORT jint JNICALL Java_WeaveProbe_stop(JNIEnv *env, jclass cls) {
    return weave_lab_stop();
}
