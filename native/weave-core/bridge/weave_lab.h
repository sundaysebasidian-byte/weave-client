#pragma once
#include <stddef.h>
#include <stdint.h>

#ifdef __cplusplus
extern "C" {
#endif
// Valid UTF-8 buffer, borrowed for the call. Returns loopback port, -1 for
// invalid input (old policy preserved), -2 for a failed start.
int32_t weave_lab_apply(const uint8_t *bytes, size_t length);
// Compile only: 0 valid, positive one-based invalid line, -1 invalid buffer.
// Non-null buffers must be valid readable spans for this call, at most 8 MiB.
// No listener, callback, instance change or ownership transfer.
int32_t weave_lab_check_v1(const uint8_t *bytes, size_t length);
// Optional open_tls failure value only for a refused or unreachable TCP
// endpoint, including a cancelled TCP dial before TLS starts. Never read,
// write or close this marker. Use NULL on TLS timeouts, untrusted peers,
// I/O errors after connect or ambiguous failures.
void *weave_lab_tls_unreachable_v1(void);
// One authenticated connection. Numeric IP and server name are NUL-terminated.
// For a numeric server identity verify its iPAddress SAN and omit SNI.
// Buffers are borrowed for one call. Open returns NULL or the above marker on failure. Read returns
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
// Same check status, with the optional valid v2 callback table for encrypted
// DNS configuration. Table and functions must be valid for the call; none
// are invoked or retained. A null table means the standalone grammar.
int32_t weave_lab_check_tls_v2(const uint8_t *bytes, size_t length, const weave_tls_callbacks *tls);
// Compile-only WCP1 frame (little endian). 0 valid, positive invalid policy
// line, -1 malformed, -2 frame/resource budget, -3 typed materialization or
// non-line policy error. Non-null input/table must be valid readable immutable
// memory for this call. No callback, listener, or instance change.
int32_t weave_lab_check_frame_v1(const uint8_t *bytes, size_t length, const weave_tls_callbacks *tls);
// Compile-only WCP2, same envelope/budget/error codes; kind 2 classical sets
// follow kinds 0/1. No TLS table, no callback or instance change. WCP1 refused.
int32_t weave_lab_check_frame_v2(const uint8_t *bytes, size_t length);
// Reload rules on a running listener. Retain only matching idle TLS streams.
// Use full apply instead if network or TLS trust changes. Same callback lifetime.
// Returns 0, -1 for invalid input or -2 when not running.
int32_t weave_lab_reload_rules_v1(const uint8_t *bytes, size_t length);
// Set an immediate SELECT member by UTF-8 name. Both byte slices are borrowed.
// 1 changed, 0 already selected, -1 invalid input or choice, -2 listener stopped.
// Keeps established TCP and DNS state. A change retires old UDP paths.
int32_t weave_lab_select_v1(const uint8_t *group, size_t group_len, const uint8_t *member, size_t member_len);
// On host memory pressure, release answers and idle TLS. Returns 0 or -2
// if stopped. TLS callbacks may run synchronously and must not re-enter.
int32_t weave_lab_trim_memory_v1(void);
// Tunnel and mixed listener are independent. Serialize access to the handle.
// The host owns routes, device and socket exclusions. Input and output contain
// raw IPv4/IPv6 without the link header, utun prefix or checksum offloading.
typedef struct weave_tun weave_tun;
typedef int32_t (*weave_tun_writer)(void *, const uint8_t *, size_t);
typedef struct {
    size_t active_tcp, active_udp, connecting;
    uint64_t received, emitted, invalid, rejected, overloaded, failed;
    uint64_t tcp_retransmits, tcp_uploaded, tcp_downloaded;
    uint64_t udp_sent, udp_received, udp_dropped, dns_questions, link_control, echo_replies, ignored_multicast;
} weave_tun_stats;
weave_tun *weave_lab_tun_open_v2(const uint8_t *, size_t, const weave_tls_callbacks *, size_t mtu, size_t limit);
#ifdef __ANDROID__
// Borrow the socket before connect. Return 0 only after VpnService.protect
// succeeds. This hook persists across apply. TLS callbacks protect their own sockets.
weave_tun *weave_lab_tun_open_protected_v2(const uint8_t *, size_t, const weave_tls_callbacks *,
                                           size_t mtu, size_t limit, int32_t (*protect_fd)(int));
#endif
// Call before the first packet. Network order, all-zero DNS disables that
// family. Supply IPv4 network base (/16 through /29) and IPv6 /112 base.
// The host reserves and routes these ranges. Returns 0 or -1.
typedef struct {
    uint8_t dns_v4[4], dns_v6[16], pool_v4[4], pool_v6[16], prefix_v4;
} weave_tun_addresses;
int32_t weave_lab_tun_set_addresses_v1(weave_tun *, const weave_tun_addresses *, size_t size);
int32_t weave_lab_tun_apply_v2(weave_tun *, const uint8_t *, size_t, const weave_tls_callbacks *);
// Same trust and network constraints as weave_lab_reload_rules_v1. Returns 0 or -1.
int32_t weave_lab_tun_reload_rules_v1(weave_tun *, const uint8_t *, size_t);
// Same selection semantics. Packet owner only. A null handle returns -1.
int32_t weave_lab_tun_select_v1(weave_tun *, const uint8_t *group, size_t group_len, const uint8_t *member, size_t member_len);
// Packet owner only. Also frees unused queue capacity. Returns 0 or -1.
int32_t weave_lab_tun_trim_memory_v1(weave_tun *);
// One packet and zero timeout, or NULL, 0 and a poll timeout in milliseconds.
// The writer receives borrowed frames and returns 0 on success. Do not re-enter.
// Returns 0, -1 for invalid arguments, -2 on I/O error or -3 on writer error.
int32_t weave_lab_tun_step(weave_tun *, const uint8_t *, size_t, uint32_t, weave_tun_writer, void *);
#ifdef __APPLE__
#if defined(__ENVIRONMENT_MAC_OS_X_VERSION_MIN_REQUIRED__)
// Connected utun control socket only, before the pump starts. On success
// the writer must handle complete UDP reply packets up to 65575 bytes.
int32_t weave_lab_tun_prepare_utun(weave_tun *, int fd);
#endif
#endif
#ifndef _WIN32
// Poll the adapter descriptor and network sockets together. The caller owns fd.
int32_t weave_lab_tun_wait_fd(weave_tun *, int fd, uint32_t, weave_tun_writer, void *);
#else
// Pass WintunGetReadWaitEvent(session). The event remains owned by the session.
int32_t weave_lab_tun_wait_event(weave_tun *, void *event, uint32_t, weave_tun_writer, void *);
#endif
// A separate event reader may wake the owner while it is in step(). Stop that
// reader and release the waker before closing the tunnel.
typedef struct weave_tun_waker weave_tun_waker;
weave_tun_waker *weave_lab_tun_waker(weave_tun *);
int32_t weave_lab_tun_wake(const weave_tun_waker *);
void weave_lab_tun_waker_close(weave_tun_waker *);
int32_t weave_lab_tun_stats_v1(weave_tun *, weave_tun_stats *, size_t size);
void weave_lab_tun_close(weave_tun *);
// Synthetic TLS fixture only. Uses a fresh lab instance, then stops it.
int32_t weave_lab_probe_tls_v2(uint16_t port, const weave_tls_callbacks *tls);
// Stops all sessions. Returns 0 or -3 (could not drain).
int32_t weave_lab_stop(void);
#ifdef __cplusplus
}
#endif
