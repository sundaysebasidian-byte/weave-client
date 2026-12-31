#ifndef WEAVE_HTTP_H
#define WEAVE_HTTP_H

#include <stdbool.h>
#include <stddef.h>
#include <stdint.h>
#include <sys/socket.h>

typedef struct WeaveHTTPRequest WeaveHTTPRequest;
typedef bool (*WeaveAddressFilter)(const struct sockaddr *, socklen_t);

// Optional injected transport dependencies for isolated TLS tests. The app uses NULL defaults.
// No setting disables certificate/hostname verification or enables proxy environment variables.
typedef struct {
    const char *certificate_authority_file;
    const char *resolve_entry;
    WeaveAddressFilter address_filter;
    const char *user_agent;
} WeaveHTTPOptions;

typedef enum {
    WEAVE_HTTP_OK,
    WEAVE_HTTP_CANCELLED,
    WEAVE_HTTP_TOO_LARGE,
    WEAVE_HTTP_PRIVATE_ADDRESS,
    WEAVE_HTTP_TLS_FAILED,
    WEAVE_HTTP_TIMEOUT,
    WEAVE_HTTP_FAILED
} WeaveHTTPResult;

WeaveHTTPRequest *weave_http_create(const WeaveHTTPOptions *options);
void weave_http_destroy(WeaveHTTPRequest *request);
void weave_http_cancel(WeaveHTTPRequest *request);
bool weave_http_cancelled(const WeaveHTTPRequest *request);
// Lets the system resolver's answer for a host name be a fake address (198.18.0.0/15), which is what
// another proxy's TUN hands out. Off by default; never for an address literal or the core's own DNS.
void weave_http_allow_fake_ip(WeaveHTTPRequest *request, bool allow);
// Whether this request may connect to the address.
bool weave_http_address_allowed(const WeaveHTTPRequest *request, const struct sockaddr *address, socklen_t length);
// Only perform and read a request on one worker at a time. Cancellation is atomic and concurrent.
WeaveHTTPResult weave_http_perform(WeaveHTTPRequest *request, const char *url, long timeout_ms, const char *resolve_entry);
const uint8_t *weave_http_body(const WeaveHTTPRequest *request);
size_t weave_http_body_size(const WeaveHTTPRequest *request);
long weave_http_status(const WeaveHTTPRequest *request);
const char *weave_http_redirect(const WeaveHTTPRequest *request);
// The last response's subscription headers, or NULL.
const char *weave_http_usage(const WeaveHTTPRequest *request);
const char *weave_http_update_interval(const WeaveHTTPRequest *request);
bool weave_http_is_public_address(const struct sockaddr *address, socklen_t length);
bool weave_http_is_public_ip(const char *literal);

#endif
