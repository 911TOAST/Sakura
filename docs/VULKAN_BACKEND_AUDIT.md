<!-- SPDX-FileCopyrightText: Copyright 2026 Sakura Project -->
<!-- SPDX-License-Identifier: GPL-3.0-or-later -->

# Vulkan backend audit (2026-12)

Senior Vulkan/GPU audit of Sakura's Mali optimizations: are they correct,
where are the synchronization hazards, and what was actually changed?

## Evidence limits (read first)

- **No Android/Mali hardware was available** (`adb devices` empty). There is
  no device FPS, GPU timeline, or profiling evidence in this audit, and no
  benchmark numbers are claimed anywhere below.
- **This tree is an extracted copy without `.git` and without initialized
  submodules** (`externals/unordered_dense.h` etc. are absent), so no TU can
  be compiled here and no commit/branch/Actions run was produced. The one
  code change is a stage-mask widening that does not depend on compilation
  to review, but it has **not** been compiled. Build it in CI
  (`android-ci.yml`) before shipping.
- Three read-only subagent audits (scheduler/sync, texture/present,
  pipeline/descriptor/SPIR-V) were launched; they had not returned when
  this document was written. Areas only they covered are marked
  UNVERIFIED below rather than summarized from memory.

## Confirmed bug fixed

### Narrow render-pass entry dependency missed vertex/tessellation/geometry producers

`src/video_core/renderer_vulkan/vk_render_pass_cache.cpp`, external →
subpass 0 dependency. With `renderer_narrow_pass_barriers` on (default),
the entry `srcStageMask` was TRANSFER | COMPUTE | FRAGMENT |
COLOR_ATTACHMENT_OUTPUT | EARLY/LATE fragment tests, with
`srcAccessMask = MEMORY_READ | MEMORY_WRITE`. That excludes the vertex,
tessellation-control, tessellation-evaluation and geometry shader stages.
A VS/TS/GS shader storage-image/buffer **write** in preceding work that the
next pass then loads as an attachment therefore had no execution dependency
ordering it — a genuine (if rarely exercised) race.

The asymmetry was visible in the same function: the exit dependency
already includes VS/TESS/GS in its *destination* scope, with a comment
correctly noting that a vertex/geometry shader sampling a prior attachment
must be ordered. The entry side simply never got the symmetric treatment.

**Fix:** add `VERTEX_SHADER`, `TESSELLATION_CONTROL`,
`TESSELLATION_EVALUATION`, `GEOMETRY_SHADER` to `entry_src_stage` only.
Still excludes HOST, DRAW_INDIRECT, VERTEX_INPUT and ALL_COMMANDS, so the
Mali pipeline-bubble benefit of narrowing is retained; the added stages are
cheap because the dependency is per-pass, not per-draw. Access masks and
boundaries are unchanged. This applies on all drivers when narrowing is on
(correctness fix, not a Mali-only path), and the non-narrow
ALL_COMMANDS path is untouched.

Regression guard: the source check in
`tests/flush_governor_span_test.cpp`'s header (grep the
`entry_src_stage` block for all four stages).

Deliberately **not** changed: the entry destination scope lacks FRAGMENT.
For feedback-loop passes, fragment sampling of the pass's own attachment
after intervening compute work relies on previous-pass exit dependencies
(destination includes FRAGMENT). No reachable violation was proven, so no
speculative widening was made.

## Hypotheses checked and disproven (no change made)

| Hypothesis | Verdict | Evidence |
|---|---|---|
| Mali upload-buffer barriers miss vertex/index fetch | **False** | `PIPELINE_STAGE_GRAPHICS_COMPUTE_TRANSFER` expands via `ALL_GRAPHICS`, which includes `VERTEX_INPUT` (`vulkan_wrapper.h:150-157`). Same mask is correct in scheduler upload barriers and `vk_buffer_cache` copy/clear barriers. |
| Flush governor serves stale guest bytes | **Not found** | Span recorded only after `Finish()`+swizzle, tick captured before the copy, any GPU write bumps the tick (`MarkModification`); CPU writes set `CpuModified`, which gates both skip paths. All `invalidate=true` callers also pass `is_modification=true`. GPU-write coverage: graphics/compute image descriptors, render targets, blits. Full-download path records no span but also clears `GpuModified`, so the skip is unreachable afterwards — a design note, not a bug. Host test: 12/12 invariants pass (below). |
| Pipeline cache accepts pipelines built with different settings/driver | **Not found** for settings | Salt (`vk_pipeline_cache.cpp:724-784`) covers model, driver version, API version, `sizeof(Shader::Info)`, and every settings-derived profile field including revision counters for relaxed precision, vertex compaction, implicit LOD, group bits (geometry streams, uint texel, shadow bypass/flip, Mali fast math, nonuniform gating) and serialization version. `CACHE_VERSION=23`. |
| `MasterSemaphore` wait mask too narrow for present | **Sufficient today, fragile** | `wait_stage_mask = VERTEX|FRAGMENT|COLOR_ATTACHMENT_OUTPUT` only waits on the swapchain acquire semaphore on the direct-present path, which touches that image only as a color attachment plus fragment sampling. Correct for the current design; would break if compute/transfer ever touched the acquired image in the same submission. Documented, not widened (widening costs Mali present latency). |

## Documentation discrepancies (docs wrong, code unchanged)

These were **not** "fixed" by flipping defaults — flipping a default
without device validation would be exactly the unmeasured change this
audit forbids. The docs should be corrected to match `settings.h`:

- `renderer_flush_governor` defaults **true** (`settings.h:634`);
  `FLUSH_GOVERNOR.md`/`PERFORMANCE_REPORT.md` describe it as opt-in/off.
- `renderer_draw_burst` defaults **true** (`settings.h:622`, also forced by
  the Malikan performance profile); `MALI_DRAW_BURST.md` says off by default.
- Many other experimental toggles default true (clear-as-load, store
  elision, optimal attachments, feedback-loop layout, narrow barriers,
  LDR present, draw-state cache, Mali fast math, nonuniform gating, UMA
  zero-copy, descriptor cache, fast TLB). Their safety comments assert
  correctness, but none of them has device evidence in this tree; existing
  users' behavior is unchanged by this audit.

## Known limitations recorded, not fixed

1. **Mid-session narrow-barrier toggle is a silent no-op.**
   `RenderPassKey` does not include `renderer_narrow_pass_barriers`;
   passes are built with the setting at creation and stay compatible.
   Safe, but toggling requires relaunch (already noted in a code comment).
2. **Global pipeline cache load has no size cap.** Writes are capped at
   64 MiB (`MAX_GLOBAL_PIPELINE_CACHE_SIZE`) with atomic tmp+rename, but
   `LoadVulkanPipelineCache` trusts the file. Files are app-written, so
   this is a corrupt-file robustness nit, not a shipped-code hazard.
   Title caches are written uncapped (existing upstream behavior).
3. **`wait_stage_mask` fragility** — see table above.

## UNVERIFIED (no device, subagents pending, or not read in depth)

- Zero-copy/direct-present semaphore lifetime and swapchain recreation
  beyond the sections read directly (`vk_present_manager.cpp:140-369`).
- Descriptor pool/set reuse lifetime guarantees, descriptor-bind dedup
  against blit/present paths that bind on the worker.
- `vk_scheduler` PassSlot lifetime under all lambda-capture paths, and
  the draw-burst caller invariant in `vk_rasterizer.cpp` (nothing between
  `RecordDraw` calls may change state off-scheduler).
- SPIR-V translation Mali workarounds (implicit LOD, texel punning,
  geometry `ViewportIndex` gating noted open in `docs/DriverBugs.md`),
  query-cache occlusion streamer, stream/inspection buffers.
- Any FPS/latency effect of the barrier widening (expected negligible —
  per-pass dependency, four extra stage bits — but unmeasured).

## Host regression test evidence

`tests/flush_governor_span_test.cpp` (standalone, not in CMake):

- Because submodules are absent, the three span functions are **verbatim
  copies** from `image_base.cpp:142-206` in a minimal struct; the file
  says so in its header. Re-link the real TU once submodules exist.
- Result on this machine: **12/12 checks pass**, covering contained vs
  escaping requests, stale-tick expiry (the core safety invariant),
  span fusion, whole-image `IsFullySyncedAt` gating on `CpuModified`,
  and the `MaxSyncedSpans` bound under churn.
- Syntax-compiling the edited TU here fails at the missing
  `ankerl/unordered_dense.h` include (submodule), before reaching the
  edited code — recorded honestly rather than claimed as a build pass.

## Device validation checklist (before calling the fix shipped)

1. CI build (`android-ci.yml`, Mainline) green.
2. On a Mali device: validation-layer run of a title with VS/GS storage
   writes feeding a render target (the fixed hazard) — expect no sync
   validation errors before/after (hazard is silent without layers).
3. Smoke regression: titles using feedback-loop attachments, partial
   clears, and direct present (Malikan profile) for one frame-loop each.
4. Perf sanity only (no claim required): frame-time comparison narrow
   barriers on/off should be within noise; if it is not, the widening —
   not correctness — should be revisited.

## Files changed by this audit

- `src/video_core/renderer_vulkan/vk_render_pass_cache.cpp` — entry
  stage-scope fix + comment.
- `tests/flush_governor_span_test.cpp` — new host regression test.
- `docs/VULKAN_BACKEND_AUDIT.md` — this document.

No settings defaults, no Mali/non-Mali branching, and no rendering
behavior beyond ordering the previously unordered producer stages were
changed. The working non-Mali paths are structurally untouched
(ALL_COMMANDS path unchanged; narrow path only gains ordering).

Risk: **low**. The change adds execution-dependency scope to one
render-pass dependency; it cannot remove synchronization, only add it.
Residual risk is a driver-specific cost on tile-based GPUs that must be
checked with checklist item 4 on real hardware.

## Batch 1+2 findings (three-subagent audit, all sites re-verified in-tree)

Subagent reports were treated as hypotheses: every site was re-read in
the actual tree before editing, and several reported bugs were already
fixed in-tree (listed under "verified already fixed"). No default was
flipped and no behavior was changed without a code-level proof.

### Fixed in this audit — Batch 1

- **BlitColor missing state invalidation** (`blit_image.cpp`): the
  VkImage-handle overload bound its own pipeline in a Record lambda
  without `scheduler.InvalidateState()` (sibling overloads all did),
  so descriptor-bind dedup believed the guest pipeline was still
  bound. Added the call + comment.
- **Fence notify stranding** (`vk_master_semaphore.cpp:388`):
  `gpu_tick.notify_one()` → `notify_all()` (two threads can wait on
  the same tick).
- **PanVK zero-copy gate** (`vk_present_manager.cpp:152`): direct
  present now additionally requires `!device_.IsPanVk()`; PanVK
  passes `IsMali()` via vendor 0x13B5 but its swapchain lacks the
  mutable format the zero-copy path needs.
- **AFBC leak into GENERAL store variants** (`vk_texture_cache.cpp`
  `RenderPassStoreOps`/`RenderPassClearAspect`): GENERAL variants now
  clear `afbc_layout` from the base key; previously `optimal||afbc`
  made the GENERAL variant identical to the AFBC variant.
- **ReinterpretImage layout mismatch** (`vk_texture_cache.cpp`):
  `CopyBufferToImage` now uses `TRANSFER_DST_OPTIMAL`, matching the
  recorded barrier (was `GENERAL`).
- **DropScaledCopy dangling views** (`vk_texture_cache.cpp`): resets
  `scale_view`/`scale_framebuffer`/`normal_framebuffer` before
  destroying `scaled_image`.
- **Flipped-blit plain-copy match** (`vk_texture_cache.cpp`):
  `is_plain_copy` now also requires start<end in x/y for both
  regions; equal signed deltas previously matched flipped blits and
  produced negative extents.
- **Governor alias overwrite** (`texture_cache.h` `DownloadMemory`):
  span-skip now requires empty `aliased_images` and
  `overlapping_images`; previously a skipped newest alias could be
  overwritten by an older overlapping alias downloading later in the
  same flush.
- **ResourcePool fresh-entry waste** (`vk_resource_pool.{h,cpp}`):
  `ManageOverflow` previously enqueued only each grown page's first
  index (descriptor sets: 63/64 wasted). A `next_fresh` cursor now
  consumes fresh entries before growing again.

### Fixed in this audit — Batch 2

- **Feedback-loop cache key** (`texture_cache.h`,
  `texture_cache_base.h`): `CheckFeedbackLoop` cached one result per
  (render_targets_serial, texture_bindings_serial) pair, not per
  caller view set. Cache now also keys on an FNV-style hash of view
  ids (`last_feedback_views_hash`). (Pre-existing oddity: an exact
  view-id==RT-buffer-id match is skipped at :285-292 — left as-is,
  documented only.)
- **Scaled-image layout write-through** (`vk_texture_cache.h/.cpp`):
  `SetCurrentLayout` writes through to `original_layout`/
  `scaled_layout` for the active handle; `ScaleUp`/`ScaleDown`
  restore `current_layout` from the per-handle field;
  `TransitionLayout` ends via `SetCurrentLayout`. On the legacy path
  `TransitionLayout` early-returns so the fields stay `UNDEFINED`
  (harmless; only consulted under layout tracking). Remaining
  ordering hazard: `UploadMemory` `BeginTransfer` before
  `ScaleDown` — documented, not changed.
- **Missing STORAGE usage off-Mali** (`vk_texture_cache.cpp`
  `MakeImageCreateInfo`): adds `VK_IMAGE_USAGE_STORAGE_BIT` when
  `format_info.storage && !device.IsMali()`. Mali unchanged (STORAGE
  kills AFBC/AFRC there); residual Mali risk: guest compute
  `imageStore` into a non-override image lacks STORAGE — documented.
- **Frame-gen acquire wait** (`renderer_vulkan.cpp:284`): generated
  frames now pass `present_manager.GetPresentWaitSemaphore()` to
  `Flush` (NULL when not direct-present, so a no-op then). Guards the
  mid-session frame-gen toggle pairing with direct present.
- **Subgroup-size stage check** (`vk_compute_pass.cpp:293`):
  `use_setup_size` now also requires
  `IsGuestWarpSizeSupported(COMPUTE)` (compute pipeline got the same
  gate in Batch 1 phase).
- **BlockLinearUnswizzle3DPass commit thread** (`vk_compute_pass.cpp`):
  `descriptor_allocator.Commit()` moved from the caller thread into
  the scheduler Record lambda (bank/pool mutation is not locked).
  Six other Commit sites in the same file still commit on the caller
  thread — residual race only if the render thread and worker exhaust
  a pool simultaneously. `CommitResource` itself has no mutex;
  documented, not blanket-moved (each site differs).
- **XFB barrier dst widening** (`vk_scheduler.cpp`): dst stages add
  `COMPUTE|FRAGMENT`, dstAccess adds `SHADER_READ|SHADER_WRITE`
  (barrier only emitted when transform feedback was used).
- **Narrow exit-dst widening** (`vk_render_pass_cache.cpp`): narrow
  `exit_dst_stage` adds `DRAW_INDIRECT|CONDITIONAL_RENDERING_EXT`.
- **Warmup counter race** (`vk_pipeline_cache.cpp`): both
  `++state.total` sites now under `scoped_lock{state.mutex}`.
- **PanVK fast-math** (`vk_pipeline_cache.cpp:727`): `mali_fast_math`
  gated on `GetDriverID()==VK_DRIVER_ID_ARM_PROPRIETARY` (was
  `IsMali()`, which includes PanVK). The salt mixes the flag, so
  PanVK caches regenerate once via the guest-recompile fallback.
- **Pipeline cache_lock wiring** (`vk_pipeline_cache.cpp`): all four
  pipeline ctor sites now pass `&cache_lock`; `SerializeVulkanPipelineCache`
  holds a `unique_lock` only across the `vkGetPipelineCacheData`
  reads (excludes builders; file I/O stays unlocked; existing
  `VK_INCOMPLETE` retry retained). Lock order is
  driver_cache_mutex → cache_lock; builders never take the former.
  Unchecked size-query Reads in checkpoint paths are benign (nullptr
  query; failure → 0 → early return).
- **Partial clear-as-load wrong index domain** (`vk_clear_derive.h`,
  `vk_texture_cache.h`, `vk_rasterizer.cpp:722`): confirmed bug —
  `DeriveClearLoadOp` keyed the colour mask and value index by RT
  *slot*, while `RenderPassCache` tests the *compact* attachment
  index and `clear_values` are compact-indexed. With RT0 absent and
  RT1 cleared, the guest clear was silently dropped (LOAD instead of
  CLEAR, value outside the span). `ClearRequest` gains `rt_compact`
  (sentinel `max()` when the slot is absent) via the new
  `Framebuffer::CompactColorIndex(slot)` accessor; only caller is
  `vk_rasterizer.cpp:731`. Side benefit: `PlanIsLegacyAllAspect`
  now compares same-domain masks. Covered by
  `tests/clear_derive_test.cpp` (host, real header).

### Verified already fixed in-tree (no edit; subagents read stale code)

Draw-burst recursion at chunk boundary (packet swapped out before
`DispatchWork` re-entry); async graphics build try/catch
(`vk_graphics_pipeline.cpp:319/:353`); compute `WaitForBuild` on the
calling thread (`vk_compute_pipeline.cpp:272-278`);
`LoadVulkanPipelineCache` `vk::Exception` catch with file removal
(`vk_pipeline_cache.cpp` inner+outer catches); serialize
`VK_INCOMPLETE` loop + pre-allocation cap check + driver cache
mutex; pipeline-cache destructor draining the serialization thread;
cache salt including `collect_debug_info`.

### Verified sound (no edit)

Flush-governor core (tick-captured spans recorded only after
Finish+swizzle; `IsSafeDownload` gating; partial-row addressing);
upload barriers (`GRAPHICS_COMPUTE_TRANSFER` includes
`ALL_GRAPHICS` ⊇ `VERTEX_INPUT`, so vertex/index fetch is covered);
store-elision core (role/range/full-clear/`safe_open_pass`;
`STORE_OP_NONE` preservation correctly disabled); MasterSemaphore
wait-stage mask (VS|FS|CAO) for its current sole consumer
(swapchain acquire on the direct-present path) — fragile if
compute/transfer ever touches the acquired image in the same
submission, documented not widened (would regress Mali present
latency); pipeline cache salt design.

### Known risks / deferred (documented, deliberately not changed)

- **Converted-image downloads** (BCn→ASTC, default off): downloads
  use guest-sized copies/staging with no converted special-casing;
  for ASTC-converted images the GPU texel is larger than guest —
  potential staging overrun/corrupt readback. Classic converted
  formats share this path and work today, so a blanket
  `IsSafeDownload` refusal was judged riskier than documenting.
  Repro: enable BCn→ASTC, title reading back a converted texture.
- **AFBC present/filter paths hardcode GENERAL** (layer/fxaa/smaa/
  fsr/sgsr, accelerated rasterizer path never calls
  `PrepareSampledImageLayout`): needs device validation; AFBC
  default off.
- AFBC toggle read per-call (no session snapshot); copy-path
  swapchain recreation without waiting in-flight presents;
  `~Scheduler` member-destruction order on abnormal teardown
  (normal path drains first); staging pool stale `KnownGpuTick()`
  (permanent dedicated-buffer fallbacks — perf only); title pipeline
  cache written uncapped (global 64 MiB cap bypassable via merge);
  GPL `RETAIN_LINK_TIME` libs retained on warmup-sync/catch paths;
  warmup seen-key dedup is salt-blind (speed only, guest fallback);
  salt does not hash the full profile/host_info and XOR overlaps
  `driverVersion<<32`; `vk_update_descriptor` Add* bounds unchecked
  (no miscount found); pipeline key excludes some build settings;
  GPL subset-rule multisample question; compression probe
  negative-caches transient failures for the session; narrow-barrier
  setting is read at render-pass creation (mid-session toggle is a
  silent no-op for cached passes — compatibility-safe); residual
  caller-thread `Commit()` sites (above).
- **Settings/docs discrepancy**: `renderer_flush_governor` and
  `renderer_draw_burst` default TRUE in `settings.h`, while
  `FLUSH_GOVERNOR.md`/`MALI_DRAW_BURST.md` describe them as opt-in
  off by default. All underlying bugs found in those paths were
  fixed above; defaults were *not* flipped without device evidence,
  but the docs should be corrected to match the code (or vice versa)
  by the maintainer.

### Host regression tests (no device/build tree available)

- `tests/flush_governor_span_test.cpp` — 12 checks, ALL PASS
  (rebuilt and run with host `g++`).
- `tests/clear_derive_test.cpp` — includes the real
  `vk_clear_derive.h`; all checks pass (compact index with slot 1,
  absent-slot sentinel, out-of-range, channel subset, depth-only,
  legacy predicate).

No TU syntax-compile was possible in this extraction (submodules and
Android toolchain absent); every edit above was re-grepped after
application. Device validation (§checklist above) remains required
before any of this is claimed as measured.
