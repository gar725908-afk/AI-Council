#pragma once

#include <stdint.h>

namespace nexus {

constexpr uint32_t initial_context_capacity(uint32_t limit) {
    // Allocation granularity, never the model's limit. The caller retains the
    // complete GGUF context window and grows this allocation when it is needed.
    return limit < 512 ? limit : 512;
}

constexpr uint32_t context_capacity_for(uint32_t current, uint32_t required, uint32_t limit) {
    if (required > limit) return 0;
    uint32_t capacity = current != 0 ? current : initial_context_capacity(limit);
    while (capacity < required) {
        // Avoid overflow and allocate the exact model limit for the final block.
        capacity = capacity > limit / 2 ? limit : capacity * 2;
    }
    return capacity;
}

} // namespace nexus
