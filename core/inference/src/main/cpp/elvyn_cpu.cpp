#include "elvyn_cpu.h"

#include <cstring>

#include "ggml-backend.h"

#if defined(__aarch64__)
#include <asm/hwcap.h>
#include <sys/auxv.h>
#endif

namespace elvyn {
namespace {

ggml_backend_reg_t cpu() { return ggml_backend_reg_by_name("CPU"); }

} // namespace

bool can_use_fast_cpu() {
#if defined(__aarch64__)
    // What -march=armv8.2-a+dotprod+fp16 lets the compiler use. The kernel reports only what every core can do.
    constexpr unsigned long needed =
            HWCAP_ASIMDDP | HWCAP_FPHP | HWCAP_ASIMDHP | HWCAP_ATOMICS | HWCAP_ASIMDRDM | HWCAP_CRC32;
    return (getauxval(AT_HWCAP) & needed) == needed;
#else
    return false;
#endif
}

bool use_fast_cpu(const std::string &library) {
    const ggml_backend_reg_t built_in = cpu();
    const ggml_backend_reg_t fast = ggml_backend_load(library.c_str());
    if (fast == nullptr) return false;
    if (built_in != nullptr) ggml_backend_unload(built_in);
    return true;
}

bool kleidiai_in_use() {
    const ggml_backend_reg_t reg = cpu();
    if (reg == nullptr) return false;
    const auto get_features = reinterpret_cast<ggml_backend_get_features_t>(
            ggml_backend_reg_get_proc_address(reg, "ggml_backend_get_features"));
    if (get_features == nullptr) return false;
    for (const ggml_backend_feature *f = get_features(reg); f->name != nullptr; ++f) {
        if (std::strcmp(f->name, "KLEIDIAI") == 0) return true;
    }
    return false;
}

} // namespace elvyn
