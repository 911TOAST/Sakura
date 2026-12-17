// SPDX-FileCopyrightText: Copyright 2026 suyu Emulator Project
// SPDX-License-Identifier: GPL-3.0-or-later

#pragma once

#include <memory>
#include <span>
#include <string_view>

#include "video_core/openmali/openmali_cmd.h"
#include "video_core/openmali/openmali_types.h"

// OpenMali — lightweight, Switch-focused GPU API for Sakura on Mali.
//
// Backend: direct EGL + OpenGL ES 3.2 calls into the vendor's Mali GLES driver on the GPU thread.
// No Vulkan, no Vulkan loader, no validation layers, no intermediate translation layer between
// OpenMali packets and the driver entry points.
//
// Status: API contract / milestone 0. The types and command encoder are complete; the GLES
// backend (Context::Create and the Context methods below), the GLSL ES shader path and renderer
// integration are not yet implemented, so nothing in Sakura calls this header yet. See
// docs/OPENMALI.md for the design, accuracy policy, GLES constraints and migration plan.

namespace OpenMali {

enum class PresentMode : u32 {
    Fifo,
    Mailbox,
    Immediate,
};

struct PresentDesc {
    PresentMode mode{PresentMode::Fifo};
    // EGL surface swap interval override. -1 = leave the EGL surface default untouched.
    s32 swap_interval{-1};
};

struct DeviceDesc {
    std::string_view app_name;
    u32 frames_in_flight{2};
    // Debug-only backend checks. Slower; use alongside the legacy renderer for frame comparison.
    bool enable_validation{false};
    // Compile/link GL programs on a worker (shared EGL context / KHR_parallel_shader_compile where
    // available) and return PipelineStatus::Pending instead of blocking the GPU thread in
    // glLinkProgram / glGetProgramBinary.
    bool async_pipeline_compile{true};
    // Prefer GL_PROGRAM_BINARY caching when the driver exposes it, so compiled Mali program
    // binaries survive across launches.
    bool prefer_program_binary_cache{true};
};

struct DeviceCaps {
    bool has_compute{false};               // GLES 3.1+
    bool has_tessellation{false};          // GLES 3.2 / EXT_tessellation_shader
    bool has_geometry_shader{false};       // usually false on Android GLES
    bool has_buffer_storage{false};        // EXT_buffer_storage (persistent mapped buffers)
    bool has_parallel_shader_compile{false};
    bool has_program_binary{false};
    bool has_invalidate_framebuffer{false};
    bool is_mali{false};
    u32 max_color_attachments{};
    u32 max_texture_units{};
    u64 max_buffer_size{};
};

// CPU-side production counters for validating the OpenMali path against the existing renderer.
// Always cheap to read; the backend updates them with relaxed atomics.
struct Telemetry {
    u64 command_packets{};
    u64 render_passes{};
    u64 barriers{};
    u64 descriptor_sets{};
    u64 pipeline_cache_hits{};
    u64 pipeline_cache_misses{};
    u64 pipeline_pending_draws_dropped{};
    u64 pipeline_ready_draws{};
    u64 encode_time_us{};
};

// One OpenMali device/context. Owns the EGL context/surface, resource tables, GL program/pipeline
// cache, descriptor binding plan, FBO render-pass cache, command list pool and submission.
//
// Fast connection rules:
//  - All OpenMali GL calls happen on the one GPU thread that owns the EGL context. There is no
//    cross-thread GL dispatch and no intermediate driver wrapper.
//  - Resource creation and pipeline requests may be called on the GPU/render thread only;
//    background GLSL/program work uses a shared EGL context created by the backend.
//  - The backend may not block the GPU thread on a pending pipeline link.
class Context {
public:
    Context(const Context&) = delete;
    Context& operator=(const Context&) = delete;
    Context(Context&&) = delete;
    Context& operator=(Context&&) = delete;
    ~Context();

    [[nodiscard]] static Result Create(const DeviceDesc& desc, std::unique_ptr<Context>* out);

    [[nodiscard]] const DeviceCaps& Caps() const noexcept;
    [[nodiscard]] Telemetry GetTelemetry() const noexcept;

    // Resources. Handles are dense table indices; releasing is deferred until in-flight frames
    // that reference them have finished.
    [[nodiscard]] Result CreateBuffer(const BufferDesc& desc, BufferHandle* out);
    [[nodiscard]] Result CreateTexture(const TextureDesc& desc, TextureHandle* out);
    [[nodiscard]] Result CreateImageView(const ImageViewDesc& desc, ImageViewHandle* out);
    [[nodiscard]] Result CreateSampler(const SamplerDesc& desc, SamplerHandle* out);
    [[nodiscard]] Result CreateShader(const ShaderDesc& desc, ShaderHandle* out);

    void ReleaseBuffer(BufferHandle handle);
    void ReleaseTexture(TextureHandle handle);
    void ReleaseImageView(ImageViewHandle handle);
    void ReleaseSampler(SamplerHandle handle);
    void ReleaseShader(ShaderHandle handle);

    // Pipelines. Requests compile/link the GL program on a worker when enabled; a cache hit
    // returns Ready immediately. A Pending pipeline must not be drawn with (the backend also
    // guards it), and a Failed request returns an invalid handle. QueryPipeline never blocks.
    [[nodiscard]] PipelineHandle RequestGraphicsPipeline(const GraphicsPipelineDesc& desc,
                                                         PipelineStatus* status = nullptr);
    [[nodiscard]] PipelineHandle RequestComputePipeline(const ComputePipelineDesc& desc,
                                                        PipelineStatus* status = nullptr);
    [[nodiscard]] PipelineStatus QueryPipeline(PipelineHandle pipeline) const;

    // Command recording. Acquire a reset list, encode packets, Submit it. Submit takes ownership
    // of the list until the GPU thread has replayed it into GLES calls, then returns it to the
    // pool. Present blits/swaps the current EGL surface.
    [[nodiscard]] Result AcquireCommandList(CommandList** out_list);
    [[nodiscard]] Result Submit(CommandList* commands);
    [[nodiscard]] Result Present(ImageViewHandle source, const PresentDesc& desc = {});

    [[nodiscard]] Result WaitIdle();

private:
    struct Impl;
    explicit Context(std::unique_ptr<Impl> impl) noexcept;
    std::unique_ptr<Impl> impl_;
};

} // namespace OpenMali
