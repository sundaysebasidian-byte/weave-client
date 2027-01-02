#pragma once
#include <stddef.h>
#include <stdint.h>

#ifdef __cplusplus
extern "C" {
#endif
// Valid UTF-8 buffer, borrowed for the call. Returns loopback port, -1 for
// invalid input (old policy preserved), -2 for a failed start.
int32_t weave_lab_apply(const uint8_t *bytes, size_t length);
// One authenticated connection. Numeric IP and server name are NUL-terminated.
// Buffers are borrowed for one call. Open returns NULL on failure. Read returns
// a byte count, 0 for EOF, or -1. Write returns 0 on success or -1 on failure.
// Ownership can move between workers. Operations on a handle are serialized.
// Each successful open has exactly one close, including on configuration changes.
// Callbacks must remain callable concurrently through stop. Timeouts are in ms.
typedef struct {
    void *(*open_tls)(const char *, uint16_t, const char *, const uint8_t *, uint32_t, uint32_t);
    int32_t (*read_tls)(void *, uint8_t *, uint32_t, uint32_t);
    void (*close_tls)(void *);
    int32_t (*write_tls)(void *, const uint8_t *, uint32_t, uint32_t);
} weave_tls_callbacks;
int32_t weave_lab_apply_tls_v2(const uint8_t *bytes, size_t length, const weave_tls_callbacks *tls);
// Synthetic TLS fixture only. Uses a fresh lab instance, then stops it.
int32_t weave_lab_probe_tls_v2(uint16_t port, const weave_tls_callbacks *tls);
// Stops all sessions. Returns 0 or -3 (could not drain).
int32_t weave_lab_stop(void);
#ifdef __cplusplus
}
#endif
