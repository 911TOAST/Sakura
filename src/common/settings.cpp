// SPDX-FileCopyrightText: Copyright 2026 suyu Emulator Project
// SPDX-License-Identifier: GPL-3.0-or-later

// SPDX-FileCopyrightText: Copyright 2021 yuzu Emulator Project
// SPDX-License-Identifier: GPL-2.0-or-later

#include <version>
#if __cpp_lib_chrono >= 201907L
#include <algorithm>
#include <chrono>
#include <exception>
#include <stdexcept>
#endif
#include <compare>
#include <cstddef>
#include <filesystem>
#include <functional>
#include <string_view>
#include <type_traits>
#include <deque>
#include <fmt/core.h>

#include "common/settings_enums.h"
#include "common/assert.h"
#include "common/fs/fs_util.h"
#include "common/fs/path_util.h"
#include "common/logging.h"
#include "common/settings.h"
#include "common/time_zone.h"

#if defined(__linux__ ) && defined(ARCHITECTURE_arm64)
#include <unistd.h>
#endif

namespace Settings {

// Clang 14 and earlier have errors when explicitly instantiating these classes
#ifndef CANNOT_EXPLICITLY_INSTANTIATE
#define SETTING(TYPE, RANGED) template class Setting<TYPE, RANGED>
#define SWITCHABLE(TYPE, RANGED) template class SwitchableSetting<TYPE, RANGED>

SETTING(AppletMode, false);
SETTING(AudioEngine, false);
SETTING(bool, false);
SETTING(int, false);
SETTING(std::string, false);
SETTING(u16, false);
SWITCHABLE(AnisotropyMode, true);
SWITCHABLE(AntiAliasing, false);
SWITCHABLE(AspectRatio, true);
SWITCHABLE(AstcDecodeMode, true);
SWITCHABLE(AstcRecompression, true);
SWITCHABLE(AudioMode, true);
SWITCHABLE(CpuBackend, true);
SWITCHABLE(CpuAccuracy, true);
SWITCHABLE(FullscreenMode, true);
SWITCHABLE(GpuAccuracy, true);
SWITCHABLE(Language, true);
SWITCHABLE(MemoryLayout, true);
SWITCHABLE(NvdecEmulation, false);
SWITCHABLE(Region, true);
SWITCHABLE(RendererBackend, true);
SWITCHABLE(ScalingFilter, false);
SWITCHABLE(SpirvOptimizeMode, true);
SWITCHABLE(TimeZone, true);
SETTING(VSyncMode, true);
SWITCHABLE(bool, false);
SWITCHABLE(int, false);
SWITCHABLE(int, true);
SWITCHABLE(s64, false);
SWITCHABLE(u16, true);
SWITCHABLE(u32, false);
SWITCHABLE(u8, false);
SWITCHABLE(u8, true);

// Used in UISettings
// TODO see if we can move this to uisettings.cpp
SWITCHABLE(ConfirmStop, true);

#undef SETTING
#undef SWITCHABLE
#endif

Values values;

std::string GetTimeZoneString(TimeZone time_zone) {
    const auto time_zone_index = static_cast<std::size_t>(time_zone);
    ASSERT(time_zone_index < Common::TimeZone::GetTimeZoneStrings().size());

    std::string location_name;
    if (time_zone_index == 0) { // Auto
#if __cpp_lib_chrono >= 201907L && !defined(MINGW)
        // Disabled for MinGW -- tzdb always returns Etc/UTC
        try {
            const struct std::chrono::tzdb& time_zone_data = std::chrono::get_tzdb();
            const std::chrono::time_zone* current_zone = time_zone_data.current_zone();
            std::string_view current_zone_name = current_zone->name();
            location_name = current_zone_name;
        } catch (std::runtime_error& runtime_error) {
            // VCRUNTIME will throw a runtime_error if the operating system's selected time zone
            // cannot be found
            location_name = Common::TimeZone::FindSystemTimeZone();
            LOG_WARNING(Common,
                        "Error occurred when trying to determine system time zone:\n{}\nFalling "
                        "back to hour offset \"{}\"",
                        runtime_error.what(), location_name);
        }
#else
        location_name = Common::TimeZone::FindSystemTimeZone();
#endif
    } else {
        location_name = Common::TimeZone::GetTimeZoneStrings()[time_zone_index];
    }
    return location_name;
}

void LogSettings() {
    std::deque<std::string> settings_list;
    for (auto& [category, settings] : values.linkage.by_category) {
        for (const auto& setting : settings) {
            // Hide the token secret, for security reasons.
            if (setting->Id() != values.suyu_token.Id()) {
                auto const is_default = setting->ToString() == setting->DefaultToString();
                auto const name = fmt::format(
                    "{:c}{:c} {}.{}",
                    is_default ? '-' : 'M',
                    setting->UsingGlobal() ? '-' : 'C', TranslateCategory(category),
                    setting->GetLabel());
                if (is_default)
                    settings_list.push_back(fmt::format("{}: {}\n", name, setting->Canonicalize()));
                else
                    settings_list.push_front(fmt::format("{}: {}\n", name, setting->Canonicalize()));
            }
        }
    }

    std::string settings_str{};
    for (auto const& e : settings_list)
        settings_str += e;
    LOG_INFO(Config, "suyu Configuration:\n{}", settings_str);
#define LOG_PATH(NAME) \
    LOG_INFO(Config, #NAME ": {}", Common::FS::PathToUTF8String(Common::FS::GetSuyuPath(Common::FS::SuyuPath::NAME)))
    LOG_PATH(CacheDir);
    LOG_PATH(ConfigDir);
    LOG_PATH(LoadDir);
    LOG_PATH(NANDDir);
    LOG_PATH(SaveDir);
    LOG_PATH(SDMCDir);
#undef LOG_PATH
}

bool getDebugKnobAt(u8 i) {
    return (values.debug_knobs.GetValue() & (1 << (i & 0xF))) != 0;
}

void UpdateGPUAccuracy() {
    values.current_gpu_accuracy = values.gpu_accuracy.GetValue();
}

bool IsGPULevelHigh() {
    return values.current_gpu_accuracy == GpuAccuracy::High;
}

bool IsDMALevelDefault() {
    return values.dma_accuracy.GetValue() == DmaAccuracy::Default;
}

bool IsDMALevelSafe() {
    return values.dma_accuracy.GetValue() == DmaAccuracy::Safe;
}

bool IsGPUFenceBehaviorDefault() {
    return values.gpu_fence_behavior.GetValue() == GpuFenceBehavior::Default;
}

bool IsGPUFenceBehaviorBalanced() {
    return values.gpu_fence_behavior.GetValue() == GpuFenceBehavior::Balanced;
}

bool IsGPUFenceBehaviorAccurate() {
    return values.gpu_fence_behavior.GetValue() == GpuFenceBehavior::Accurate;
}

bool IsGPUFenceBehaviorStrict() {
    return values.gpu_fence_behavior.GetValue() == GpuFenceBehavior::Strict;
}

bool IsFastmemEnabled() {
    if (values.cpu_accuracy.GetValue() == Settings::CpuAccuracy::Debugging)
        return bool(values.cpuopt_fastmem);
    else if (values.cpu_accuracy.GetValue() == CpuAccuracy::Unsafe)
        return bool(values.cpuopt_unsafe_host_mmu);
#if defined(__linux__) && defined(ARCHITECTURE_arm64)
    // Only 4kb systems support host MMU right now
    // TODO: Support this
    return getpagesize() == 4096;
#elif !defined(__APPLE__) && !defined(__ANDROID__) && !defined(_WIN32) && !defined(__linux__) && !defined(__FreeBSD__)
    return false;
#else
    return true;
#endif
}

static bool is_nce_enabled = false;

void ApplyPerformanceProfile() {
    // Applied while the game is being loaded, before the renderer and its pipeline cache are
    // constructed. Anything set later (for example inside a renderer constructor) is too late for
    // settings that are read during pipeline cache creation.
#if defined(__ANDROID__)
#if defined(SAKURA_OPTIMIZED)
    // Keep the optimized build on the Mali-tuned Vulkan path regardless of an old config file.
    values.renderer_backend.SetValue(RendererBackend::Malikan);
#endif
    // Everything below is a defaults profile, not a per-launch override. Re-applying it used to
    // silently reset every graphics/HLE toggle the user changed and every per-game override on
    // the next launch. first_launch is the persisted "this profile has not run yet" marker.
    if (!values.first_launch.GetValue()) {
        return;
    }
    values.first_launch.SetValue(false);

    // Grouped, dirty-mask vertex-buffer binding is strictly cheaper than the legacy per-slot path.
    values.use_optimized_vertex_buffers.SetValue(true);
    // Heavyweight, throughput-oriented profile. These are deliberately set before the renderer,
    // device and pipeline cache are constructed so every subsystem picks them up.
    values.use_asynchronous_shaders.SetValue(true);
    values.use_vulkan_driver_pipeline_cache.SetValue(true);
    // VK_EXT_graphics_pipeline_library: pre-built stage/state sub-libraries fast-link into a
    // usable pipeline on first encounter, then an optimized LTO link runs in the background
    // (vk_graphics_pipeline.cpp LinkOptimized). The pipeline code self-validates: use_gpl is
    // only taken when the driver reports graphicsPipelineLibraryFastLinking, and fast-link
    // failure falls back to the monolithic path (gpl_active = false), so enabling the setting
    // here is safe on drivers without the extension or with broken fast linking.
    values.use_graphics_pipeline_library.SetValue(true);
    values.use_disk_shader_cache.SetValue(true);
    values.native_gpu_mode.SetValue(true);
    values.use_asynchronous_gpu_emulation.SetValue(true);
    // Asynchronous presentation is off by default on Android for a reason: the extra present
    // thread races swapchain recreation. It buys latency, not throughput.
    values.async_presentation.SetValue(false);
    values.barrier_feedback_loops.SetValue(true);
    values.use_fast_gpu_time.SetValue(true);
    values.fast_gpu_time.SetValue(GpuOverclock::High);
    // GpuAccuracy::Low skips the MustFlushRegion texture readback checks (vk_rasterizer.cpp
    // IsGPULevelHigh gate): readback-dependent effects (lens flare, water, CPU-polled render
    // targets) can be stale under this profile. That is the deliberate performance trade-off;
    // titles that need those effects should set GPU accuracy to High per-game, which re-enables
    // the flush checks while reactive flushing (enabled above) keeps the common path cheap.
    values.gpu_accuracy.SetValue(GpuAccuracy::Low);
    values.current_gpu_accuracy = GpuAccuracy::Low;
    values.vram_usage_mode.SetValue(VramUsageMode::Aggressive);

    // Mailbox presents the newest frame on each display refresh without FIFO's producer stall or
    // Immediate's tearing and uneven delivery.
    values.vsync_mode.SetValue(VSyncMode::Mailbox);
    values.frame_pacing_mode.SetValue(FramePacingMode::Target_Auto);
    values.use_video_framerate.SetValue(false);

    // Never inherit a slowed-down emulation clock from a global or per-game override.
    values.use_speed_limit.SetValue(true);
    values.speed_limit.SetValue(100);
    values.current_speed_mode.SetValue(SpeedMode::Standard);

    // Fewer pipeline permutations and less per-draw state churn.
    // Prefer EDS3 (dynamic blend/enables) so per-draw blend/enable state stays out of the pipeline
    // key, which keeps the MaxwellBypass steady-state path effective. Do NOT force EDS2 here:
    // EDS2 strips VK_EXT_extended_dynamic_state3 in Device, which both restores blend/enable
    // pipeline-key permutations and loses the EDS3 dynamic-state coverage. Hardware/driver quirks
    // are handled where they are knowable, in Device construction: unsupported EDS3 features are
    // removed, and known-broken drivers (e.g. ARM proprietary below r42) fall back to EDS1/EDS2
    // or Disabled automatically.
    values.dyna_state.SetValue(ExtendedDynamicState::EDS3);
    values.vertex_input_dynamic_state.SetValue(true);

    // Draw-burst fast path & draw-state cache: fold consecutive steady-state draws into one
    // scheduler packet and reuse pipeline/descriptor/dynamic state across repeated draws.
    values.renderer_draw_state_cache.SetValue(true);
    values.renderer_draw_burst.SetValue(true);
    // Relaxed FP32 precision in fragment colour math (2x ALU rate on Mali Valhall) stays opt-in:
    // fp16 colour chains visibly band and shimmer, which reads as fine noise plus a soft image.

    // Native guest resolution, no supersampling: the profile never pays for extra shaded pixels,
    // and FSR's extra full-screen taps cost more than the 0.75x fill saving on this GPU.
    if (values.resolution_setup.GetValue() > ResolutionSetup::Res1X) {
        values.resolution_setup.SetValue(ResolutionSetup::Res1X);
    }
    values.scaling_filter.SetValue(ScalingFilter::Bilinear);

    // Cheap texture paths: no anisotropic filtering, no AA, reactive flushing instead of forced
    // flushes. CPU-side invalidation stays enabled: it is a correctness barrier, not a luxury.
    values.anti_aliasing.SetValue(AntiAliasing::None);
    values.max_anisotropy.SetValue(AnisotropyMode::Default);
    values.accelerate_astc.SetValue(AstcDecodeMode::Gpu);
    values.astc_recompression.SetValue(AstcRecompression::Uncompressed);
    values.use_reactive_flushing.SetValue(true);
    // Skipping CPU-side invalidation is a coherency gamble: the GPU can write a buffer the guest
    // still reads from stale cache, which shows up as random guest crashes, not as a visual bug.
    values.skip_cpu_inner_invalidation.SetValue(false);

    // CPU fallback (when NCE is unavailable) uses the fastest Dynarmic configuration.
    values.cpu_accuracy.SetValue(CpuAccuracy::Unsafe);

    // Shader-side and diagnostic savings. Loop safety checks stay on: removing them turns a
    // malformed shader into an unbounded loop, which the OS sees as a frozen, killed app.
    values.disable_shader_loop_safety_checks.SetValue(false);
    values.renderer_debug.SetValue(false);
    values.renderer_shader_feedback.SetValue(false);

    LOG_INFO(Common,
             "[Malikan] Performance defaults applied once: native 1x + bilinear, mailbox present, "
             "async GPU, EDS3 (quirk-gated) + dynamic vertex input, reactive flushing, "
             "low GPU accuracy");
#endif
}

void SetNceEnabled(bool is_39bit) {
    // The JIT/Dynarmic choice was removed from the UI: 64-bit code always prefers native
    // execution. Dynarmic is still compiled in as the fallback when NCE cannot be used.
    const bool fastmem_available = IsFastmemEnabled();
    if (!fastmem_available) {
        LOG_WARNING(Common, "Fastmem is required to natively execute code in a performant manner, "
                            "falling back to Dynarmic");
    }
    if (!is_39bit) {
        LOG_WARNING(
            Common,
            "Program does not utilize 39-bit address space, unable to natively execute code");
    }
    is_nce_enabled = fastmem_available && is_39bit;

    ApplyPerformanceProfile();
}

bool IsNceEnabled() {
    return is_nce_enabled;
}

bool IsHlePerformancePresetEnabled() {
    return values.hle_performance_preset.GetValue();
}

static u64 current_program_id = 0;

void SetCurrentProgramID(u64 program_id) {
    current_program_id = program_id;
}

u64 GetCurrentProgramID() {
    return current_program_id;
}

bool IsDockedMode() {
    return values.use_docked_mode.GetValue() == Settings::ConsoleMode::Docked;
}

float Volume() {
    if (values.audio_muted) {
        return 0.0f;
    }
    return values.volume.GetValue() / static_cast<f32>(values.volume.GetDefault());
}

const char* TranslateCategory(Category category) {
    switch (category) {
    case Category::Android:
        return "Android";
    case Category::Audio:
        return "Audio";
    case Category::Core:
        return "Core";
    case Category::Cpu:
    case Category::CpuDebug:
    case Category::CpuUnsafe:
        return "Cpu";
    case Category::Overlay:
        return "Overlay";
    case Category::Renderer:
    case Category::RendererAdvanced:
    case Category::RendererHacks:
    case Category::RendererDebug:
    case Category::RendererExtensions:
        return "Renderer";
    case Category::System:
    case Category::SystemAudio:
        return "System";
    case Category::DataStorage:
        return "Data Storage";
    case Category::Debugging:
    case Category::DebuggingGraphics:
        return "Debugging";
    case Category::GpuDriver:
        return "GpuDriver";
    case Category::LibraryApplet:
        return "LibraryApplet";
    case Category::Linux:
        return "Linux";
    case Category::Miscellaneous:
        return "Miscellaneous";
    case Category::Network:
        return "Network";
    case Category::WebService:
        return "WebService";
    case Category::AddOns:
        return "DisabledAddOns";
    case Category::Controls:
        return "Controls";
    case Category::Ui:
    case Category::UiGeneral:
        return "UI";
    case Category::UiAudio:
        return "UiAudio";
    case Category::UiLayout:
        return "UILayout";
    case Category::UiGameList:
        return "UIGameList";
    case Category::Screenshots:
        return "Screenshots";
    case Category::Shortcuts:
        return "Shortcuts";
    case Category::Multiplayer:
        return "Multiplayer";
    case Category::Services:
        return "Services";
    case Category::Paths:
        return "Paths";
    case Category::MaxEnum:
        break;
    }
    return "Miscellaneous";
}

void TranslateResolutionInfo(ResolutionSetup setup, ResolutionScalingInfo& info) {
    info.downscale = false;
    switch (setup) {
    case ResolutionSetup::Res1_4X:
        info.up_scale = 1;
        info.down_shift = 2;
        info.downscale = true;
        break;
    case ResolutionSetup::Res1_2X:
        info.up_scale = 1;
        info.down_shift = 1;
        info.downscale = true;
        break;
    case ResolutionSetup::Res3_4X:
        info.up_scale = 3;
        info.down_shift = 2;
        info.downscale = true;
        break;
    case ResolutionSetup::Res1X:
        info.up_scale = 1;
        info.down_shift = 0;
        break;
    case ResolutionSetup::Res3_2X:
        info.up_scale = 3;
        info.down_shift = 1;
        break;
    case ResolutionSetup::Res5_4X:
        info.up_scale = 5;
        info.down_shift = 2;
        break;
    case ResolutionSetup::Res2X:
        info.up_scale = 2;
        info.down_shift = 0;
        break;
    case ResolutionSetup::Res3X:
        info.up_scale = 3;
        info.down_shift = 0;
        break;
    case ResolutionSetup::Res4X:
        info.up_scale = 4;
        info.down_shift = 0;
        break;
    case ResolutionSetup::Res5X:
        info.up_scale = 5;
        info.down_shift = 0;
        break;
    case ResolutionSetup::Res6X:
        info.up_scale = 6;
        info.down_shift = 0;
        break;
    case ResolutionSetup::Res7X:
        info.up_scale = 7;
        info.down_shift = 0;
        break;
    case ResolutionSetup::Res8X:
        info.up_scale = 8;
        info.down_shift = 0;
        break;
    case ResolutionSetup::ResTarget540p:
    case ResolutionSetup::ResTarget720p:
    case ResolutionSetup::ResTarget900p:
    case ResolutionSetup::ResTarget1080p:
        // Placeholder factor: the renderer derives the real one from the guest's native
        // framebuffer height once it is known (see RendererVulkan::ApplyPendingResolutionChange).
        info.up_scale = 1;
        info.down_shift = 0;
        break;
    default:
        UNREACHABLE();
    }
    info.up_factor = static_cast<f32>(info.up_scale) / (1U << info.down_shift);
    info.down_factor = static_cast<f32>(1U << info.down_shift) / info.up_scale;
    info.active = info.up_scale != 1 || info.down_shift != 0;
}

void UpdateRescalingInfo() {
    const auto setup = values.resolution_setup.GetValue();
    auto& info = values.resolution_info;
    TranslateResolutionInfo(setup, info);
}

u32 FrameGenMultiplier() {
    return std::clamp(values.frame_gen_multiplier.GetValue(), MIN_FRAME_GEN_MULTIPLIER,
                      MAX_FRAME_GEN_MULTIPLIER);
}

size_t FrameGenGenerations() {
    if (!values.frame_gen.GetValue()) {
        return 0;
    }
    return FrameGenMultiplier() - 1;
}

size_t FrameGenMaxGenerations() {
    if (!values.frame_gen.GetValue()) {
        return 0;
    }
    if (values.frame_gen_target_rate.GetValue() != 0) {
        return MAX_FRAME_GEN_MULTIPLIER - 1;
    }
    return FrameGenMultiplier() - 1;
}

void RestoreGlobalState(bool is_powered_on) {
    // If a game is running, DO NOT restore the global settings state
    if (is_powered_on) {
        return;
    }

    for (const auto& reset : values.linkage.restore_functions) {
        reset();
    }

    // Reset per-game flags
    values.use_squashed_iterated_blend = false;
}

static bool configuring_global = true;

bool IsConfiguringGlobal() {
    return configuring_global;
}

void SetConfiguringGlobal(bool is_global) {
    configuring_global = is_global;
}

u16 SpeedLimit() {
    switch (SpeedMode(values.current_speed_mode)) {
    case SpeedMode::Standard:
        return values.speed_limit.GetValue();
    case SpeedMode::Turbo:
        return values.turbo_speed_limit.GetValue();
    case SpeedMode::Slow:
        return values.slow_speed_limit.GetValue();
    default:
        UNIMPLEMENTED();
    }

    return 100;
}

void SetSpeedMode(const SpeedMode& mode) {
    values.current_speed_mode.SetValue(mode);

    switch (mode) {
    case SpeedMode::Turbo:
    case SpeedMode::Slow:
        values.use_speed_limit.SetValue(true);
        break;
    case SpeedMode::Standard:
    default:
        break;
    }
}

void ToggleStandardMode() {
    values.use_speed_limit.SetValue(!values.use_speed_limit.GetValue());
    SetSpeedMode(SpeedMode::Standard);
}

void ToggleTurboMode() {
    if (values.current_speed_mode.GetValue() != SpeedMode::Turbo)
        SetSpeedMode(SpeedMode::Turbo);
    else
        SetSpeedMode(SpeedMode::Standard);
}

void ToggleSlowMode() {
    if (values.current_speed_mode.GetValue() != SpeedMode::Slow)
        SetSpeedMode(SpeedMode::Slow);
    else
        SetSpeedMode(SpeedMode::Standard);
}

bool IsOpenGL() {
    const auto backend = Settings::values.renderer_backend.GetValue();
    switch (backend) {
    case RendererBackend::OpenGL_GLSL:
    case RendererBackend::OpenGL_GLASM:
    case RendererBackend::OpenGL_SPIRV:
        return true;
    default:
        return false;
    }
}

} // namespace Settings
