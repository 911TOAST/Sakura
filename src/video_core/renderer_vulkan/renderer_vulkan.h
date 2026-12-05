// SPDX-FileCopyrightText: Copyright 2025 suyu Emulator Project
// SPDX-License-Identifier: GPL-3.0-or-later

// SPDX-FileCopyrightText: Copyright 2018 yuzu Emulator Project
// SPDX-License-Identifier: GPL-2.0-or-later

#pragma once

#include <chrono>
#include <cstdint>
#include <memory>
#include <string>
#include <variant>

#include "common/dynamic_library.h"
#include "common/drs_policy.h"
#include "core/frontend/framebuffer_layout.h"
#include "video_core/host1x/gpu_device_memory_manager.h"
#include "video_core/renderer_base.h"
#include "video_core/renderer_vulkan/present/frame_gen.h"
#include "video_core/renderer_vulkan/vk_blit_screen.h"
#include "video_core/renderer_vulkan/vk_present_manager.h"
#include "video_core/renderer_vulkan/vk_rasterizer.h"
#include "video_core/renderer_vulkan/vk_scheduler.h"
#include "video_core/renderer_vulkan/vk_state_tracker.h"
#include "video_core/renderer_vulkan/vk_swapchain.h"
#include "video_core/renderer_vulkan/vk_turbo_mode.h"
#include "video_core/vulkan_common/vulkan_device.h"
#include "video_core/vulkan_common/vulkan_memory_allocator.h"
#include "video_core/vulkan_common/vulkan_wrapper.h"

namespace Core::Memory {
class Memory;
}

namespace Tegra {
class GPU;
}

namespace Vulkan {

Device CreateDevice(const vk::Instance& instance, const vk::InstanceDispatch& dld,
                    VkSurfaceKHR surface);

class RendererVulkan : public VideoCore::RendererBase {
public:
    explicit RendererVulkan(Core::Frontend::EmuWindow& emu_window,
                            Tegra::MaxwellDeviceMemoryManager& device_memory_, Tegra::GPU& gpu_,
                            std::unique_ptr<Core::Frontend::GraphicsContext> context_);
    ~RendererVulkan() override;

    void Composite(std::span<const Tegra::FramebufferConfig> framebuffers) override;

    std::vector<u8> GetAppletCaptureBuffer() override;

    VideoCore::RasterizerInterface* ReadRasterizer() override {
        return &rasterizer;
    }

    [[nodiscard]] std::string GetDeviceVendor() const override {
        return device.GetDriverName();
    }
    [[nodiscard]] std::string GetDeviceModel() const override {
        return std::string{device.GetModelName()};
    }

    bool IsHeadless() const override { return is_headless; }
    const std::vector<u8>& GetLastRenderedFrame() const override { return headless_frame_data; }
    u32 GetHeadlessWidth() const override { return headless_width; }
    u32 GetHeadlessHeight() const override { return headless_height; }

    // Enhanced platform-specific initialization
    void InitializePlatformSpecific();

protected:
    Device& GetDevice() { return device; }

private:
    void InterpolateFrames(Frame* prev_frame, Frame* curr_frame);
    Frame* previous_frame = nullptr;  // Store the previous frame for interpolation
    VkCommandBuffer BeginSingleTimeCommands();
    void EndSingleTimeCommands(VkCommandBuffer command_buffer);
    void Report() const;

    vk::Buffer RenderToBuffer(std::span<const Tegra::FramebufferConfig> framebuffers,
                              const Layout::FramebufferLayout& layout, VkFormat format,
                              VkDeviceSize buffer_size);
    void RenderScreenshot(std::span<const Tegra::FramebufferConfig> framebuffers);
    void RenderAppletCaptureLayer(std::span<const Tegra::FramebufferConfig> framebuffers);

    /// Applies an internal resolution change requested between frames. Runs on the GPU thread at a
    /// frame boundary, which is the only point where the device can be idled and the texture
    /// cache can drop its rescaled allocations safely.
    void ApplyPendingResolutionChange();

    /// True when the frame already on screen still describes the guest's output, so the
    /// composition pass can be skipped entirely. See renderer_static_frame_skip.
    bool CanSkipStaticFrame(std::span<const Tegra::FramebufferConfig> framebuffers) const;

    /// True when this frame should keep the image already on screen instead of compositing a late
    /// one. Mild adaptive frame skip; see renderer_adaptive_frame_skip.
    bool ShouldSkipLateFrame();

    /// Records the guest output that the frame just presented corresponds to.
    void RememberCompositedFrame(std::span<const Tegra::FramebufferConfig> framebuffers);

    /// Steps the dynamic-resolution policy from the measured present interval. Only active when
    /// renderer_drs is set; adjusts drs_offset, which ApplyPendingResolutionChange folds into the
    /// effective internal-resolution pick. The user's setting itself is never written.
    void TickDynamicResolution();

    /// renderer_drs value seen at the previous tick; Reset()s the policy on enable changes.
    bool drs_enabled_prev{false};
    /// User's ResolutionSetup index seen at the last tick; bounds are rebuilt when it changes.
    u32 drs_user_setup{};
    /// Ladder steps the effective pick sits below the user's ResolutionSetup (0 = no scaling).
    int drs_offset{0};
    /// True while DRS holds the resolution below the user's pick (for a single restore log).
    bool drs_active{false};
    /// EMA/thermal step policy; pure and host-testable (common/drs_policy.h).
    Common::DrsPolicy drs_policy{};

    Tegra::MaxwellDeviceMemoryManager& device_memory;
    Tegra::GPU& gpu;

    std::shared_ptr<Common::DynamicLibrary> library;
    vk::InstanceDispatch dld;

    // Keep original handles for compatibility with existing code
    vk::Instance instance;

    vk::DebugUtilsMessenger debug_messenger;

    vk::SurfaceKHR surface;

    Device device;
    MemoryAllocator memory_allocator;
    StateTracker state_tracker;
    Scheduler scheduler;
    /// LSFG frame generation (ported from Eden / lsfg-vk): drives LsfgChain from Composite.
    FrameGen frame_gen;
    Swapchain swapchain;
    PresentManager present_manager;
    BlitScreen blit_swapchain;
    BlitScreen blit_capture;
    BlitScreen blit_applet;
    RasterizerVulkan rasterizer;
    std::optional<TurboMode> turbo_mode;

    Frame applet_frame;
    /// Layer list of the last composited frame. The applet capture is rendered on demand from this
    /// instead of every frame: nothing but the guest's capture request ever reads it.
    std::vector<Tegra::FramebufferConfig> applet_layers;

    bool is_headless{false};
    std::vector<u8> headless_frame_data;
    u32 headless_width{1280};
    u32 headless_height{720};

    /// Internal-resolution setup the renderer's scaling state was last derived from. Compared as a
    /// plain integer so this header does not need the settings enums.
    u32 applied_resolution_setup{};

    /// Last frame that actually reached the swapchain, kept for the static-frame predicate.
    std::vector<Tegra::FramebufferConfig> composited_layers;
    Layout::FramebufferLayout composited_layout{};
    u64 composited_draw_count{};
    u32 composited_resolution_setup{};
    bool has_composited_frame{false};

    /// Steady-clock time the previous Composite started; the frame interval the skip policy reads.
    std::chrono::steady_clock::time_point last_composite{};
    /// Consecutive over-budget frame intervals; the policy arms at kFrameSkipArmFrames.
    u32 over_budget_frames{};
    /// Consecutive in-budget intervals after arming; the policy disarms at kFrameSkipDisarmFrames.
    u32 in_budget_frames{};
    /// True while a held frame is allowed at all.
    bool skip_frame_armed{false};
    /// Presented frames remaining before another may be held (0 = a hold is allowed now).
    u32 skip_cooldown{};
    /// Exponential moving average of composite intervals, only used when the frame pacing
    /// target is Auto. With Auto there is no externally requested rate, so the skip policy
    /// budgets against the game's own cadence instead of a fixed 60 Hz frame.
    std::int64_t auto_interval_ema_ns{};
};

} // namespace Vulkan
