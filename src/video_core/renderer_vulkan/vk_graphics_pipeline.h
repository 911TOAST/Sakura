// SPDX-FileCopyrightText: Copyright 2026 suyu Emulator Project
// SPDX-License-Identifier: GPL-3.0-or-later

// SPDX-FileCopyrightText: Copyright 2021 yuzu Emulator Project
// SPDX-License-Identifier: GPL-2.0-or-later

#pragma once

#include <algorithm>
#include <array>
#include <atomic>
#include <condition_variable>
#include <mutex>
#include <shared_mutex>
#include <type_traits>
#include <unordered_map>
#include <vector>

#include "common/thread_worker.h"
#include "shader_recompiler/shader_info.h"
#include "video_core/engines/maxwell_3d.h"
#include "video_core/renderer_vulkan/fixed_pipeline_state.h"
#include "video_core/renderer_vulkan/vk_buffer_cache.h"
#include "video_core/renderer_vulkan/vk_descriptor_pool.h"
#include "video_core/renderer_vulkan/vk_texture_cache.h"
#include "video_core/vulkan_common/vulkan_wrapper.h"

namespace VideoCore {
class ShaderNotify;
}

namespace Vulkan {

struct GraphicsPipelineCacheKey {
    std::array<u64, 6> unique_hashes;
    FixedPipelineState state;

    size_t Hash() const noexcept;

    bool operator==(const GraphicsPipelineCacheKey& rhs) const noexcept;

    bool operator!=(const GraphicsPipelineCacheKey& rhs) const noexcept {
        return !operator==(rhs);
    }

    size_t Size() const noexcept {
        return sizeof(unique_hashes) + state.Size();
    }
};
static_assert(std::has_unique_object_representations_v<GraphicsPipelineCacheKey>);
static_assert(std::is_trivially_copyable_v<GraphicsPipelineCacheKey>);
static_assert(std::is_trivially_constructible_v<GraphicsPipelineCacheKey>);

} // namespace Vulkan

namespace std {
template <>
struct hash<Vulkan::GraphicsPipelineCacheKey> {
    size_t operator()(const Vulkan::GraphicsPipelineCacheKey& k) const noexcept {
        return k.Hash();
    }
};
} // namespace std

namespace Vulkan {

class Device;
class PipelineStatistics;
class RenderPassCache;
class RescalingPushConstant;
class RenderAreaPushConstant;
class Scheduler;

class GraphicsPipeline {
    static constexpr size_t NUM_STAGES = Tegra::Engines::Maxwell3D::Regs::MaxShaderStage;

public:
    explicit GraphicsPipeline(
        Scheduler& scheduler, BufferCache& buffer_cache, TextureCache& texture_cache,
        vk::PipelineCache& pipeline_cache, VideoCore::ShaderNotify* shader_notify,
        const Device& device, DescriptorPool& descriptor_pool,
        GuestDescriptorQueue& guest_descriptor_queue, Common::ThreadWorker* worker_thread,
        PipelineStatistics* pipeline_statistics, RenderPassCache& render_pass_cache,
        const GraphicsPipelineCacheKey& key, std::array<vk::ShaderModule, NUM_STAGES> stages,
        const std::array<const Shader::Info*, NUM_STAGES>& infos,
        std::shared_mutex* cache_lock = nullptr);

    bool HasDynamicVertexInput() const noexcept { return key.state.dynamic_vertex_input; }
    bool SupportsAlphaToCoverage() const noexcept {
        return fragment_has_color0_output;
    }

    bool SupportsAlphaToOne() const noexcept {
        return fragment_has_color0_output;
    }

    bool UsesExtendedDynamicState() const noexcept {
        return key.state.extended_dynamic_state != 0;
    }

    /// Conservative per-attachment write mask for store-op decisions (Scheduler::EndRenderPass):
    /// bit k (0..7) = colour attachment k can receive a fragment write, bit 8 = depth can be
    /// written, bit 9 = stencil can be written. "Conservative" means uncertainty resolves toward
    /// "written": a false positive only costs a store op that could have been elided, while a
    /// false negative would silently drop a real write (STORE_OP_NONE discards it). Dynamic
    /// colour-write-enable state is not tracked, so pipelines using it always report their
    /// attachments as writable.
    [[nodiscard]] u16 AttachmentWriteMask() const noexcept;
    GraphicsPipeline& operator=(GraphicsPipeline&&) noexcept = delete;
    GraphicsPipeline(GraphicsPipeline&&) noexcept = delete;

    GraphicsPipeline& operator=(const GraphicsPipeline&) = delete;
    GraphicsPipeline(const GraphicsPipeline&) = delete;

    void AddTransition(GraphicsPipeline* transition);

    bool Configure(bool is_indexed) {
        return configure_func(this, is_indexed);
    }

    /// Re-checks the guest texture/sampler descriptor handles this pipeline last bound. Constant-
    /// buffer DATA writes do not bump register_epoch (Maxwell3D::CallMethod skips them on purpose,
    /// because they usually only rewrite buffer contents), so a game that swaps just a texture
    /// handle inside a const buffer would otherwise let the draw-state cache rebind the previous
    /// frame's descriptor set. Instead of the full Configure chain this only re-reads the handle
    /// words themselves (a handful of u32 loads) and reports whether any of them moved. Must be
    /// called on the GPU thread, like Configure.
    bool DescriptorHandlesUnchanged() const {
        if (descriptor_handle_addresses.empty()) {
            return true;
        }
        for (size_t i = 0; i < descriptor_handle_addresses.size(); ++i) {
            if (gpu_memory->Read<u32>(descriptor_handle_addresses[i]) !=
                descriptor_handle_values[i]) {
                // Configure repopulates both lists with the fresh handles on the next full pass.
                return false;
            }
        }
        return true;
    }

    [[nodiscard]] GraphicsPipeline* Next(const GraphicsPipelineCacheKey& current_key) noexcept {
        if (key == current_key) {
            return this;
        }
        // Hash-bucketed transition lookup (renderer_pipeline_transition_index pattern): the
        // linear scan used to hash-compare every outgoing edge on every state-changing draw.
        // Buckets keep only indices whose u64 key hash matches, so equality still does the full
        // key comparison and collisions fall through safely.
        const size_t current_hash{current_key.Hash()};
        const auto bucket_it = transition_index.find(current_hash);
        if (bucket_it == transition_index.end()) {
            return nullptr;
        }
        for (const u32 i : bucket_it->second) {
            if (transition_keys[i] == current_key) {
                return transitions[i];
            }
        }
        return nullptr;
    }

    [[nodiscard]] bool IsBuilt() const noexcept {
        return is_built.load(std::memory_order::relaxed);
    }

    /// Block the CALLING (render) thread until the async build finishes. Must never be invoked
    /// from inside a scheduler command lambda on VulkanWorker while a VkCommandBuffer is open.
    void WaitForBuild();

    template <typename Spec>
    static auto MakeConfigureSpecFunc() {
        return [](GraphicsPipeline* pl, bool is_indexed) { return pl->ConfigureImpl<Spec>(is_indexed); };
    }

    void SetEngine(Tegra::Engines::Maxwell3D* maxwell3d_, Tegra::MemoryManager* gpu_memory_) {
        maxwell3d = maxwell3d_;
        gpu_memory = gpu_memory_;
    }

private:
    template <typename Spec>
    bool ConfigureImpl(bool is_indexed);

    void ConfigureDraw(const RescalingPushConstant& rescaling,
                       const RenderAreaPushConstant& render_are);

    void MakePipeline(VkRenderPass render_pass);

    void LinkOptimized();

    void Validate();

    const GraphicsPipelineCacheKey key;
    Tegra::Engines::Maxwell3D* maxwell3d;
    Tegra::MemoryManager* gpu_memory;
    const Device& device;
    TextureCache& texture_cache;
    BufferCache& buffer_cache;
    vk::PipelineCache& pipeline_cache;
    Scheduler& scheduler;
    GuestDescriptorQueue& guest_descriptor_queue;
    std::shared_mutex* cache_lock{};
    /// Runtime statistics used for stutter attribution (wait/driver-build/latency counters).
    PipelineStatistics* stutter_statistics{};

    bool (*configure_func)(GraphicsPipeline*, bool){};

    std::vector<size_t> transition_key_hashes;
    std::vector<GraphicsPipelineCacheKey> transition_keys;
    std::vector<GraphicsPipeline*> transitions;
    std::unordered_map<size_t, std::vector<u32>> transition_index;

    std::array<vk::ShaderModule, NUM_STAGES> spv_modules;

    std::array<Shader::Info, NUM_STAGES> stage_infos;
    std::array<u32, 5> enabled_uniform_buffer_masks{};
    VideoCommon::UniformBufferSizes uniform_buffer_sizes{};
    u32 num_descriptor_entries{};
    size_t num_image_elements{};
    u32 num_textures{};
    /// Guest addresses and last-read values of every texture/sampler descriptor handle word this
    /// pipeline reads out of const buffers, refreshed by ConfigureImpl. See
    /// DescriptorHandlesUnchanged for why the draw-state cache needs them.
    std::vector<GPUVAddr> descriptor_handle_addresses;
    std::vector<u32> descriptor_handle_values;
    bool fragment_has_color0_output{};
    /// Set by ConfigureImpl when this draw samples an active render target and therefore has to
    /// use the framebuffer's GENERAL render pass variant.
    bool uses_general_render_pass{};
    /// Set by ConfigureImpl when the draw is a feedback loop but the device supports
    /// VK_EXT_attachment_feedback_loop_layout, so the compressible feedback variant is used.
    bool uses_feedback_render_pass{};

    vk::DescriptorSetLayout descriptor_set_layout;
    DescriptorAllocator descriptor_allocator;
    vk::PipelineLayout pipeline_layout;
    vk::DescriptorUpdateTemplate descriptor_update_template;
    vk::Pipeline pipeline;
    vk::Pipeline opt_pipeline;
    std::array<vk::Pipeline, 4> gpl_libs;
    VkRenderPass gpl_render_pass{};
    std::atomic<bool> use_opt{false};
    bool gpl_active{false};

    std::condition_variable build_condvar;
    std::mutex build_mutex;
    std::atomic_bool is_built{false};
    bool uses_push_descriptor{false};

    /// Open-addressed ring cache (renderer_descriptor_cache). Accessed only from scheduler
    /// command lambdas on VulkanWorker, like every other DescriptorAllocator::Commit call, so
    /// DescriptorBank stays single-threaded. An entry is reusable only while its guard tick is
    /// still in flight: the allocator cannot recycle (and rewrite) the set until the GPU passes
    /// that tick, so the set still holds the payload the entry was created with. A hit refreshes
    /// both the pool slot's tick and the entry's guard tick to the current submission, otherwise
    /// a later Commit would recycle the set out from under the re-binding draw. Expired entries
    /// are invalidated in place and reused; only when every slot is live does the ring cursor
    /// overwrite the oldest slot, so a burst of new payloads no longer clears the whole cache.
    struct DescriptorSetCacheEntry {
        u64 payload_hash;
        VkDescriptorSet set;
        u64 guard_tick;
        size_t slot_index;
        bool valid;
    };
    static constexpr size_t MAX_DESCRIPTOR_SET_CACHE_ENTRIES = 128;
    std::array<DescriptorSetCacheEntry, MAX_DESCRIPTOR_SET_CACHE_ENTRIES> descriptor_set_cache{};
    size_t descriptor_set_cache_cursor{};
};

} // namespace Vulkan
