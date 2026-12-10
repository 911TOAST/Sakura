// SPDX-FileCopyrightText: Copyright 2026 Sakura Emulator Project
// SPDX-License-Identifier: GPL-3.0-or-later
//
// Host regression test for DeriveClearLoadOp (vk_clear_derive.h).
// Build: g++ -std=c++20 -I. tests/clear_derive_test.cpp -o /tmp/clear_derive_test
//
// Covers the compact-index contract: render pass attachments skip absent RT slots, so the
// clear mask and clear-value index must use the compact attachment index, not the RT slot.

#include <cstdio>
#include <limits>

#include "video_core/renderer_vulkan/vk_clear_derive.h"

using namespace Vulkan;

static int failures = 0;
#define CHECK(cond, msg)                                                                 \
    do {                                                                                 \
        if (!(cond)) {                                                                   \
            std::printf("FAIL: %s (line %d)\n", msg, __LINE__);                          \
            ++failures;                                                                  \
        }                                                                                \
    } while (0)

static ClearRequest BaseReq() {
    ClearRequest req{};
    req.use_color = true;
    req.clear_r = req.clear_g = req.clear_b = req.clear_a = true;
    req.rect_x = req.rect_y = 0;
    req.rect_w = req.area_w = 640;
    req.rect_h = req.area_h = 480;
    req.layer0_single = true;
    return req;
}

int main() {
    const ClearFbShape shape{.num_color_buffers = 2, .has_depth = true, .has_stencil = false,
                             .single_layer = true};

    // RT slot 1 cleared, slot 0 absent on the framebuffer: slot 1 is compact attachment 0.
    {
        auto req = BaseReq();
        req.rt = 1;
        req.rt_compact = 0;
        const auto plan = DeriveClearLoadOp(req, shape);
        CHECK(plan.use_clear_variant, "variant selected for compact 0");
        CHECK(plan.color_mask == 0b01, "mask uses compact index, not slot");
        CHECK(plan.value_color_index == 0, "value index uses compact index");
    }

    // RT slot 1 cleared with slot 0 present: compact index 1.
    {
        auto req = BaseReq();
        req.rt = 1;
        req.rt_compact = 1;
        const auto plan = DeriveClearLoadOp(req, shape);
        CHECK(plan.color_mask == 0b10, "mask bit 1 when slot 0 present");
        CHECK(plan.value_color_index == 1, "value index 1");
    }

    // Cleared slot absent from the framebuffer: compact sentinel must not produce a clear.
    {
        auto req = BaseReq();
        req.rt = 0;
        req.rt_compact = (std::numeric_limits<u32>::max)();
        const auto plan = DeriveClearLoadOp(req, shape);
        CHECK(plan.color_mask == 0, "absent slot yields no colour clear");
    }

    // Compact index out of range for the framebuffer shape.
    {
        auto req = BaseReq();
        req.rt = 3;
        req.rt_compact = 2;
        const auto plan = DeriveClearLoadOp(req, shape);
        CHECK(plan.color_mask == 0, "out-of-range compact index yields no colour clear");
    }

    // Channel subset: loadOp CLEAR cannot write a subset, regardless of indexing.
    {
        auto req = BaseReq();
        req.rt = 1;
        req.rt_compact = 0;
        req.clear_a = false;
        const auto plan = DeriveClearLoadOp(req, shape);
        CHECK(plan.color_mask == 0, "channel subset keeps explicit path");
    }

    // Depth-only clear still works when the colour slot is absent.
    {
        auto req = BaseReq();
        req.use_color = false;
        req.rt_compact = (std::numeric_limits<u32>::max)();
        req.use_depth = true;
        const auto plan = DeriveClearLoadOp(req, shape);
        CHECK(plan.use_clear_variant && plan.depth_clear, "depth-only variant");
        CHECK(PlanIsLegacyAllAspect(plan, shape) == false, "not legacy (colour missing)");
    }

    // Legacy predicate with a single-colour framebuffer fully cleared.
    {
        const ClearFbShape one{.num_color_buffers = 1, .has_depth = false,
                               .has_stencil = false, .single_layer = true};
        auto req = BaseReq();
        req.rt = 0;
        req.rt_compact = 0;
        const auto plan = DeriveClearLoadOp(req, one);
        CHECK(PlanIsLegacyAllAspect(plan, one), "single-colour full clear is legacy");
    }

    if (failures == 0) {
        std::printf("clear_derive_test: all checks passed\n");
        return 0;
    }
    std::printf("clear_derive_test: %d failure(s)\n", failures);
    return 1;
}
