#include <jni.h>
#include <stddef.h>
#include <stdint.h>
#include <stdlib.h>

extern ptrdiff_t weave_subscription_decode(const uint8_t *, size_t, uint8_t *, size_t);

JNIEXPORT jbyteArray JNICALL
Java_io_weave_client_subscription_NativeSubscriptionEnvelope_decode(JNIEnv *env, jclass cls, jbyteArray input) {
    (void)cls;
    if (!input) return NULL;
    jsize length = (*env)->GetArrayLength(env, input);
    if (length == 0) return (*env)->NewByteArray(env, 0);
    jbyte *src = (*env)->GetByteArrayElements(env, input, NULL);
    if (!src) return NULL;
    uint8_t *dest = malloc((size_t)length);
    ptrdiff_t written = dest ? weave_subscription_decode((const uint8_t *)src, (size_t)length, dest, (size_t)length) : -1;
    (*env)->ReleaseByteArrayElements(env, input, src, JNI_ABORT);
    jbyteArray result = NULL;
    if (written >= 0 && written <= length) {
        result = (*env)->NewByteArray(env, (jsize)written);
        if (result) (*env)->SetByteArrayRegion(env, result, 0, (jsize)written, (const jbyte *)dest);
    }
    free(dest);
    return result;
}
