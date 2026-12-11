#include "../../main/cpp/ContextReplay.h"

// Host regression for the exact decode schedule, including prefix reuse.
// A nonzero exit identifies the assertion; no test framework/CRT is required.
int main() {
    const uint32_t ends[] = {440, 441, 442, 443};
    const uint32_t offsets[] = {0, 440, 441, 442};
    const uint32_t sizes[] = {440, 1, 1, 1};
    size_t calls = 0;
    bool same_schedule = true;
    if (!nexus::replay_context_batches(ends, 4, 443, [&](uint32_t offset, uint32_t count) {
        if (calls >= 4 || offset != offsets[calls] || count != sizes[calls]) same_schedule = false;
        ++calls;
        return true;
    }) || !same_schedule || calls != 4) return 1;

    // Reusing 439 tokens would split the original 440-token prefill. Reprocess
    // that entire block so the fresh logits have the same computation history.
    if (nexus::reusable_context_prefix(ends, 4, 439) != 0) return 2;
    if (nexus::reusable_context_prefix(ends, 4, 440) != 440) return 3;
    if (nexus::reusable_context_prefix(ends, 4, 442) != 442) return 4;
    if (nexus::reusable_context_prefix(ends, 4, 900) != 443) return 5;

    const uint32_t long_ends[] = {512, 1024, 1025};
    if (nexus::reusable_context_prefix(long_ends, 3, 1023) != 512) return 6;
    if (nexus::reusable_context_prefix(long_ends, 3, 1024) != 1024) return 7;
    if (nexus::reusable_context_prefix(nullptr, 0, 12) != 0) return 8;

    calls = 0;
    if (!nexus::replay_context_batches(nullptr, 0, 0, [&](uint32_t, uint32_t) {
        ++calls;
        return true;
    }) || calls != 0) return 9;

    calls = 0;
    if (nexus::replay_context_batches(ends, 4, 443, [&](uint32_t, uint32_t) {
        ++calls;
        return calls != 2;
    }) || calls != 2) return 10; // cancellation/error stops replay immediately

    if (nexus::replay_context_batches(ends, 3, 443, [](uint32_t, uint32_t) { return true; })) return 11;
    if (nexus::replay_context_batches(ends, 4, 442, [](uint32_t, uint32_t) { return true; })) return 12;
    const uint32_t duplicate_ends[] = {4, 4};
    if (nexus::replay_context_batches(duplicate_ends, 2, 4, [](uint32_t, uint32_t) { return true; })) return 13;
    return 0;
}
