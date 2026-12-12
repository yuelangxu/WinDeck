/* WinDeck QR. A musl/Linux filter: UTF-8 on stdin, one "0"/"1" row per line on stdout. */
#include "qrcodegen.h"
#include <unistd.h>
#include <errno.h>

enum { LIMIT = 768, VERSION = 24, SIDE = 4 * VERSION + 17 };
static uint8_t input[LIMIT + 1], data[LIMIT], eci[3];
static uint8_t scratch[qrcodegen_BUFFER_LEN_FOR_VERSION(VERSION)];
static uint8_t qr[sizeof(scratch)];
static char output[SIDE * (SIDE + 1)];

int main(void) {
    size_t n = 0;
    while (n < sizeof(input)) {
        ssize_t k = read(0, input + n, sizeof(input) - n);
        if (k < 0 && errno == EINTR) continue;
        if (k < 0) return 3;
        if (!k) break;
        n += (size_t)k;
    }
    if (n == 0 || n > LIMIT) return 2;
    struct qrcodegen_Segment segs[] = {
        qrcodegen_makeEci(26, eci),
        qrcodegen_makeBytes(input, n, data)
    };
    if (!qrcodegen_encodeSegmentsAdvanced(segs, 2, qrcodegen_Ecc_MEDIUM, 1,
            VERSION, qrcodegen_Mask_AUTO, true, scratch, qr)) return 4;
    int side = qrcodegen_getSize(qr);
    if (side < 21 || side > SIDE) return 5;
    n = 0;
    for (int y = 0; y < side; ++y) {
        for (int x = 0; x < side; ++x)
            output[n++] = qrcodegen_getModule(qr, x, y) ? '1' : '0';
        output[n++] = '\n';
    }
    for (size_t i = 0; i < n;) {
        ssize_t k = write(1, output + i, n - i);
        if (k < 0 && errno == EINTR) continue;
        if (k <= 0) return 6;
        i += (size_t)k;
    }
    return 0;
}
