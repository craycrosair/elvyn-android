// Offers the packed ternary maths of elvyn_ternary.h to ggml as a buffer type of its own, the way ggml's own repacked
// weights work. Only libelvyn_fast.so contains this file. The model loader asks every buffer type in turn whether it
// can hold a weight, so other weights go where they always went.
#include <algorithm>

#include "elvyn_ternary.h"
#include "ggml-backend-impl.h"
#include "ggml-cpu-impl.h"
#include "ggml-cpu.h"
#include "ggml-impl.h"
#include "traits.h"

namespace {

ggml_backend_buffer_type_t ternary_buffer_type();

bool is_packed(const ggml_tensor *weights) {
    return weights != nullptr && weights->buffer != nullptr && weights->buffer->buft == ternary_buffer_type();
}

class TernaryWeights : public ggml::cpu::tensor_traits {
public:
    explicit TernaryWeights(int n_scales) : n_scales_(n_scales) {}

    bool work_size(int /*n_threads*/, const ggml_tensor *op, size_t &size) override {
        if (op->op != GGML_OP_MUL_MAT) return false;
        size = elvyn::ternary_input_size(op->src[1]->ne[0], ggml_nrows(op->src[1]));
        return true;
    }

    bool compute_forward(ggml_compute_params *params, ggml_tensor *op) override {
        if (op->op != GGML_OP_MUL_MAT) return false;
        const ggml_tensor *weights = op->src[0];
        const ggml_tensor *input = op->src[1];
        const int64_t n_columns = weights->ne[0];
        const int64_t n_rows = weights->ne[1];
        const int64_t n_inputs = ggml_nrows(input);
        GGML_ASSERT(params->wsize >= elvyn::ternary_input_size(n_columns, n_inputs));

        for (int64_t group = params->ith; 4 * group < n_inputs; group += params->nth) {
            elvyn::ternary_prepare(static_cast<const float *>(input->data), input->nb[1] / sizeof(float), n_columns,
                                   n_inputs, group, params->wdata);
        }

        // Fast and slow cores work side by side, so each takes the next small part when it is done with one.
        const int64_t parts = std::min<int64_t>(n_rows / elvyn::kTernaryRows, params->nth == 1 ? 1 : int64_t{8} * params->nth);
        const auto row_of = [&](int64_t part) { return n_rows / elvyn::kTernaryRows * part / parts * elvyn::kTernaryRows; };
        if (params->ith == 0) ggml_threadpool_chunk_set(params->threadpool, params->nth);
        ggml_barrier(params->threadpool);
        for (int64_t part = params->ith; part < parts; part = ggml_threadpool_chunk_add(params->threadpool, 1)) {
            elvyn::ternary_multiply(n_scales_, weights->data, n_columns, row_of(part), row_of(part + 1), params->wdata,
                                    n_inputs, static_cast<float *>(op->data), op->nb[1] / sizeof(float));
        }
        return true;
    }

private:
    int n_scales_;
};

class TernaryBufferType : public ggml::cpu::extra_buffer_type {
public:
    bool supports_op(ggml_backend_dev_t, const ggml_tensor *op) override {
        const ggml_tensor *weights = op->src[0];
        const ggml_tensor *input = op->src[1];
        return op->op == GGML_OP_MUL_MAT && is_packed(weights) && ggml_n_dims(weights) == 2 &&
               elvyn::ternary_can_pack(weights->type, weights->ne[0], weights->ne[1]) &&
               (input->buffer == nullptr || ggml_backend_buft_is_host(input->buffer->buft)) &&
               input->type == GGML_TYPE_F32 && op->type == GGML_TYPE_F32 && ggml_is_contiguous(input) && ggml_is_contiguous(op);
    }

    ggml::cpu::tensor_traits *get_tensor_traits(const ggml_tensor *op) override {
        if (op->op != GGML_OP_MUL_MAT || !is_packed(op->src[0])) return nullptr;
        return static_cast<ggml::cpu::tensor_traits *>(op->src[0]->extra);
    }
};

void set_tensor(ggml_backend_buffer_t, ggml_tensor *tensor, const void *data, size_t offset, size_t size) {
    static TernaryWeights traits[2] = {TernaryWeights(1), TernaryWeights(2)};
    GGML_ASSERT(offset == 0 && size == ggml_nbytes(tensor));
    tensor->extra = &traits[elvyn::ternary_pack(tensor->type, data, tensor->ne[0], tensor->ne[1], tensor->data) - 1];
}

ggml_backend_buffer_t alloc_buffer(ggml_backend_buffer_type_t type, size_t size) {
    ggml_backend_buffer_t buffer = ggml_backend_buft_alloc_buffer(ggml_backend_cpu_buffer_type(), size);
    if (buffer == nullptr) return nullptr;
    buffer->buft = type;
    buffer->iface.init_tensor = nullptr;
    buffer->iface.set_tensor = set_tensor;
    buffer->iface.get_tensor = nullptr;
    buffer->iface.cpy_tensor = nullptr;
    return buffer;
}

size_t alloc_size(ggml_backend_buffer_type_t, const ggml_tensor *tensor) {
    const bool packed = ggml_n_dims(tensor) == 2 && elvyn::ternary_can_pack(tensor->type, tensor->ne[0], tensor->ne[1]);
    return packed ? elvyn::ternary_packed_size(tensor->ne[0], tensor->ne[1]) : ggml_nbytes(tensor);
}

ggml_backend_buffer_type_t ternary_buffer_type() {
    static TernaryBufferType context;
    static ggml_backend_buffer_type type = [] {
        ggml_backend_buffer_type t{};
        t.iface.get_name = [](ggml_backend_buffer_type_t) { return "ELVYN_TERNARY"; };
        t.iface.alloc_buffer = alloc_buffer;
        t.iface.get_alignment = [](ggml_backend_buffer_type_t) -> size_t { return TENSOR_ALIGNMENT; };
        t.iface.get_alloc_size = alloc_size;
        t.device = ggml_backend_reg_dev_get(ggml_backend_cpu_reg(), 0);
        t.context = static_cast<ggml::cpu::extra_buffer_type *>(&context);
        return t;
    }();
    return &type;
}

// Runs when the library is opened, before the engine asks it for its buffer types.
[[gnu::constructor]] void add_ternary_buffer_type() {
    auto &types = ggml_backend_cpu_get_extra_buffer_types();
    types.insert(types.begin(), ternary_buffer_type());
}

} // namespace
