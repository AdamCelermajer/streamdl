// strict.c: HEVC inter prediction against the C code, stricter than checkasm: every filter position, every width,
// patterns that drive each filter to its limits, and memory that ends exactly where the C code stops reading.
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/mman.h>
#include <setjmp.h>
#include <signal.h>
#include "libavutil/cpu.h"
#include "libavcodec/hevc/dsp.h"
#define N 64
static uint32_t st = 1;
static uint32_t rnd(void) { st ^= st << 13; st ^= st >> 17; st ^= st << 5; return st; }
static HEVCDSPContext c, a;
static const int W[] = { 2, 4, 6, 8, 12, 16, 24, 32, 48, 64 }, H[] = { 2, 4, 6, 8, 12, 16, 64 };
static long calls, bad, newfn, outside;
static sigjmp_buf jb;
static void segv(int n) { siglongjmp(jb, 1); }
static uint8_t *guard(size_t n)   // n usable bytes between two forbidden pages; returns their end
{
    size_t p = 65536, m = (n + p - 1) / p * p;
    uint8_t *b = mmap(NULL, m + 2 * p, PROT_NONE, MAP_PRIVATE | MAP_ANONYMOUS, -1, 0);
    mprotect(b + p, m, PROT_READ | PROT_WRITE);
    return b + p + m;
}
static int pixel(int kind, int x, int y, const int8_t *fx, const int8_t *fy, int tx, int ty, int max)
{
    int s, hi;
    switch (kind) {
    case 0: return rnd() % (max + 1);
    case 1: return rnd() & 1 ? max : 0;
    case 2: return 0;
    case 3: return max;
    default:                            // the pattern that gives sample (0,0) mod taps its largest or smallest value
        s = 1;
        if (fx) s *= fx[((x % tx) + tx) % tx] < 0 ? -1 : 1;
        if (fy) s *= fy[((y % ty) + ty) % ty] < 0 ? -1 : 1;
        hi = (s > 0) ^ (kind == 5);
        return hi ? max : 0;
    }
}
int main(int argc, char **argv)
{
    int depth = argc > 2 ? atoi(argv[2]) : 10, max = (1 << depth) - 1, part = argc > 3 ? atoi(argv[3]) : 0, parts = argc > 4 ? atoi(argv[4]) : 1;
    int slack = argc > 5 ? atoi(argv[5]) : 0;   // pixels that may be read to the right of that
    if (argc > 1) st = atoi(argv[1]) * 2654435761u + 1;
    signal(SIGSEGV, segv); signal(SIGBUS, segv);
    av_force_cpu_flags(0);  ff_hevc_dsp_init(&c, depth);
    av_force_cpu_flags(-1); ff_hevc_dsp_init(&a, depth);
    uint8_t *srcend = guard(2 * 200 * 80), *s2end = guard(2 * N * N), *s1end = guard(2 * N * N);
    static uint16_t d0[(N + 2) * 96], d1[(N + 2) * 96];
    int job = 0;
    for (int luma = 0; luma < 2; luma++) {
        int taps = luma ? 8 : 4, before = taps / 2 - 1, pos = luma ? 4 : 8;
        for (int wi = 0; wi < 10; wi++) for (int hi = 0; hi < 7; hi++) for (int my = 0; my < pos; my++) for (int mx = 0; mx < pos; mx++)
        for (int kind = 0; kind < 6; kind++) for (int type = 0; type < 4; type++) {
            int w = W[wi], h = H[hi], v = !!my, o = !!mx;
            if (job++ / 4 % parts != part) continue;      // all four types stay together
            void *fc, *fa;
#define PICK(t) (luma ? (void *)t.put_hevc_qpel##_x[wi][v][o] : (void *)t.put_hevc_epel##_x[wi][v][o])
#define T(sfx) fc = luma ? (void *)c.put_hevc_qpel##sfx[wi][v][o] : (void *)c.put_hevc_epel##sfx[wi][v][o]; \
               fa = luma ? (void *)a.put_hevc_qpel##sfx[wi][v][o] : (void *)a.put_hevc_epel##sfx[wi][v][o];
            if (type == 0) { T() } else if (type == 1) { T(_uni) } else if (type == 2) { T(_uni_w) } else { T(_bi) }
            if (fc == fa) continue;
            newfn++;
            const int8_t *fx = mx ? luma ? ff_hevc_qpel_filters[mx] : ff_hevc_epel_filters[mx] : NULL;
            const int8_t *fy = my ? luma ? ff_hevc_qpel_filters[my] : ff_hevc_epel_filters[my] : NULL;
            // exactly what the C code reads: w + taps - 1 pixels in h + taps - 1 rows (only the block where a direction has no filter);
            // 4 and 6 wide chroma may read one more to the right, like the 8-bit code
            int l = mx ? before : 0, r = mx ? taps - 1 - before + (taps == 4 && w < 8) : 0, t = my ? before : 0, b = my ? taps - 1 - before : 0;
            int cols = l + w + r + slack, rows = t + h + b;
            for (int side = 0; side < 2; side++) {                    // memory ends right after, or begins right before
                int stride = cols + (side ? 0 : rnd() % 8);
                uint16_t *base = side ? (uint16_t *)(srcend - (2 * 200 * 80 + 65535) / 65536 * 65536)
                                      : (uint16_t *)srcend - ((rows - 1) * stride + cols);
                for (int y = 0; y < rows; y++) for (int x = 0; x < cols; x++) base[y * stride + x] = pixel(kind, x, y, fx, fy, taps, taps, max);
                const uint8_t *src = (uint8_t *)(base + t * stride + l);
                int16_t *s2 = (int16_t *)s2end - ((h - 1) * N + w);
                for (int y = 0; y < h; y++) for (int x = 0; x < w; x++) s2[y * N + x] = kind == 0 ? rnd() % (max + 1) << (14 - depth) : rnd();
                int denom = rnd() % 8, wx = (int)(rnd() % 384) - 128, ox = (int)(rnd() % (kind ? 1024 : 256)) - (kind ? 512 : 128);
                if (kind > 1) { denom = rnd() & 1 ? 7 : 0; wx = rnd() & 1 ? 255 : -128; }
                for (int i = 0; i < (N + 2) * 96; i++) d0[i] = d1[i] = rnd();
                int ds = type ? 80 : N;
                uint16_t *p0 = d0 + ds + 8, *p1 = d1 + ds + 8;
#define PUT(f, d) ((void (*)(int16_t *, const uint8_t *, ptrdiff_t, int, intptr_t, intptr_t, int))f)((int16_t *)d, src, 2 * stride, h, mx, my, w)
#define UNI(f, d) ((void (*)(uint8_t *, ptrdiff_t, const uint8_t *, ptrdiff_t, int, intptr_t, intptr_t, int))f)((uint8_t *)d, 2 * ds, src, 2 * stride, h, mx, my, w)
#define UNW(f, d) ((void (*)(uint8_t *, ptrdiff_t, const uint8_t *, ptrdiff_t, int, int, int, int, intptr_t, intptr_t, int))f)((uint8_t *)d, 2 * ds, src, 2 * stride, h, denom, wx, ox, mx, my, w)
#define BI(f, d) ((void (*)(uint8_t *, ptrdiff_t, const uint8_t *, ptrdiff_t, const int16_t *, int, intptr_t, intptr_t, int))f)((uint8_t *)d, 2 * ds, src, 2 * stride, s2, h, mx, my, w)
                if (sigsetjmp(jb, 1)) {
                    if (outside++ < 10) printf("READS OUTSIDE %s type %d %dx%d mx %d my %d side %d\n", luma ? "qpel" : "epel", type, w, h, mx, my, side);
                    continue;
                }
                if (type == 0) { PUT(fc, p0); PUT(fa, p1); } else if (type == 1) { UNI(fc, p0); UNI(fa, p1); }
                else if (type == 2) { UNW(fc, p0); UNW(fa, p1); } else { BI(fc, p0); BI(fa, p1); }
                calls++;
                if (memcmp(d0, d1, sizeof(d0))) {
                    if (bad++ < 10) for (int i = 0; i < (N + 2) * 96; i++) if (d0[i] != d1[i]) {
                        int k = i - ds - 8;
                        printf("DIFFERS %s type %d %dx%d mx %d my %d kind %d side %d at x %d y %d: C %d new %d (denom %d wx %d ox %d)\n", luma ? "qpel" : "epel", type, w, h, mx, my, kind, side, k % ds, k / ds, d0[i], d1[i], denom, wx, ox);
                        break;
                    }
                }
            }
        }
    }
    printf("seed %s depth %d part %d: %ld calls, %ld wrong, %ld read outside, %ld cases with their own code\n", argc > 1 ? argv[1] : "-", depth, part, calls, bad, outside, newfn);
    return !!(bad + outside);
}
