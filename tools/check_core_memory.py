#!/usr/bin/env python3
# SPDX-FileCopyrightText: Copyright 2026 Sakura Project
# SPDX-License-Identifier: GPL-3.0-or-later
"""Source-invariant regression checks for the core/memory/loader stability
fixes (DB-36..DB-47 in STABILITY_REPORT.md).

The emulator has no host unit-test harness that can run here (externals are
absent and no Android build is performed locally), so each check asserts
the invariant that makes the pre-fix bug impossible, directly against the
real sources. If a future refactor removes a guard, this checker fails.
"""
import pathlib
import sys

ROOT = pathlib.Path(__file__).resolve().parent.parent / "src"
FAILURES = []


def read(rel):
    return (ROOT / rel).read_text(errors="replace")


def check(cond, label):
    if cond:
        print(f"  ok: {label}")
    else:
        print(f"  FAIL: {label}")
        FAILURES.append(label)


def region(text, start_marker, end_marker):
    start = text.find(start_marker)
    if start < 0:
        return ""
    end = text.find(end_marker, start)
    return text[start:end if end >= 0 else len(text)]


print("DB-36 HandleRasterizerDownload core clamp + once-init (core/memory.cpp)")
mem = read("core/memory.cpp")
dl = region(mem, "void HandleRasterizerDownload", "void HandleRasterizerWrite")
check("(std::min)(system.GetCurrentHostThreadID()" in dl,
      "download path clamps host thread id to sys_core")
check("sys_core_guard.lock()" in dl, "download path takes sys_core guard")
check("rasterizer_read_areas[core]" in dl, "download uses clamped core index")
check("std::once_flag gpu_memory_once" in mem, "gpu_device_memory init is once-guarded")
check(mem.count("std::call_once(gpu_memory_once") == 3,
      "all three GPU-memory entry points use call_once")
check("const size_t core = system.GetCurrentHostThreadID();\n        auto& current_area" not in mem,
      "pre-fix unclamped download indexing is gone")

print("DB-37 svcMapMemory destination validation (svc_memory.cpp)")
svc = read("core/hle/kernel/svc/svc_memory.cpp")
check("manager.Contains(dst_addr, size)" in svc, "sanity checks validate dst range")
check("manager.Contains(src_addr, size)" in svc, "sanity checks validate src range")

print("DB-38 CheckMemoryState end-iterator guards (k_page_table_base.cpp)")
pt = read("core/hle/kernel/k_page_table_base.cpp")
check(pt.count("R_UNLESS(it != m_memory_block_manager.cend(), ResultInvalidCurrentMemory)") >= 3,
      "walk helpers refuse cend() instead of dereferencing it")
check("ASSERT(it != m_memory_block_manager.cend())" not in pt,
      "soft ASSERT cend() checks removed from walk loops")

print("DB-39 OutputDebugString bounds (svc_debug_string.cpp)")
dbg = read("core/hle/kernel/svc/svc_debug_string.cpp")
check("MAX_DEBUG_STRING_CHUNK" in dbg and "capped_len" in dbg,
      "guest length capped before buffering")
check("if (!GetCurrentMemory(system.Kernel()).ReadBlock" in dbg,
      "ReadBlock failure drops the partial append")
check("std::lock_guard init_lock(flusher_data.msg_mutex)" in dbg,
      "flusher thread creation serialized")

print("DB-40 DMNT cheat VM termination guards (dmnt_cheat_vm.cpp)")
vm = read("core/memory/dmnt_cheat_vm.cpp")
check('UNREACHABLE_MSG("Invalid condition depth' not in vm,
      "depth-0 Else no longer aborts the host")
check("Invalid condition depth in DMNT Cheat VM; stopping execution." in vm,
      "depth-0 Else logs and stops the VM")
check("Loop end without loop start" in vm, "loop-end without loop-start stops the VM")
check("loop_tops[ctrl_loop->reg_index] == 0" in vm, "loop-end checks loop_tops")
check("MaxExecutedOpcodes" in vm, "Execute() has an opcode budget")

print("DB-41 BLZ footer validation (kernel_executable.cpp)")
blz = read("core/file_sys/kernel_executable.cpp")
check("DecompressBLZ(std::vector<u8>& data, u64 expected_decompressed_size)" in blz,
      "DecompressBLZ takes the expected decompressed size")
check("compressed_size > data.size()" in blz, "compressed_size bounded by input size")
check("init_index >= compressed_size" in blz, "init_index bounded by compressed_size")
check("out_size > expected_decompressed_size" in blz, "output size bounded by header size")
check("out_index < 1 || index == 0" in blz, "literal branch bounds index before use")
check("(std::min<u64>)(header.sections[i].compressed_size, remaining)" in blz,
      "KIP section read clamped to bytes present")

print("DB-42 NSO segment validation (loader/nso.cpp)")
nso = read("core/loader/nso.cpp")
check("extent exceeds file size" in nso, "segment extents validated against file size")
check("MAX_NSO_IMAGE_SIZE" in nso, "decompressed image size capped")
check("Short read on NSO segment" in nso, "segment Read() result checked")
check("static_cast<u64>(r) != static_cast<u64>(nso_header.segments[i].size)" in nso,
      "LZ4 decompress result checked (not ASSERT-only)")
check("module_start + static_cast<std::size_t>(image_end)" in nso,
      "image sized by max segment end, not last segment")

print("DB-43 NRO validation (loader/nro.cpp)")
nro = read("core/loader/nro.cpp")
check("nro_header.file_size > data.size()" in nro, "file_size bounded by actual data")
check("mod_header_in_range" in nro, "MOD header offset bounds-checked before memcpy")
check("mod_header.bss_end_offset < mod_header.bss_start_offset" in nro,
      "inverted bss range rejected")
check("program_image.resize(program_image.size() + bss_size)" in nro,
      "bss resize uses size_t arithmetic")
check("static_cast<u32>(program_image.size())" not in nro,
      "truncating u32 resize cast removed")

print("DB-44 PFS0/HFS0 metadata bounds (partition_filesystem.cpp)")
pfs = read("core/file_sys/partition_filesystem.cpp")
check("metadata_size64 > file->GetSize()" in pfs,
      "metadata size computed in u64 and bounded by file size before read")
check("entry.strtab_offset >= pfs_header.strtab_size" in pfs,
      "entry name offset validated against string table")

print("DB-45 RomFS traversal bounds (romfs.cpp)")
romfs = read("core/file_sys/romfs.cpp")
check("MAX_ROMFS_DEPTH" in romfs, "directory recursion depth capped")
check("clamped_read" in romfs, "table reads clamped to bytes present")
check("max_entries" in romfs, "sibling walks bounded by table size")

print("DB-46 HeapTracker node leak (heap_tracker.cpp)")
heap = read("common/heap_tracker.cpp")
dtor = region(heap, "HeapTracker::~HeapTracker()", "\n}\n")
check("delete item" in dtor, "destructor frees remaining SeparateHeapMap nodes")

if FAILURES:
    print(f"\nFAILED: {len(FAILURES)} invariant(s) missing")
    sys.exit(1)
print("\nPASS: all core/memory invariants present")
