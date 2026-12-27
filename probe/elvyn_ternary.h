#pragma once

#include <cstddef>
#include <cstdint>

#include "ggml.h"

// Fast maths for models whose weights are only -1, 0 and +1 (ggml types Q2_0 and PTQ1_0) on phones with dot product.
//
// llama.cpp unpacks such a weight every time it is used and handles one row at a time. Here eight rows are packed side
// by side when the model is loaded, so one load feeds eight results, and up to four tokens share the unpacked weights.
// The results are the same as llama.cpp's, up to the rounding of the last bits.
namespace elvyn {

constexpr int kTernaryRows = 8;

// Whether a weight matrix of this shape can be packed.
bool ternary_can_pack(ggml_type type, int64_t n_columns, int64_t n_rows);

// Bytes that the packed weights need at most.
size_t ternary_packed_size(int64_t n_columns, int64_t n_rows);

// Packs the whole matrix. Returns how many scales each row has per 128 columns, 1 or 2, which ternary_multiply needs.
int ternary_pack(ggml_type type, const void *weights, int64_t n_columns, int64_t n_rows, void *packed);

// Bytes that `n_inputs` prepared inputs need.
size_t ternary_input_size(int64_t n_columns, int64_t n_inputs);

// Prepares inputs 4 * group to 4 * group + 3, or fewer at the end. Different groups may be prepared at the same time.
void ternary_prepare(const float *inputs, size_t input_stride, int64_t n_columns, int64_t n_inputs, int64_t group, void *prepared);

// Multiplies rows [row_begin, row_end), both multiples of kTernaryRows, with every prepared input.
// out[i * out_stride + row] receives the result of `row` for input i.
void ternary_multiply(int n_scales, const void *packed, int64_t n_columns, int64_t row_begin, int64_t row_end,
                      const void *prepared, int64_t n_inputs, float *out, size_t out_stride);

} // namespace elvyn
