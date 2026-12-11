#pragma once

#include <stddef.h>
#include <stdint.h>

namespace nexus {

// Reuse only complete original decode batches. Splitting a previously batched
// prompt into a kept prefix + single-token decode changes the backend arithmetic.
inline uint32_t reusable_context_prefix(const uint32_t * batch_ends, size_t count, uint32_t common_tokens) {
    uint32_t keep = 0;
    for (size_t i = 0; i < count && batch_ends[i] <= common_tokens; ++i) keep = batch_ends[i];
    return keep;
}

template <typename Decode>
bool replay_context_batches(const uint32_t * batch_ends, size_t count, uint32_t token_count, Decode decode) {
    uint32_t offset = 0;
    for (size_t i = 0; i < count; ++i) {
        const uint32_t end = batch_ends[i];
        if (end <= offset || end > token_count) return false;
        if (!decode(offset, end - offset)) return false;
        offset = end;
    }
    return offset == token_count;
}

} // namespace nexus
