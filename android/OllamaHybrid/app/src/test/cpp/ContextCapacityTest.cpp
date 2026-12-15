#include "../../main/cpp/ContextCapacity.h"

// No runtime/framework dependencies: this also runs as a freestanding host
// executable with the NDK clang driver. A nonzero exit identifies the assertion.
int main() {
    using nexus::context_capacity_for;
    using nexus::initial_context_capacity;
    if (initial_context_capacity(32768) == 0 || initial_context_capacity(32768) >= 32768) return 1;
    if (initial_context_capacity(256) != 256) return 2;
    if (context_capacity_for(512, 500, 32768) != 512) return 3;
    const uint32_t first_growth = context_capacity_for(512, 513, 32768);
    if (first_growth < 513 || first_growth > 1024) return 4;
    const uint32_t long_prompt = context_capacity_for(512, 6000, 32768);
    if (long_prompt < 6000 || long_prompt > 8192) return 5;
    if (context_capacity_for(8192, 10000, 10000) != 10000) return 6;
    if (context_capacity_for(8192, 10001, 10000) != 0) return 7;
    if (context_capacity_for(1u << 30, (1u << 30) + 1, 0x7fffffffu) != 0x7fffffffu) return 8;
    if (context_capacity_for(0, 1, 32768) == 0) return 9;
    if (initial_context_capacity(0) != 0) return 10;
    // Zero is the user's automatic mode. A GGUF trained at 4096 must be able
    // to both start a longer prompt and continue a response past that point.
    if (context_capacity_for(4096, 4097, 0) < 4097) return 11;
    if (context_capacity_for(512, 65000, 0) < 65000) return 12;
    if (context_capacity_for(4096, 4097, 4096) != 0) return 13;
    if (context_capacity_for(4096, 4097, 5000) != 5000) return 14;
    if (context_capacity_for(1u << 30, (1u << 30) + 1, 0) != 0x7fffff00u) return 15;
    if (context_capacity_for(512, 0x7fffff01u, 0) != 0) return 16;
    // A real position embedding table (e.g. GPT-2) cannot be indexed beyond
    // its rows. RoPE models have no such tensor, regardless of n_ctx_train.
    if (!nexus::position_available(65536, 0)) return 17;
    if (!nexus::position_available(4095, 4096)) return 18;
    if (nexus::position_available(4096, 4096)) return 19;
    if (context_capacity_for(512, 1, 1000000) != 512) return 20;
    if (context_capacity_for(524288, 999999, 1000000) != 1000000) return 21;
    if (context_capacity_for(1000000, 1000001, 1000000) != 0) return 22;
    if (context_capacity_for(1000000, 1000001, 0) <= 1000000) return 23;
    return 0;
}
