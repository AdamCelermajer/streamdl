// SHA-1 with the instructions of ARMv8, for 32-bit programs on such a processor (Rust has them there
// only in its nightly versions). The caller has asked the system for them: see armv8.rs.
#include <arm_neon.h>
#include <stddef.h>

void streamdl_sha1_armv8(uint32_t state[5], const uint8_t *block, size_t blocks) {
    static const uint32_t K[4] = {0x5a827999, 0x6ed9eba1, 0x8f1bbcdc, 0xca62c1d6};
    uint32x4_t abcd = vld1q_u32(state);
    uint32_t e = state[4];
    for (; blocks > 0; blocks--, block += 64) {
        uint32x4_t w[4], s = abcd;
        uint32_t f = e;
        for (int i = 0; i < 4; i++) w[i] = vreinterpretq_u32_u8(vrev32q_u8(vld1q_u8(block + 16 * i)));
        // Four of the 80 rounds at a time.
#pragma clang loop unroll(full)
        for (int i = 0; i < 20; i++) {
            if (i >= 4) w[i % 4] = vsha1su1q_u32(vsha1su0q_u32(w[i % 4], w[(i + 1) % 4], w[(i + 2) % 4]), w[(i + 3) % 4]);
            uint32x4_t k = vaddq_u32(w[i % 4], vdupq_n_u32(K[i / 5]));
            uint32_t next = vsha1h_u32(vgetq_lane_u32(s, 0));
            s = i < 5 ? vsha1cq_u32(s, f, k) : i / 5 == 2 ? vsha1mq_u32(s, f, k) : vsha1pq_u32(s, f, k);
            f = next;
        }
        abcd = vaddq_u32(abcd, s);
        e += f;
    }
    vst1q_u32(state, abcd);
    state[4] = e;
}
