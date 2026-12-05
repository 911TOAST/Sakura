# Sakura optimized build — performance reports

Date: 2026-10-24 (CPU pass), updated 2026-12-03 (mild adaptive frame skip + guest RAM/heap large pages), updated 2026-12-03 (peak native codegen pass), updated 2026-12-03 (frame-health HUD + overlay poll pass), updated 2026-11-25 (hot-path micro pass + flush governor), updated 2026-11-14 (memory budget pass), updated 2026-11-12 (Mali layout experiments + BCn→ASTC)

## 2026-12-03 pass 3 — mild adaptive frame skip + guest RAM / heap large pages

Branch: `perf/audit-pass-2026-12`. Files:
`src/video_core/renderer_vulkan/renderer_vulkan.{h,cpp}`,
`src/video_core/renderer_vulkan/vk_present_manager.{h,cpp}`, `src/common/settings.h`,
`src/common/host_memory.cpp`, the settings enum/view/strings in the Kotlin app, and
`src/android/app/src/main/jni/{CMakeLists.txt,native.cpp}`.

### What changed

- **`renderer_adaptive_frame_skip` (new, on by default only on Android, in
  RendererAdvanced).** This is the "frame skip" that previously only existed for
  *static* frames (`renderer_static_frame_skip`, developer switch, off): the old
  path keeps the displayed frame only while the guest records no draw at all. The
  new path covers the opposite case, a title that keeps drawing but cannot
  compose at the pace the frame-pacing setting asks for. Once the interval
  between two `Composite` calls has stayed over 1.25x the pacing budget for 30
    frames, one frame in three keeps the image already on screen instead of compositing another late one, so the present queue stops backing up behind
  the display. The budget is floored at a 60 Hz frame, so a 120 FPS pacing cap
  on a 60 Hz panel cannot make every on-time frame look late; only a sustained
  drop below about 48 FPS arms it. It never holds two frames in a row (two presented frames between
  holds), needs half a second of sustained overload to arm, turns itself off
  after 90 in-budget frames, and is skipped entirely while frame generation is
  on or a screenshot was requested. The guest keeps running at full speed; only
  which frame the display shows changes. No emulation state is touched.
- **`FramePacingTargetNs` moved from the anonymous namespace of
  `vk_present_manager.cpp` to the `Vulkan` namespace, declared in
  `vk_present_manager.h`.** The skip policy and the ADPF report now compare the
  frame interval against the same pacing budget instead of the skip path
  hardcoding 16.67 ms (which would skip at a 30 FPS cap the frame that is
  actually on time, and never skip at a 120 FPS cap).
- **Guest RAM large pages placed where the memory actually is.**
  `host_memory.cpp` used to call `madvise(MADV_HUGEPAGE)` on the `PROT_NONE`
  reservation, which `Map()` immediately replaces with a `MAP_FIXED` slice per
  guest range; a VMA-level hint does not survive that, so the call had no
  effect. The hint is now placed on the backing `memfd` mapping (which holds
  every guest page) and on each guest slice after its `mmap` in `Map()`. Fastmem
  and NCE run guest memory through the host MMU, so this is one TLB entry per
  2 MiB of guest RAM instead of one per 4 KiB when the kernel's shmem THP policy
  allows it. `madvise` failing (shmem THP disabled) is ignored, exactly like
  before.
- **mimalloc tuned for an emulator instead of a server.** The optimized flavor
  already replaces scudo with mimalloc. `native.cpp` now sets two of its options
  before anything allocates: `mi_option_allow_large_os_pages` (mimalloc then
  asks for 2 MiB pages on its arenas and eager commits, and otherwise disables
  THP for the whole process, per `prim/unix/prim.c`) and `mi_option_purge_delay`
  from 10 ms to 1000 ms, so a segment freed and reallocated every frame is not
  decommitted and faulted back in each time. Guarded by
  `SAKURA_USE_MIMALLOC`, which the JNI CMake now defines only when the mimalloc
  target exists, so the mainline flavor is unchanged.

### Considered and skipped

- **Skipping guest draws (the Dolphin/PPSSPP style frame skip)**: that is the
  only variant that removes guest GPU time, but a frame whose render target is
  sampled later (bloom, shadow cascades, any title that reads back its own color
  buffer) would read stale pixels. The audit's own list keeps correctness of
  guest rendering ahead of this, so the skip stops at composition.
- **`MADV_COLLAPSE` at guest-map time**: synchronous, so collapsing 6-12 GiB at
  load would stall boot; THP may still collapse the hinted ranges in the
  background.
- **16 KB ELF segments**: already the default of NDK r28; verified on this
  machine by linking a throwaway shared object with the NDK
  `aarch64-linux-android26` driver and reading its program headers
  (`LOAD ... Align 0x4000`), so no flag was added. It is a load/alignment win,
  not a per-frame one.
- **MME ARM64 JIT, bindless descriptors, `AHardwareBuffer` guest RAM, and
  `VK_GOOGLE_display_timing`**: still the scoped items from
  `docs/MOBILE_PERF_AUDIT.md`. Each needs a device to validate against and a
  wrong descriptor stride or a stale descriptor set is a GPU hang, not a visual
  glitch.

### Verification

- No full local build (AGENTS.md Step 3 defers it to GitHub Actions) and no
  device attached, so **no FPS, frametime, thermal or memory number is claimed**.
  What is claimed is the mechanism: which call was ineffective, where the hint
  or option now lands, and the exact limits the skip policy enforces.
- What was checked locally: brace/parenthesis balance (with comments and
  strings stripped) for every edited C++/header file, `strings.xml` parsed as
  XML, and the Kotlin enum name, settings view entry and strings IDs counted to
  match; the moved `FramePacingTargetNs` was read back at its new `Vulkan`
  scope.
- **Not compiled**: this tree has no `compile_commands.json` (it has never been
  configured locally) and AGENTS.md defers compilation to GitHub Actions, so
  none of the changed C++ has been through a compiler yet. The first real
  check is a local configure/build or the `android-ci.yml` run, not this pass.

## 2026-12-03 pass 2 — peak native codegen (whole-program devirtualization, PLT-free external calls)

Branch: `perf/audit-pass-2026-12`. Files: `src/android/app/build.gradle.kts`,
`src/CMakeLists.txt`. Both changes apply to the `optimized` flavor only; the
mainline, legacy and debug flavors keep their previous flags.

### What changed

- **`-fwhole-program-vtables` + `-Wl,--lto-whole-program-visibility`**: the
  optimized flavor already compiles with `-flto=thin`, `-O3`,
  `-fvisibility=hidden -fvisibility-inlines-hidden` and
  `-fno-semantic-interposition`, so every vtable in this library is sealed and
  hidden, but each ThinLTO partition still assumed a vtable could be replaced
  after the fact, which discards devirtualization. The compile-side option opts
  into whole-program vtable analysis and the link-side option tells the linker's
  LTO to act on it across partitions. Indirect calls through `Core::System`,
  the `Renderer*` hierarchy, HLE service bases and the shader/recompiler
  interfaces become direct calls, and the vtable-slot load before each of them
  goes away. This is the same optimization family as the WPD-enabled releases
  of LLVM/clang, not a behaviour change: it relies on the hierarchy being
  closed, which `final`/hidden visibility already guarantee in this tree.
- **`-fno-plt`** (compile side): calls into Bionic and libc++ that live outside
  this library (`malloc`/`free`, pthreads, `ioctl`, `dl*`, `memcpy`, ...) were
  emitted as a `bl symbol` through a PLT stub. `-fno-plt` emits
  `ldr xN, [xN, :got_lo12:symbol]` + `blr xN` instead, so each such call loses
  the stub's `adrp`/`ldr`/`br` sequence and an extra taken branch. Calls inside
  this library were already direct because their symbols are hidden; the
  difference is visible in the disassembly: `bl ext_call` becomes
  `adrp x8, :got:ext_call; ldr x8, [x8, :got_lo12:ext_call]; blr x8`.
  It is also applied to the C dependencies built here (mbedtls, libusb,
  astc-encoder) through `cFlags`.
- **`-Wl,-Bsymbolic-functions`** (link side): lld's default for `-shared` is
  `--Bno-symbolic` ("Don't bind default visibility defined symbols locally",
  `ld.lld --help`), so calls to exported definitions inside this library still
  went through a preemptible GOT/PLT slot. Binding them at link time makes those
  call sites direct and stops the loader from publishing them as preemptible;
  this is the link-time half of the `-fno-semantic-interposition` the optimized
  flavor already builds with.
- **`-Wl,--exclude-libs,ALL`** (link side): the static dependencies
  (`fmt`, Vulkan-Headers, VulkanMemoryAllocator, Vulkan-Utility-Libraries,
  sirit, boost headers-only code, ...) were auto-exported into the dynamic
  symbol table of `libyuzu-android.so`. Nothing outside the library uses those
  symbols, so every one of them only added a dynamic-symbol lookup, an
  exported vtable and a relocation for the loader to resolve at process start.

### Considered and skipped

These are the levers that would go past what codegen can do blind, and why they
are not in this pass:

- **`-flto=full` instead of ThinLTO**: the maximal link-time inlining, but the
  whole-program link of ~28 MB of text in one LLVM module needs well over the
  16 GiB a GitHub Actions runner has, and a single OOM kills the only build path
  this repo uses. No measurement backs the extra gain over ThinLTO with
  `-Wl,--lto-O3` + WPD, so this is skipped rather than risking CI.
- **`-ffast-math` / `-Ofast` / `-fassociative-math` / `-fno-signed-zeros`**: the
  largest single compile-flag win available, and exactly what an emulator must not
  do: it reassociates and flushes the floating-point arithmetic the JIT and the
  shader compiler are supposed to reproduce bit-exactly.
- **PGO (`YUZU_PGO_USE`) and BOLT**: both need a representative device profile
  of this build (the two-phase PGO workflow is documented in the root
  `CMakeLists.txt`); without one they would only guess at the hot branch
  layout. The infrastructure stays in place for a profile measured on hardware.
- **`--icf=all`, machine-function merging, higher inline/unroll thresholds**: all
  trade code size or function-address identity for speed with no profile to
  predict the instruction-cache outcome on a 2 GHz big core; `--icf=safe` stays
  the default.
- **`-fno-unwind-tables`, `-fno-stack-protector` (already off in the optimized
  flavor), `-z,noseparate-code`**: crash reports, or a few kilobytes of file
  size, not measurable frame time.

### Verification

- NDK 28.2 clang++ compiles a representative TU (virtual call + external call)
  with the exact optimized-flavor flag list including the two new compile flags;
  `-fno-plt` codegen was inspected in the emitted assembly.
- `ld.lld` 28.2 `--help` confirms `--lto-whole-program-visibility` and
  `--Bsymbolic-functions` exist and that `--Bno-symbolic` is the shared-object
  default, and a throwaway arm64 shared library built through the Android
  toolchain with the exact new link-option set configures, compiles and links
  cleanly (Ninja, cmake 3.31.6, `libt.so` produced).
- The edited `src/CMakeLists.txt` block from the repository was re-run as a
  standalone project against the Android toolchain and built successfully.
- **Not verified**: no full local build (AGENTS.md Step 3 defers it to GitHub
  Actions), no device attached, and therefore **no FPS, frametime, thermal or
  memory number is claimed**. The effect of this pass is the work removed from
  the generated instruction stream (indirect call sites, PLT stubs, exported
  dynamic symbols), not a benchmark result.

## 2026-12-03 pass — in-game frame-health HUD, cheaper overlay poll

Branch: `perf/audit-pass-2026-12`. Files:
`src/android/app/src/main/java/org/yuzu/yuzu_emu/overlay/PerfHudView.kt` (new),
`src/android/app/src/main/java/org/yuzu/yuzu_emu/fragments/EmulationFragment.kt`,
`src/android/app/src/main/res/layout/fragment_emulation.xml`,
`src/android/app/src/main/res/values/strings.xml`; `overlay/SparklineView.kt` deleted.

### What changed

- **`PerfHudView`** replaces the text row plus bare sparkline as the frame-health surface: FPS,
  frame time, 1% low, jank share, and a frame-time trace with a budget guide that follows the
  cadence the game is actually running at (16.667 ms above 24 ms mean, 33.333 ms below it) and a
  tick for every frame that landed well past the session average. Tap toggles compact mode. The
  draw path is allocation-free (rewound `Path`s, no per-draw objects), the panel is measured rather
  than animated so no poll triggers a relayout, and the only per-frame work — the eased headline
  number — drives itself with `postInvalidateOnAnimation` and stops at convergence.
- Jank is defined here as the share of frames in the sampled window slower than 1.35x the window
  mean. It is a session-relative stutter indicator, not a fixed-frame-budget counter, so a 30 FPS
  title is not reported as permanently janky.
- **Overlay poll**: the updater ran two sticky `ACTION_BATTERY_CHANGED` reads per tick (one in the
  temperature helper, one in the power row), each a binder round trip into system_server, for the
  whole session. Exactly one read is taken per tick now, and only when either battery toggle is
  on. The frame-time tail (`getFrametimeLow`) and history (`fillFrametimeHistory`) probes likewise
  run once and feed both the text row and the HUD, instead of the history probe being conditional
  on the frame-time toggle.
- The text row stays for the stats the HUD does not carry (RAM, power, backend, shader counters)
  and is shifted below the card in the default top-start placement so the two cannot overlap.

### Verification

Static only. There is no JDK on this machine and no device attached, so nothing here was compiled,
installed or measured. The two edited XML files parse, both edited Kotlin files are brace-balanced
and every referenced resource (`perf_hud`, `perf_hud_description`, `perf_hud_fps`) exists. No FPS,
frametime, RSS or thermal number is claimed for this pass; the on-device check is the existing
`show_performance_overlay` toggle with the game running, comparing the jank share against the
frames the HUD marks.

## 2026-11-25 pass — texture flush governor (learning-based download reduction)

Branch: `perf/malikan-hostpass`. Full design, safety proof and limits live in
`FLUSH_GOVERNOR.md`. Summary: an **opt-in** toggle (`renderer_flush_governor`,
Graphics → Advanced) that learns, per image, which guest byte ranges were
already read back from the GPU at the current modification tick, and then

- answers repeat flush polls inside a learned span from guest memory at zero
  GPU cost, and
- downloads pitch-linear images polled in sub-regions by the affected row
  group instead of the whole image.

Every reduction is backed by a download this very image already performed, so
served bytes are bit-exact; any GPU write expires the learned state. Off by
default; also skips the garbage-collector eviction download only when a
learned span provably covers the whole image at the current tick. **Not
measured** — no device number exists; see FLUSH_GOVERNOR.md for the on-device
A/B checklist before quoting any expected saving.

## 2026-11-25 pass — hot-path micro pass (batched downloads, transfer-engine blits, sync churn)

Branch: `perf/zero-cost-hot-paths`. Files:
`src/video_core/texture_cache/texture_cache.h`,
`src/video_core/renderer_vulkan/vk_texture_cache.cpp`,
`src/video_core/renderer_vulkan/vk_buffer_cache.cpp`,
`src/video_core/dma_pusher.h`,
`src/core/hle/service/nvdrv/devices/nvhost_gpu.cpp`,
`src/core/core_timing.cpp`,
`src/core/hle/kernel/k_scheduler.cpp`,
`src/common/bounded_threadsafe_queue.h`.

### What changed

All of these are mechanism-level changes found by a code audit plus external literature; none is
measured. Each removes work that executes unconditionally on a hot path, with no behavioural
change intended.

- **Batched texture download drain** (`texture_cache.h`, `DownloadMemory`): the flush path called
  `runtime.Finish()` (full submit + wait, which on a tiler also flushes tile writeback of prior
  passes) once **per image** inside the loop. The batch records every `CopyImageToBuffer` into
  the current stream and issues one `Finish` for up to 4 images / 32 MiB (residency cap degrades
  to per-image behaviour beyond that). Copy order and swizzle order are unchanged; the single
  wait happens before any map is read, as before.
- **Transfer-engine path for same-format 1:1 color blits** (`vk_texture_cache.cpp`,
  `BlitImage`): same-format, unscaled, `SrcCopy`/nearest, non-rescaled color blits now fall
  through to the existing `vkCmdBlitImage` transfer path instead of the shader helper. The
  shader variant cost a render pass (tile store + load), a descriptor commit and a pipeline bind
  per blit; the transfer variant is one blit-engine command. Format conversion, scaling,
  filtering, MSAA and rescaled surfaces all keep the shader path.
- **Exact subresource ranges on download barriers** (`vk_texture_cache.cpp`,
  `Image::DownloadMemory`): both the MSAA-resolve and regular download lambdas barriered
  `VK_REMAINING_MIP_LEVELS / VK_REMAINING_ARRAY_LAYERS`; they now compute a `RangedBarrierRange`
  from the actual copies, mirroring what the upload path already does.
- **Narrowed write-barrier scopes on non-upload buffer copies** (`vk_buffer_cache.cpp`,
  `CopyBuffer` / `PostCopyBarrier`): on Mali the destination stage is now
  `GRAPHICS|COMPUTE|TRANSFER|DRAW_INDIRECT`, matching the scope the scheduler's upload-completion
  barrier already uses; other drivers keep `ALL_COMMANDS`.
- **GPFIFO submit skips the zeroing pass** (`dma_pusher.h`, `nvhost_gpu.cpp`): the non-kickoff
  submit paths value-initialized the whole header list and then `memcpy`ed/overwrote it. A new
  iterator-range `CommandList` constructor copies the headers straight into uninitialized
  storage; the one-shot kickoff path keeps the previous behaviour.
- **`CoreTiming::UnscheduleEvent` identity compare** (`core_timing.cpp`): the O(queue) scan
  resolved a `weak_ptr` (acquire+release refcount pair) per queued entry just to compare
  pointers; it now compares control-block identity via `owner_before`.
- **Yield/park fixes** (`k_scheduler.cpp`, `core_timing.cpp`): the scheduler context-guard spin
  loop burns a full core slice with no hint when a loser contends; it now issues
  `__builtin_arm_yield()` (WFE) on aarch64. `CoreTiming::SyncPause`'s naked spin got a yield.
- **`SPSCQueue` steady-state fast path** (`bounded_threadsafe_queue.h`): `EmplaceWait`/`PopWait`
  took two mutex round trips plus an unconditional condvar notify per item even when the queue
  was neither full nor empty. Space/emptiness is now checked before locking, and notify only
  fires when the peer is actually parked (a parked-flag atomic in each side's struct; both wait
  sides still re-check their predicate under the mutex, so the skipped-notify race is benign).

### Considered and rejected

- **No-op'ing the Mali occlusion-query streamer**: the initial audit claimed Mali discards query
  results, but the async-flush path (`PushUnsyncedQueries` → `SamplesQueryBank::Sync` →
  `QueryCacheBase::SemiFlushQueryDirty`) writes those results to guest memory. Skewing them
  (e.g. always "visible", 1) would be a behaviour change, not a free win.
- **Eliding the pre-dispatch barrier between consecutive compute dispatches**: that barrier *is*
  the memory dependency that makes dispatch N's writes visible to dispatch N's reads; Vulkan
  provides no implicit compute→compute visibility inside a command buffer.
- **Snapshotting clock settings in `GetClockTicks`**: `SwitchableSetting::GetValue` supports
  live per-game overrides; snapshotting at `Initialize` would freeze mid-session UI changes.
- **Hoisting `ArmNce::Initialize` out of `RunThread`**: it registers the per-thread signal
  altstack and must re-run per host thread that enters a core.

### Verification

Static only. No device, no build: this pass was written in a worktree and the tree builds in
GitHub Actions (Step 5 of `AGENTS.md`). There is no RSS, FPS, frametime or thermal number to
report for any bullet above; each is a removal of work that the code provably did. The
measurement hooks are the existing `[TileFlow]` counters (`renderer_tileflow_counters`, which
will show fewer `TileFlowBreak::ImageDownload`/`BlitImage` pass breaks per flush event) and
`malioc`/Streamline on-device A/B per `docs/MOBILE_PERF_AUDIT.md`.

## 2026-11-14 pass — 6 GiB process budget, deep memory pass

Branch: `perf/relaxed-precision-and-core-pinning`. Files:
`src/common/memory_budget.{h,cpp}`, `src/common/CMakeLists.txt`,
`src/core/hle/kernel/board/nintendo/nx/k_system_control.cpp`,
`src/core/arm/dynarmic/arm_dynarmic_64.cpp`, `arm_dynarmic_32.cpp`,
`src/video_core/vulkan_common/vulkan_device.cpp`,
`src/video_core/renderer_vulkan/vk_pipeline_cache.cpp`,
`src/android/app/src/main/jni/android_settings.h`,
`src/android/app/src/main/java/org/yuzu/yuzu_emu/features/settings/model/view/SettingsItem.kt`,
`src/android/app/src/main/java/org/yuzu/yuzu_emu/utils/MemoryUtil.kt`,
`src/android/app/src/main/res/values/strings.xml`.

### What changed

The pass targets one number: the process working set on an 8 GiB phone, which previously had no
ceiling anywhere in the tree. `Common::MemoryBudget` (new) is the single place every subsystem
reads its ceiling from:

- **Emulated DRAM layout clamp** (`k_system_control.cpp`): the 8/10/12 GiB layouts reserved more
  guest DRAM than the device can hold, which by itself accounted for the "8 GB" working set.
  `GetMemorySizeForInit`/`GetMemoryArrangeForInit` now clamp the selected layout to 6 GiB on
  Android (4 GiB on devices that cannot hold even that). The default 4 GiB layout is unchanged.
- **Process budget** (`memory_budget.cpp`): 6 GiB ceiling on 8 GiB-class devices (RAM minus 2 GiB
  for Android/SurfaceFlinger, capped at 6 GiB). Devices above 8 GiB keep their previous sizing.
- **Cache ceiling** (`vulkan_device.cpp`): the Mali `device_access_memory` estimate now starts
  from `CacheBudgetBytes()` (~1 GiB on an 8 GiB device) instead of `system_ram / 5` capped at
  the 2.5 GiB hardcoded value, so the texture cache, the buffer cache and the staging pools share
  one ceiling that fits inside the process budget. The user slider still wins when it is lower,
  and its floor moved from 1024 to 512 MiB.
- **JIT code cache** (`arm_dynarmic_64.cpp`, `arm_dynarmic_32.cpp`): 128 MiB → 64 MiB per backend
  on Android. The code cache is an LRU over compiled blocks; a smaller one costs recompiles, not
  correctness.
- **Pipeline workers** (`vk_pipeline_cache.cpp`): the boot-time compile pool is capped at 4 and the
  play-time pool slider now goes down to 2 (was 4). Every worker holds a full
  `vkCreateGraphicsPipelines` working set, so the transient compile spike scales with this.
- **Device-wide pipeline cache** (`vk_pipeline_cache.cpp`): `MAX_GLOBAL_PIPELINE_CACHE_SIZE`
  128 MiB → 64 MiB. The blob is read in full on every boot, so this halves the transient boot
  allocation.
- **Stream buffer default** (`android_settings.h`): `mali_stream_buffer_mib` 64 → 32. The upload
  ring is committed up front on Mali, and the default was larger than most frames need.
- **Requirement warning** (`MemoryUtil.kt`): `REQUIRED_MEMORY` 8 → 6, so the "device RAM" toast
  matches the budget the emulator actually targets.

### Verification

Static only. No build and no device were used, so there is no RSS, FPS, frametime, LMK or
thermal measurement to report; every claim above is arithmetic on the allocations the code used
to make (guest layout clamp, cache ceiling, JIT cache, worker pools, stream buffer), not a
benchmark result. The measurement hook is the existing `Process RAM` overlay entry
(`show_app_ram_usage`) and `adb shell dumpsys meminfo` on an 8 GiB device before/after this pass.

## 2026-11-13 pass 2 — RelaxedPrecision chain hardening, core-3 pinning policy, audit correction

Branch: `perf/relaxed-precision-and-core-pinning`. Files:
`src/shader_recompiler/backend/spirv/spirv_emit_context.h`, `emit_spirv.cpp`,
`emit_spirv_floating_point.cpp`, `emit_spirv_context_get_set.cpp`, `emit_spirv_image.cpp`,
`src/core/cpu_manager.cpp`, `src/android/app/src/main/res/values/strings.xml`,
`docs/MOBILE_PERF_AUDIT.md`.

### RelaxedPrecision: chain sources and depth guard

Pass 1 decorated fragment FP32 arithmetic only. That is the shape that makes Mali and Adreno
emit `cvt.f16.f32` / `cvt.f32.f16` around each decorated instruction, because the operands are
still FP32 — which is slower than leaving the shader alone. The decoration now also lands on the
values that feed those arithmetic instructions:

- `EmitGetCbufF32` (`emit_spirv_context_get_set.cpp`) decorates both return paths, the
  descriptor-aliasing load and the `OpBitcast` from the u32x4 path.
- `EmitImageSampleImplicitLod` and `EmitImageSampleExplicitLod` (`emit_spirv_image.cpp`)
  decorate the sampled result when the texture is not integer-typed.

`OpPhi` results and U32-bitcast composite ops stay undecorated on purpose: decorating them would
either be rejected or force exactly the conversions this change exists to avoid.
`EmitSPIRV` (`emit_spirv.cpp`) now clears `relax_fp32_precision` for any shader with
`program.info.stores_frag_depth`, so depth reconstruction and depth bias — where reduced
precision shows up as z-fighting — keep full FP32. The stage check moved into
`EmitContext::CanRelaxF32()` / `EmitContext::Relax()` in `spirv_emit_context.h`, so the helper is
shared by the three emitter files instead of being duplicated.

HDR values above 65504.0 still clip to inf under FP16. That is a property of the arithmetic, not
of the decoration, and it is one more reason the switch stays off by default.

### Core pinning: guest core 3 released

Pass 1 pinned all four guest cores plus the record thread, i.e. five heavy threads into a
four-core fast mask while SurfaceFlinger, audio and kernel workers compete for the same cores.
`CpuManager::RunThread` now pins guest cores 0-2 and the GPU thread and leaves guest core 3 (the
HOS system/idle thread) unpinned so it can float to a smaller core. The mask itself is unchanged.
Setting description in `strings.xml` updated to match.

### Audit correction: NCE is present in this tree

Earlier text in `docs/MOBILE_PERF_AUDIT.md` claimed native execution does not exist here and that
`MRS TPIDRRO_EL0` is not applicable. That was wrong. `src/core/arm/nce/` is present, `cpu_backend`
defaults to `CpuBackend::Nce` under `HAS_NCE`, and `Settings::IsNceEnabled()` gates it. The TLS
patch the checklist asks for is already implemented: `Patcher::Patch`
(`src/core/arm/nce/patcher.cpp:117-130`) matches `MRS Xn, TPIDR_EL0` / `TPIDRRO_EL0` and
`WriteMrsHandler` rewrites them to `MRS Xn, TPIDR_EL0; LDR Xn, [Xn, #offset]; B <next>`. The doc
now records that, plus the Dynarmic path (`ir.GetTPIDRRO()`, x64 emitter reading the config
pointer), instead of the incorrect "not applicable". The Dynarmic half was checked further: on the
arm64 host backend the guest `TPIDRRO_EL0` read compiles to `MOV Xscratch0, <&conf.tpidrro_el0>`
plus `LDR Xvalue, [Xscratch0]` in `EmitIR<Opcode::A64GetTPIDRRO>`, so there is no host callback to
remove — the item is closed for both backends.

### Verification

All five changed translation units compile in the arm64 Release build tree
(`emit_spirv.cpp.o`, `emit_spirv_context_get_set.cpp.o`, `emit_spirv_image.cpp.o`,
`emit_spirv_floating_point.cpp.o`, `cpu_manager.cpp.o`; ninja reports no further work). **No
device was attached, so there is no FPS, frametime, thermal or malioc/IR3 data for this pass.**
The offline check that would confirm or refute the FP16 hypothesis is documented in
`docs/MOBILE_PERF_AUDIT.md` section 3. MME ARM64 JIT, bindless descriptors and ADPF/thermal
pacing are scoped there with integration points and reasons they are not in this change.



Files: `src/common/settings.h`, `src/common/thread.{h,cpp}`, `src/core/cpu_manager.cpp`,
`src/shader_recompiler/profile.h`, `src/shader_recompiler/backend/spirv/emit_spirv_floating_point.cpp`,
`src/video_core/renderer_vulkan/vk_pipeline_cache.cpp`,
`src/android/app/src/main/java/org/yuzu/yuzu_emu/features/settings/{model/BooleanSetting.kt,model/view/SettingsItem.kt,ui/SettingsFragmentPresenter.kt}`,
`src/android/app/src/main/res/values/strings.xml`, `docs/MOBILE_PERF_AUDIT.md` (new).

### Relaxed fragment precision (`renderer_relaxed_precision`, default off)

Fragment FP32 arithmetic (add, multiply, fma, min/max, negate, reciprocal, sqrt, saturate/clamp,
round/floor/ceil/trunc, sin/cos/exp2/log2) is now decorated `RelaxedPrecision` before the SPIR-V
module is handed to the driver. The decoration does not change the result the shader computes; it
tells the driver that the operation may be evaluated at reduced precision, which is how Mali and
Adreno are allowed to run that chain at 16-bit and with fewer registers. Vertex math, depth,
integer and comparison instructions are left alone, and the switch is off by default because
whether a driver takes the hint — and whether a title looks right when it does — is unverified on
hardware. The flag is part of the SPIR-V disk-cache salt, so toggling it regenerates shaders
instead of replaying cached SPIR-V that was built with the other setting.

### Thread pinning

`PinCurrentThreadToFastCores` used to mask onto every core at peak capacity, which on a 1+3+4 or
1+4+3 part is a single prime core, and only the GPU thread used it. The mask is now the four
fastest cores, widened to the next capacity tier when the peak tier holds one core, and
`CpuManager::RunThread` applies the same mask to every guest CPU thread. The existing
`renderer_core_pinning` switch controls both.

### Verification

Both changed translation units compile in the arm64 Release build tree
(`shader_recompiler/backend/spirv/emit_spirv_floating_point.cpp`,
`video_core/renderer_vulkan/vk_pipeline_cache.cpp`, `common/thread.cpp`, `core/cpu_manager.cpp`).
**No device, FPS or frametime measurement was taken for this update**, so it records mechanism, not
a benchmark result. `docs/MOBILE_PERF_AUDIT.md` lists which items of the circulating Android
emulator optimisation checklist are already implemented, which are still open, and which do not
apply to the Dynarmic and NCE backends in this tree.


## 2026-11-12 update — Mali layout experiments, BCn→ASTC and sync-request fast path

Files: `src/common/settings.h`,
`src/video_core/renderer_vulkan/{vk_texture_cache.{h,cpp},maxwell_to_vk.cpp,
vk_render_pass_cache.{h,cpp},vk_scheduler.{h,cpp},vk_graphics_pipeline.{h,cpp},vk_rasterizer.cpp,
vk_swapchain.cpp,vulkan_common/vulkan_device.{h,cpp}}`,
`src/video_core/{gpu.cpp,surface.{h,cpp},texture_cache/{texture_cache.h,util.cpp}}`,
`src/video_core/textures/astc_encode.{h,cpp}`, `externals/CMakeLists.txt`.

### Render-target traffic

- **Store elision** (`renderer_store_elision`, default on): when the very next pass clears a
  target this pass just wrote, its store is emitted as `DONT_CARE`, removing a full attachment
  write on a tile-based GPU. Targets that are sampled, presented or loaded again keep their store.
- **AFBC-native layouts** (`renderer_afbc_layouts`, default off): images track their Vulkan layout
  instead of resting in `GENERAL`, using `SHADER_READ_ONLY_OPTIMAL` /
  `DEPTH_STENCIL_ATTACHMENT_OPTIMAL` at rest so Mali can apply lossless AFBC. Transfer helpers move
  to `GENERAL` and restore afterwards.
- **Feedback-loop optimal layout** (`renderer_feedback_loop_layout`, default on when
  `VK_EXT_attachment_feedback_loop_layout` is available): self-sampling draws keep a compressible
  attachment layout instead of dropping to `GENERAL`.
- **Narrow pass barriers** (`renderer_narrow_pass_barriers`, default off): render-pass external
  dependencies narrow their stage masks from `ALL_COMMANDS` to the producing/consuming stages.
  Access masks are unchanged.
- **Clear as load** and **optimal attachments** from the previous pass remain default on.

### Texture bandwidth

- **BCn→ASTC 4x4 recompression** (`renderer_bcn_to_astc`, default off): on devices without native
  BCn, BC1/BC2/BC3/BC7 colour textures are decoded to RGBA8 and re-encoded to ASTC 4x4 (8 bpp)
  instead of being uploaded as RGBA8 (32 bpp). Encoding runs on the async decode worker.
- A content-keyed on-disk cache under `CacheDir/astc_bcn` skips repeated encodes. It is bounded to
  512 MiB: past that, the oldest entries are trimmed down to 384 MiB every 64 writes. A failed
  encode is never cached, and failed slices are zero-filled rather than uploading uninitialised
  staging memory.

### CPU-side

- `GPU::TickWork()` now checks a lock-free pending-request counter before taking
  `sync_request_mutex`, so the common empty case on the draw path no longer touches the mutex or
  bounces its cache line against the CPU thread.
- The in-game drawer gains an Auto-tune entry that benchmarks the running game and applies
  existing renderer settings; it does not change the renderer itself.

### Verification

Built locally as a signed `optimized` release APK on 2026-11-12. **No device, FPS or frametime
measurement was taken**, so this section records what work was removed or made optional, not a
benchmark result. The new toggles are correctness-sensitive; validate on Mali hardware before
treating any of them as a win.

## 2026-11-09 update — dead resource removal and per-frame driver query cache

Files: `src/android/app/build.gradle.kts`, `src/CMakeLists.txt`,
`src/android/app/src/main/res/...` (53 deleted resource files),
`src/video_core/vulkan_common/vulkan_device.{h,cpp}`.

### Removed assets

- `neotron_logo.png` (262,221 bytes) and `ic_yuzu_splash.png` (84,092
  bytes) had no reference anywhere in the tree: no `@drawable/`/`R.drawable.`,
  no string lookup, no manifest or theme use. Both are deleted.
- The release build type now sets `isShrinkResources = true`. R8 already
  removes dead Kotlin/Java, so the resource shrinker can compute the real
  reference graph from the surviving code and strip every unreferenced
  drawable, layout, string, style and colour at package time.
- The same tree-wide audit of `res/` (all qualifiers, view-binding class names
  included) found 48 more unreferenced files, and they are deleted too: dead
  layouts (`fragment_early_access.xml`, `fragment_search.xml`,
  `dialog_bottom_sheet.xml`, two netplay items), the unused
  `menu_navigation.xml` pair and `menu_game_filters.xml`, the remaining
  `ic_*`/`suyu_*` drawables, seven `sakura_*` animations, the
  `raw/sakura_flower.svg` source, and the two duplicate
  `drawable*/ic_launcher.xml` adaptive icons (the manifest only uses
  `@mipmap/ic_launcher`). Removing those last two orphaned
  `drawable/ic_icon_bg.xml`, so it and both legacy-flavor launcher bitmaps are
  deleted as well. `isShrinkResources` stays enabled so future dead resources
  are stripped from release APKs even if a file is left on disk.
- `menu_game_filters.xml` was never inflated, but it was the only place that
  declared the `alphabetical`, `filter_recently_played` and
  `filter_recently_added` IDs that `GamesFragment` persists and compares. Those
  three IDs now live in `res/values/ids.xml`; the dead menu and its drawable
  and string dependencies are gone.
- A 24,616,200-byte `libVkLayer_khronos_validation.so` left in
  `src/android/app/src/main/jniLibs` by an earlier validation-layer build was
  deleted, along with an unused 655,169-byte `externals/spirv-headers-new.zip`.
  The Gradle build already passes `-DYUZU_DOWNLOAD_ANDROID_VVL=OFF`, so nothing
  regenerates or needs the layer, but with `jniLibs.useLegacyPackaging = true`
  it would have been packaged into any APK built while it was present.
- Only one runtime name lookup exists in the app
  (`resources.getIdentifier("config_navBarInteractionMode", "integer",
  "android")`, a framework resource), so shrinking cannot drop anything the
  code still needs.

### Cached memory budget query

`TextureCache::TickFrame()` and `BufferCache::TickFrame()` both called
`Device::GetDeviceMemoryUsage()` once per frame to size their garbage
collection. That call issues `vkGetPhysicalDeviceMemoryProperties2` - a driver
round-trip, which Mali serialises against the GPU - so the GPU thread paid two
driver queries per frame to read a value that changes slowly.

`Device::GetDeviceMemoryUsage()` now caches the reading and refreshes it every
15 accessor calls (about every 7-8 frames with both caches ticking, so roughly
eight times a second at 60 FPS) via mutable members. Both caches share the
cached value, so the steady-state cost drops from two driver queries per frame
to roughly one every 15 accessor calls. The value is still far more
accurate than the pre-existing byte estimate the caches fall back to when
`VK_EXT_memory_budget` is missing, and a few frames of staleness cannot change
a collection decision in any meaningful way.

### Link-time section GC and identical-code folding

The `optimized` flavor now compiles with `-ffunction-sections -fdata-sections`
and links with `-Wl,--gc-sections -Wl,--icf=safe -Wl,-O2` (see the
`SAKURA_OPTIMIZED` block in `src/CMakeLists.txt`). ThinLTO can only remove code
from the call graph it can see; the section pass also discards unreachable
unwind/registration tables and folds functions that lower to identical
instructions. This is applied only to the aggressive Android flavor, so the
mainline and legacy builds keep their previous link settings.

### Verification

Static only. No build and no device were used, so there is no FPS, frametime or
memory measurement to report; the effect claimed above is the removed work
(two driver calls per frame, 26,010,109 bytes of unreferenced assets), not a
benchmark result. `git diff` review, reference scans over every `res/`
qualifier and view-binding class name, and XML parsing of the touched resource
tree were used to confirm the edits.

## 2026-11-07 update — shader warmup and cross-title GPU pipeline cache

Files: `src/video_core/renderer_vulkan/vk_pipeline_cache.{h,cpp}`,
`src/video_core/vulkan_common/vulkan_wrapper.{h,cpp}`.
Full description: `SHADER_WARMUP_AND_CACHE.md`.

- The Vulkan driver pipeline cache (the driver's compiled device code) is now a
  **device-wide** cache, `vulkan_pipelines_global_<salt>.bin`, loaded at boot and
  merged with the per-title `vulkan_pipelines.bin` through
  `vkMergePipelineCaches`. A pipeline compiled for one game is reused by the
  next game on the same device/driver. The salt prevents sharing blobs between
  different drivers. The global file is capped at 128 MiB.
- Boot-time warmup now reports what it actually did:
  `[ShaderWarmup] N pipelines ready in T ms: X from disk, Y compiled, Z failed`.
  The `Y compiled` counter is the number to drive to zero per title.
- Duplicate pipeline keys in the append-only cache file are skipped before they
  reach a worker, so a pipeline is never created twice in one boot.
- Fixed a malformed format string in the driver-cache load log (`"{}"` missing),
  which could throw from inside cache loading with fmt's checked strings.

Deterministic effect: fewer `vkCreateGraphicsPipelines` calls at boot and across
titles. No device is attached, so no FPS/frametime claim is made; the warmup
log line is the measurement hook to use on hardware.

## 2026-10-27 update — block-linear segment copies (latest build)

- APK: `artifacts/Sakura-optimized-deswizzle-segments.apk`
- Package: `org.suyu.suyu_emu.optimized` (arm64-v8a only)
- Version: `versionCode 34150824`, `versionName 0.0`
- Size: `22,711,780` bytes
- SHA-256: `90EB419CCC5B8D2F938533FC3D9F6444DE2F2244BCC571585FA84BA4A8305AED`
- Signer: `CN=suyu Mali, OU=emulator, O=suyu, ST=none, C=US` (release key,
  APK Signature Scheme v2)
- Native library: `lib/arm64-v8a/libyuzu-android.so`, `27,805,384` bytes,
  SHA-256 `3A7897EB5AA17C9E6736C45009C7217FFAA0FE3086BB3CDA00AF0DB2C41CDB9B`
- Build: `:app:assembleOptimizedRelease` **BUILD SUCCESSFUL in 4m 12s**,
  exit code 0; `zipalign -c 4` pass; `apksigner verify` pass

### What changed

Only `src/video_core/textures/decoders.cpp` changed. The CPU block-linear
swizzler now moves whole 16-byte segments instead of one pixel at a time.

The block-linear swizzle keeps the low four bits of the byte offset inside a
GOB contiguous: `SWIZZLE_X_BITS = 0b100101111` starts with `0b1111`. A 16-byte
aligned chunk is therefore always a contiguous 16-byte run in the tiled image.
Inside one GOB row the four segments land at the fixed offsets 0, 32, 256 and
288; `offset_x`, `offset_y` and `offset_z` select the GOB, row and slice.

`SwizzleImpl` now:

- hoists `slice * pitch * height + line * pitch` and
  `offset_z + offset_y + swizzled_y` out of the column loop;
- handles a full 64-byte GOB with four fixed 16-byte copies and one shifted GOB
  base;
- handles partial trailing GOBs with `SegmentSwizzledX` (bits 4 and 5 of `x`);
- leaves at most 15 bytes of each row, and the 3/6/12-byte block formats that
  cannot be split into whole 16-byte pixels, on the previous scalar path.

`SwizzleSubrectImpl` uses the same scheme. It first advances to the next
16-byte boundary, copies full segments, then handles the tail. The linear side
of a subrect is tightly packed, so it stays indexed by `column * bytes_per_pixel`
rather than by the tiled `origin_x + column`.

This is a technique transfer from nvn/nxnative's texture-copy work, not a code
port. nxnative is an iOS/Metal native-execution project and does not contain an
emulator; its `nv-objects.md` describes the 16-byte segment observation and the
associated deswizzle speedup. Suyu performs the same block-linear layout on the
CPU for the non-accelerated display fallback (`Layer::UpdateRawImage`), texture
uploads, Maxwell DMA and the software blitter.

### Expected effect

The fallback display path deswizzles an entire RGBA8 frame on the CPU every
present (8.3 MB at 1920 x 1080). `UnswizzleTexture` pre-merges pixels up to
16 bytes, so the old loop already moved 16 bytes per iteration, but paid the
`pdep`/`incrpdep` and offset arithmetic for every segment. The new GOB loop is
four `ldr q0`/`str q0` pairs plus a handful of address adds per 64 bytes; the
per-16-byte instruction count is roughly 2x to 3x lower (arithmetic claim, not
a benchmark). Subrect callers (Maxwell DMA, software blitter, engine upload)
do not get the 16-byte pixel merge, so their copy count drops 4x for RGBA8 and
8x for 16-bit-per-pixel formats.

### Verification

- Differential model against the previous implementation: **783,860 cases,
  0 mismatches**. Coverage: bytes-per-pixel 1/2/3/4/6/8/12/16, width 1-400,
  height 1-120, depth 1-6, block height 0-5, block depth 0-5, stride
  alignments log2 0-4, structured and random subrect origins/extents, both
  directions.
- Full Android `arm64-v8a` Ninja build: success. Disassembly of the linked
  `libyuzu-android.so` shows the new `ldr q0`/`str q0` segment loop inside
  `Tegra::Texture::UnswizzleTexture`.
- APK: `zipalign -c 4` pass, `apksigner verify` pass (v2), packaged native
  library hash matches the build output.

**No Android device is attached**, so there is no measured FPS, frametime,
power or thermal result. The effect above is derived from the instruction
stream and the amount of copied data, not from a device benchmark.

### Signing note

This APK is signed with the release key (`CN=suyu Mali`), like
`artifacts/Sakura-optimized-release.apk`, and unlike the debug-signed
`Sakura-optimized-zerocopy-overdrive.apk`. If a debug-signed optimized build is
installed, uninstall `org.suyu.suyu_emu.optimized` once before installing this
one; upgrades within the release-signed family work normally. The zero-copy
display changes from 2026-10-26 are still included.

## 2026-10-26 update — zero-copy display path

- APK: `artifacts/Sakura-optimized-zerocopy-overdrive.apk`
- Package: `org.suyu.suyu_emu.optimized` (arm64-v8a only)
- Version: `versionCode 34138908`, `versionName c0dd2ff554`
- Size: `22,709,100` bytes
- SHA-256: `C88CC98ADB5B16C06C34A64123814A6D4ED34E0F6A13E6F1EE42B37825DFF1F4`
- Signer: `C=US, O=Android, CN=Android Debug`
- Native library: `lib/arm64-v8a/libyuzu-android.so`, SHA-256
  `F2F9D9C0F0F5400F9EB65C9DDC93EFB1327EC7E0A46A878F4ADE6AFB8B410168`
- Build: `:app:assembleOptimizedRelease` **BUILD SUCCESSFUL in 40m 36s**,
  exit code 0; `zipalign -c 4` pass; `apksigner verify` pass
- The final stripped library contains
  `[Present] Zero-copy direct presentation enabled`, so the new display path is
  in the shipped binary.

### What changed in the display path

On ARM Mali with Malikan/native GPU, `PresentManager` now renders the window
composition pass directly into the image acquired from Android's Vulkan WSI.
The pass ends in `VK_IMAGE_LAYOUT_PRESENT_SRC_KHR`, and that same image is
handed to `vkQueuePresentKHR`. The previous intermediate full-screen image,
the full-screen `vkCmdCopyImage`/blit, its two barriers, the separate copy
submission, and the present-thread hop are not executed on this path.

Deterministic savings at 1220 x 2712 (reference panel):

- `75.72 MiB` of intermediate frame images (six swapchain buffers) no longer
  allocated;
- `25.24 MiB` of copy traffic removed per presented frame
  (`1.59 GB/s` at 60 FPS);
- display-path render-target traffic drops from 3 full-screen passes
  (composition write + copy read + copy write) to 1.

The fallback path for non-Mali drivers and non-Malikan renderer modes is
unchanged. Full architecture, gating, code map, and rollback:
`ZERO_COPY_OVERDRIVE.md`.

**No device is attached to this machine**, so there is still no measured FPS,
frametime, power, or thermal result. The numbers above are arithmetic on the
removed work, not benchmark claims.

### Signing / upgrade note

This APK uses the same debug certificate as the `performance-overhaul` and
`smoothness-overhaul` artifacts. It is **not** the same key as
`artifacts/Sakura-optimized-release.apk` (`CN=suyu Mali`). If that build is
installed, uninstall `org.suyu.suyu_emu.optimized` once before installing this
one; otherwise `adb install -r` upgrades work normally within the debug-signed
family.

## CPU-side pass (2026-10-24 artifact)

### What was built

> Historical record: the path below was later overwritten by a subsequent build.
> The current `artifacts/Sakura-optimized-release.apk` is `versionCode 34133218`,
> signed by `CN=suyu Mali`. The size/hash/version in this section describe the
> 2026-10-24 capture, not the file currently at that path.

- APK: `artifacts/Sakura-optimized-release.apk`
- Package: `org.suyu.suyu_emu.optimized` (arm64-v8a only)
- Version: `versionCode 34124794`, `versionName c0dd2ff554`
- Size: `23,105,440` bytes
- SHA-256: `887CAE375B78A326009AE526662E0E7A747F5C305DAF662B67086FD969749D2A`
- Signer: `CN=suyu Mali, OU=emulator, O=suyu, ST=none, C=US`
- Native library inside the APK matches the freshly stripped build:
  `lib/arm64-v8a/libyuzu-android.so`, SHA-256
  `EAEE4101DDC00EA75756CD1B291F43EC000D391E043C5CBC5EF2CC680CD420EC`

A ready-to-install comparison build from 2026-10-22 is also present:

- `artifacts/Sakura-optimized-release-baseline-2026-10-22.apk`
- `versionCode 34107362`, SHA-256
  `0BB524AEA02D9B6A489DA731B9817F77B88ADBF2922475B966B05C2574A0221E`

## CPU-side changes in this pass

### 1. Native `svcGetSystemTick` fast path (NCE)

Files: `src/core/arm/nce/patcher.cpp`

When the guest executes `SVC #0x1E` and all of the following are true:

- NCE is active (39-bit process with fastmem),
- multicore is enabled,
- fast CPU time is `Off`,
- `sync_core_speed` is disabled,

the patcher now emits the existing `MRS CNTVCT_EL0` + fixed-point scaling
handler instead of the full SVC trampoline. This avoids:

- the context lock,
- saving/restoring all 31 GPRs and 32 128-bit vector registers,
- returning to the host and re-entering the guest.

In this timing configuration `CoreTiming::GetClockTicks()` is exactly the
scaled host counter, so the value is identical to `svcGetSystemTick`.

If any of the conditions change, the normal trampoline is used. The decision is
made when the module is patched; restart the game after changing CPU timing
settings.

### 2. Inline `svcGetSystemTick` in Dynarmic (A64 fallback)

Files:

- `src/dynarmic/src/dynarmic/interface/A64/config.h`
- `src/dynarmic/src/dynarmic/frontend/A64/translate/a64_translate.h`
- `src/dynarmic/src/dynarmic/frontend/A64/translate/impl/a64_exception_generating.cpp`
- `src/dynarmic/src/dynarmic/backend/arm64/a64_address_space.cpp`
- `src/core/arm/dynarmic/arm_dynarmic_64.cpp`

Added a `fast_svc_get_system_tick` translation option. Under the same
multicore/default-timing conditions, the A64 translator emits
`GetCNTPCT()` into guest `X0` instead of `CallSupervisor(0x1E)`. This removes a
JIT exit and supervisor-call round trip for every tick poll.

The option is disabled by default and is only enabled by the suyu frontend when
`GetCNTPCT()` is known to match the guest's `svcGetSystemTick`. The x64
Dynarmic backend is unchanged.

### 3. Barrier-free host counter reads

File: `src/common/cpu_features.cpp`

`WallClock::GetUptime()` no longer executes `DSB ISH` before and after
`MRS CNTVCT_EL0`. The counter is globally coherent and the barriers only
serialized the host pipeline. This path is used by every guest tick read,
context switch, and host-time query.

### 4. `CoreTiming::GetClockTicks()` default-timing fast path

File: `src/core/core_timing.cpp`

When fast CPU time is `Off` and `sync_core_speed` is disabled, the function now
returns the counter directly. The floating-point overclock/speed-limit path is
only entered when one of those settings is active. A 100% speed limit is also
treated as the identity instead of performing a float divide.

### 5. Scheduler priority queue bitmask

File: `src/core/hle/kernel/k_priority_queue.h`

Replaced the per-core `std::bitset<64>` scans with a `u64` bitmask and
`std::countr_zero`. `GetFront()` and `GetNextSet()` now find the highest-priority
ready thread with a single instruction instead of a loop over bits.

### 6. Removed the unused fiber rewind stack

Files: `src/common/fiber.cpp`, `src/common/fiber.h`

`Common::Fiber` allocated a second 2 MiB stack (`rewind_stack`) plus
`rewind_context`, `rewind_point`, and `rewind_stack_limit`. `SetRewindPoint()`
had no callers. Removing these members halves the per-fiber stack allocation and
zero-initialization cost. Guest threads use fibers, so this reduces memory
pressure and page-fault work on memory-constrained Android devices.

### 7. Cached address-space bound in `Memory::Impl`

File: `src/core/memory.cpp`

`SetCurrentPageTable()` now caches `1ULL << page_table.GetAddressSpaceBits()`.
`GetPointerImpl()` and the region operations use the cached bound instead of
recomputing the shift on every call. This is on the HLE read/write and
rasterizer fast paths.

## Build verification

- Full Android `arm64-v8a` Ninja build: **success**, `ninja: no work to do` after
  the last object was linked.
- Gradle `:app:assembleOptimizedRelease`: **BUILD SUCCESSFUL**.
- APK signature verification with `apksigner`: **success**.
- APK native library hash matches the freshly stripped build output.
- No Android device is connected (`adb devices` is empty), so no FPS,
  frametime, thermal, or regression measurements were possible.

## How to measure on a Mali device

1. Install the new build:
   `adb install -r artifacts/Sakura-optimized-release.apk`
2. Confirm the default CPU timing settings:
   multicore on, fast CPU time `Off`, sync core speed off, CPU accuracy
   `Unsafe` (the performance profile sets the last one).
3. Use a repeatable scene (same save, same route, same renderer settings) and
   record average FPS and 1% low frametime for at least 60 seconds.
4. Compare against the baseline APK. The baseline has a lower version code, so
   install it with `adb install -r -d <baseline.apk>` or uninstall the new build
   first.
5. If possible, capture a Perfetto/simpleperf trace and compare time in:
   - `CoreTiming::GetClockTicks`
   - the NCE SVC trampoline
   - `KPriorityQueue::GetFront` / `GetNext`
   - `Memory::Impl::GetPointerImpl`
6. Watch `adb logcat` for crashes or SVC/timing warnings.

## Important limitations

- The 30% target cannot be guaranteed or verified without the target device and
  game. The actual gain depends on how much time the game spends in tick
  polling, SVC entry/exit, scheduler queue scans, and HLE memory access. A
  GPU-bound scene will see little benefit from CPU-side changes.
- The NCE fast path requires NCE (39-bit + fastmem), multicore, and default
  timing. The Dynarmic fast path requires Dynarmic (48-bit or no fastmem),
  multicore, and default timing. Otherwise the previous paths are used.
- CPU timing changes are applied at process/module load. Restart the game after
  changing `fast_cpu_time`, `sync_core_speed`, or `use_multi_core`.
- The Dynarmic changes are in `src/dynarmic`, which is the copy used by the
  build. The unused `externals/dynarmic` submodule was left untouched.

## Rollback

Use `artifacts/Sakura-optimized-release-baseline-2026-10-22.apk`, or revert the
files listed above. The working tree is not committed; the repository remains at
`c0dd2ff554` with the performance work applied on top.
