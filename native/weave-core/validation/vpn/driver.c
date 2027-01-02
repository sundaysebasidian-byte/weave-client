// Only in the disposable AVD comparison package. Inherit the app-owned
// VpnService descriptor as fd 3 in the standalone comparison driver.
#include <errno.h>
#include <fcntl.h>
#include <inttypes.h>
#include <jni.h>
#include <limits.h>
#include <spawn.h>
#include <stdio.h>
#include <sys/wait.h>
#include <unistd.h>

extern char **environ;

JNIEXPORT jint JNICALL Java_io_weave_lab_VpnProbe_runBench(
    JNIEnv *env, jclass type, jint tun, jstring libs, jstring dir, jlong net, jint mtu) {
    const char *lib = (*env)->GetStringUTFChars(env, libs, NULL);
    const char *files = (*env)->GetStringUTFChars(env, dir, NULL);
    char binary[PATH_MAX], log[PATH_MAX], network[32], size[16];
    snprintf(binary, sizeof(binary), "%s/libtun_bench.so", lib);
    snprintf(log, sizeof(log), "%s/result.log", files);
    snprintf(network, sizeof(network), "%" PRIu64, (uint64_t)net);
    snprintf(size, sizeof(size), "%d", mtu);
    char *args[] = {binary, "suite", (char *)lib, (char *)files, network, size, NULL};
    pid_t pid;
    posix_spawn_file_actions_t actions;
    int error = posix_spawn_file_actions_init(&actions);
    if (!error) {
        error = posix_spawn_file_actions_adddup2(&actions, tun, 3);
        if (!error) error = posix_spawn_file_actions_addopen(&actions, 1, log, O_WRONLY | O_CREAT | O_TRUNC, 0600);
        if (!error) error = posix_spawn_file_actions_adddup2(&actions, 1, 2);
        if (!error) error = posix_spawn(&pid, binary, &actions, NULL, args, environ);
        posix_spawn_file_actions_destroy(&actions);
    }
    (*env)->ReleaseStringUTFChars(env, dir, files);
    (*env)->ReleaseStringUTFChars(env, libs, lib);
    if (error) return -error;
    int status;
    while (waitpid(pid, &status, 0) == -1) {
        if (errno != EINTR) return -errno;
    }
    return WIFEXITED(status) ? WEXITSTATUS(status) : 128 + WTERMSIG(status);
}
