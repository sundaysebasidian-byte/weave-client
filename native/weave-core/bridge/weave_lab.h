#pragma once
#include <stddef.h>
#include <stdint.h>

#ifdef __cplusplus
extern "C" {
#endif
// Valid UTF-8 buffer, borrowed for the call. Returns loopback port, -1 for
// invalid input (old policy preserved), -2 for a failed start.
int32_t weave_lab_apply(const uint8_t *bytes, size_t length);
// Stops all sessions. Returns 0 or -3 (could not drain).
int32_t weave_lab_stop(void);
#ifdef __cplusplus
}
#endif
