#include <arpa/inet.h>
#include <assert.h>
#include <sys/time.h>
#include <unistd.h>
#include <stdio.h>
#include <string.h>
#include "weave_lab.h"

static int apply(const char *text) {
    return weave_lab_apply((const uint8_t *)text, strlen(text));
}

static void expect(int fd, const char *message) {
    char reply[64];
    size_t len = strlen(message);
    assert(len <= sizeof(reply));
    assert(recv(fd, reply, len, MSG_WAITALL) == (ssize_t)len);
    assert(memcmp(reply, message, len) == 0);
}

int main(void) {
    assert(weave_lab_apply(NULL, 0) == -1);
    assert(weave_lab_apply((const uint8_t *)"\xff", 1) == -1);
    int port = apply("MATCH,REJECT");
    assert(port > 0);
    char policy[64], request[64];
    snprintf(policy, sizeof(policy), "DST-PORT,%d,DIRECT\nMATCH,REJECT", port);
    assert(apply(policy) == port);
    int fd = socket(AF_INET, SOCK_STREAM, 0);
    assert(fd >= 0);
    struct timeval timeout = {.tv_sec = 5};
    assert(setsockopt(fd, SOL_SOCKET, SO_RCVTIMEO, &timeout, sizeof(timeout)) == 0);
    struct sockaddr_in addr = {.sin_family = AF_INET, .sin_port = htons(port),
                               .sin_addr.s_addr = htonl(INADDR_LOOPBACK)};
    assert(connect(fd, (struct sockaddr *)&addr, sizeof(addr)) == 0);
    int size = snprintf(request, sizeof(request), "CONNECT 127.0.0.1:%d HTTP/1.1\r\n\r\n", port);
    assert(write(fd, request, size) == size);
    expect(fd, "HTTP/1.1 200 Connection Established\r\n\r\n");
    assert(apply("MATCH,REJECT") == port);
    assert(apply("MATCH,unknown") == -1);
    assert(write(fd, request, size) == size);
    assert(shutdown(fd, SHUT_WR) == 0);
    expect(fd, "HTTP/1.1 403 Forbidden\r\n\r\n");
    char last;
    assert(read(fd, &last, 1) == 0);
    close(fd);
    assert(weave_lab_stop() == 0);
    assert(weave_lab_stop() == 0);
    assert(apply("MATCH,REJECT") > 0);
    assert(weave_lab_stop() == 0);
    puts("BRIDGE C OK");
}
