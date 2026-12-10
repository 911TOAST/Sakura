#!/usr/bin/env python3
# SPDX-FileCopyrightText: Copyright 2026 Sakura contributors
# SPDX-License-Identifier: GPL-3.0-or-later
"""Regression invariants for STABILITY_REPORT DB-05..DB-10 (present/swapchain).

Static source checks (no Vulkan device or C++ build available in the audit
environment). Each check fails on the pre-fix code shape described in
STABILITY_REPORT.md.
"""
import pathlib
import sys

ROOT = pathlib.Path(__file__).resolve().parent.parent
PM = ROOT / "src/video_core/renderer_vulkan/vk_present_manager.cpp"
SC = ROOT / "src/video_core/renderer_vulkan/vk_swapchain.cpp"
SCH = ROOT / "src/video_core/renderer_vulkan/vk_swapchain.h"

failures = []


def check(name, ok):
    print(f"{'OK  ' if ok else 'FAIL'} {name}")
    if not ok:
        failures.append(name)


pm = PM.read_text()
sc = SC.read_text()
sch = SCH.read_text()

# DB-05: old surface must be retired (moved to a local) before the new surface is
# assigned, at all three recreation sites, so the swapchain built from it is
# destroyed while the old surface is still alive.
check("DB-05 surface retired before assignment x3",
      pm.count("vk::SurfaceKHR retired_surface{std::move(surface)}") == 3)

# DB-06a: copy-path recreation waits for device idle before destroying semaphores.
recreate = pm[pm.index("void PresentManager::RecreateSwapchain(Frame* frame) {"):]
recreate = recreate[:recreate.index("swapchain.Create(*surface")]
check("DB-06a RecreateSwapchain WaitIdle before Create",
      "WaitIdle()" in recreate)

# DB-06b: present_done fence retired before the surface-lost retry resubmits it.
check("DB-06b present_done retired around Present",
      "frame->present_done.Wait() == VK_SUCCESS" in pm
      and "frame->present_done.Reset()" in pm)

# DB-07: unexpected acquire results throw instead of reporting a stale success.
acquire = sc[sc.index("bool Swapchain::AcquireNextImage"):]
acquire = acquire[:acquire.index("void Swapchain::Present(VkSemaphore")]
check("DB-07 unexpected acquire throws vk::Check",
      "default:" in acquire and "vk::Check(result)" in acquire
      and 'LOG_ERROR(Render_Vulkan, "vkAcquireNextImageKHR returned' not in acquire)

# DB-08: zero-extent / null-surface Create tears down to the empty state.
create = sc[sc.index("void Swapchain::Create("):]
create = create[:create.index("bool Swapchain::AcquireNextImage")]
check("DB-08 zero-extent Create cleans up",
      create.count("image_count = 0") >= 2 and create.count("images.clear()") >= 2)
check("DB-08 empty-semaphore acquire guard",
      "if (present_semaphores.empty())" in acquire)

# DB-09: suboptimal acquire returns false (image accepted); loops are bounded.
check("DB-09 suboptimal accepted (return false after latch)",
      "    return false;\n}" in acquire)
check("DB-09 direct acquire loop bounded",
      "attempt < 4 && !acquired" in pm)
check("DB-09 copy acquire loop bounded",
      "attempt < 4 && swapchain.AcquireNextImage()" in pm)
check("DB-09 copy surface-lost retry bounded",
      "++attempts > 4" in pm)

# DB-10: present-side suboptimal latches the flag; NeedsRecreation includes outdated.
present = sc[sc.index("void Swapchain::Present(VkSemaphore render_semaphore, u32 presented_image) {"):]
present = present[:present.index("bool Swapchain::InitDisplayTiming()")]
check("DB-10 present SUBOPTIMAL sets is_suboptimal",
      "case VK_SUBOPTIMAL_KHR:" in present and "is_suboptimal = true" in present)
check("DB-10 NeedsRecreation includes IsOutDated",
      "return IsOutDated() || IsSubOptimal() || NeedsPresentModeUpdate();" in sch)

print()
if failures:
    print(f"check_vulkan_present: FAIL ({len(failures)} invariant(s))")
    sys.exit(1)
print("check_vulkan_present: PASS")
