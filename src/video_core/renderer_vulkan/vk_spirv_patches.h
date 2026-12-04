// SPDX-FileCopyrightText: Copyright 2026 suyu Emulator Project
// SPDX-License-Identifier: GPL-3.0-or-later

// SPIR-V binary-level compatibility patches applied after EmitSPIRV.
//
// Adapted from the NieR:Automata Android native port (MIT, Copyright 2026 BelmanteGu,
// https://github.com/Brandon04Gonzalez/nier-android, runtime/src/nvn/nvn_spirv_patch.cpp),
// which validated these fixes against real game breakage:
//  - ZeroInitVertexOutputs: a Maxwell vertex shader may write an output only on some paths or
//    only some of its components; the rest is undefined in SPIR-V and may hold NaN garbage on
//    Mali, which a fragment shader normalizing a tangent frame turns into NaN lighting (black
//    characters/terrain). Giving every Location output a zero initializer makes the undefined
//    reads read 0 instead; defined results are unchanged.
//  - MakePositionInvariant: a colour pass after a depth pre-pass tests EQUAL against depth
//    another vertex shader wrote. Two shaders computing the same position may round differently
//    unless the output is decorated Invariant, leaving characters black. Decorating every vertex
//    shader's Position Invariant makes the passes agree.
//  - PreserveInfNan: Maxwell shaders keep infinities and NaNs (min against 1/0, NaN compares)
//    and the translated code relies on it. Vulkan lets a compiler assume finite values unless
//    SignedZeroInfNanPreserve is requested, so request it for 32-bit floats.

#pragma once

#include "common/common_types.h"
#include "shader_recompiler/shader_info.h"
#include "shader_recompiler/stage.h"

namespace Vulkan {

class Device;

/// Applies the vendor-compat SPIR-V patches appropriate for `device` and `stage` in place.
/// Cheap no-ops when nothing applies. Returns true when the module was modified.
bool ApplySpirvCompatPatches(const Device& device, Shader::Stage stage,
                             std::vector<u32>& spirv);

} // namespace Vulkan
