#pragma once

#include <stdint.h>

namespace nexus {

// llama_pos is signed 32-bit and llama.cpp pads n_ctx to a multiple of 256.
// This is an arithmetic boundary, never an allocation request at startup.
constexpr uint32_t max_context_positions = INT32_MAX & ~255u;

constexpr bool position_available(uint64_t position, uint64_t embedding_rows) {
    return embedding_rows == 0 || position < embedding_rows;
}

constexpr uint32_t initial_context_capacity(uint32_t limit) {
    // Allocation granularity only. Auto mode grows as input and output arrive.
    return limit < 512 ? limit : 512;
}

constexpr uint32_t context_capacity_for(uint32_t current, uint32_t required, uint32_t requested) {
    const uint32_t limit = requested == 0 ? max_context_positions : requested;
    if (required > limit) return 0;
    uint32_t capacity = current != 0 ? current : initial_context_capacity(limit);
    while (capacity < required) {
        // Avoid overflow and respect a manually selected window.
        capacity = capacity > limit / 2 ? limit : capacity * 2;
    }
    return capacity;
}

} // namespace nexus
