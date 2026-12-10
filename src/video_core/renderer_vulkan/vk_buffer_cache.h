// SPDX-FileCopyrightText: Copyright 2026 suyu Emulator Project
// SPDX-License-Identifier: GPL-3.0-or-later

// SPDX-FileCopyrightText: Copyright 2019 yuzu Emulator Project
// SPDX-License-Identifier: GPL-2.0-or-later

#pragma once

#include <atomic>
#include <limits>
#include <span>

#include "video_core/buffer_cache/buffer_cache_base.h"
#include "video_core/buffer_cache/memory_tracker_base.h"
#include "video_core/buffer_cache/usage_tracker.h"
#include "video_core/engines/maxwell_3d.h"
#include "video_core/renderer_vulkan/vk_compute_pass.h"
#include "video_core/renderer_vulkan/vk_scheduler.h"
#include "video_core/renderer_vulkan/vk_staging_buffer_pool.h"
#include "video_core/renderer_vulkan/vk_update_descriptor.h"
#include "video_core/surface.h"
#include "video_core/vulkan_common/vulkan_memory_allocator.h"
#include "video_core/vulkan_common/vulkan_wrapper.h"

namespace Vulkan {

class Device;
class DescriptorPool;
class Scheduler;
struct HostVertexBinding;

class BufferCacheRuntime;

class Buffer : public VideoCommon::BufferBase {
public:
    explicit Buffer(BufferCacheRuntime&, VideoCommon::NullBufferParams null_params);
    explicit Buffer(BufferCacheRuntime& runtime, VAddr cpu_addr_, u64 size_bytes_);

    [[nodiscard]] VkBufferView View(u32 offset, u32 size, VideoCore::Surface::PixelFormat format);

    [[nodiscard]] VkBuffer Handle() const noexcept {
        return *buffer;
    }

    /// True when the region was already accessed by work in the submission still being built.
    /// Such uploads must stay in place instead of moving ahead of earlier reads or writes.
    [[nodiscard]] bool IsRegionUsed(u64 offset, u64 size) const noexcept;

    void MarkUsage(u64 offset, u64 size) noexcept;

    /// Direct host write into the buffer's mapped memory, bypassing the staging buffer,
    /// vkCmdCopyBuffer and the transfer barrier. Only safe when every copy's region is idle:
    /// not used by work in the current submission (IsRegionUsed) and the last submission that
    /// touched the buffer has completed on the GPU (timeline check). Returns false when any
    /// copy cannot be written directly; the caller then falls back to the staging path.
    template <typename Fill>
    bool TryDirectUpload(std::span<const VideoCommon::BufferCopy> copies, Fill&& fill) {
        if (is_null || !buffer.IsHostVisible()) {
            return false;
        }
        if (last_usage_tick != 0 &&
            last_usage_tick > scheduler->GetMasterSemaphore().KnownGpuTick()) {
            return false;
        }
        std::span<u8> mapped = buffer.Mapped();
        for (const VideoCommon::BufferCopy& copy : copies) {
            if (copy.dst_offset + copy.size > mapped.size() ||
                IsRegionUsed(copy.dst_offset, copy.size)) {
                return false;
            }
        }
        for (const VideoCommon::BufferCopy& copy : copies) {
            fill(mapped.data() + copy.dst_offset, copy);
            buffer.Flush(copy.dst_offset, copy.size); // No-op on coherent memory.
            MarkUsage(copy.dst_offset, copy.size);
        }
        return true;
    }

    void ResetUsageTracking() noexcept {
        tracker.Reset();
    }

    /// False when the tracker already holds no ranges, i.e. there is nothing left to reset.
    [[nodiscard]] bool HasUsageTracking() const noexcept {
        return tracker.HasDirtyPages();
    }

    [[nodiscard]] u64 LastUsageTick() const noexcept {
        return last_usage_tick;
    }

    operator VkBuffer() const noexcept {
        return *buffer;
    }

private:
    struct BufferView {
        u32 offset;
        u32 size;
        VideoCore::Surface::PixelFormat format;
        vk::BufferView handle;
    };

    const Device* device{};
    Scheduler* scheduler{};
    vk::Buffer buffer;
    std::vector<BufferView> views;
    VideoCommon::UsageTracker tracker;
    /// Logical tick (submission counter) of the last recorded use of this buffer. Also used to skip
    /// the whole usage bitmap once the submission that recorded it has completed.
    u64 last_usage_tick{};
    bool is_null{};
};

class QuadArrayIndexBuffer;
class QuadStripIndexBuffer;

class BufferCacheRuntime {
    friend Buffer;

    using PrimitiveTopology = Tegra::Engines::Maxwell3D::Regs::PrimitiveTopology;
    using IndexFormat = Tegra::Engines::Maxwell3D::Regs::IndexFormat;

public:
    explicit BufferCacheRuntime(const Device& device_, MemoryAllocator& memory_manager_,
                                Scheduler& scheduler_, StagingBufferPool& staging_pool_,
                                GuestDescriptorQueue& guest_descriptor_queue,
                                ComputePassDescriptorQueue& compute_pass_descriptor_queue,
                                DescriptorPool& descriptor_pool);
    ~BufferCacheRuntime();

    void TickFrame(Common::SlotVector<Buffer>& slot_buffers) noexcept;

    u64 CurrentTick();

    u64 KnownGpuTick();

    void Wait(u64 buffer_tick);

    void Finish();

    u64 GetDeviceLocalMemory() const;

    u64 GetDeviceMemoryUsage() const;

    bool CanReportMemoryUsage() const;

    u32 GetUniformBufferAlignment() const;

    u32 GetStorageBufferAlignment() const;

    [[nodiscard]] StagingBufferRef UploadStagingBuffer(size_t size);

    [[nodiscard]] StagingBufferRef DownloadStagingBuffer(size_t size, bool deferred = false);

    bool CanReorderUpload(Buffer& buffer, std::span<const VideoCommon::BufferCopy> copies);

    void FreeDeferredStagingBuffer(StagingBufferRef& ref);

    void PreCopyBarrier();

    void CopyBuffer(VkBuffer src_buffer, VkBuffer dst_buffer,
                    std::span<const VideoCommon::BufferCopy> copies, bool barrier,
                    bool can_reorder_upload = false);

    void PostCopyBarrier();

    void ClearBuffer(VkBuffer dest_buffer, u32 offset, size_t size, u32 value);

    void BindIndexBuffer(PrimitiveTopology topology, IndexFormat index_format, u32 num_indices,                         u32 base_vertex, VkBuffer buffer, u32 offset, u32 size);

    void BindQuadIndexBuffer(PrimitiveTopology topology, u32 first, u32 count);

    /// Records (or skips) a vkCmdBindIndexBuffer, shared by BindIndexBuffer and the quad
    /// index-buffer binds so every path goes through one dedup. See the member comment for the
    /// epoch guard.
    void RecordIndexBind(VkBuffer buffer, VkDeviceSize offset, VkIndexType type);

    void BindVertexBuffer(u32 index, VkBuffer buffer, u32 offset, u32 size, u32 stride);

    void BindVertexBuffers(VideoCommon::HostBindings<Buffer>& bindings);

    void BindTransformFeedbackBuffer(u32 index, VkBuffer buffer, u32 offset, u32 size);

    void BindTransformFeedbackBuffers(VideoCommon::HostBindings<Buffer>& bindings);

    std::span<u8> BindMappedUniformBuffer([[maybe_unused]] size_t stage,
                                          [[maybe_unused]] u32 binding_index,
                                          u32 size) {
        const StagingBufferRef ref = staging_pool.Request(size, MemoryUsage::Upload);
        BindBuffer(ref.buffer, static_cast<u32>(ref.offset), size);
        return ref.mapped_span;
    }

    void BindUniformBuffer(VkBuffer buffer, u32 offset, u32 size) {
        BindBuffer(buffer, offset, size);
    }

    void BindStorageBuffer(VkBuffer buffer, u32 offset, u32 size,
                           [[maybe_unused]] bool is_written) {
        BindBuffer(buffer, offset, size);
    }

    void BindTextureBuffer(Buffer& buffer, u32 offset, u32 size,
                           VideoCore::Surface::PixelFormat format) {
        guest_descriptor_queue.AddTexelBuffer(buffer.View(offset, size, format));
    }

    bool ShouldLimitDynamicStorageBuffers() const {
        return limit_dynamic_storage_buffers;
    }

    u32 GetMaxDynamicStorageBuffers() const {
        return max_dynamic_storage_buffers;
    }

private:
    void BindBuffer(VkBuffer buffer, u32 offset, u32 size) {
        if (buffer == VK_NULL_HANDLE) {
            guest_descriptor_queue.AddBuffer(buffer, 0, VK_WHOLE_SIZE);
        } else {
            guest_descriptor_queue.AddBuffer(buffer, offset, size);
        }
    }

    void ReserveNullBuffer();
    vk::Buffer CreateNullBuffer();

    const Device& device;
    MemoryAllocator& memory_allocator;
    Scheduler& scheduler;
    StagingBufferPool& staging_pool;
    GuestDescriptorQueue& guest_descriptor_queue;

    std::shared_ptr<QuadArrayIndexBuffer> quad_array_index_buffer;
    std::shared_ptr<QuadStripIndexBuffer> quad_strip_index_buffer;

    vk::Buffer null_buffer;

    std::unique_ptr<Uint8Pass> uint8_pass;
    QuadIndexedPass quad_index_pass;
    std::atomic<u64> copy_regions{};
    std::atomic<u64> copy_batches{};

    // Render-thread state for copies that deliberately omit their own post-copy barrier.
    bool pending_copy_barrier = false;
    bool limit_dynamic_storage_buffers = false;
    u32 max_dynamic_storage_buffers = (std::numeric_limits<u32>::max)();

    // Last-bound index buffer dedup. An identical BindIndexBuffer with no intervening bind is
    // recorded: the driver call is skipped. Guarded by the scheduler's render-pass serial, which
    // is bumped whenever the command stream's bound state is dropped (new command buffer or a
    // blit that rebinds behind the renderer's back), so a stale answer cannot survive there.
    VkBuffer last_bound_index_buffer = VK_NULL_HANDLE;
    VkDeviceSize last_bound_index_offset = 0;
    VkIndexType last_bound_index_type = VK_INDEX_TYPE_MAX_ENUM;
    u64 last_index_bind_epoch = 0;
};

struct BufferCacheParams {
    using Runtime = Vulkan::BufferCacheRuntime;
    using Buffer = Vulkan::Buffer;
    using Async_Buffer = Vulkan::StagingBufferRef;
    using MemoryTracker = VideoCommon::MemoryTrackerBase<Tegra::MaxwellDeviceMemoryManager>;

    static constexpr bool IS_OPENGL = false;
    static constexpr bool HAS_PERSISTENT_UNIFORM_BUFFER_BINDINGS = false;
    static constexpr bool HAS_FULL_INDEX_AND_PRIMITIVE_SUPPORT = false;
    static constexpr bool NEEDS_BIND_UNIFORM_INDEX = false;
    static constexpr bool NEEDS_BIND_STORAGE_INDEX = false;
    static constexpr bool USE_MEMORY_MAPS = true;
    static constexpr bool SEPARATE_IMAGE_BUFFER_BINDINGS = false;
    static constexpr bool USE_MEMORY_MAPS_FOR_UPLOADS = true;
};

using BufferCache = VideoCommon::BufferCache<BufferCacheParams>;

} // namespace Vulkan
