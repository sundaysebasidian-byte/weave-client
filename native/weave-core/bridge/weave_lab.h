#pragma once
#include <stddef.h>
#include <stdint.h>

#ifdef __cplusplus
extern "C" {
#endif
// Valid UTF-8 buffer, borrowed for the call. Returns loopback port, -1 for
// invalid input (old policy preserved), -2 for a failed start.
int32_t weave_lab_apply(const uint8_t *bytes, size_t length);
// One authenticated request. Numeric IP and server name are NUL-terminated.
// Buffers are borrowed for one call. Open returns NULL on failure. Read returns
// a byte count or -1. The same worker closes each successful open exactly once.
// Callbacks must remain callable concurrently through stop. Timeouts are in ms.
typedef struct {
    void *(*open_tls)(const char *, uint16_t, const char *, const uint8_t *, uint32_t, uint32_t);
    int32_t (*read_tls)(void *, uint8_t *, uint32_t, uint32_t);
    void (*close_tls)(void *);
} weave_tls_callbacks;
int32_t weave_lab_apply_tls(const uint8_t *bytes, size_t length, const weave_tls_callbacks *tls);
// Synthetic TLS fixture only. Uses a fresh lab instance, then stops it.
int32_t weave_lab_probe_tls(uint16_t port, const weave_tls_callbacks *tls);
// Stops all sessions. Returns 0 or -3 (could not drain).
int32_t weave_lab_stop(void);
#ifdef __cplusplus
}
#endif
