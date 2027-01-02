#include <jni.h>
#include <errno.h>
#include <unistd.h>
#include <stdlib.h>
#include <pthread.h>
#include "weave_lab.h"

static const weave_tls_callbacks tls;

JNIEXPORT jint JNICALL Java_WeaveProbe_apply(JNIEnv *env, jclass cls, jbyteArray input) {
    if (!input) return -1;
    jsize n = (*env)->GetArrayLength(env, input);
    jbyte *bytes = (*env)->GetByteArrayElements(env, input, NULL);
    if (!bytes) return -1;
    int32_t result = weave_lab_apply_tls_v2((const uint8_t *)bytes, (size_t)n, &tls);
    (*env)->ReleaseByteArrayElements(env, input, bytes, JNI_ABORT);
    return result;
}

JNIEXPORT jint JNICALL Java_WeaveProbe_stop(JNIEnv *env, jclass cls) {
    return weave_lab_stop();
}

static JavaVM *vm;
static jclass provider;
static pthread_key_t worker_attachment;

static void detach_worker(void *value) {
    (*vm)->DetachCurrentThread(vm);
}
static jmethodID start_tls, read_tls, close_tls, write_tls, protect_fd;
static jfieldID tls_buffer;

JNIEXPORT jint JNICALL JNI_OnLoad(JavaVM *machine, void *reserved) {
    vm = machine;
    JNIEnv *env;
    if ((*vm)->GetEnv(vm, (void **)&env, JNI_VERSION_1_6) != JNI_OK) return JNI_ERR;
    jclass cls = (*env)->FindClass(env, "io/weave/lab/DnsTls");
    if (!cls) return JNI_ERR;
    provider = (*env)->NewGlobalRef(env, cls);
    if (!provider) return JNI_ERR;
    protect_fd = (*env)->GetStaticMethodID(env, provider, "protect", "(I)Z");
    if (!protect_fd) return JNI_ERR;
    start_tls = (*env)->GetStaticMethodID(env, provider, "open",
        "(Ljava/lang/String;ILjava/lang/String;[BI)Lio/weave/lab/DnsTls;");
    if (!start_tls) return JNI_ERR;
    tls_buffer = (*env)->GetFieldID(env, provider, "buffer", "[B");
    if (!tls_buffer) return JNI_ERR;
    read_tls = (*env)->GetMethodID(env, provider, "read", "(II)I");
    if (!read_tls) return JNI_ERR;
    write_tls = (*env)->GetMethodID(env, provider, "write", "([BI)V");
    if (!write_tls) return JNI_ERR;
    close_tls = (*env)->GetMethodID(env, provider, "close", "()V");
    if (!close_tls || pthread_key_create(&worker_attachment, detach_worker)) return JNI_ERR;
    return JNI_VERSION_1_6;
}

// A pooled connection can return to a different Rust worker, or be dropped
// by the Java caller on reload. Never detach a JVM-owned thread.
static JNIEnv *enter(void) {
    JNIEnv *env;
    jint status = (*vm)->GetEnv(vm, (void **)&env, JNI_VERSION_1_6);
    if (status == JNI_OK) return env;
    if (status != JNI_EDETACHED || (*vm)->AttachCurrentThreadAsDaemon(vm, &env, NULL) != JNI_OK)
        return NULL;
    // Keep the attachment for this native worker, not for the movable socket.
    if (pthread_setspecific(worker_attachment, env)) {
        (*vm)->DetachCurrentThread(vm);
        return NULL;
    }
    return env;
}

static void leave(JNIEnv *env) {
    if ((*env)->ExceptionCheck(env)) (*env)->ExceptionClear(env);
}

static void *open_stream(const char *ip, uint16_t port, const char *host,
                         const uint8_t *data, uint32_t length, uint32_t timeout) {
    JNIEnv *env = enter();
    if (!env) return NULL;
    jobject result = NULL;
    if ((*env)->PushLocalFrame(env, 4) < 0) goto done;
    jstring address = (*env)->NewStringUTF(env, ip);
    if (!address) goto pop;
    jstring name = (*env)->NewStringUTF(env, host);
    if (!name) goto pop;
    jbyteArray bytes = (*env)->NewByteArray(env, (jsize)length);
    if (!bytes) goto pop;
    (*env)->SetByteArrayRegion(env, bytes, 0, (jsize)length, (const jbyte *)data);
    if ((*env)->ExceptionCheck(env)) goto pop;
    jobject stream = (*env)->CallStaticObjectMethod(env, provider, start_tls,
        address, (jint)port, name, bytes, (jint)timeout);
    if (!(*env)->ExceptionCheck(env))
        result = stream ? (*env)->NewGlobalRef(env, stream) : weave_lab_tls_unreachable_v1();
pop:
    (*env)->PopLocalFrame(env, NULL);
done:
    leave(env);
    return result;
}

static int32_t read_stream(void *stream, uint8_t *data, uint32_t length, uint32_t timeout) {
    JNIEnv *env = enter();
    if (!env) return -1;
    jint n = (*env)->CallIntMethod(env, (jobject)stream, read_tls, (jint)length, (jint)timeout);
    if (!(*env)->ExceptionCheck(env) && n > 0 && (uint32_t)n <= length) {
        jbyteArray bytes = (*env)->GetObjectField(env, (jobject)stream, tls_buffer);
        if (bytes) {
            (*env)->GetByteArrayRegion(env, bytes, 0, n, (jbyte *)data);
            (*env)->DeleteLocalRef(env, bytes);
        } else {
            n = -1;
        }
    }
    if ((*env)->ExceptionCheck(env)) n = -1;
    leave(env);
    return n;
}

static int32_t write_stream(void *stream, const uint8_t *data, uint32_t length, uint32_t timeout) {
    JNIEnv *env = enter();
    if (!env) return -1;
    jbyteArray bytes = (*env)->GetObjectField(env, (jobject)stream, tls_buffer);
    // A pair of HTTP requests with a long path can exceed the scratch space.
    if (bytes && length > (uint32_t)(*env)->GetArrayLength(env, bytes)) {
        (*env)->DeleteLocalRef(env, bytes);
        bytes = (*env)->NewByteArray(env, (jsize)length);
    }
    if (bytes) {
        (*env)->SetByteArrayRegion(env, bytes, 0, (jsize)length, (const jbyte *)data);
        if (!(*env)->ExceptionCheck(env))
            (*env)->CallVoidMethod(env, (jobject)stream, write_tls, bytes, (jint)length);
        (*env)->DeleteLocalRef(env, bytes);
    }
    int status = bytes && !(*env)->ExceptionCheck(env) ? 0 : -1;
    leave(env);
    return status;
}

static void close_stream(void *stream) {
    JNIEnv *env = enter();
    if (!env) return;
    (*env)->CallVoidMethod(env, (jobject)stream, close_tls);
    (*env)->DeleteGlobalRef(env, (jobject)stream);
    leave(env);
}

static const weave_tls_callbacks tls = {open_stream, read_stream, close_stream, write_stream};

JNIEXPORT jint JNICALL Java_WeaveProbe_probeTls(JNIEnv *env, jclass cls, jint port) {
    return weave_lab_probe_tls_v2((uint16_t)port, &tls);
}


enum { WEAVE_VPN_MTU = 9000 };

// Android's nonblocking VpnService descriptor stays owned by ParcelFileDescriptor.
static int32_t protect_socket(int fd) {
    JNIEnv *env = enter();
    if (!env) return -1;
    jboolean ok = (*env)->CallStaticBooleanMethod(env, provider, protect_fd, (jint)fd);
    int result = !(*env)->ExceptionCheck(env) && ok ? 0 : -1;
    leave(env);
    return result;
}

struct test_device {
    weave_tun *tun;
    int fd;
    int loss_port;
    unsigned packets[2], uploads[2], sacks[2];
};

static int32_t write_frame(void *arg, const uint8_t *data, size_t length) {
    struct test_device *device = arg;
    if (device->loss_port) {
        // Drop three nonadjacent test payloads in the initial TCP burst per family.
        int v6 = (data[0] >> 4) == 6;
        size_t start = v6 ? 40 : 20;
        if (length >= start + 20 && data[v6 ? 6 : 9] == 6 &&
            ((data[start] << 8) | data[start+1]) == device->loss_port) {
            size_t header = (data[start+12] >> 4)*4;
            if (header >= 32 && length >= start + header && data[start+22] == 5)
                device->sacks[v6]++;
            if (length > start + header) {
                unsigned n = ++device->packets[v6];
                if (n == 1 || n == 4 || n == 7) return 0;
            }
        }
    }
    return write(device->fd, data, length) == (ssize_t)length ? 0 : -1;
}

JNIEXPORT jlong JNICALL Java_io_weave_lab_VpnProbe_open(JNIEnv *env, jclass cls, jbyteArray input, jint fd, jint mtu, jint loss_port) {
    if (!input || mtu > WEAVE_VPN_MTU) return 0;
    jsize n = (*env)->GetArrayLength(env, input);
    jbyte *bytes = (*env)->GetByteArrayElements(env, input, NULL);
    if (!bytes) return 0;
    weave_tun *t = weave_lab_tun_open_protected_v2((const uint8_t *)bytes, (size_t)n, &tls, mtu, 128, protect_socket);
    (*env)->ReleaseByteArrayElements(env, input, bytes, JNI_ABORT);
    const weave_tun_addresses addresses = {
        .dns_v4 = {172, 19, 0, 2},
        .dns_v6 = {0xfd, 0xfe, 0xdc, 0xba, 0x98, 0x76, [15] = 2},
        .pool_v4 = {198, 18, 0, 0},
        .pool_v6 = {0xfd, 0xfe, 0xdc, 0xba, 0x98, 0x76, 0, 1},
        .prefix_v4 = 16,
    };
    if (t && weave_lab_tun_set_addresses_v1(t, &addresses, sizeof(addresses)) != 0) {
        weave_lab_tun_close(t);
        return 0;
    }
    if (!t) return 0;
    struct test_device *device = calloc(1, sizeof(*device));
    if (!device) {
        weave_lab_tun_close(t);
        return 0;
    }
    device->tun = t;
    device->fd = fd;
    device->loss_port = loss_port;
    return (jlong)(intptr_t)device;
}

JNIEXPORT jint JNICALL Java_io_weave_lab_VpnProbe_step(JNIEnv *env, jclass cls, jlong handle) {
    struct test_device *device = (struct test_device *)(intptr_t)handle;
    weave_tun *t = device->tun;
    int fd = device->fd;
    uint8_t data[WEAVE_VPN_MTU];
    int count = 0;
    int paused = 0;
    for (; count < 32; ++count) {
        ssize_t n = read(fd, data, sizeof(data));
        if (n == -1 && errno == EAGAIN) break;
        if (n <= 0) return -4;
        if (device->loss_port) {
            int v6 = (data[0] >> 4) == 6;
            size_t start = v6 ? 40 : (data[0] & 15)*4;
            if ((size_t)n >= start + 20 && data[v6 ? 6 : 9] == 6 &&
                ((data[start+2] << 8) | data[start+3]) == device->loss_port &&
                (size_t)n > start + (data[start+12] >> 4)*4) {
                unsigned uploaded = ++device->uploads[v6];
                if (uploaded == 6 || uploaded == 10 || uploaded == 14) continue;
            }
        }
        // Count kernel zero-window announcements in the two test streams.
        // At most 32 packets per step. Errors remain negative.
        if (n >= 40 && data[0] == 0x45 && data[9] == 6 && !data[34] && !data[35]) paused++;
        if (n >= 60 && (data[0] >> 4) == 6 && data[6] == 6 && !data[54] && !data[55]) paused += 256;
        int rc = weave_lab_tun_step(t, data, (size_t)n, 0, write_frame, device);
        if (rc) return rc;
    }
    int rc = weave_lab_tun_wait_fd(t, fd, count == 0 ? 50 : 0, write_frame, device);
    return rc == 0 ? paused : rc;
}

JNIEXPORT jlongArray JNICALL Java_io_weave_lab_VpnProbe_finish(JNIEnv *env, jclass cls, jlong handle) {
    struct test_device *device = (struct test_device *)(intptr_t)handle;
    weave_tun *t = device->tun;
    unsigned sacks4 = device->sacks[0], sacks6 = device->sacks[1];
    free(device);
    weave_tun_stats s;
    int rc = weave_lab_tun_stats_v1(t, &s, sizeof(s));
    weave_lab_tun_close(t);
    if (rc != 0) return NULL;
    jlong values[] = {(jlong)s.active_tcp, (jlong)s.connecting, (jlong)s.failed, (jlong)s.overloaded,
        (jlong)s.tcp_uploaded, (jlong)s.tcp_downloaded, (jlong)s.udp_sent, (jlong)s.udp_received,
        (jlong)s.udp_dropped, (jlong)s.dns_questions, (jlong)s.invalid, (jlong)s.tcp_retransmits,
        (jlong)s.received, (jlong)s.emitted, (jlong)s.rejected, (jlong)s.link_control,
        (jlong)sacks4, (jlong)sacks6};
    const jsize n = sizeof(values) / sizeof(values[0]);
    jlongArray result = (*env)->NewLongArray(env, n);
    if (result) (*env)->SetLongArrayRegion(env, result, 0, n, values);
    return result;
}
