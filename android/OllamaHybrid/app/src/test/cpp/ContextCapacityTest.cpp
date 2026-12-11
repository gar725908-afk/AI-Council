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
    return 0;
}
