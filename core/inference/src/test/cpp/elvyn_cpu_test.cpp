// The faster maths library takes over completely when it loads, gives the same results, and is not missed when it does
// not load. On an ARM computer this is the very code phones run; elsewhere it tests the exchange, not ARM's routines.
#include <algorithm>
#include <chrono>
#include <cmath>
#include <cstdio>
#include <string>
#include <vector>

#include "elvyn_cpu.h"
#include "ggml-alloc.h"
#include "ggml-backend.h"
#include "ggml-cpu.h"
#include "ggml.h"

namespace {

int failures = 0;

void check(bool ok, const std::string &name, const std::string &detail = "") {
    std::printf("%s: %s%s%s\n", ok ? "PASS" : "FAIL", name.c_str(), detail.empty() ? "" : " | ", detail.c_str());
    if (!ok) ++failures;
}

struct Result {
    std::vector<float> values;
    double ms = 0;
    bool repacked = false;
};

constexpr int kColumns = 512, kRows = 256, kQuestions = 32;

std::vector<float> numbers(size_t n, unsigned seed) {
    std::vector<float> out(n);
    for (float &v : out) {
        seed = seed * 1103515245u + 12345u;
        v = static_cast<float>((seed >> 16) & 1023) / 512.0f - 1.0f;
    }
    return out;
}

// One matrix product as a model layer does it, with the weights in the layout the library in use likes best.
Result multiply(ggml_type type) {
    ggml_backend_dev_t device = ggml_backend_dev_by_type(GGML_BACKEND_DEVICE_TYPE_CPU);
    ggml_backend_reg_t reg = ggml_backend_dev_backend_reg(device);
    ggml_backend_t backend = ggml_backend_dev_init(device, nullptr);

    const std::vector<float> weights = numbers(kColumns * kRows, 1), question = numbers(kColumns * kQuestions, 2);
    std::vector<char> packed(ggml_row_size(type, kColumns) * kRows);
    ggml_quantize_chunk(type, weights.data(), packed.data(), 0, kRows, kColumns, nullptr);

    const ggml_init_params params{ggml_tensor_overhead() * 8 + ggml_graph_overhead(), nullptr, true};
    ggml_context *weights_ctx = ggml_init(params), *ctx = ggml_init(params);
    ggml_tensor *w = ggml_new_tensor_2d(weights_ctx, type, kColumns, kRows);
    ggml_tensor *q = ggml_new_tensor_2d(ctx, GGML_TYPE_F32, kColumns, kQuestions);
    ggml_tensor *product = ggml_mul_mat(ctx, w, q);

    Result result;
    ggml_backend_buffer_t weights_buffer = nullptr;
    const auto special = reinterpret_cast<ggml_backend_dev_get_extra_bufts_t>(
            ggml_backend_reg_get_proc_address(reg, "ggml_backend_dev_get_extra_bufts"));
    for (ggml_backend_buffer_type_t *type_in_use = special(device); *type_in_use != nullptr; ++type_in_use) {
        // The same question llama.cpp asks: can this product be done with the weights in that kind of memory?
        ggml_backend_buffer_t probe = ggml_backend_buft_alloc_buffer(*type_in_use, 0);
        w->buffer = probe;
        const bool usable = ggml_backend_dev_supports_op(device, product);
        w->buffer = nullptr;
        ggml_backend_buffer_free(probe);
        if (usable) {
            weights_buffer = ggml_backend_alloc_ctx_tensors_from_buft(weights_ctx, *type_in_use);
            result.repacked = true;
            break;
        }
    }
    if (weights_buffer == nullptr) {
        weights_buffer = ggml_backend_alloc_ctx_tensors_from_buft(weights_ctx, ggml_backend_cpu_buffer_type());
    }
    ggml_backend_tensor_set(w, packed.data(), 0, packed.size());

    ggml_cgraph *graph = ggml_new_graph(ctx);
    ggml_build_forward_expand(graph, product);
    ggml_backend_buffer_t buffer = ggml_backend_alloc_ctx_tensors(ctx, backend);
    ggml_backend_tensor_set(q, question.data(), 0, question.size() * sizeof(float));

    constexpr int kTimes = 10;
    const auto start = std::chrono::steady_clock::now();
    bool ok = true;
    for (int i = 0; i < kTimes; ++i) ok = ggml_backend_graph_compute(backend, graph) == GGML_STATUS_SUCCESS && ok;
    result.ms = std::chrono::duration<double, std::milli>(std::chrono::steady_clock::now() - start).count() / kTimes;
    if (ok) {
        result.values.resize(kRows * kQuestions);
        ggml_backend_tensor_get(product, result.values.data(), 0, result.values.size() * sizeof(float));
    }
    ggml_backend_buffer_free(buffer);
    ggml_backend_buffer_free(weights_buffer);
    ggml_free(ctx);
    ggml_free(weights_ctx);
    ggml_backend_free(backend);
    return result;
}

double difference(const std::vector<float> &a, const std::vector<float> &b) {
    if (a.empty() || a.size() != b.size()) return 1;
    double error = 0, size = 0;
    for (size_t i = 0; i < a.size(); ++i) {
        error += (a[i] - b[i]) * (a[i] - b[i]);
        size += b[i] * b[i];
    }
    return size > 0 ? std::sqrt(error / size) : 1;
}

} // namespace

extern "C" int Java_cpu_test(const char *library) {
    const ggml_type types[] = {GGML_TYPE_Q4_K, GGML_TYPE_Q4_0, GGML_TYPE_Q8_0, GGML_TYPE_Q6_K, GGML_TYPE_F16, GGML_TYPE_F32};
    std::vector<Result> before;
    for (const ggml_type type : types) before.push_back(multiply(type));

#if defined(__x86_64__)
    if (!__builtin_cpu_supports("avx2") || !__builtin_cpu_supports("fma")) {
#else
    if (!elvyn::can_use_fast_cpu()) {
#endif
        std::printf("SKIP: this computer cannot run the fast library\n");
        return 0;
    }

    const ggml_backend_reg_t built_in = ggml_backend_reg_by_name("CPU");
    check(!elvyn::use_fast_cpu("libelvyn_not_there.so") && ggml_backend_reg_by_name("CPU") == built_in &&
                  ggml_backend_reg_count() == 1, "a missing library leaves the built-in maths in place");
    check(elvyn::use_fast_cpu(library), "the fast library loads");
    check(ggml_backend_reg_count() == 1 && ggml_backend_dev_count() == 1 && ggml_backend_reg_by_name("CPU") != built_in,
          "it is the only maths left");
    std::printf("KleidiAI: %s\n", elvyn::kleidiai_in_use() ? "yes" : "no");

    for (size_t i = 0; i < std::size(types); ++i) {
        const Result after = multiply(types[i]);
        const double error = difference(after.values, before[i].values);
        char detail[160];
        std::snprintf(detail, sizeof(detail), "error %.5f, built in %.3f ms, fast %.3f ms%s", error, before[i].ms, after.ms,
                      after.repacked ? ", repacked" : "");
        check(error < 0.01, std::string("same result with ") + ggml_type_name(types[i]), detail);
    }
    std::printf("%d failure(s)\n", failures);
    return failures == 0 ? 0 : 1;
}
