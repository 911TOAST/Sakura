// SPDX-FileCopyrightText: Copyright 2026 suyu Emulator Project
// SPDX-License-Identifier: GPL-3.0-or-later

#pragma once

#include <array>
#include <cstddef>
#include <span>
#include <string_view>
#include <type_traits>

#include "common/common_types.h"

// OpenMali — the public value types of Sakura's lightweight Switch-focused GPU API.
//
// OpenMali is not a Mali kernel/userspace driver and is not affiliated with ARM. It is an
// internal renderer contract that talks directly to the platform's EGL / OpenGL ES 3.2 driver on
// the GPU thread, shaped for the exact things a Switch emulator does on a tile-based Mali GPU.
// OpenMali itself does not use Vulkan. See docs/OPENMALI.md.

namespace OpenMali {

template <typename Tag>
struct Handle {
    u32 id{};

    [[nodiscard]] constexpr explicit operator bool() const noexcept {
        return id != 0;
    }
    [[nodiscard]] constexpr bool operator==(const Handle&) const noexcept = default;
    [[nodiscard]] constexpr bool operator!=(const Handle&) const noexcept = default;
};

struct BufferTag;
struct TextureTag;
struct ImageViewTag;
struct SamplerTag;
struct ShaderTag;
struct PipelineTag;

using BufferHandle = Handle<BufferTag>;
using TextureHandle = Handle<TextureTag>;
using ImageViewHandle = Handle<ImageViewTag>;
using SamplerHandle = Handle<SamplerTag>;
using ShaderHandle = Handle<ShaderTag>;
using PipelineHandle = Handle<PipelineTag>;

enum class Result : u32 {
    Ok,
    Pending,
    InvalidArgument,
    Unsupported,
    OutOfMemory,
    DeviceLost,
};

enum class PipelineStatus : u32 {
    Pending,
    Ready,
    Failed,
};

enum class PipelineBindPoint : u32 {
    Graphics,
    Compute,
};

// ---------------------------------------------------------------------------------------------
// Formats
// ---------------------------------------------------------------------------------------------

enum class Format : u32 {
    Undefined = 0,

    R8_UNORM,
    R8_SNORM,
    R8_UINT,
    R8_SINT,

    R16_UNORM,
    R16_SNORM,
    R16_UINT,
    R16_SINT,
    R16_FLOAT,

    R8G8_UNORM,
    R8G8_SNORM,
    R8G8_UINT,
    R8G8_SINT,

    R32_UINT,
    R32_SINT,
    R32_FLOAT,

    R16G16_UNORM,
    R16G16_SNORM,
    R16G16_UINT,
    R16G16_SINT,
    R16G16_FLOAT,

    R8G8B8A8_UNORM,
    R8G8B8A8_SNORM,
    R8G8B8A8_UINT,
    R8G8B8A8_SINT,
    R8G8B8A8_SRGB,
    B8G8R8A8_UNORM,
    B8G8R8A8_SRGB,

    R16G16B16A16_UNORM,
    R16G16B16A16_SNORM,
    R16G16B16A16_UINT,
    R16G16B16A16_SINT,
    R16G16B16A16_FLOAT,

    R32G32_UINT,
    R32G32_SINT,
    R32G32_FLOAT,

    R32G32B32A32_UINT,
    R32G32B32A32_SINT,
    R32G32B32A32_FLOAT,

    R10G10B10A2_UNORM,
    R10G10B10A2_UINT,
    R11G11B10_FLOAT,
    R9G9B9E5_SHAREDEXP,

    D16_UNORM,
    D24_UNORM_S8_UINT,
    D32_FLOAT,
    D32_FLOAT_S8_UINT,

    BC1_RGBA_UNORM,
    BC1_RGBA_SRGB,
    BC2_UNORM,
    BC2_SRGB,
    BC3_UNORM,
    BC3_SRGB,
    BC4_UNORM,
    BC5_UNORM,
    BC6H_UFLOAT,
    BC7_UNORM,
    BC7_SRGB,

    ASTC_4x4_UNORM,
    ASTC_4x4_SRGB,
    ASTC_5x5_UNORM,
    ASTC_5x5_SRGB,
    ASTC_6x6_UNORM,
    ASTC_6x6_SRGB,
    ASTC_8x8_UNORM,
    ASTC_8x8_SRGB,

    MaxValue,
};

struct FormatInfo {
    u32 bytes_per_block{};
    u32 block_width{1};
    u32 block_height{1};
    bool depth{false};
    bool stencil{false};
    bool compressed{false};
    bool srgb{false};
};

// Resolves a guest-neutral format to block geometry. Implemented by the backend/format table.
[[nodiscard]] FormatInfo GetFormatInfo(Format format) noexcept;

// ---------------------------------------------------------------------------------------------
// Resources
// ---------------------------------------------------------------------------------------------

enum class BufferUsage : u32 {
    None = 0,
    Vertex = 1u << 0,
    Index = 1u << 1,
    Uniform = 1u << 2,
    Storage = 1u << 3,
    Indirect = 1u << 4,
    TransferSrc = 1u << 5,
    TransferDst = 1u << 6,
    HostMapped = 1u << 7,
    GuestMemory = 1u << 8,
};

constexpr BufferUsage operator|(BufferUsage a, BufferUsage b) noexcept {
    return static_cast<BufferUsage>(static_cast<u32>(a) | static_cast<u32>(b));
}
constexpr BufferUsage operator&(BufferUsage a, BufferUsage b) noexcept {
    return static_cast<BufferUsage>(static_cast<u32>(a) & static_cast<u32>(b));
}
constexpr bool Any(BufferUsage value) noexcept {
    return static_cast<u32>(value) != 0;
}

struct BufferDesc {
    u64 size{};
    BufferUsage usage{BufferUsage::None};
    // GuestMemory: the backend may alias the mapped guest allocation instead of copying.
    // HostMapped: persistently visible to both CPU and GPU (UMA path on MediaTek Mali).
    bool persistent_map{false};
    std::string_view debug_name;
};

enum class TextureUsage : u32 {
    None = 0,
    Sampled = 1u << 0,
    ColorAttachment = 1u << 1,
    DepthStencilAttachment = 1u << 2,
    TransferSrc = 1u << 3,
    TransferDst = 1u << 4,
    Storage = 1u << 5,
    InputAttachment = 1u << 6,
    Present = 1u << 7,
};

constexpr TextureUsage operator|(TextureUsage a, TextureUsage b) noexcept {
    return static_cast<TextureUsage>(static_cast<u32>(a) | static_cast<u32>(b));
}
constexpr TextureUsage operator&(TextureUsage a, TextureUsage b) noexcept {
    return static_cast<TextureUsage>(static_cast<u32>(a) & static_cast<u32>(b));
}
constexpr bool Any(TextureUsage value) noexcept {
    return static_cast<u32>(value) != 0;
}

enum class TextureType : u32 {
    Type1D,
    Type2D,
    Type3D,
    Cube,
    Type1DArray,
    Type2DArray,
    CubeArray,
};

struct TextureDesc {
    TextureType type{TextureType::Type2D};
    Format format{Format::Undefined};
    u32 width{};
    u32 height{1};
    u32 depth{1};
    u32 layers{1};
    u32 levels{1};
    u32 samples{1};
    TextureUsage usage{TextureUsage::None};
    // Lets the backend use the driver's lossless framebuffer compression (AFBC on Mali) when the
    // format/layout allow it. Render targets and sampled formats win the most.
    bool prefer_compression{true};
    std::string_view debug_name;
};

struct ImageViewDesc {
    TextureHandle texture{};
    Format format{Format::Undefined}; // Undefined = texture's format
    TextureType view_type{TextureType::Type2D};
    u32 base_level{0};
    u32 level_count{1};
    u32 base_layer{0};
    u32 layer_count{1};
};

enum class Filter : u32 {
    Nearest,
    Linear,
};

enum class MipmapMode : u32 {
    Nearest,
    Linear,
};

enum class AddressMode : u32 {
    Repeat,
    MirroredRepeat,
    ClampToEdge,
    ClampToBorder,
    MirrorClampToEdge,
};

enum class BorderColor : u32 {
    TransparentBlack,
    OpaqueBlack,
    OpaqueWhite,
};

struct SamplerDesc {
    Filter min_filter{Filter::Nearest};
    Filter mag_filter{Filter::Nearest};
    MipmapMode mipmap_mode{MipmapMode::Nearest};
    AddressMode address_u{AddressMode::Repeat};
    AddressMode address_v{AddressMode::Repeat};
    AddressMode address_w{AddressMode::Repeat};
    BorderColor border_color{BorderColor::TransparentBlack};
    bool compare_enable{false};
    bool anisotropy_enable{false};
    u32 max_anisotropy{1};
    f32 lod_bias{0.0f};
    f32 min_lod{0.0f};
    f32 max_lod{1000.0f};
};

// ---------------------------------------------------------------------------------------------
// Shaders and pipelines
// ---------------------------------------------------------------------------------------------

enum class ShaderStage : u32 {
    Vertex,
    TessControl,
    TessEval,
    Geometry,
    Fragment,
    Compute,
};

constexpr u32 MaxShaderStages = 5;

enum class ShaderStageFlags : u32 {
    None = 0,
    Vertex = 1u << 0,
    TessControl = 1u << 1,
    TessEval = 1u << 2,
    Geometry = 1u << 3,
    Fragment = 1u << 4,
    Compute = 1u << 5,
};

constexpr ShaderStageFlags operator|(ShaderStageFlags a, ShaderStageFlags b) noexcept {
    return static_cast<ShaderStageFlags>(static_cast<u32>(a) | static_cast<u32>(b));
}
constexpr ShaderStageFlags operator&(ShaderStageFlags a, ShaderStageFlags b) noexcept {
    return static_cast<ShaderStageFlags>(static_cast<u32>(a) & static_cast<u32>(b));
}

enum class ShaderLanguage : u32 {
    GLSL_ES_310,
    GLSL_ES_320,
};

struct ShaderDesc {
    ShaderStage stage{ShaderStage::Vertex};
    // GLSL ES source handed to the Mali GLES compiler. OpenMali does not use SPIR-V or Vulkan.
    ShaderLanguage language{ShaderLanguage::GLSL_ES_320};
    std::span<const u8> source;
    u64 content_hash{};
    std::string_view debug_name;
};

enum class PrimitiveTopology : u32 {
    Points,
    Lines,
    LineStrip,
    Triangles,
    TriangleStrip,
    TriangleFan,
    LinesAdjacency,
    TrianglesAdjacency,
};

enum class CullMode : u32 {
    None,
    Front,
    Back,
    FrontAndBack,
};

enum class FrontFace : u32 {
    CounterClockwise,
    Clockwise,
};

enum class CompareOp : u32 {
    Never,
    Less,
    Equal,
    LessEqual,
    Greater,
    NotEqual,
    GreaterEqual,
    Always,
};

enum class BlendFactor : u32 {
    Zero,
    One,
    SourceColor,
    OneMinusSourceColor,
    SourceAlpha,
    OneMinusSourceAlpha,
    DestinationColor,
    OneMinusDestinationColor,
    DestinationAlpha,
    OneMinusDestinationAlpha,
    ConstantColor,
    OneMinusConstantColor,
    ConstantAlpha,
    OneMinusConstantAlpha,
    SourceAlphaSaturate,
    Source1Color,
    OneMinusSource1Color,
    Source1Alpha,
    OneMinusSource1Alpha,
};

enum class BlendOp : u32 {
    Add,
    Subtract,
    ReverseSubtract,
    Minimum,
    Maximum,
};

enum class LogicOp : u32 {
    Clear,
    And,
    AndReverse,
    Copy,
    AndInverted,
    NoOp,
    Xor,
    Or,
    Nor,
    Equivalent,
    Invert,
    OrReverse,
    OrInverted,
    Nand,
    Set,
};

enum class StencilOp : u32 {
    Keep,
    Zero,
    Replace,
    IncrementAndClamp,
    DecrementAndClamp,
    Invert,
    IncrementAndWrap,
    DecrementAndWrap,
};

enum class ColorWriteMask : u8 {
    None = 0,
    R = 1u << 0,
    G = 1u << 1,
    B = 1u << 2,
    A = 1u << 3,
    All = 0x0F,
};

constexpr ColorWriteMask operator|(ColorWriteMask a, ColorWriteMask b) noexcept {
    return static_cast<ColorWriteMask>(static_cast<u8>(a) | static_cast<u8>(b));
}
constexpr ColorWriteMask operator&(ColorWriteMask a, ColorWriteMask b) noexcept {
    return static_cast<ColorWriteMask>(static_cast<u8>(a) & static_cast<u8>(b));
}

enum class DynamicState : u32 {
    None = 0,
    Viewport = 1u << 0,
    Scissor = 1u << 1,
    DepthBias = 1u << 2,
    BlendConstants = 1u << 3,
    DepthBounds = 1u << 4,
    StencilMasks = 1u << 5,
    LineWidth = 1u << 6,
    PrimitiveTopology = 1u << 7,
    VertexInput = 1u << 8,
};

constexpr DynamicState operator|(DynamicState a, DynamicState b) noexcept {
    return static_cast<DynamicState>(static_cast<u32>(a) | static_cast<u32>(b));
}
constexpr DynamicState operator&(DynamicState a, DynamicState b) noexcept {
    return static_cast<DynamicState>(static_cast<u32>(a) & static_cast<u32>(b));
}

struct VertexBinding {
    u32 binding{};
    u32 stride{};
    u32 divisor{};
    bool per_instance{false};
};

struct VertexAttribute {
    u32 location{};
    u32 binding{};
    Format format{Format::Undefined};
    u32 offset{};
};

struct VertexInputLayout {
    static constexpr u32 MaxBindings = 16;
    static constexpr u32 MaxAttributes = 32;

    std::array<VertexBinding, MaxBindings> bindings{};
    u32 binding_count{};
    std::array<VertexAttribute, MaxAttributes> attributes{};
    u32 attribute_count{};
    bool dynamic{false};
};

struct StencilFaceState {
    StencilOp fail_op{StencilOp::Keep};
    StencilOp pass_op{StencilOp::Keep};
    StencilOp depth_fail_op{StencilOp::Keep};
    CompareOp compare_op{CompareOp::Always};
    u32 compare_mask{0xFF};
    u32 write_mask{0xFF};
    u32 reference{0};
};

struct BlendAttachmentState {
    bool blend_enable{false};
    BlendFactor src_color{BlendFactor::One};
    BlendFactor dst_color{BlendFactor::Zero};
    BlendOp color_op{BlendOp::Add};
    BlendFactor src_alpha{BlendFactor::One};
    BlendFactor dst_alpha{BlendFactor::Zero};
    BlendOp alpha_op{BlendOp::Add};
    ColorWriteMask write_mask{ColorWriteMask::All};
};

struct GraphicsPipelineDesc {
    VertexInputLayout vertex_input;

    // Stage order: vertex, tess control, tess eval, geometry, fragment. Null stages skipped.
    std::array<ShaderHandle, MaxShaderStages> stages{};
    u32 patch_control_points{};

    PrimitiveTopology topology{PrimitiveTopology::Triangles};
    bool primitive_restart{false};
    bool rasterizer_discard{false};
    CullMode cull_mode{CullMode::None};
    FrontFace front_face{FrontFace::CounterClockwise};
    bool depth_clamp{false};
    bool depth_bias_enable{false};
    f32 depth_bias_constant{0.0f};
    f32 depth_bias_slope{0.0f};
    f32 line_width{1.0f};

    bool depth_test{false};
    bool depth_write{false};
    CompareOp depth_compare{CompareOp::Always};
    bool depth_bounds_test{false};
    f32 min_depth_bounds{0.0f};
    f32 max_depth_bounds{1.0f};

    bool stencil_test{false};
    StencilFaceState stencil_front{};
    StencilFaceState stencil_back{};

    std::array<BlendAttachmentState, 8> blend_attachments{};
    u32 color_attachment_count{};
    bool logic_op_enable{false};
    LogicOp logic_op{LogicOp::Copy};
    bool dual_source_blend{false};

    Format depth_stencil_format{Format::Undefined};
    std::array<Format, 8> color_formats{};
    u32 samples{1};

    // State listed here must be re-specified through dynamic commands. Everything else is baked
    // into the pipeline object, so pipeline lookups are a key hit instead of state translation.
    DynamicState dynamic_state{DynamicState::None};
    bool depth_read_only{false};
    bool feedback_loop{false};
};

struct ComputePipelineDesc {
    ShaderHandle shader{};
    u32 shared_memory_size{};
};

// ---------------------------------------------------------------------------------------------
// Descriptors
// ---------------------------------------------------------------------------------------------

enum class DescriptorType : u32 {
    UniformBuffer,
    StorageBuffer,
    SampledTexture,
    StorageImage,
    CombinedImageSampler,
    InputAttachment,
};

// Flat descriptor table entry. Slots are dense and declared by the pipeline; the backend maps
// them onto one pre-baked descriptor layout / push-descriptor template. No per-draw VkDescriptorSet
// allocation is required.
struct DescriptorValue {
    u32 slot{};
    DescriptorType type{DescriptorType::SampledTexture};
    BufferHandle buffer{};
    ImageViewHandle view{};
    SamplerHandle sampler{};
    u64 offset{};
    u64 range{};
};

// ---------------------------------------------------------------------------------------------
// Render pass and draw state
// ---------------------------------------------------------------------------------------------

struct Rect2D {
    s32 x{};
    s32 y{};
    u32 width{};
    u32 height{};
};

struct ClearValue {
    f32 color[4]{};
    f32 depth{1.0f};
    u32 stencil{};
};

enum class LoadOp : u32 {
    Load,
    Clear,
    // Contents are undefined at pass start. On a tiler this skips the whole attachment read and
    // is only valid when no draw in the pass depends on prior contents.
    Discard,
};

enum class StoreOp : u32 {
    Store,
    // Skip writing the tile back to memory. Valid only when the next pass provably discards or
    // re-clears the target; never use for images that are presented, sampled or loaded later.
    Discard,
};

struct ColorAttachment {
    ImageViewHandle view{};
    ImageViewHandle resolve_view{};
    LoadOp load{LoadOp::Load};
    StoreOp store{StoreOp::Store};
    ClearValue clear{};
};

struct DepthStencilAttachment {
    ImageViewHandle view{};
    LoadOp load{LoadOp::Load};
    StoreOp store{StoreOp::Store};
    ClearValue clear{};
    bool read_only{false};
};

struct RenderPassDesc {
    static constexpr u32 MaxColorAttachments = 8;

    std::array<ColorAttachment, MaxColorAttachments> colors{};
    u32 color_count{};
    DepthStencilAttachment depth_stencil{};
    bool has_depth_stencil{false};
    Rect2D render_area{};
};

enum class IndexType : u32 {
    U16,
    U32,
};

struct Viewport {
    f32 x{0.0f};
    f32 y{0.0f};
    f32 width{1.0f};
    f32 height{1.0f};
    f32 min_depth{0.0f};
    f32 max_depth{1.0f};
};

struct Scissor {
    s32 x{};
    s32 y{};
    u32 width{};
    u32 height{};
};

enum class PipelineStage : u32 {
    None = 0,
    VertexInput = 1u << 0,
    VertexShader = 1u << 1,
    Tessellation = 1u << 2,
    GeometryShader = 1u << 3,
    FragmentShader = 1u << 4,
    ColorAttachment = 1u << 5,
    DepthStencil = 1u << 6,
    ComputeShader = 1u << 7,
    Transfer = 1u << 8,
    Host = 1u << 9,
    AllGraphics = 1u << 10,
    AllCommands = 1u << 11,
};

constexpr PipelineStage operator|(PipelineStage a, PipelineStage b) noexcept {
    return static_cast<PipelineStage>(static_cast<u32>(a) | static_cast<u32>(b));
}
constexpr PipelineStage operator&(PipelineStage a, PipelineStage b) noexcept {
    return static_cast<PipelineStage>(static_cast<u32>(a) & static_cast<u32>(b));
}

enum class MemoryAccess : u32 {
    None = 0,
    Read = 1u << 0,
    Write = 1u << 1,
    Color = 1u << 2,
    DepthStencil = 1u << 3,
    ShaderRead = 1u << 4,
    ShaderWrite = 1u << 5,
    TransferRead = 1u << 6,
    TransferWrite = 1u << 7,
    HostRead = 1u << 8,
    HostWrite = 1u << 9,
};

constexpr MemoryAccess operator|(MemoryAccess a, MemoryAccess b) noexcept {
    return static_cast<MemoryAccess>(static_cast<u32>(a) | static_cast<u32>(b));
}
constexpr MemoryAccess operator&(MemoryAccess a, MemoryAccess b) noexcept {
    return static_cast<MemoryAccess>(static_cast<u32>(a) & static_cast<u32>(b));
}

} // namespace OpenMali
