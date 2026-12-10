#!/usr/bin/env python3
# SPDX-FileCopyrightText: Copyright 2026 Sakura contributors
# SPDX-License-Identifier: GPL-3.0-or-later
"""Regression invariants for STABILITY_REPORT DB-23..DB-29 (shader/pipeline cache).

Static source checks (no Vulkan device or C++ build available in the audit
environment). Each check fails on the pre-fix code shape described in
STABILITY_REPORT.md.
"""
import pathlib
import sys

ROOT = pathlib.Path(__file__).resolve().parent.parent
failures = []


def check(name, ok):
    print(f"{'OK  ' if ok else 'FAIL'} {name}")
    if not ok:
        failures.append(name)


def read(rel):
    return (ROOT / rel).read_text()


tw = read("src/common/thread_worker.h")
check("DB-23 thread worker contains task exceptions",
      'LOG_ERROR(Common, "Thread worker task threw' in tw and "task();" in tw)

isberd = read("src/shader_recompiler/frontend/maxwell/translate/impl/"
              "internal_stage_buffer_entry_read.cpp")
check("DB-28 ISBERD reserved encodings throw, never UNREACHABLE",
      "default: UNREACHABLE()" not in isberd
      and isberd.count('throw NotImplementedException("ISBERD reserved encoding")') == 4)

pc = read("src/video_core/renderer_vulkan/vk_pipeline_cache.cpp")

ser = pc[pc.index("size_t PipelineCache::SerializeVulkanPipelineCache"):]
ser = ser[:ser.index("std::filesystem::rename")]
check("DB-26 serialize loops on VK_INCOMPLETE",
      "VK_INCOMPLETE" in ser and "cache_data.resize(required)" in ser)
check("DB-26 serialize checks cap before allocating",
      ser.index("cache_size > max_size") < ser.index("cache_data.resize(cache_size)"))
check("DB-26 serialize checks Read results",
      ser.count("pipeline_cache.Read(&cache_size, nullptr) != VK_SUCCESS") == 1
      and "result != VK_SUCCESS" in ser)

load = pc[pc.index("vk::PipelineCache PipelineCache::LoadVulkanPipelineCache"):]
check("DB-27 load discards driver-rejected blob",
      "Driver rejected cached pipeline blob" in load
      and load.count("catch (const vk::Exception& e)") >= 2)

lg = pc[pc.index("const auto load_graphics"):]
lg = lg[:lg.index("workers.QueueWork")]
check("DB-24 load_graphics validates env/stage count",
      "expected_envs" in lg and "envs.size() != expected_envs" in lg)
check("DB-24 primary env span guarded",
      'throw Shader::LogicError(' in pc
      and "Cached pipeline key claims more stages than serialized envs" in pc)
check("DB-24 dump-handler env span guarded",
      "this handler must not throw" in pc)

env = read("src/video_core/shader_environment.cpp")
deser = env[env.index("void FileEnvironment::Deserialize"):]
deser = deser[:deser.index("code.resize(Common::DivCeil(code_size")]
check("DB-25 Deserialize bounds code_size by remaining file bytes",
      "code_size exceeds remaining file size" in deser)

rpc = read("src/video_core/renderer_vulkan/vk_render_pass_cache.cpp")
get = rpc[rpc.index("VkRenderPass RenderPassCache::Get"):]
check("DB-29 render-pass cache erases entry on creation failure",
      "cache.erase(pair)" in get)

print()
if failures:
    print(f"check_shader_cache: FAIL ({len(failures)} invariant(s))")
    sys.exit(1)
print("check_shader_cache: PASS")
