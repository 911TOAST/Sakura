// SPDX-FileCopyrightText: Copyright 2026 suyu Emulator Project
// SPDX-License-Identifier: GPL-3.0-or-later

#pragma once

#include <cstddef>
#include <cstring>
#include <span>
#include <string_view>
#include <type_traits>
#include <vector>

#include "video_core/openmali/openmali_types.h"

// OpenMali command stream.
//
// Commands are fixed, 8-byte-aligned packets in one contiguous buffer. The renderer encodes
// packets directly (no std::function, no per-command heap allocation, no virtual dispatch) and the
// backend replays them in a single tight switch loop that issues GLES calls directly on the GPU
// thread. This is the structural difference from writing GLES by hand: there is no global state
// machine exposed to the renderer and no per-draw driver round-trip through layers; state is
// captured in immutable pipeline objects, packets are replayed in order, and a small backend
// shadow state elides redundant gl* calls.

namespace OpenMali {

enum class Opcode : u16 {
    BeginRenderPass = 1,
    EndRenderPass,
    BindPipeline,
    BindVertexBuffer,
    BindIndexBuffer,
    SetDescriptors,
    PushConstants,
    SetViewport,
    SetScissor,
    SetDepthBias,
    SetBlendConstants,
    SetDepthBounds,
    SetStencilReference,
    SetPrimitiveTopology,
    Draw,
    DrawIndexed,
    DrawIndirect,
    Dispatch,
    DispatchIndirect,
    Barrier,
    CopyBufferToTexture,
    CopyTextureToBuffer,
    CopyTexture,
    BlitTexture,
    ClearTexture,
    UpdateBuffer,
    DebugLabel,
};

struct alignas(8) PacketHeader {
    Opcode opcode{};
    u16 flags{};
    // Total packet bytes including this header and trailing padding to 8 bytes.
    u32 size{};
};
static_assert(sizeof(PacketHeader) == 8);

struct BeginRenderPassCommand {
    RenderPassDesc desc;
};

struct BindPipelineCommand {
    PipelineHandle pipeline{};
    PipelineBindPoint bind_point{PipelineBindPoint::Graphics};
};

struct BindVertexBufferCommand {
    BufferHandle buffer{};
    u64 offset{};
    u32 binding{};
    u32 stride{};
};

struct BindIndexBufferCommand {
    BufferHandle buffer{};
    u64 offset{};
    IndexType type{IndexType::U32};
    u32 reserved{};
};

struct DescriptorTableHeader {
    u32 count{};
    u32 reserved{};
};

struct PushConstantsHeader {
    ShaderStageFlags stages{ShaderStageFlags::None};
    u32 offset{};
    u32 size{};
    u32 reserved{};
};

struct SetViewportCommand {
    Viewport viewport;
};

struct SetScissorCommand {
    Scissor scissor;
};

struct SetDepthBiasCommand {
    f32 constant_factor{};
    f32 slope_factor{};
    f32 clamp{};
};

struct SetBlendConstantsCommand {
    f32 constants[4]{};
};

struct SetDepthBoundsCommand {
    f32 min_depth{};
    f32 max_depth{};
};

struct SetStencilReferenceCommand {
    u32 reference{};
};

struct SetPrimitiveTopologyCommand {
    PrimitiveTopology topology{PrimitiveTopology::Triangles};
};

struct DrawCommand {
    u32 vertex_count{};
    u32 instance_count{1};
    u32 first_vertex{};
    u32 first_instance{};
};

struct DrawIndexedCommand {
    u32 index_count{};
    u32 instance_count{1};
    u32 first_index{};
    s32 vertex_offset{};
    u32 first_instance{};
};

struct DrawIndirectCommand {
    BufferHandle buffer{};
    u64 offset{};
    u32 draw_count{};
    u32 stride{};
};

struct DispatchCommand {
    u32 group_count_x{1};
    u32 group_count_y{1};
    u32 group_count_z{1};
};

struct DispatchIndirectCommand {
    BufferHandle buffer{};
    u64 offset{};
};

struct BarrierCommand {
    PipelineStage src_stage{PipelineStage::None};
    PipelineStage dst_stage{PipelineStage::None};
    MemoryAccess src_access{MemoryAccess::None};
    MemoryAccess dst_access{MemoryAccess::None};
};

struct BufferTextureCopyCommand {
    BufferHandle buffer{};
    ImageViewHandle view{};
    u64 buffer_offset{};
    u32 buffer_row_length{};
    u32 buffer_image_height{};
    s32 texture_x{};
    s32 texture_y{};
    s32 texture_z{};
    u32 width{};
    u32 height{};
    u32 depth{1};
    u32 base_layer{};
    u32 layer_count{1};
    u32 level{};
};

struct CopyTextureCommand {
    ImageViewHandle src{};
    ImageViewHandle dst{};
    s32 src_x{};
    s32 src_y{};
    s32 src_z{};
    s32 dst_x{};
    s32 dst_y{};
    s32 dst_z{};
    u32 width{};
    u32 height{};
    u32 depth{1};
    u32 src_level{};
    u32 dst_level{};
    u32 src_layer{};
    u32 dst_layer{};
    u32 layer_count{1};
};

struct BlitTextureCommand {
    ImageViewHandle src{};
    ImageViewHandle dst{};
    Rect2D src_rect{};
    Rect2D dst_rect{};
    Filter filter{Filter::Nearest};
    u32 src_level{};
    u32 dst_level{};
    u32 src_layer{};
    u32 dst_layer{};
};

struct ClearTextureCommand {
    ImageViewHandle view{};
    ClearValue value{};
    Rect2D area{};
    u32 level{};
    u32 base_layer{};
    u32 layer_count{1};
};

struct UpdateBufferCommand {
    BufferHandle buffer{};
    u64 offset{};
    u32 size{};
};

struct DebugLabelHeader {
    f32 color[4]{};
    u32 size{};
};

// Records OpenMali packets into a flat byte buffer. The class is backend-agnostic and cheap to
// keep per-frame; Context::Submit consumes the buffer and resets it.
class CommandList {
public:
    CommandList() = default;
    CommandList(const CommandList&) = delete;
    CommandList& operator=(const CommandList&) = delete;
    CommandList(CommandList&&) noexcept = default;
    CommandList& operator=(CommandList&&) noexcept = default;

    void Reserve(size_t bytes) {
        storage_.reserve(bytes);
    }

    void Reset() noexcept {
        storage_.clear();
    }

    [[nodiscard]] bool Empty() const noexcept {
        return storage_.empty();
    }

    [[nodiscard]] std::span<const u8> Data() const noexcept {
        return storage_;
    }

    void BeginRenderPass(const RenderPassDesc& desc) {
        Command<BeginRenderPassCommand>(Opcode::BeginRenderPass).desc = desc;
    }

    void EndRenderPass() {
        AllocPacket(Opcode::EndRenderPass, 0);
    }

    void BindPipeline(PipelineHandle pipeline,
                      PipelineBindPoint bind_point = PipelineBindPoint::Graphics) {
        auto& cmd{Command<BindPipelineCommand>(Opcode::BindPipeline)};
        cmd.pipeline = pipeline;
        cmd.bind_point = bind_point;
    }

    void BindVertexBuffer(BufferHandle buffer, u64 offset, u32 binding, u32 stride) {
        auto& cmd{Command<BindVertexBufferCommand>(Opcode::BindVertexBuffer)};
        cmd.buffer = buffer;
        cmd.offset = offset;
        cmd.binding = binding;
        cmd.stride = stride;
    }

    void BindIndexBuffer(BufferHandle buffer, u64 offset, IndexType type) {
        auto& cmd{Command<BindIndexBufferCommand>(Opcode::BindIndexBuffer)};
        cmd.buffer = buffer;
        cmd.offset = offset;
        cmd.type = type;
    }

    void SetDescriptors(std::span<const DescriptorValue> values) {
        const u32 data_bytes{static_cast<u32>(values.size() * sizeof(DescriptorValue))};
        const u32 payload{(static_cast<u32>(sizeof(DescriptorTableHeader)) + data_bytes + 7u) &
                          ~7u};
        u8* const raw{AllocPacket(Opcode::SetDescriptors, payload)};
        auto* const header{reinterpret_cast<DescriptorTableHeader*>(raw)};
        header->count = static_cast<u32>(values.size());
        header->reserved = 0;
        if (data_bytes != 0) {
            std::memcpy(raw + sizeof(DescriptorTableHeader), values.data(), data_bytes);
        }
    }

    void PushConstants(ShaderStageFlags stages, u32 offset, std::span<const u8> data) {
        const u32 data_bytes{static_cast<u32>(data.size())};
        const u32 payload{(static_cast<u32>(sizeof(PushConstantsHeader)) + data_bytes + 7u) & ~7u};
        u8* const raw{AllocPacket(Opcode::PushConstants, payload)};
        auto* const header{reinterpret_cast<PushConstantsHeader*>(raw)};
        header->stages = stages;
        header->offset = offset;
        header->size = data_bytes;
        header->reserved = 0;
        if (data_bytes != 0) {
            std::memcpy(raw + sizeof(PushConstantsHeader), data.data(), data_bytes);
        }
    }

    void SetViewport(const Viewport& viewport) {
        Command<SetViewportCommand>(Opcode::SetViewport).viewport = viewport;
    }

    void SetScissor(const Scissor& scissor) {
        Command<SetScissorCommand>(Opcode::SetScissor).scissor = scissor;
    }

    void SetDepthBias(f32 constant_factor, f32 slope_factor, f32 clamp) {
        auto& cmd{Command<SetDepthBiasCommand>(Opcode::SetDepthBias)};
        cmd.constant_factor = constant_factor;
        cmd.slope_factor = slope_factor;
        cmd.clamp = clamp;
    }

    void SetBlendConstants(f32 r, f32 g, f32 b, f32 a) {
        auto& cmd{Command<SetBlendConstantsCommand>(Opcode::SetBlendConstants)};
        cmd.constants[0] = r;
        cmd.constants[1] = g;
        cmd.constants[2] = b;
        cmd.constants[3] = a;
    }

    void SetDepthBounds(f32 min_depth, f32 max_depth) {
        auto& cmd{Command<SetDepthBoundsCommand>(Opcode::SetDepthBounds)};
        cmd.min_depth = min_depth;
        cmd.max_depth = max_depth;
    }

    void SetStencilReference(u32 reference) {
        Command<SetStencilReferenceCommand>(Opcode::SetStencilReference).reference = reference;
    }

    void SetPrimitiveTopology(PrimitiveTopology topology) {
        Command<SetPrimitiveTopologyCommand>(Opcode::SetPrimitiveTopology).topology = topology;
    }

    void Draw(u32 vertex_count, u32 instance_count = 1, u32 first_vertex = 0,
              u32 first_instance = 0) {
        auto& cmd{Command<DrawCommand>(Opcode::Draw)};
        cmd.vertex_count = vertex_count;
        cmd.instance_count = instance_count;
        cmd.first_vertex = first_vertex;
        cmd.first_instance = first_instance;
    }

    void DrawIndexed(u32 index_count, u32 instance_count = 1, u32 first_index = 0,
                     s32 vertex_offset = 0, u32 first_instance = 0) {
        auto& cmd{Command<DrawIndexedCommand>(Opcode::DrawIndexed)};
        cmd.index_count = index_count;
        cmd.instance_count = instance_count;
        cmd.first_index = first_index;
        cmd.vertex_offset = vertex_offset;
        cmd.first_instance = first_instance;
    }

    void DrawIndirect(BufferHandle buffer, u64 offset, u32 draw_count, u32 stride) {
        auto& cmd{Command<DrawIndirectCommand>(Opcode::DrawIndirect)};
        cmd.buffer = buffer;
        cmd.offset = offset;
        cmd.draw_count = draw_count;
        cmd.stride = stride;
    }

    void Dispatch(u32 group_count_x, u32 group_count_y = 1, u32 group_count_z = 1) {
        auto& cmd{Command<DispatchCommand>(Opcode::Dispatch)};
        cmd.group_count_x = group_count_x;
        cmd.group_count_y = group_count_y;
        cmd.group_count_z = group_count_z;
    }

    void DispatchIndirect(BufferHandle buffer, u64 offset) {
        auto& cmd{Command<DispatchIndirectCommand>(Opcode::DispatchIndirect)};
        cmd.buffer = buffer;
        cmd.offset = offset;
    }

    void Barrier(PipelineStage src_stage, PipelineStage dst_stage, MemoryAccess src_access,
                 MemoryAccess dst_access) {
        auto& cmd{Command<BarrierCommand>(Opcode::Barrier)};
        cmd.src_stage = src_stage;
        cmd.dst_stage = dst_stage;
        cmd.src_access = src_access;
        cmd.dst_access = dst_access;
    }

    void CopyBufferToTexture(const BufferTextureCopyCommand& copy) {
        Command<BufferTextureCopyCommand>(Opcode::CopyBufferToTexture) = copy;
    }

    void CopyTextureToBuffer(const BufferTextureCopyCommand& copy) {
        Command<BufferTextureCopyCommand>(Opcode::CopyTextureToBuffer) = copy;
    }

    void CopyTexture(const CopyTextureCommand& copy) {
        Command<CopyTextureCommand>(Opcode::CopyTexture) = copy;
    }

    void BlitTexture(const BlitTextureCommand& blit) {
        Command<BlitTextureCommand>(Opcode::BlitTexture) = blit;
    }

    void ClearTexture(const ClearTextureCommand& clear) {
        Command<ClearTextureCommand>(Opcode::ClearTexture) = clear;
    }

    void UpdateBuffer(BufferHandle buffer, u64 offset, std::span<const u8> data) {
        const u32 data_bytes{static_cast<u32>(data.size())};
        const u32 payload{static_cast<u32>(sizeof(UpdateBufferCommand)) + data_bytes};
        const u32 aligned{(payload + 7u) & ~7u};
        u8* const raw{AllocPacket(Opcode::UpdateBuffer, aligned)};
        auto* const cmd{reinterpret_cast<UpdateBufferCommand*>(raw)};
        cmd->buffer = buffer;
        cmd->offset = offset;
        cmd->size = data_bytes;
        if (data_bytes != 0) {
            std::memcpy(raw + sizeof(UpdateBufferCommand), data.data(), data_bytes);
        }
    }

    void DebugLabel(PipelineStage /*stage*/, std::string_view label, f32 r = 1.0f,
                    f32 g = 1.0f, f32 b = 1.0f, f32 a = 1.0f) {
        const u32 data_bytes{static_cast<u32>(label.size())};
        const u32 payload{(static_cast<u32>(sizeof(DebugLabelHeader)) + data_bytes + 7u) & ~7u};
        u8* const raw{AllocPacket(Opcode::DebugLabel, payload)};
        auto* const header{reinterpret_cast<DebugLabelHeader*>(raw)};
        header->color[0] = r;
        header->color[1] = g;
        header->color[2] = b;
        header->color[3] = a;
        header->size = data_bytes;
        if (data_bytes != 0) {
            std::memcpy(raw + sizeof(DebugLabelHeader), label.data(), data_bytes);
        }
    }

private:
    [[nodiscard]] u8* AllocPacket(Opcode opcode, u32 payload_bytes) {
        const u64 raw_size{static_cast<u64>(sizeof(PacketHeader)) + payload_bytes};
        const u64 aligned{(raw_size + 7ull) & ~7ull};
        const size_t offset{storage_.size()};
        storage_.resize(offset + static_cast<size_t>(aligned), u8{0});
        auto* const header{reinterpret_cast<PacketHeader*>(storage_.data() + offset)};
        header->opcode = opcode;
        header->flags = 0;
        header->size = static_cast<u32>(aligned);
        return storage_.data() + offset + sizeof(PacketHeader);
    }

    template <typename T>
    T& Command(Opcode opcode) {
        static_assert(std::is_trivially_copyable_v<T>);
        static_assert(alignof(T) <= 8);
        const u32 payload{(static_cast<u32>(sizeof(T)) + 7u) & ~7u};
        T* const out{reinterpret_cast<T*>(AllocPacket(opcode, payload))};
        *out = T{};
        return *out;
    }

    std::vector<u8> storage_;
};

} // namespace OpenMali
