// SPDX-FileCopyrightText: Copyright 2026 suyu Emulator Project
// SPDX-License-Identifier: GPL-3.0-or-later

// SPDX-FileCopyrightText: Copyright 2021 yuzu Emulator Project
// SPDX-License-Identifier: GPL-2.0-or-later

#include <string_view>

#include <fmt/ranges.h>

#include "common/common_types.h"
#include "common/logging.h"
#include "common/settings.h"
#include "video_core/renderer_vulkan/pipeline_statistics.h"
#include "video_core/vulkan_common/vulkan_device.h"
#include "video_core/vulkan_common/vulkan_wrapper.h"

namespace Vulkan {

using namespace std::string_view_literals;

namespace {

// A wait shorter than this does not register as a visible hitch and is only counted.
constexpr u64 kSlowWaitThresholdUs = 2'000;
// Cap the per-wait slow log lines so one pathological title cannot flood logcat.
constexpr u64 kMaxSlowWaitLogs = 64;

void UpdateMax(std::atomic<u64>& target, u64 value) noexcept {
    u64 previous = target.load(std::memory_order_relaxed);
    while (value > previous &&
           !target.compare_exchange_weak(previous, value, std::memory_order_relaxed)) {
    }
}

} // Anonymous namespace

static u64 GetUint64(const VkPipelineExecutableStatisticKHR& statistic) {
    switch (statistic.format) {
    case VK_PIPELINE_EXECUTABLE_STATISTIC_FORMAT_INT64_KHR:
        return static_cast<u64>(statistic.value.i64);
    case VK_PIPELINE_EXECUTABLE_STATISTIC_FORMAT_UINT64_KHR:
        return statistic.value.u64;
    case VK_PIPELINE_EXECUTABLE_STATISTIC_FORMAT_FLOAT64_KHR:
        return static_cast<u64>(statistic.value.f64);
    default:
        return 0;
    }
}

PipelineStatistics::PipelineStatistics(const Device& device_) {}

void PipelineStatistics::RecordCacheHit() noexcept { cache_hits.fetch_add(1, std::memory_order_relaxed); }
void PipelineStatistics::RecordCacheMiss() noexcept { cache_misses.fetch_add(1, std::memory_order_relaxed); }
void PipelineStatistics::RecordBuild() noexcept { cache_builds.fetch_add(1, std::memory_order_relaxed); }
void PipelineStatistics::RecordDroppedDraw() noexcept { dropped_draws.fetch_add(1, std::memory_order_relaxed); }

void PipelineStatistics::ReportCache() const {
    LOG_INFO(Render_Vulkan, "[PipelineCache] hits={} misses={} builds={} dropped_draws={}",
             cache_hits.load(std::memory_order_relaxed), cache_misses.load(std::memory_order_relaxed),
             cache_builds.load(std::memory_order_relaxed), dropped_draws.load(std::memory_order_relaxed));
}

void PipelineStatistics::RecordGraphicsWait(u64 key_hash, u64 wait_us) noexcept {
    graphics_waits.fetch_add(1, std::memory_order_relaxed);
    graphics_wait_us.fetch_add(wait_us, std::memory_order_relaxed);
    UpdateMax(graphics_wait_max_us, wait_us);
    if (wait_us < kSlowWaitThresholdUs ||
        !Settings::values.renderer_pipeline_stutter_stats.GetValue()) {
        return;
    }
    if (slow_wait_logs.fetch_add(1, std::memory_order_relaxed) >= kMaxSlowWaitLogs) {
        return;
    }
    LOG_WARNING(Render_Vulkan,
                "[ShaderStutter] render thread blocked {} us on graphics pipeline 0x{:016x} "
                "(total waits={} total_us={})",
                wait_us, key_hash, graphics_waits.load(std::memory_order_relaxed),
                graphics_wait_us.load(std::memory_order_relaxed));
}

void PipelineStatistics::RecordComputeWait(u64 key_hash, u64 wait_us) noexcept {
    compute_waits.fetch_add(1, std::memory_order_relaxed);
    compute_wait_us.fetch_add(wait_us, std::memory_order_relaxed);
    UpdateMax(compute_wait_max_us, wait_us);
    if (wait_us < kSlowWaitThresholdUs ||
        !Settings::values.renderer_pipeline_stutter_stats.GetValue()) {
        return;
    }
    if (slow_wait_logs.fetch_add(1, std::memory_order_relaxed) >= kMaxSlowWaitLogs) {
        return;
    }
    LOG_WARNING(Render_Vulkan,
                "[ShaderStutter] render thread blocked {} us on compute pipeline 0x{:016x} "
                "(total waits={} total_us={})",
                wait_us, key_hash, compute_waits.load(std::memory_order_relaxed),
                compute_wait_us.load(std::memory_order_relaxed));
}

void PipelineStatistics::RecordRenderWork(bool graphics, u64 work_us) noexcept {
    if (graphics) {
        graphics_render_us.fetch_add(work_us, std::memory_order_relaxed);
        UpdateMax(graphics_render_max_us, work_us);
    } else {
        compute_render_us.fetch_add(work_us, std::memory_order_relaxed);
        UpdateMax(compute_render_max_us, work_us);
    }
}

void PipelineStatistics::RecordDriverBuild(bool graphics, u64 build_us) noexcept {
    if (graphics) {
        graphics_driver_us.fetch_add(build_us, std::memory_order_relaxed);
        UpdateMax(graphics_driver_max_us, build_us);
    } else {
        compute_driver_us.fetch_add(build_us, std::memory_order_relaxed);
        UpdateMax(compute_driver_max_us, build_us);
    }
}

void PipelineStatistics::RecordBuildLatency(bool graphics, u64 latency_us) noexcept {
    if (graphics) {
        UpdateMax(graphics_latency_max_us, latency_us);
    } else {
        UpdateMax(compute_latency_max_us, latency_us);
    }
}

void PipelineStatistics::ReportStutter() const {
    const auto load = [](const std::atomic<u64>& value) {
        return value.load(std::memory_order_relaxed);
    };
    LOG_INFO(Render_Vulkan,
             "[ShaderStutter] totals: waits[graphics={} total_us={} max_us={} | compute={} "
             "total_us={} max_us={}] render_work[graphics_total_us={} graphics_max_us={} | "
             "compute_total_us={} compute_max_us={}] driver_build[graphics_total_us={} "
             "graphics_max_us={} | compute_total_us={} compute_max_us={}] build_latency_max["
             "graphics_us={} compute_us={}] builds={} dropped_draws={} slow_wait_logs={}",
             load(graphics_waits), load(graphics_wait_us), load(graphics_wait_max_us),
             load(compute_waits), load(compute_wait_us), load(compute_wait_max_us),
             load(graphics_render_us), load(graphics_render_max_us), load(compute_render_us),
             load(compute_render_max_us), load(graphics_driver_us), load(graphics_driver_max_us),
             load(compute_driver_us), load(compute_driver_max_us), load(graphics_latency_max_us),
             load(compute_latency_max_us), load(cache_builds), load(dropped_draws),
             load(slow_wait_logs));
}

void PipelineStatistics::Collect(const Device& device, VkPipeline pipeline) {
    const std::vector properties{device.GetLogical().GetPipelineExecutablePropertiesKHR(pipeline)};
    const u32 num_executables{static_cast<u32>(properties.size())};
    for (u32 executable = 0; executable < num_executables; ++executable) {
        const auto statistics{device.GetLogical().GetPipelineExecutableStatisticsKHR(pipeline, executable)};
        if (statistics.empty()) {
            continue;
        }
        Stats stage_stats;
        for (const auto& statistic : statistics) {
            const char* const name{statistic.name};
            if (name == "Binary Size"sv || name == "Code size"sv || name == "Instruction Count"sv) {
                stage_stats.code_size = GetUint64(statistic);
            } else if (name == "Register Count"sv) {
                stage_stats.register_count = GetUint64(statistic);
            } else if (name == "SGPRs"sv || name == "numUsedSgprs"sv) {
                stage_stats.sgpr_count = GetUint64(statistic);
            } else if (name == "VGPRs"sv || name == "numUsedVgprs"sv) {
                stage_stats.vgpr_count = GetUint64(statistic);
            } else if (name == "Branches"sv) {
                stage_stats.branches_count = GetUint64(statistic);
            } else if (name == "Basic Block Count"sv) {
                stage_stats.basic_block_count = GetUint64(statistic);
            }
        }
        std::scoped_lock lock{mutex};
        collected_stats.push_back(stage_stats);
    }
}

void PipelineStatistics::Report() const {
    double num{};
    Stats total;
    {
        std::scoped_lock lock{mutex};
        for (const Stats& stats : collected_stats) {
            total.code_size += stats.code_size;
            total.register_count += stats.register_count;
            total.sgpr_count += stats.sgpr_count;
            total.vgpr_count += stats.vgpr_count;
            total.branches_count += stats.branches_count;
            total.basic_block_count += stats.basic_block_count;
        }
        num = static_cast<double>(collected_stats.size());
    }
    std::string report;
    const auto add = [&](const char* fmt, u64 value) {
        if (value > 0) {
            report += fmt::format(fmt::runtime(fmt), static_cast<double>(value) / num);
        }
    };
    add("Code size:      {:9.03f}\n", total.code_size);
    add("Register count: {:9.03f}\n", total.register_count);
    add("SGPRs:          {:9.03f}\n", total.sgpr_count);
    add("VGPRs:          {:9.03f}\n", total.vgpr_count);
    add("Branches count: {:9.03f}\n", total.branches_count);
    add("Basic blocks:   {:9.03f}\n", total.basic_block_count);

    LOG_INFO(Render_Vulkan,
             "\nAverage pipeline statistics\n"
             "==========================================\n"
             "{}\n",
             report);
}

} // namespace Vulkan
