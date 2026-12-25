#!/bin/sh
# Host tests for the camera QoS record decoder.
set -eu
cd "$(dirname "$0")/.."
tmp=$(mktemp -d)
trap 'rm -f "$tmp/read"; rmdir "$tmp"' EXIT
cc -std=c11 -O2 -Wall -Wextra -Werror -Iksu_module/exynos2200_perf/native -x c - -ldl -o "$tmp/read" <<'C'
#include <assert.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <errno.h>
#include <limits.h>
#include <sys/types.h>
#include "camera_qos.h"
int main(void) {
    struct {
        struct camera_log_header h;
        unsigned char body[64];
    } msg = { {0}, "\004WNC]QosController\0profile" };
    msg.h = (struct camera_log_header){
        .pid=88, .sec=1796931280, .nsec=951000000, .buffer=0,
        .header=sizeof(msg.h), .len=sizeof("\004WNC]QosController\0profile") };
    size_t n = msg.h.header + msg.h.len;
    const unsigned char *data = (const unsigned char *)&msg;
    assert(camera_qos_record(data, n, 88, 1796931270) > 0);
    assert(camera_qos_record(data, n, 89, 1796931270) == 0);
    assert(camera_qos_record(data, n, 88, 1796931281) == 0);
    assert(camera_qos_record(data, n - 1, 88, 0) < 0);
    assert(camera_qos_record(data, 1, 88, 0) < 0);
    msg.h.buffer = 2;
    assert(camera_qos_record(data, n, 88, 0) == 0);
    msg.h.buffer = 3;
    msg.body[1] = 'X';
    assert(camera_qos_record(data, n, 88, 0) == 0);
    msg.body[1] = 'W';
    msg.body[21] = '\n';
    assert(camera_qos_record(data, n, 88, 0) < 0);
    msg.h.header = 60000;
    assert(camera_qos_record(data, n, 88, 0) < 0);
    assert(camera_qos("88", "1") == 2);
    assert(camera_qos("0", "1") == 2);
}
C
result=$("$tmp/read")
[ "$result" = "1796931280.951 WNC]QosController profile" ]
echo 'PASS camera QoS log PID, timestamp, buffer, tag, record bounds and multiline rejection'
