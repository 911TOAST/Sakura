// SPDX-FileCopyrightText: Copyright 2026 Sakura Project
// SPDX-License-Identifier: GPL-3.0-or-later
// Host regression test for the flush-governor synced-span logic.
//
// IMPORTANT: this extraction ships without git submodules
// (externals/unordered_dense, boost, ...), so image_base.cpp cannot be
// compiled here. The three functions below are VERBATIM copies of
// ImageBase::CanSkipDownload / IsFullySyncedAt / RecordSyncedSpan from
// src/video_core/texture_cache/image_base.cpp (lines 142-206 at audit
// time), with only the member accesses rewritten to a minimal struct.
// They test the governor's safety invariants, not the build. When
// submodules are initialized, prefer linking the real TU and deleting
// the marked section.
//
// Also guards the narrow-barrier fix in vk_render_pass_cache.cpp by
// static source check (run from repo root):
//   grep -A12 'entry_src_stage =' src/video_core/renderer_vulkan/
//     vk_render_pass_cache.cpp  (see docs/VULKAN_BACKEND_AUDIT.md)
//
// Build & run:
//   g++ -std=c++20 tests/flush_governor_span_test.cpp -o /tmp/opencode/fgt && /tmp/opencode/fgt

#include <algorithm>
#include <cstdint>
#include <cstdio>
#include <limits>
#include <vector>

using u64 = std::uint64_t;
using u32 = std::uint32_t;

// ==== begin verbatim logic from image_base.{h,cpp} (member names kept) ====
constexpr std::size_t MaxSyncedSpans = 8;

struct SyncedSpan {
    u64 modification_tick{};
    u64 begin{};
    u64 end{};
    u32 hits{};
};

struct ImageBaseReplica {
    u64 modification_tick{};
    u64 cpu_addr{};
    u64 cpu_addr_end{};
    bool cpu_modified{};
    std::vector<SyncedSpan> synced_spans;

    bool CanSkipDownload(u64 l, u64 r) noexcept {
        for (SyncedSpan& span : synced_spans) {
            if (span.modification_tick != modification_tick) {
                continue;
            }
            if (span.begin <= l && r <= span.end) {
                ++span.hits;
                return true;
            }
        }
        return false;
    }

    [[nodiscard]] bool IsFullySyncedAt(u64 tick) const noexcept {
        if (synced_spans.empty() || cpu_modified) {
            return false;
        }
        for (const SyncedSpan& span : synced_spans) {
            if (span.modification_tick == tick && span.begin <= static_cast<u64>(cpu_addr) &&
                static_cast<u64>(cpu_addr_end) <= span.end) {
                return true;
            }
        }
        return false;
    }

    void RecordSyncedSpan(u64 l, u64 r, u64 tick) noexcept {
        for (SyncedSpan& span : synced_spans) {
            if (span.modification_tick == tick && span.begin <= r && l <= span.end) {
                span.begin = (std::min)(span.begin, l);
                span.end = (std::max)(span.end, r);
                ++span.hits;
                return;
            }
        }
        while (synced_spans.size() >= MaxSyncedSpans) {
            std::size_t victim = synced_spans.size();
            u32 victim_hits = (std::numeric_limits<u32>::max)();
            for (std::size_t i = 0; i < synced_spans.size(); ++i) {
                const u32 hits = synced_spans[i].modification_tick == modification_tick
                                     ? synced_spans[i].hits
                                     : 0U;
                if (hits < victim_hits) {
                    victim_hits = hits;
                    victim = i;
                }
            }
            if (victim == synced_spans.size()) {
                break;
            }
            synced_spans.erase(synced_spans.begin() + static_cast<std::ptrdiff_t>(victim));
        }
        synced_spans.push_back(SyncedSpan{tick, l, r, 1U});
    }
};
// ==== end verbatim logic ====

namespace {
int failures = 0;
void Check(bool cond, const char* what) {
    std::printf("%s: %s\n", cond ? "ok  " : "FAIL", what);
    if (!cond) {
        ++failures;
    }
}
}  // namespace

int main() {
    ImageBaseReplica img;
    img.cpu_addr = 0x1000;
    img.cpu_addr_end = 0x3000;

    // 1. Record then contained / escaping requests, tick still current.
    img.modification_tick = 5;
    img.RecordSyncedSpan(0x1000, 0x2000, 5);
    Check(img.CanSkipDownload(0x1000, 0x1800), "contained request skips");
    Check(img.CanSkipDownload(0x1000, 0x2000), "exact-span request skips");
    Check(!img.CanSkipDownload(0x1000, 0x2001), "request escaping span does not skip");
    Check(!img.CanSkipDownload(0x0fff, 0x1800), "request starting before span does not skip");

    // 2. A GPU modification bumps the tick (MarkModification): spans expire.
    img.modification_tick = 6;
    Check(!img.CanSkipDownload(0x1000, 0x1800), "stale-tick span never skips");

    // 3. Recording contiguous coverage at the new tick fuses to the union.
    img.RecordSyncedSpan(0x1000, 0x2000, 6);
    img.RecordSyncedSpan(0x2000, 0x2800, 6);
    Check(img.CanSkipDownload(0x1800, 0x2400), "fused spans cover the bridge");
    Check(!img.IsFullySyncedAt(6), "partial coverage is not fully synced");

    // 4. Whole-image coverage only counts at the tick with no CpuModified.
    img.RecordSyncedSpan(0x2800, 0x3000, 6);
    Check(img.IsFullySyncedAt(6), "full coverage at tick is fully synced");
    img.cpu_modified = true;
    Check(!img.IsFullySyncedAt(6), "CpuModified blocks fully-synced claim");
    img.cpu_modified = false;
    Check(!img.IsFullySyncedAt(5), "old tick is not fully synced");

    // 5. Churn many disjoint stale spans: cache stays bounded, and a
    //    re-learned current-tick span is usable afterwards.
    for (u64 i = 0; i < 64; ++i) {
        img.RecordSyncedSpan(0x10000 + i * 0x100, 0x10080 + i * 0x100, 1000 + i);
    }
    Check(img.synced_spans.size() <= MaxSyncedSpans, "span cache bounded at MaxSyncedSpans");
    img.RecordSyncedSpan(0x1000, 0x3000, 6);
    Check(img.IsFullySyncedAt(6), "re-learned current span usable after churn");

    std::printf(failures == 0 ? "ALL PASS\n" : "%d FAILURES\n", failures);
    return failures == 0 ? 0 : 1;
}
