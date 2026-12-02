#include <jni.h>
#include <stdint.h>
#include <stddef.h>

void grayscale(const uint32_t *, uint8_t *, size_t);

JNIEXPORT jboolean JNICALL
Java_io_weave_client_subscription_QrLuma_convertNative(
    JNIEnv *env, jobject self, jintArray argb, jbyteArray luma, jint offset, jint count
) {
    (void)self;
    if (!argb || !luma || offset < 0 || count <= 0 ||
        count > (*env)->GetArrayLength(env, argb) ||
        offset > (*env)->GetArrayLength(env, luma) - count) return JNI_FALSE;

    jboolean input_copy = JNI_FALSE;
    jint *input = (*env)->GetPrimitiveArrayCritical(env, argb, &input_copy);
    if (!input) return JNI_FALSE;
    if (input_copy) {
        (*env)->ReleasePrimitiveArrayCritical(env, argb, input, JNI_ABORT);
        return JNI_FALSE;
    }
    jboolean output_copy = JNI_FALSE;
    jbyte *output = (*env)->GetPrimitiveArrayCritical(env, luma, &output_copy);
    if (output && !output_copy) {
        grayscale((const uint32_t *)input, (uint8_t *)output + offset, (size_t)count);
    }
    if (output) (*env)->ReleasePrimitiveArrayCritical(env, luma, output, JNI_ABORT);
    (*env)->ReleasePrimitiveArrayCritical(env, argb, input, JNI_ABORT);
    return output && !output_copy ? JNI_TRUE : JNI_FALSE;
}
