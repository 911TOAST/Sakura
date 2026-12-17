// SPDX-FileCopyrightText: Copyright 2026 suyu Emulator Project
// SPDX-License-Identifier: GPL-3.0-or-later

// SPDX-FileCopyrightText: Copyright 2021 yuzu Emulator Project
// SPDX-License-Identifier: GPL-2.0-or-later

#pragma once

#include <mutex>
#include <atomic>
#include <vector>

#include "common/common_types.h"
#include "video_core/vulkan_common/vulkan_wrapper.h"

namespace Vulkan {

class Device;

class PipelineStatistics {
public:
    explicit PipelineStatistics(const Device& device_);
    void Collect(const Device& device, VkPipeline pipeline);
    void Report() const;
    void RecordCacheHit() noexcept;
    void RecordCacheMiss() noexcept;
    void RecordBuild() noexcept;
    void RecordDroppedDraw() noexcept;
    void ReportCache() const;

    // Pipeline-stutter attribution (see renderer_pipeline_stutter_stats). All durations are in
    // microseconds. Collection is unconditional (one relaxed atomic add per event); only the log
    // output is gated on the setting so logcat stays quiet by default.
    void RecordGraphicsWait(u64 key_hash, u64 wait_us) noexcept;
    void RecordComputeWait(u64 key_hash, u64 wait_us) noexcept;
    /// Runtime cache-miss work done on the render thread (translation + SPIR-V emit + module).
    void RecordRenderWork(bool graphics, u64 work_us) noexcept;
    /// Driver pipeline creation (vkCreateGraphicsPipelines / vkCreateComputePipelines).
    void RecordDriverBuild(bool graphics, u64 build_us) noexcept;
    /// Time from the pipeline request (render thread) to is_built (worker completion).
    void RecordBuildLatency(bool graphics, u64 latency_us) noexcept;
    /// Emit one running-totals line under the [ShaderStutter] tag.
    void ReportStutter() const;

private:
    struct Stats {
        u64 code_size{};
        u64 register_count{};
        u64 sgpr_count{};
        u64 vgpr_count{};
        u64 branches_count{};
        u64 basic_block_count{};
    };
    mutable std::mutex mutex;
    std::vector<Stats> collected_stats;
    std::atomic<u64> cache_hits{};
    std::atomic<u64> cache_misses{};
    std::atomic<u64> cache_builds{};
    std::atomic<u64> dropped_draws{};
    std::atomic<u64> graphics_waits{};
    std::atomic<u64> graphics_wait_us{};
    std::atomic<u64> graphics_wait_max_us{};
    std::atomic<u64> compute_waits{};
    std::atomic<u64> compute_wait_us{};
    std::atomic<u64> compute_wait_max_us{};
    std::atomic<u64> graphics_render_us{};
    std::atomic<u64> graphics_render_max_us{};
    std::atomic<u64> compute_render_us{};
    std::atomic<u64> compute_render_max_us{};
    std::atomic<u64> graphics_driver_us{};
    std::atomic<u64> graphics_driver_max_us{};
    std::atomic<u64> compute_driver_us{};
    std::atomic<u64> compute_driver_max_us{};
    std::atomic<u64> graphics_latency_max_us{};
    std::atomic<u64> compute_latency_max_us{};
    std::atomic<u64> slow_wait_logs{};
};

} // namespace Vulkan
