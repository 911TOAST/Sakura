// SPDX-FileCopyrightText: Copyright 2026 suyu Emulator Project
// SPDX-License-Identifier: GPL-3.0-or-later

// See vk_spirv_patches.h for what these patches are and where they come from.

#include "video_core/renderer_vulkan/vk_spirv_patches.h"
#include "video_core/vulkan_common/vulkan_device.h"

#include <algorithm>
#include <cstring>
#include <span>
#include <utility>
#include <vector>

#include "common/logging/log.h"

namespace Vulkan {
namespace {

constexpr u32 OpExtensionOp = 10;
constexpr u32 OpEntryPointOp = 15;
constexpr u32 OpExecutionModeOp = 16;
constexpr u32 OpCapabilityOp = 17;
constexpr u32 OpTypePointer = 32;
constexpr u32 OpConstantNull = 46;
constexpr u32 OpDecorate = 71;
constexpr u32 OpMemberDecorate = 72;
constexpr u32 OpVariable = 59;
constexpr u32 DecorationBuiltIn = 11;
constexpr u32 DecorationLocation = 30;
constexpr u32 DecorationInvariant = 18;
constexpr u32 BuiltInPosition = 0;
constexpr u32 StorageOutput = 3;
constexpr u32 ModelVertex = 0;
constexpr u32 CapSignedZeroInfNanPreserve = 4466;
constexpr u32 ModeSignedZeroInfNanPreserve = 4461;

struct Inst {
    size_t at;
    u32 op;
    u32 len;
};

// Parses the instruction stream (after the 5-word preamble). Returns false on malformed input,
// in which case the caller must leave the module untouched.
bool ParseInstructions(std::span<const u32> in, std::vector<Inst>& insts) {
    for (size_t i = 5; i < in.size();) {
        const u32 len = in[i] >> 16;
        if (len == 0 || i + len > in.size()) {
            return false;
        }
        insts.push_back({i, in[i] & 0xffff, len});
        i += len;
    }
    return true;
}

// Gives every Location-decorated output variable of a vertex module a zero initializer, so a
// Maxwell shader that writes an output only on some paths or components reads 0 instead of
// undefined (NaN on Mali) register garbage. Defined results are unchanged.
bool ZeroInitVertexOutputs(std::span<const u32> in, std::vector<u32>& out) {
    if (in.size() < 5) {
        return false;
    }
    std::vector<Inst> insts;
    if (!ParseInstructions(in, insts)) {
        return false;
    }
    std::vector<u32> location;
    std::vector<std::pair<u32, u32>> pointee; // (pointer type id, pointee type id)
    bool vertex = false;
    for (const Inst& n : insts) {
        const u32* w = &in[n.at];
        if (n.op == OpEntryPointOp && n.len >= 3) {
            vertex |= w[1] == ModelVertex;
        } else if (n.op == OpDecorate && n.len >= 4 && w[2] == DecorationLocation) {
            location.push_back(w[1]);
        } else if (n.op == OpTypePointer && n.len == 4 && w[2] == StorageOutput) {
            pointee.emplace_back(w[1], w[3]);
        }
    }
    if (!vertex || location.empty() || pointee.empty()) {
        return false;
    }
    u32 bound = in[3];
    bool any = false;
    out.assign(in.begin(), in.begin() + 5);
    for (const Inst& n : insts) {
        const u32* w = &in[n.at];
        if (n.op == OpVariable && n.len == 4 && w[3] == StorageOutput &&
            std::find(location.begin(), location.end(), w[2]) != location.end()) {
            const auto pt = std::find_if(pointee.begin(), pointee.end(),
                                         [&](const auto& p) { return p.first == w[1]; });
            if (pt == pointee.end()) {
                return false;
            }
            const u32 zero = bound++;
            out.insert(out.end(), {(3u << 16) | OpConstantNull, pt->second, zero});
            out.insert(out.end(), {(5u << 16) | OpVariable, w[1], w[2], StorageOutput, zero});
            any = true;
            continue;
        }
        out.insert(out.end(), in.begin() + static_cast<long>(n.at),
                   in.begin() + static_cast<long>(n.at + n.len));
    }
    out[3] = bound;
    return any;
}

// Decorates the Position built-in Invariant in vertex shaders, so a depth pre-pass and the
// colour pass that tests EQUAL against its depth agree bit-for-bit on the position. Idempotent:
// ids already decorated Invariant are left alone.
bool MakePositionInvariant(std::span<const u32> in, std::vector<u32>& out) {
    if (in.size() < 5) {
        return false;
    }
    std::vector<Inst> insts;
    if (!ParseInstructions(in, insts)) {
        return false;
    }
    bool vertex = false;
    std::vector<u32> already_invariant;
    for (const Inst& n : insts) {
        const u32* w = &in[n.at];
        if (n.op == OpEntryPointOp && n.len >= 3 && in[n.at + 1] == ModelVertex) {
            vertex = true;
        } else if (n.op == OpDecorate && n.len == 3 && w[2] == DecorationInvariant) {
            already_invariant.push_back(w[1]);
        }
    }
    if (!vertex) {
        return false;
    }
    const auto is_invariant = [&](u32 id) {
        return std::find(already_invariant.begin(), already_invariant.end(), id) !=
               already_invariant.end();
    };
    out.assign(in.begin(), in.begin() + 5);
    bool changed = false;
    for (const Inst& n : insts) {
        const u32* w = &in[n.at];
        out.insert(out.end(), in.begin() + static_cast<long>(n.at),
                   in.begin() + static_cast<long>(n.at + n.len));
        if (n.op == OpDecorate && n.len == 4 && w[2] == DecorationBuiltIn &&
            w[3] == BuiltInPosition && !is_invariant(w[1])) {
            out.insert(out.end(), {(3u << 16) | OpDecorate, w[1], DecorationInvariant});
            changed = true;
        } else if (n.op == OpMemberDecorate && n.len == 5 && w[3] == DecorationBuiltIn &&
                   w[4] == BuiltInPosition && !is_invariant(w[1])) {
            out.insert(out.end(), {(4u << 16) | OpMemberDecorate, w[1], w[2], DecorationInvariant});
            changed = true;
        }
    }
    return changed;
}

// Requests SignedZeroInfNanPreserve for 32-bit floats: Maxwell shaders keep infinities and NaNs
// and the translated code relies on them; without this a compiler may fold them away.
bool PreserveInfNan(std::span<const u32> in, std::vector<u32>& out) {
    if (in.size() < 5) {
        return false;
    }
    std::vector<Inst> insts;
    if (!ParseInstructions(in, insts)) {
        return false;
    }
    size_t after_cap = 0, after_ext = 0, after_mode = 0;
    u32 entry = 0;
    bool already_present = false;
    for (const Inst& n : insts) {
        const u32* w = &in[n.at];
        if (n.op == OpCapabilityOp) {
            after_cap = n.at + n.len;
            already_present |= w[1] == CapSignedZeroInfNanPreserve;
        } else if (n.op == OpExtensionOp) {
            after_ext = n.at + n.len;
            // "SPV_KHR_float_controls" is 6 literal words (22 chars + nul, padded).
            static constexpr char kFloatControls[] = "SPV_KHR_float_controls";
            already_present |= n.len == 7 &&
                               std::memcmp(&in[n.at + 1], kFloatControls, sizeof kFloatControls) == 0;
        } else if (n.op == OpEntryPointOp) {
            if (entry == 0) {
                entry = w[2];
            }
            after_mode = std::max(after_mode, n.at + n.len);
        } else if (n.op == OpExecutionModeOp) {
            after_mode = std::max(after_mode, n.at + n.len);
            already_present |= w[2] == ModeSignedZeroInfNanPreserve;
        }
    }
    if (entry == 0 || after_cap == 0 || after_mode == 0 || already_present) {
        return false; // malformed, or the request is already in the module
    }
    if (after_ext == 0) {
        after_ext = after_cap; // extensions follow the capabilities
    }
    // "SPV_KHR_float_controls" as a literal string: 23 bytes with the nul, 6 words.
    const char name[] = "SPV_KHR_float_controls";
    std::vector<u32> ext((sizeof name + 3) / 4, 0);
    std::memcpy(ext.data(), name, sizeof name);
    ext.insert(ext.begin(), (u32(ext.size() + 1) << 16) | OpExtensionOp);
    const std::vector<u32> cap = {(2u << 16) | OpCapabilityOp, CapSignedZeroInfNanPreserve};
    const std::vector<u32> mode = {(4u << 16) | OpExecutionModeOp, entry,
                                   ModeSignedZeroInfNanPreserve, 32};
    const size_t p[3] = {after_cap, std::max(after_ext, after_cap), after_mode};
    out.assign(in.begin(), in.begin() + static_cast<long>(p[0]));
    out.insert(out.end(), cap.begin(), cap.end());
    out.insert(out.end(), in.begin() + static_cast<long>(p[0]),
               in.begin() + static_cast<long>(p[1]));
    out.insert(out.end(), ext.begin(), ext.end());
    out.insert(out.end(), in.begin() + static_cast<long>(p[1]),
               in.begin() + static_cast<long>(p[2]));
    out.insert(out.end(), mode.begin(), mode.end());
    out.insert(out.end(), in.begin() + static_cast<long>(p[2]), in.end());
    return true;
}

} // Anonymous namespace

bool ApplySpirvCompatPatches(const Device& device, Shader::Stage stage, std::vector<u32>& spirv) {
    const bool is_vertex = stage == Shader::Stage::VertexA || stage == Shader::Stage::VertexB;
    if (!is_vertex && !device.IsMali()) {
        // Nothing applies: the patches only matter on vertex stages or on Mali.
        return false;
    }
    std::vector<u32> patched;
    bool changed = false;
    if (is_vertex) {
        // Zero-init first so Invariant decorates the rewritten module's final instruction stream.
        if (ZeroInitVertexOutputs(spirv, patched)) {
            spirv = std::move(patched);
            patched.clear();
            changed = true;
        }
        if (device.IsMali() && MakePositionInvariant(spirv, patched)) {
            spirv = std::move(patched);
            patched.clear();
            changed = true;
        }
    }
    if (device.IsMali() && PreserveInfNan(spirv, patched)) {
        spirv = std::move(patched);
        changed = true;
    }
    if (changed) {
        LOG_DEBUG(Render_Vulkan, "Applied SPIR-V compat patches to a {} shader",
                  is_vertex ? "vertex" : "compute");
    }
    return changed;
}

} // namespace Vulkan
