// time.c: nanoseconds and cycles per call of the 10-bit filters for every pair of filter positions, C and assembly
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <time.h>
#include "libavutil/cpu.h"
#include "libavcodec/hevc/dsp.h"
static double now(void) { struct timespec t; clock_gettime(CLOCK_MONOTONIC_RAW, &t); return t.tv_sec * 1e9 + t.tv_nsec; }
static double ghz(void)
{
    double best = 1e9;
    for (int i = 0; i < 20; i++) {
        double t = now(); long n = 100000;
        __asm__ volatile("1: add x9, x9, #1\n add x9, x9, #1\n add x9, x9, #1\n add x9, x9, #1\n add x9, x9, #1\n add x9, x9, #1\n add x9, x9, #1\n add x9, x9, #1\n subs %0, %0, #1\n b.ne 1b" : "+r"(n) :: "x9", "cc");
        t = now() - t; if (t < best) best = t;
    }
    return 800000 / best;
}
static uint16_t src[200 * 200]; static int16_t dst[64 * 64], s2[64 * 64];
int main(int argc, char **argv)
{
    static HEVCDSPContext c, a; const char *name = argc > 1 ? argv[1] : "";
    av_force_cpu_flags(0); ff_hevc_dsp_init(&c, 10); av_force_cpu_flags(-1); ff_hevc_dsp_init(&a, 10);
    for (int i = 0; i < 40000; i++) src[i] = rand() & 1023;
    double g = ghz(); printf("CLOCK,%s,%.2f\n", name, g);
    static const int idx[] = { 1, 3, 5, 7 }, size[] = { 4, 8, 16, 32 };
    for (int luma = 1; luma >= 0; luma--) for (int type = 0; type < 4; type++) for (int k = 0; k < 4; k++) for (int my = 0; my < 4; my++) for (int mx = 0; mx < 4; mx++) {
        int n = size[k], i = idx[k], v = !!my, h = !!mx; double t[2];
        if (!luma && (mx > 1 || my > 1)) continue;
        for (int w = 0; w < 2; w++) {
            HEVCDSPContext *d = w ? &a : &c; double best = 1e18; int reps = 20000 / (n * n) + 4; const uint8_t *s = (uint8_t *)(src + 200 * 8 + 8);
            if (w == 0 && strcmp(name, "asm9")) { t[0] = 0; continue; }
            for (int r = 0; r < 60; r++) {
                double b = now();
                for (int q = 0; q < reps; q++)
                    if (type == 0) (luma ? d->put_hevc_qpel : d->put_hevc_epel)[i][v][h](dst, s, 400, n, mx, my, n);
                    else if (type == 1) (luma ? d->put_hevc_qpel_uni : d->put_hevc_epel_uni)[i][v][h]((uint8_t *)dst, 128, s, 400, n, mx, my, n);
                    else if (type == 2) (luma ? d->put_hevc_qpel_uni_w : d->put_hevc_epel_uni_w)[i][v][h]((uint8_t *)dst, 128, s, 400, n, 6, 70, 3, mx, my, n);
                    else (luma ? d->put_hevc_qpel_bi : d->put_hevc_epel_bi)[i][v][h]((uint8_t *)dst, 128, s, 400, s2, n, mx, my, n);
                b = (now() - b) / reps; if (b < best) best = b;
            }
            t[w] = best;
        }
        printf("TIME,%s,%s%s,%d,%d,%d,%.1f,%.1f,%.0f\n", name, luma ? "qpel" : "epel", (const char *[]){ "", "_uni", "_uni_w", "_bi" }[type], n, mx, my, t[0], t[1], t[1] * g);
    }
}
