#include <assert.h>
#include <stdio.h>
#include <string.h>
#include "weave_lab.h"

static int apply(const char *text) {
    return weave_lab_apply((const uint8_t *)text, strlen(text));
}

int main(void) {
    assert(weave_lab_apply(NULL, 0) == -1);
    assert(weave_lab_apply((const uint8_t *)"\xff", 1) == -1);
    int port = apply("MATCH,REJECT");
    assert(port > 0);
    assert(apply("MATCH,unknown") == -1);
    assert(apply("DST-PORT,1,REJECT\nMATCH,DIRECT") == port);
    assert(weave_lab_stop() == 0);
    assert(weave_lab_stop() == 0);
    assert(apply("MATCH,REJECT") > 0);
    assert(weave_lab_stop() == 0);
    puts("BRIDGE C OK");
}
