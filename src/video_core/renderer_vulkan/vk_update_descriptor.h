// SPDX-FileCopyrightText: Copyright 2026 suyu Emulator Project
// SPDX-License-Identifier: GPL-3.0-or-later

// SPDX-FileCopyrightText: Copyright 2019 yuzu Emulator Project
// SPDX-License-Identifier: GPL-2.0-or-later

#pragma once

#include <array>
#include <memory>
#include <variant>
#include "video_core/vulkan_common/vulkan_wrapper.h"

namespace Vulkan {

class Device;
class Scheduler;

union DescriptorUpdateEntry {
    DescriptorUpdateEntry() = default;
    DescriptorUpdateEntry(VkDescriptorImageInfo image_) : raw{} {
        image = image_;
    }
    DescriptorUpdateEntry(VkDescriptorBufferInfo buffer_) : raw{} {
        buffer = buffer_;
    }
    DescriptorUpdateEntry(VkBufferView texel_buffer_) : raw{} {
        texel_buffer = texel_buffer_;
    }
    std::array<u64, 3> raw{};
    std::monostate empty;
    VkDescriptorImageInfo image;
    VkDescriptorBufferInfo buffer;
    VkBufferView texel_buffer;
};

class UpdateDescriptorQueue final {
    // This should be plenty for the vast majority of cases. Most desktop platforms only
    // provide up to 3 swapchain images.
    static constexpr size_t FRAMES_IN_FLIGHT = 8;
    static constexpr size_t FRAME_PAYLOAD_SIZE = 0x20000;
    static constexpr size_t PAYLOAD_SIZE = FRAME_PAYLOAD_SIZE * FRAMES_IN_FLIGHT;

public:
    explicit UpdateDescriptorQueue(const Device& device_);
    ~UpdateDescriptorQueue();

    void TickFrame();
    void Acquire(Scheduler& scheduler, size_t required_entries = 0);

    const DescriptorUpdateEntry* UpdateData() const noexcept {
        return upload_start;
    }

    void RewindToUploadStart() noexcept {
        payload_cursor = const_cast<DescriptorUpdateEntry*>(upload_start);
    }

    // \p layout should be the image's actual current layout when known (e.g. the AFBC rest
    // layout, SHADER_READ_ONLY_OPTIMAL). Mali drivers validate the declared layout against the
    // image's real one; declaring GENERAL for an image resting in a specific optimal layout can
    // fall back to uncompressed paths or emit layout-mismatch handling.
    void AddSampledImage(VkImageView image_view, VkSampler sampler,
                         VkImageLayout layout = VK_IMAGE_LAYOUT_GENERAL) {
        *(payload_cursor++) = VkDescriptorImageInfo{
            .sampler = sampler,
            .imageView = image_view,
            .imageLayout = layout,
        };
    }

    void AddImage(VkImageView image_view,
                  VkImageLayout layout = VK_IMAGE_LAYOUT_GENERAL) {
        *(payload_cursor++) = VkDescriptorImageInfo{
            .sampler = VK_NULL_HANDLE,
            .imageView = image_view,
            .imageLayout = layout,
        };
    }

    void AddBuffer(VkBuffer buffer, VkDeviceSize offset, VkDeviceSize size) {
        *(payload_cursor++) = VkDescriptorBufferInfo{
            .buffer = buffer,
            .offset = offset,
            .range = size,
        };
    }

    void AddTexelBuffer(VkBufferView texel_buffer) {
        *(payload_cursor++) = texel_buffer;
    }

private:
    const Device& device;
    size_t frame_index{0};
    DescriptorUpdateEntry* payload_cursor = nullptr;
    DescriptorUpdateEntry* payload_start = nullptr;
    const DescriptorUpdateEntry* upload_start = nullptr;
    // Heap-allocated: the full payload is ~24 MiB (8 frames * 0x20000 * sizeof(entry)); keeping
    // it inline used to bloat RasterizerVulkan (and every object containing it) by that amount.
    std::unique_ptr<std::array<DescriptorUpdateEntry, PAYLOAD_SIZE>> payload{
        std::make_unique<std::array<DescriptorUpdateEntry, PAYLOAD_SIZE>>()};
};

// TODO: should these be separate classes instead?
using GuestDescriptorQueue = UpdateDescriptorQueue;
using ComputePassDescriptorQueue = UpdateDescriptorQueue;

} // namespace Vulkan
