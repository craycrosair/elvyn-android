#include "elvyn_ternary.h"

#include <algorithm>
#include <cmath>

#if defined(__ARM_NEON) && defined(__ARM_FEATURE_DOTPROD) && defined(__ARM_FEATURE_FP16_VECTOR_ARITHMETIC)
#include <arm_neon.h>
#define ELVYN_TERNARY_NEON 1
#endif

#define GGML_COMMON_DECL_CPP
#include "ggml-common.h"

namespace elvyn {
namespace {

constexpr int kColumns = 128;   // of one block; up to this many columns share one scale per row
constexpr int kInputColumns = 64; // columns that share one scale per input
constexpr int kInputs = 4;
constexpr int kInputBlocks = kColumns / kInputColumns;
constexpr int kStep = 16; // columns of one step of the inner loop
constexpr int kHalf = 4;  // rows whose results fit one register

/**
 * Eight rows of 128 weights, each stored as 0, 1 or 2 for -1, 0 or +1.
 *
 * bits[step][half] covers rows 4 * half to 4 * half + 3 and columns 16 * step to 16 * step + 15. Its byte 4 * row + c
 * holds columns c, c + 4, c + 8 and c + 12 of that row, two bits each, the lowest first.
 */
template <int kScales> struct PackedWeights {
    ggml_fp16_t scale[kScales][kTernaryRows];
    uint8_t bits[kColumns / kStep][kTernaryRows / kHalf][16];
};

/**
 * Up to four inputs of 128 columns, rounded to 8 bits. Inputs that do not exist are zero.
 *
 * `values` holds four columns of input 0, the same four of input 1, and so on. A single input, which is what writing a
 * reply needs, is in one piece at the start instead.
 */
struct PreparedInputs {
    float scale[kInputBlocks][kInputs];
    int32_t sum[kInputBlocks][kInputs];
    int8_t values[kColumns * kInputs];

    static int place(int column, int input, int count) {
        return count == 1 ? column : (column / 4 * kInputs + input) * 4 + column % 4;
    }
};

struct Block {
    uint8_t codes[kColumns];
    ggml_fp16_t scale[2];
};

void unpack(ggml_type type, const void *row, int64_t block, Block &out) {
    if (type == GGML_TYPE_Q2_0) {
        const block_q2_0 *b = static_cast<const block_q2_0 *>(row) + 2 * block;
        for (int j = 0; j < kColumns; ++j) {
            out.codes[j] = (b[j / QK2_0].qs[(j % QK2_0) / 4] >> (2 * (j % 4))) & 3;
        }
        out.scale[0] = b[0].d;
        out.scale[1] = b[1].d;
        return;
    }
    // Base 3: five weights in a byte, spread over runs of 16 and 8 bytes, and four in each of the last two bytes.
    const block_ptq1_0 *b = static_cast<const block_ptq1_0 *>(row) + block;
    constexpr uint8_t kPower[5] = {1, 3, 9, 27, 81};
    const auto digit = [&](uint8_t byte, int n) {
        return static_cast<uint8_t>((static_cast<uint8_t>(byte * kPower[n]) * 3) >> 8);
    };
    uint8_t *code = out.codes;
    size_t at = 0;
    for (const size_t run : {size_t{32}, size_t{16}, size_t{8}}) {
        for (; at + run <= sizeof(b->qs); at += run) {
            for (int n = 0; n < 5; ++n) {
                for (size_t i = 0; i < run; ++i) *code++ = digit(b->qs[at + i], n);
            }
        }
    }
    for (int n = 0; n < 4; ++n) {
        for (const uint8_t byte : b->qh) *code++ = digit(byte, n);
    }
    out.scale[0] = out.scale[1] = b->d;
}

template <int kScales>
void pack(ggml_type type, const void *weights, int64_t n_columns, int64_t n_rows, void *packed) {
    auto *out = static_cast<PackedWeights<kScales> *>(packed);
    const size_t row_bytes = ggml_row_size(type, n_columns);
    Block block;
    for (int64_t first = 0; first < n_rows; first += kTernaryRows) {
        for (int64_t b = 0; b < n_columns / kColumns; ++b, ++out) {
            *out = {};
            for (int r = 0; r < kTernaryRows; ++r) {
                unpack(type, static_cast<const char *>(weights) + (first + r) * row_bytes, b, block);
                for (int s = 0; s < kScales; ++s) out->scale[s][r] = block.scale[s];
                for (int j = 0; j < kColumns; ++j) {
                    const int in_step = j % kStep;
                    out->bits[j / kStep][r / kHalf][4 * (r % kHalf) + in_step % 4] |= block.codes[j] << (2 * (in_step / 4));
                }
            }
        }
    }
}

#ifdef ELVYN_TERNARY_NEON

template <int kCount, int kLane>
inline void add_input(int32x4_t (&acc)[kCount][2], const uint8x16_t (&w)[2][4], const int8x16_t (&y)[4]) {
    if constexpr (kLane < kCount) {
        for (int half = 0; half < 2; ++half) {
            for (int g = 0; g < 4; ++g) {
                acc[kLane][half] = vdotq_laneq_s32(acc[kLane][half], vreinterpretq_s8_u8(w[half][g]), y[g], kLane);
            }
        }
        add_input<kCount, kLane + 1>(acc, w, y);
    }
}

/** Rounds 64 inputs and returns their scale. */
inline float round_inputs(const float *x, int8_t *rounded) {
    float32x4_t peaks = vdupq_n_f32(0.0f);
    for (int j = 0; j < kInputColumns; j += 4) peaks = vmaxq_f32(peaks, vabsq_f32(vld1q_f32(x + j)));
    const float scale = vmaxvq_f32(peaks) / 127.0f;
    const float inverse = scale != 0.0f ? 1.0f / scale : 0.0f;
    const auto eight = [&](const float *from) {
        return vqmovn_s16(vcombine_s16(vqmovn_s32(vcvtaq_s32_f32(vmulq_n_f32(vld1q_f32(from), inverse))),
                                       vqmovn_s32(vcvtaq_s32_f32(vmulq_n_f32(vld1q_f32(from + 4), inverse)))));
    };
    for (int j = 0; j < kInputColumns; j += 8) vst1_s8(rounded + j, eight(x + j));
    return scale;
}

/**
 * Eight rows and one input, 64 columns. The four columns that belong together sit in one lane of the input.
 *
 * Two of the four groups of weights stay where they are in their byte, 4 or 16 times too large, and are summed on their
 * own. Dividing the sums at the end takes far fewer steps than moving every weight.
 */
inline void multiply_single(int32x4_t (&acc)[2], const uint8_t (*bits)[kTernaryRows / kHalf][16], const int8_t *values, int32_t sum) {
    const uint8x16_t low = vdupq_n_u8(3), second = vdupq_n_u8(3 << 2), third = vdupq_n_u8(3 << 4);
    int32x4_t fours[2], sixteens[2];
    for (int half = 0; half < 2; ++half) {
        acc[half] = vdupq_n_s32(-sum); // The weights are one too high, which adds the sum of the inputs to every result.
        fours[half] = sixteens[half] = vdupq_n_s32(0);
    }
    for (int step = 0; step < kInputColumns / kStep; ++step) {
        const int8x16_t y = vld1q_s8(values + step * kStep);
        for (int half = 0; half < 2; ++half) {
            const uint8x16_t v = vld1q_u8(bits[step][half]);
            acc[half] = vdotq_laneq_s32(acc[half], vreinterpretq_s8_u8(vandq_u8(v, low)), y, 0);
            fours[half] = vdotq_laneq_s32(fours[half], vreinterpretq_s8_u8(vandq_u8(v, second)), y, 1);
            sixteens[half] = vdotq_laneq_s32(sixteens[half], vreinterpretq_s8_u8(vandq_u8(v, third)), y, 2);
            acc[half] = vdotq_laneq_s32(acc[half], vreinterpretq_s8_u8(vshrq_n_u8(v, 6)), y, 3);
        }
    }
    for (int half = 0; half < 2; ++half) {
        acc[half] = vsraq_n_s32(vsraq_n_s32(acc[half], fours[half], 2), sixteens[half], 4);
    }
}

template <int kScales, int kCount>
void multiply_rows(const PackedWeights<kScales> *w, const PreparedInputs *y, int64_t n_blocks, float *out, size_t stride) {
    [[maybe_unused]] const uint8x16_t low = vdupq_n_u8(3);
    float32x4_t total[kCount][2];
    for (auto &t : total) t[0] = t[1] = vdupq_n_f32(0.0f);

    for (int64_t b = 0; b < n_blocks; ++b, ++w, ++y) {
        __builtin_prefetch(w + 4);
        for (int s = 0; s < kScales; ++s) {
            float32x4_t part[kCount][2];
            for (auto &p : part) p[0] = p[1] = vdupq_n_f32(0.0f);
            for (int k = s * kInputBlocks / kScales; k < (s + 1) * kInputBlocks / kScales; ++k) {
                constexpr int kSteps = kInputColumns / kStep;
                int32x4_t acc[kCount][2];
                if constexpr (kCount == 1) {
                    multiply_single(acc[0], w->bits + k * kSteps, y->values + k * kInputColumns, y->sum[k][0]);
                } else {
                    for (int i = 0; i < kCount; ++i) acc[i][0] = acc[i][1] = vdupq_n_s32(-y->sum[k][i]);
                    for (int at = k * kSteps; at < (k + 1) * kSteps; ++at) {
                        uint8x16_t bits[2][4];
                        for (int half = 0; half < 2; ++half) {
                            const uint8x16_t v = vld1q_u8(w->bits[at][half]);
                            bits[half][0] = vandq_u8(v, low);
                            bits[half][1] = vandq_u8(vshrq_n_u8(v, 2), low);
                            bits[half][2] = vandq_u8(vshrq_n_u8(v, 4), low);
                            bits[half][3] = vshrq_n_u8(v, 6);
                        }
                        const int8_t *values = y->values + at * kStep * kInputs;
                        add_input<kCount, 0>(acc, bits, {vld1q_s8(values), vld1q_s8(values + 16), vld1q_s8(values + 32), vld1q_s8(values + 48)});
                    }
                }
                for (int i = 0; i < kCount; ++i) {
                    const float32x4_t scale = vdupq_n_f32(y->scale[k][i]);
                    part[i][0] = vfmaq_f32(part[i][0], vcvtq_f32_s32(acc[i][0]), scale);
                    part[i][1] = vfmaq_f32(part[i][1], vcvtq_f32_s32(acc[i][1]), scale);
                }
            }
            const float16x8_t scale = vreinterpretq_f16_u16(vld1q_u16(w->scale[s]));
            for (int i = 0; i < kCount; ++i) {
                total[i][0] = vfmaq_f32(total[i][0], part[i][0], vcvt_f32_f16(vget_low_f16(scale)));
                total[i][1] = vfmaq_f32(total[i][1], part[i][1], vcvt_high_f32_f16(scale));
            }
        }
    }
    for (int i = 0; i < kCount; ++i) {
        vst1q_f32(out + i * stride, total[i][0]);
        vst1q_f32(out + i * stride + 4, total[i][1]);
    }
}

#else

/** Rounds 64 inputs and returns their scale. */
inline float round_inputs(const float *x, int8_t *rounded) {
    float peak = 0.0f;
    for (int j = 0; j < kInputColumns; ++j) peak = std::max(peak, std::fabs(x[j]));
    const float scale = peak / 127.0f;
    const float inverse = scale != 0.0f ? 1.0f / scale : 0.0f;
    for (int j = 0; j < kInputColumns; ++j) rounded[j] = static_cast<int8_t>(std::round(x[j] * inverse));
    return scale;
}

template <int kScales, int kCount>
void multiply_rows(const PackedWeights<kScales> *w, const PreparedInputs *y, int64_t n_blocks, float *out, size_t stride) {
    const ggml_type_traits *f16 = ggml_get_type_traits(GGML_TYPE_F16);
    float total[kCount][kTernaryRows] = {};
    for (int64_t b = 0; b < n_blocks; ++b, ++w, ++y) {
        for (int s = 0; s < kScales; ++s) {
            float scale[kTernaryRows];
            f16->to_float(w->scale[s], scale, kTernaryRows);
            float part[kCount][kTernaryRows] = {};
            for (int k = s * kInputBlocks / kScales; k < (s + 1) * kInputBlocks / kScales; ++k) {
                for (int i = 0; i < kCount; ++i) {
                    for (int r = 0; r < kTernaryRows; ++r) {
                        int32_t acc = -y->sum[k][i];
                        for (int j = k * kInputColumns; j < (k + 1) * kInputColumns; ++j) {
                            const uint8_t byte = w->bits[j / kStep][r / kHalf][4 * (r % kHalf) + j % 4];
                            const int8_t value = y->values[PreparedInputs::place(j, i, kCount)];
                            acc += ((byte >> (2 * (j % kStep / 4))) & 3) * value;
                        }
                        part[i][r] += static_cast<float>(acc) * y->scale[k][i];
                    }
                }
            }
            for (int i = 0; i < kCount; ++i) {
                for (int r = 0; r < kTernaryRows; ++r) total[i][r] += part[i][r] * scale[r];
            }
        }
    }
    for (int i = 0; i < kCount; ++i) std::copy_n(total[i], kTernaryRows, out + i * stride);
}

#endif

template <int kScales>
void multiply(const void *packed, int64_t n_columns, int64_t row_begin, int64_t row_end, const void *prepared,
              int64_t n_inputs, float *out, size_t out_stride) {
    const int64_t n_blocks = n_columns / kColumns;
    const auto *weights = static_cast<const PackedWeights<kScales> *>(packed) + row_begin / kTernaryRows * n_blocks;
    for (int64_t row = row_begin; row < row_end; row += kTernaryRows, weights += n_blocks) {
        const auto *inputs = static_cast<const PreparedInputs *>(prepared);
        for (int64_t i = 0; i < n_inputs; i += kInputs, inputs += n_blocks) {
            float *to = out + i * out_stride + row;
            switch (std::min<int64_t>(kInputs, n_inputs - i)) {
                case 1: multiply_rows<kScales, 1>(weights, inputs, n_blocks, to, out_stride); break;
                case 2: multiply_rows<kScales, 2>(weights, inputs, n_blocks, to, out_stride); break;
                case 3: multiply_rows<kScales, 3>(weights, inputs, n_blocks, to, out_stride); break;
                default: multiply_rows<kScales, 4>(weights, inputs, n_blocks, to, out_stride); break;
            }
        }
    }
}

} // namespace

bool ternary_can_pack(ggml_type type, int64_t n_columns, int64_t n_rows) {
    return (type == GGML_TYPE_Q2_0 || type == GGML_TYPE_PTQ1_0) && n_columns > 0 && n_columns % kColumns == 0 &&
           n_rows > 0 && n_rows % kTernaryRows == 0;
}

size_t ternary_packed_size(int64_t n_columns, int64_t n_rows) {
    return sizeof(PackedWeights<2>) * static_cast<size_t>(n_columns / kColumns * (n_rows / kTernaryRows));
}

int ternary_pack(ggml_type type, const void *weights, int64_t n_columns, int64_t n_rows, void *packed) {
    bool one_scale = true;
    if (type == GGML_TYPE_Q2_0) {
        const auto *b = static_cast<const block_q2_0 *>(weights);
        for (int64_t i = 0; i < n_rows * n_columns / QK2_0 && one_scale; i += 2) one_scale = b[i].d == b[i + 1].d;
    }
    if (one_scale) {
        pack<1>(type, weights, n_columns, n_rows, packed);
        return 1;
    }
    pack<2>(type, weights, n_columns, n_rows, packed);
    return 2;
}

size_t ternary_input_size(int64_t n_columns, int64_t n_inputs) {
    return sizeof(PreparedInputs) * static_cast<size_t>(n_columns / kColumns * ((n_inputs + kInputs - 1) / kInputs));
}

void ternary_prepare(const float *inputs, size_t input_stride, int64_t n_columns, int64_t n_inputs, int64_t group, void *prepared) {
    const int64_t n_blocks = n_columns / kColumns;
    auto *out = static_cast<PreparedInputs *>(prepared) + group * n_blocks;
    const auto count = static_cast<int>(std::min<int64_t>(kInputs, n_inputs - group * kInputs));
    for (int64_t b = 0; b < n_blocks; ++b, ++out) {
        *out = {};
        for (int i = 0; i < count; ++i) {
            const float *x = inputs + (group * kInputs + i) * input_stride + b * kColumns;
            for (int k = 0; k < kInputBlocks; ++k, x += kInputColumns) {
                int8_t rounded[kInputColumns];
                const float scale = round_inputs(x, rounded);
                int32_t sum = 0;
                for (int j = 0; j < kInputColumns; ++j) {
                    out->values[PreparedInputs::place(k * kInputColumns + j, i, count)] = rounded[j];
                    sum += rounded[j];
                }
                out->scale[k][i] = scale;
                out->sum[k][i] = sum;
            }
        }
    }
}

void ternary_multiply(int n_scales, const void *packed, int64_t n_columns, int64_t row_begin, int64_t row_end,
                      const void *prepared, int64_t n_inputs, float *out, size_t out_stride) {
    if (n_scales == 1) {
        multiply<1>(packed, n_columns, row_begin, row_end, prepared, n_inputs, out, out_stride);
    } else {
        multiply<2>(packed, n_columns, row_begin, row_end, prepared, n_inputs, out, out_stride);
    }
}

} // namespace elvyn
