#include <jni.h>
#include "weave_lab.h"

static const weave_tls_callbacks tls;

JNIEXPORT jint JNICALL Java_WeaveProbe_apply(JNIEnv *env, jclass cls, jbyteArray input) {
    if (!input) return -1;
    jsize n = (*env)->GetArrayLength(env, input);
    jbyte *bytes = (*env)->GetByteArrayElements(env, input, NULL);
    if (!bytes) return -1;
    int32_t result = weave_lab_apply_tls((const uint8_t *)bytes, (size_t)n, &tls);
    (*env)->ReleaseByteArrayElements(env, input, bytes, JNI_ABORT);
    return result;
}

JNIEXPORT jint JNICALL Java_WeaveProbe_stop(JNIEnv *env, jclass cls) {
    return weave_lab_stop();
}

static JavaVM *vm;
static jclass provider;
static jmethodID start_tls, read_tls, close_tls;

JNIEXPORT jint JNICALL JNI_OnLoad(JavaVM *machine, void *reserved) {
    vm = machine;
    JNIEnv *env;
    if ((*vm)->GetEnv(vm, (void **)&env, JNI_VERSION_1_6) != JNI_OK) return JNI_ERR;
    jclass cls = (*env)->FindClass(env, "DnsTls");
    if (!cls) return JNI_ERR;
    provider = (*env)->NewGlobalRef(env, cls);
    if (!provider) return JNI_ERR;
    start_tls = (*env)->GetStaticMethodID(env, provider, "open",
        "(Ljava/lang/String;ILjava/lang/String;[BI)Ljavax/net/ssl/SSLSocket;");
    if (!start_tls) return JNI_ERR;
    read_tls = (*env)->GetStaticMethodID(env, provider, "read", "(Ljavax/net/ssl/SSLSocket;[BI)I");
    if (!read_tls) return JNI_ERR;
    close_tls = (*env)->GetStaticMethodID(env, provider, "close", "(Ljavax/net/ssl/SSLSocket;)V");
    return close_tls ? JNI_VERSION_1_6 : JNI_ERR;
}

// Core calls the three callbacks on the same Rust-created thread. Local references
// remain valid from attachment through close, without a global socket registry.
static void *open_stream(const char *ip, uint16_t port, const char *host,
                         const uint8_t *data, uint32_t length, uint32_t timeout) {
    JNIEnv *env;
    if ((*vm)->AttachCurrentThread(vm, &env, NULL) != JNI_OK) return NULL;
    jstring address = (*env)->NewStringUTF(env, ip);
    if (!address) goto fail;
    jstring name = (*env)->NewStringUTF(env, host);
    if (!name) goto fail;
    jbyteArray bytes = (*env)->NewByteArray(env, (jsize)length);
    if (!bytes) goto fail;
    (*env)->SetByteArrayRegion(env, bytes, 0, (jsize)length, (const jbyte *)data);
    if ((*env)->ExceptionCheck(env)) goto fail;
    jobject stream = (*env)->CallStaticObjectMethod(env, provider, start_tls,
        address, (jint)port, name, bytes, (jint)timeout);
    if (!(*env)->ExceptionCheck(env) && stream) return stream;
fail:
    (*env)->ExceptionClear(env);
    (*vm)->DetachCurrentThread(vm);
    return NULL;
}

static int32_t read_stream(void *stream, uint8_t *data, uint32_t length, uint32_t timeout) {
    JNIEnv *env;
    if ((*vm)->GetEnv(vm, (void **)&env, JNI_VERSION_1_6) != JNI_OK) return -1;
    jbyteArray bytes = (*env)->NewByteArray(env, (jsize)length);
    if (!bytes) {
        (*env)->ExceptionClear(env);
        return -1;
    }
    jint n = (*env)->CallStaticIntMethod(env, provider, read_tls, (jobject)stream, bytes, (jint)timeout);
    if (!(*env)->ExceptionCheck(env) && n > 0 && (uint32_t)n <= length)
        (*env)->GetByteArrayRegion(env, bytes, 0, n, (jbyte *)data);
    if ((*env)->ExceptionCheck(env)) {
        (*env)->ExceptionClear(env);
        n = -1;
    }
    (*env)->DeleteLocalRef(env, bytes);
    return n;
}

static void close_stream(void *stream) {
    JNIEnv *env;
    if ((*vm)->GetEnv(vm, (void **)&env, JNI_VERSION_1_6) != JNI_OK) return;
    (*env)->CallStaticVoidMethod(env, provider, close_tls, (jobject)stream);
    if ((*env)->ExceptionCheck(env)) (*env)->ExceptionClear(env);
    (*vm)->DetachCurrentThread(vm);
}

static const weave_tls_callbacks tls = {open_stream, read_stream, close_stream};

JNIEXPORT jint JNICALL Java_WeaveProbe_probeTls(JNIEnv *env, jclass cls, jint port) {
    return weave_lab_probe_tls((uint16_t)port, &tls);
}
