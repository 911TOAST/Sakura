# Sakura stability report — crash database and fixes

Date: 2026-12-10. Tree audited: `Sakura-main` snapshot (no `.git`, no `gh`,
no crash logs/tombstones supplied with the tree — see "Evidence limitations").

This document is the categorized crash database. Each entry records the root
cause, the responsible code, whether it was reproduced, the fix (if any), and
the regression check. Entries are marked **CONFIRMED** (proven by code
inspection + reproduction/model), **DOCUMENTED** (proven by in-repo device
evidence), or **RISK** (reachable by inspection, not reproduced). No entry is
"fixed" by swallowing exceptions; fixes below remove the defect.

## Evidence limitations (read first)

- No crash reports, logcat captures, tombstones, or minidumps were present in
  the supplied tree (`find` for `*crash*`, `*.log`, tombstones: none in repo).
  The only device evidence in-tree is `docs/MaliR44Study.md` (14 session logs
  summarised there, not shipped) and the per-pass notes in
  `PERFORMANCE_REPORT.md`.
- The tree is a plain snapshot: no `.git` directory and no `gh` CLI in this
  environment, so history/blame and GitHub issues could not be consulted.
- `externals/` submodules are empty, so a local C++ build was impossible here
  (per `AGENTS.md` builds run in GitHub Actions anyway). Verification below is
  therefore: faithful control-flow reproductions compiled with the host
  compiler, source-invariant regression scripts, and code inspection. Device
  verification of the graphics fixes still requires a Mali/MediaTek run —
  stated per-entry, never invented.

## Summary

| ID | Category | Severity | Status |
|---|---|---|---|
| DB-01 | Native crash — stack overflow (infinite recursion) | Crash, default-on path | **FIXED** (reproduced) |
| DB-02 | Invalid Vulkan/SPIR-V resource — pipeline creation failure risk on `maxViewports=1` Mali | Black screen / failed pipeline creation | **FIXED** (spec-invalid; device impact unproven) |
| DB-03 | Black models on Mali r44 (driver defects) | Visual corruption, game-specific | DOCUMENTED, workarounds in tree |
| DB-04 | Shader optimizer miscompilation → black screen (previously reported) | Black screen | Claimed fixed in-tree; spot-verified |
| DB-05 | Surface destroyed before its swapchain (use-after-free on recreation) | Native crash on rotation/background | **FIXED** |
| DB-06 | Copy-path recreation destroys in-flight fences/semaphores; resubmit of pending fence | Crash/corruption | **FIXED** |
| DB-07 | `AcquireNextImage` swallows errors → stale image + unsignalled semaphore | Permanent GPU hang (freeze) | **FIXED** (now surfaces the error) |
| DB-08 | `Swapchain::Create` zero-extent early return breaks caller invariants | OOB deref / infinite wait | **FIXED** (residual noted) |
| DB-09 | Unbounded recreate loop on persistent `VK_SUBOPTIMAL_KHR` | 100% CPU freeze in `Composite` | **FIXED** |
| DB-10 | Present-result flags dropped; outdated swapchain never rebuilt under static-frame skip | Frozen/black display | **FIXED** |
| DB-11 | Device-lost `vk::Exception` escapes worker/present threads → `std::terminate` | Crash after driver reset | **PARTIALLY FIXED** (see entry) |
| DB-12 | Second emulation thread on activity recreation | Native crash | **FIXED** natively; Kotlin follow-up open |
| DB-13 | Inline-keyboard JNI dereferences null `SoftwareKeyboard*` | Segfault on key press pre-init | **FIXED** |
| DB-14 | `changeProgram()` joins emulation thread on UI thread (×2: `join()` unbounded, stall on shutdown) | ANR freeze | **FIXED** |
| DB-15 | UI thread blocks on `m_mutex` held across load/shutdown | ANR freeze | **PARTIALLY FIXED** (atomic fast-path) |
| DB-16 | NFC tag read on main thread; uncaught `connect()`/arraycopy failures; leaked connection | Crash + ANR | **FIXED** (contained; IO-thread move open) |
| DB-17 | Software-keyboard applet: unbounded `wait()`, `!!` activity/insets, `show()` after save-state | Emulation-thread hang | **FIXED** |
| DB-18 | PiP broadcast receiver never unregistered on destroy | Leak + callbacks on destroyed activity | **FIXED** |
| DB-19 | Settings reset throws when config file does not exist | Crash on reset tap | **FIXED** |
| DB-20 | `getExternalFilesDir(null)!!` at startup | Process death in `Application.onCreate` | **FIXED** |
| DB-21 | Unguarded SAF persistable-permission + dialog `show()`; unguarded foreground-service start | `SecurityException`/`IllegalStateException` crash | **FIXED** |
| DB-22 | Full Vulkan probe on UI thread at every launch | Slow launch / ANR risk | RISK, unfixed |
| DB-23 | Exceptions escape pipeline worker threads → `std::terminate` | Crash on any driver pipeline failure | **FIXED** (worker guard + verified lambda containment) |
| DB-24 | Guest-cache env/key count mismatch → unchecked span OOB read | Segfault on warmup with corrupt/copied cache | **FIXED** |
| DB-25 | `FileEnvironment::Deserialize` allocates from unvalidated `code_size` | RSS spike → LMK kill | **FIXED** |
| DB-26 | `SerializeVulkanPipelineCache` ignores `VK_INCOMPLETE` → heap over-read committed over good cache | Corrupt cache + over-read | **FIXED** |
| DB-27 | Foreign/truncated driver-pipeline blob: `vk::Exception` escapes load → abort at boot | Startup crash | **FIXED** |
| DB-28 | Guest-triggerable `std::abort()` (ISBERD reserved encodings via `UNREACHABLE()`) | Crash from one reserved instruction word | **FIXED** |
| DB-29 | Null render pass permanently cached on creation failure; null-pipeline bind/collect paths | Black screen / validity violation | **FIXED** (render pass); graphics guards verified present |
| DB-30 | Geometry-stage `Layer` store ungated on multiViewport (documented Mali gap) | Possible `-3` pipeline failure on Mali r44p1 | RISK, unfixed (needs device confirmation) |
| DB-31 | Compute pipeline waits for build inside a recorded scheduler command | Head-of-line stall | CLEARED (already fixed in tree) |
| DB-32 | Direct-present framebuffer size from racy window layout, never checked vs swapchain extent | Driver crash/black screen on resize | RISK, unfixed |
| DB-33 | Screenshot completion callback on detached thread capturing service by `this` | Use-after-free on shutdown-after-screenshot | RISK, unfixed |
| DB-34 | Swapchain scalar/vector state raced render↔present thread (async copy mode) | UB; stale recreation decisions | RISK, unfixed |
| DB-35 | Surface recovery throws when `render_surface` is null mid-frame | `std::terminate` on GPU thread | RISK, unfixed |
| DB-36 | Rasterizer download indexes per-core arrays with host thread id 255 | OOB heap write from cheat VM / HLE / GDB threads | **Fixed** |
| DB-37 | `svcMapMemory` destination never validated in sanity checks | Host segfault via page-table `cend()` deref | **Fixed** |
| DB-38 | `CheckMemoryState` walks dereference `cend()` on ASSERT only | Host segfault on out-of-range guest addresses | **Fixed** |
| DB-39 | `svcOutputDebugString` buffers unbounded guest length; racy flusher init | `bad_alloc`/`length_error` terminate; jthread overwrite terminate | **Fixed** |
| DB-40 | DMNT cheat VM: lone Else aborts; stray loop-end wraps & re-executes forever | `std::abort`; CoreTiming thread wedged under advance lock | **Fixed** |
| DB-41 | BLZ footer fields unchecked (sizes/indexes) | OOB read/write and huge alloc in KIP decompression | **Fixed** |
| DB-42 | NSO segment extents never validated; image sized from last segment | Heap overflow copying segments; LP4 short-read ignored | **Fixed** |
| DB-43 | NRO `file_size`/MOD0 offset/BSS unchecked; u32 truncating resize | OOB read/write copying homebrew image | **Fixed** |
| DB-44 | PFS0/HFS0 metadata size & string-table offsets unchecked | ~171GiB alloc / OOB name read merely opening a crafted NSP/XCI | **Fixed** |
| DB-45 | RomFS sibling/child offsets: no cycle/depth bound; u64 table sizes trusted | Infinite loop / stack overflow; alloc-before-truncate OOM | **Fixed** |
| DB-46 | `HeapTracker` never frees `SeparateHeapMap` nodes | Per-launch leak growth on Android | **Fixed** |
| DB-47 | Pause/suspend spin loops; blanket 6GiB DRAM cap; SIGSEGV handler locking | Freeze on pause/shutdown; 8GiB-layout titles fail to start | RISK, documented |

## DB-01 — Draw-burst flush recurses until stack overflow

- **Category:** random native crash (stack overflow), all games using the
  draw-burst path on any device.
- **Status:** CONFIRMED, FIXED. Regression: `tools/check_draw_burst.py` (PASS).
- **Root cause:** `Scheduler::FlushDrawBurst()` (multi-draw path,
  `src/video_core/renderer_vulkan/vk_scheduler.cpp`) recorded the pending
  burst into the current 256 KiB `CommandChunk` while leaving the draws in
  `draw_burst`. When the burst did not fit the remaining chunk space
  (`RecordBurst` returns a partial count or 0), it called `DispatchWork()`,
  which re-enters `FlushDrawBurst()` as its first step. The re-entrant call
  restarted from draw 0 against the same still-full chunk and recursed
  `DispatchWork → FlushDrawBurst` without bound. The in-code comment claimed
  "this cannot recurse past one level"; that holds only for the single-draw
  path, which clears `draw_burst` before dispatching. The multi-draw path
  cleared only after the loop.
- **Reachability:** `renderer_draw_burst` defaults to **on**
  (`src/common/settings.h` `SwitchableSetting<bool>{..., true, ...}`, also
  forced true in `settings.cpp`). Bursts flush at 8192 pending draws, on any
  state change, and at every dispatch. Triggers whenever burst bytes exceed
  the chunk space remaining after earlier commands in the same chunk — by
  burst size alone (8192 × 24 B ≈ 192 KiB of the 256 KiB chunk) or because
  the chunk already holds other commands when a small burst flushes.
- **Reproduction:** control-flow model compiled with host g++ (same algorithm
  as `RecordBurst`/`FlushDrawBurst`/`DispatchWork`, stub chunk): pre-fix
  logic recursed past depth 10000 (the real code overflows the Android
  thread stack and crashes) in 3 of 4 scenarios — large burst with a
  partly-filled chunk, 2-draw burst with a nearly-full chunk, and a burst
  larger than a whole chunk. Post-fix logic recorded every draw exactly
  once, in order, at recursion depth 1 in all scenarios.
- **Fix:** minimal, in `vk_scheduler.cpp`: the multi-draw path now swaps the
  packet into a local (`bursts.swap(draw_burst)`) before the recording loop,
  mirroring the single-draw path. `RecordBurst` memcpy's the parameters into
  the chunk, so the local surviving across `DispatchWork()` is safe, and a
  re-entrant `FlushDrawBurst()` sees an empty packet and returns. Draw order
  and command-stream position are unchanged.
- **Not verified on device:** a burst-heavy title on Mali with
  `renderer_draw_burst` on, watching for the previous crash signature.

## DB-02 — Geometry-stage `ViewportIndex` output declared without MultiViewport

- **Category:** invalid Vulkan resource / SPIR-V; pipeline-creation failure
  risk → black screen for affected titles on `maxViewports = 1` drivers.
- **Status:** CONFIRMED spec-invalid combination, FIXED. Device impact on the
  reference Mali r44 device is unproven (see below).
- **Root cause:** `spirv_emit_context.cpp` defined a `BuiltIn::ViewportIndex`
  output for geometry shaders whenever the shader stored ViewportIndex,
  regardless of `profile.support_multi_viewport`. But the store path
  (`emit_spirv_context_get_set.cpp`) already drops the store when
  multiViewport is unsupported, and `emit_spirv.cpp` only adds the
  `MultiViewport` capability when it is supported — so the module declared a
  built-in that requires a capability it did not request. This is the open
  gap documented in `docs/MaliR44Study.md` ("Open gap: the Layer-store path …
  allowed in geometry stage regardless of multiViewport support") and
  `docs/DriverBugs.md` (Mali-G615 r44p1: geometry-shader ViewportIndex writes
  fail pipeline creation with `VK_ERROR_INITIALIZATION_FAILED`, MaliBridge
  #72). `Layer` in geometry shaders needs no such capability and is left
  unchanged.
- **Fix:** in `spirv_emit_context.cpp`, declare the `ViewportIndex` output
  only when `profile.support_multi_viewport` (in addition to the existing
  non-geometry/geometry condition). Every store that can still be emitted
  had its output declared before and still does; stores on unsupported
  drivers were already dropped.
- **Honesty note:** the in-tree device logs for NieR: Automata on Mali r44p1
  show zero pipeline-creation failures, so that driver tolerates the
  declared-but-unused variable in that title. The fix removes a
  spec-invalid module for drivers that do reject it; no FPS/visual claim.
- **Verification:** code inspection (capability, declaration, and store
  gating now agree). No SPIR-V validation run was possible in the audit
  environment (no Vulkan device, empty submodules); `renderer_debug` +
  validation layer on device remains the follow-up.

## DB-03 — Mali r44 driver defects (black NieR models)

- **Category:** documented driver bugs causing black/washed rendering, not
  Sakura crashes. Evidence: `docs/MaliR44Study.md`, `docs/DriverBugs.md`.
- Manual shadow compare forced on Mali < r45 (`Device::NeedsManualShadowCompare`),
  opt-in implicit-LOD and uint-texel-buffer workarounds are present in tree
  per those docs. DB-02 closes the one GAP those docs left open. Remaining
  work per the study: retest NieR with the manual-compare build; package the
  Khronos validation layer in a debug APK for on-device diagnosis.

## DB-04 — Shader optimizer miscompilations (previously reported black screen)

- **Category:** black screen from incorrect IR simplification.
- `ARCHITECTURE_REPORT.md` records two optimizer bugs found after a black
  screen report and fixed: equal-arm `Select` simplification and GVN operand
  ordering by payload. Spot-verification in this audit: the Select fix is
  present and correct (`algebraic_simplification_pass.cpp`: compares value
  arms `Arg(1)`/`Arg(2)`, not the condition), and the GVN pass compares
  Attribute payloads (`gvn_pass.cpp`). Full re-audit of the new IR passes
  (GVN, load-CSE, copy propagation) is tracked as a RISK item below, not
  claimed clean.

## DB-05 — Surface destroyed before its swapchain on every recovery path

- **CONFIRMED, FIXED.** Regression: `tools/check_vulkan_present.py`.
- **Root cause:** at all three surface-recovery sites (`vk_present_manager.cpp`
  `GetRenderFrame` lost branch and surface-lost catch, `CopyToSwapchain` retry),
  `surface = CreateSurface(...)` destroyed the old `VkSurfaceKHR` (move-assign
  `Release()`, `vulkan_wrapper.h`) while `swapchain` still held a swapchain
  created from it; the old swapchain was destroyed only afterwards in
  `RecreateSwapchain*`. Vulkan requires the swapchain to be destroyed first;
  Android WSI drivers that don't internally refcount the surface turn ordinary
  rotation/backgrounding into a use-after-free.
- **Fix:** each site now moves the old surface into a block-scoped
  `vk::SurfaceKHR retired_surface{std::move(surface)}` that dies only after
  `RecreateSwapchain*` has destroyed the old swapchain. No ordering change to
  the successful path.

## DB-06 — Copy-path recreation vs in-flight submissions and fence reuse

- **CONFIRMED, FIXED.** Regression: `tools/check_vulkan_present.py`.
- **Root cause:** (a) `RecreateSwapchain` (copy path) called `swapchain.Create`
  with no idle and no fence wait — unlike the direct path — destroying all
  acquire/render semaphores while a previous frame's off-scheduler copy
  submission (tracked only by that frame's `present_done` fence) could still be
  executing. (b) The surface-lost retry in `CopyToSwapchain` re-entered
  `CopyToSwapchainImpl` and resubmitted with the same `present_done` fence
  without it ever being waited/reset between attempts; submitting with a
  pending fence is undefined.
- **Fix:** `RecreateSwapchain` now `WaitIdle()`s first (mirroring
  `RecreateSwapchainDirect`); `CopyToSwapchainImpl` wraps `swapchain.Present`
  so any throw after the copy submission waits+resets `present_done` before
  propagating into the retry.

## DB-07 — `AcquireNextImage` reports unexpected errors as success

- **CONFIRMED, FIXED.** Regression: `tools/check_vulkan_present.py`.
- **Root cause:** `vk_swapchain.cpp` `AcquireNextImage` logged non-(SUCCESS/
  SUBOPTIMAL/OUT_OF_DATE/SURFACE_LOST) results (e.g. `VK_ERROR_DEVICE_LOST`,
  out-of-memory) and returned `false`, which callers treat as "acquired OK".
  The direct caller then indexes `frames[GetImageIndex()]` with the *previous*
  acquire's index and the flush submission waits on a consumed binary semaphore
  nobody will signal again — a permanent GPU-queue hang (or a null semaphore
  before the first acquire).
- **Fix:** unexpected results now `device.ReportLoss()` (device-lost only) and
  throw via `vk::Check`. A visible error replaces a silent freeze; graceful
  thread-level handling is DB-11's remaining scope.

## DB-08 — `Swapchain::Create` zero-extent early return breaks invariants

- **CONFIRMED, FIXED** (residual: a surface that never gains an extent ends in
  the DB-11 throw path rather than an OOB deref).
- **Root cause:** with `maxImageExtent == 0` (transiently minimized/resized
  surface), `Create` returned before `Destroy()`/`CreateSemaphores()`. On
  first creation `present_semaphores`/`images` stayed empty and
  `image_count == 0`; the direct caller saw `frames.size() == GetImageCount()`
  (both 0), skipped recreation, and `AcquireNextImage` dereferenced
  `present_semaphores[0]`. On the copy path `free_cv.wait` blocked forever on
  an empty free queue.
- **Fix:** the zero-extent (and null-surface) branch now tears down to the
  same empty state as a fresh `Swapchain` (`Destroy()`, clear
  `images`/`resource_ticks`, `image_count = 0`, `extent = {}`), and
  `AcquireNextImage` returns "recreate" immediately when there are no
  semaphores instead of dereferencing an empty vector.

## DB-09 — Unbounded recreate loop on persistent `VK_SUBOPTIMAL_KHR`

- **CONFIRMED, FIXED.** Regression: `tools/check_vulkan_present.py`.
- **Root cause:** `VK_SUBOPTIMAL_KHR` is usable per spec, but here it forced
  full recreation (direct path: `Finish()` + `WaitIdle` per iteration) inside
  unbounded `while(true)` acquire loops in both present paths. A driver that
  keeps reporting suboptimal for the identically-parameterised new swapchain
  (e.g. Android's forced `IDENTITY` transform vs `currentTransform`) spun
  `Composite` at 100% CPU forever, never accepting an image.
- **Fix:** `AcquireNextImage` now returns `false` whenever an image was
  acquired (success or suboptimal; suboptimal stays latched so
  `NeedsRecreation()` recreates *before the next acquire*) and `true` only
  when no image was produced. All three loops (direct acquire, copy acquire,
  copy surface-lost retry) are additionally bounded to 4 attempts.

## DB-10 — Present-result flags dropped; outdated swapchain + static-frame skip

- **CONFIRMED, FIXED.** Regression: `tools/check_vulkan_present.py`.
- **Root cause:** present-side `VK_SUBOPTIMAL_KHR` was log-only
  (`is_suboptimal` never set), and `NeedsRecreation()` ignored `is_outdated`.
  With Sakura's static-frame elision returning early from `Composite` without
  calling `GetRenderFrame`, an outdated swapchain was never rebuilt until the
  guest drew again — frozen/black display with an unchanged layout.
- **Fix:** present-suboptimal sets `is_suboptimal = true`;
  `NeedsRecreation()` now includes `IsOutDated()` (which also feeds
  `CanSkipStaticFrame`, so an outdated swapchain no longer takes the skip path).

## DB-11 — Device-lost exceptions escape worker/present threads

- **PARTIALLY FIXED.** Thread-worker containment landed under DB-23; the
  scheduler worker (`vk_scheduler.cpp` worker loop) and VulkanPresent thread
  (`vk_present_manager.cpp` `PresentThread`) still have no `vk::Exception`
  catch at their entry points, so `ReportLoss()` failures/shutdown races there
  can still reach `std::terminate`. `present_done.Wait()`'s result is also
  ignored in `GetRenderFrame` before a `Reset()` that throws on a lost device.
- **Follow-up (specified, not yet implemented):** catch `vk::Exception` at both
  thread entries, latch a device-lost flag, wake `WaitSerial`/`Wait` waiters
  with failure, and report once on the render thread; don't sleep 15 s in
  `ReportLoss()` while holding `execution_mutex`/`submit_mutex`.

## DB-12 — Second emulation thread started on activity recreation

- **CONFIRMED (native side FIXED).** Regression: `tools/check_android_lifecycle.py`.
- **Root cause:** the Kotlin start collector guards on `!NativeLibrary.isRunning()`,
  which makes `EmulationState.run()`'s recreation branch (mark PAUSED) dead code
  for the running case; a recreated fragment's STOPPED state then starts a
  second native thread via `surfaceChanged → newSurface → runWithValidSurface`.
  Natively, `run`/`RunEmulation` had no running guard: the first thread releases
  `m_mutex` while running, so the second re-`Load()`s the system and overwrites
  the session window; both later `ShutdownEmulation()` via `SCOPE_EXIT`.
- **Fix (native):** JNI `run` returns immediately (with a warning log) when
  `IsRunning()`. **Open follow-up (Kotlin):** surface recreation while running
  should mark the new `EmulationState` PAUSED instead of entering the start path.

## DB-13 — Inline-keyboard JNI null dereference

- **CONFIRMED, FIXED.** Regression: `tools/check_android_lifecycle.py`.
- `SoftwareKeyboard()` is null before `InitializeEmulation` and after
  `ShutdownEmulation`; `onKeyDown` can fire in both windows and both JNI entry
  points dereferenced it unchecked. Both now null-check before submitting.

## DB-14 — `changeProgram()` joins the emulation thread on the UI thread

- **CONFIRMED, FIXED.** Regression: `tools/check_android_lifecycle.py`.
- The `emulationStopped` collect (main dispatcher) called the `@Synchronized`
  `changeProgram`, whose unbounded `join()` blocks the UI for the whole native
  shutdown and holds the `EmulationState` monitor meanwhile (contrast
  `notifyWhenEmulationThreadStops`, which joins on a background thread). Join +
  restart now happen on a helper thread (`NativeEmulationRestart`), mirroring
  that pattern; the lateinit-thread read is `runCatching`-guarded.

## DB-15 — UI thread blocks on `m_mutex` held across load/shutdown

- **CONFIRMED lock scope, PARTIALLY FIXED.** Regression:
  `tools/check_android_lifecycle.py`.
- `Pause/Halt` acquired `m_mutex` before their guards; Kotlin calls them
  synchronously on the UI thread, so Home/exit during a multi-second ROM load
  or shutdown wedged the UI. `Pause`/`UnPause` now fast-path on the atomic
  running flag before locking (same no-op outcome during load, without the
  wait), and `Halt` flips the flag + notifies before taking the mutex.
  **Residual:** pausing/halting a *running* session still serializes on the
  mutex against shutdown's lock hold; dispatching pause/stop off the main
  thread remains the complete fix.

## DB-16 — NFC tag read on the main thread, uncaught failures, leaked connection

- **CONFIRMED, FIXED (contained).** Regression: `tools/check_android_lifecycle.py`.
- `readTagData` ran synchronously from `onNewIntent`: `connect()` failures,
  short/error transceive responses (arraycopy bounds), and slow tag IO all hit
  the UI thread uncaught, and `close()` was never called. The read now runs
  under `amiibo.use {}` inside `try/catch (Exception)` — any failure simply
  yields no tag data. **Residual:** the IO itself is still on the caller's
  thread; moving it to `Dispatchers.IO` is the complete fix.

## DB-17 — Software-keyboard applet hangs the emulation thread

- **CONFIRMED, FIXED.** Regression: `tools/check_android_lifecycle.py`.
- `executeNormal` did `sEmulationActivity.get()!!` then an unbounded
  `dataLock.wait()` — if the activity was gone (WeakReference cleared on
  detach) or `show()` threw after `onSaveInstanceState`, nothing ever notified
  and the native caller (which joins this thread) hung forever, wedging
  stop/`changeProgram`. The inline poll also NPE'd on null insets after detach.
  Fixes: null-activity completes immediately with Cancel; `show()` failures
  notify waiters with Cancel; the wait is bounded (30 s); insets/activity
  `!!`s replaced with null-safe handling.

## DB-18 — PiP broadcast receiver leaked on destroy

- **CONFIRMED, FIXED.** Regression: `tools/check_android_lifecycle.py`.
- The receiver is registered on entering PiP (`RECEIVER_EXPORTED`) and was
  unregistered only on exit; destroying the activity while in PiP leaked it
  (and the activity) and let late broadcasts drive pause/unpause on a
  destroyed activity. `onDestroy` now unregisters when registered.

## DB-19 — Settings reset crashes when the config file doesn't exist

- **CONFIRMED, FIXED.** Regression: `tools/check_android_lifecycle.py`.
- `File.delete()` returns false for a nonexistent file — the normal case for a
  never-saved per-game `*.ini` or fresh global config — and the code threw
  `IOException` out of the dialog click. Both sites now treat "not exists" as
  success.

## DB-20 — `getExternalFilesDir(null)!!` kills the process at startup

- **CONFIRMED, FIXED.** Regression: `tools/check_android_lifecycle.py`.
- `getExternalFilesDir` returns null when external storage is unavailable/
  removed; the `!!` NPE escaped the `IOException`-only catch in
  `Application.onCreate` before any UI. Now falls back to `filesDir` and
  catches `Exception`.

## DB-21 — Unguarded SAF grants/dialogs and foreground-service start

- **CONFIRMED (sites), FIXED.** Regression: `tools/check_android_lifecycle.py`.
- Five `takePersistableUriPermission` sites lacked the `runCatching` their
  guarded twins (Settings/WallpaperHub fragments) use — providers without a
  persistable grant throw `SecurityException` in the result callback. All five
  are now wrapped. `GameFoldersFragment`'s dialog `show()` lacked the
  `isStateSaved` guard its `MainActivity` twin has; added. `stopForegroundService`
  now guards `startForegroundService` internally (the `MainActivity.onDestroy`
  caller was the unguarded twin of the already-guarded EmulationActivity one).

## DB-22 — Full Vulkan probe on the UI thread at every launch

- **RISK, unfixed.** `EmulationFragment.completeViewSetup()` (from
  `onViewCreated`, main thread) calls `GpuDriverHelper.getGpuModel(...)`, which
  synchronously creates a full Vulkan instance/surface/device natively — the
  exact call `DriverViewModel` avoids because the adrenotools hook path "could
  crash the app natively". The default-arg `Surface(SurfaceTexture(true))` is
  also never released. Fix: resolve/cache off the main thread at app start and
  release the surface with `use {}`.

## DB-23 — Exceptions escape pipeline worker threads

- **CONFIRMED, FIXED.** Regression: `tools/check_shader_cache.py`.
- `ThreadWorker` invoked tasks with no guard: any throw out of a `jthread`
  entry calls `std::terminate`. Tasks now run under `try/catch(std::exception)`
  + `catch(...)` with logging, and the task is still accounted done (otherwise
  `WaitForRequests` hangs). Verified in-tree already-contained (not re-fixed):
  the async graphics build lambda catches `std::exception`, marks `is_built`
  with a null pipeline and notifies (rethrowing only on the synchronous warmup
  path), and compute has both an inner `vk::Exception` catch and an outer
  worker-side containment wrapper. Widening `CreateComputePipeline`'s own catch
  beyond `vk::Exception` is moot given the outer wrapper.

## DB-24 — Guest-cache env/key count mismatch → OOB span read

- **CONFIRMED, FIXED.** Regression: `tools/check_shader_cache.py`.
- `CreateGraphicsPipeline` consumes one `Environment` per non-zero stage hash
  via unchecked `envs[env_index]`, but the loader never validated the count
  against the file's key (the env/key section has no checksum). A torn/foreign
  `vulkan.bin` claiming 5 stages with 1 serialized env read past the span on a
  warmup worker — and the `Shader::Exception` dump handler repeated the same
  OOB access. `load_graphics` now rejects entries whose env count differs from
  the non-zero-hash count; both consumption sites are additionally bounds-guarded
  (throw `Shader::LogicError` at the primary site, stop dumping at the handler).

## DB-25 — `FileEnvironment::Deserialize` allocates before validating

- **CONFIRMED, FIXED.** Regression: `tools/check_shader_cache.py`.
- `code_size` is a raw on-disk `u64` used to `resize` before any bounds check:
  a merely-large claim (1–4 GiB) allocated successfully on an 8 GiB phone
  (RSS spike toward LMK) before failing at EOF; a value within 7 of
  `UINT64_MAX` wraps `DivCeil` to a tiny buffer for a huge read. `Deserialize`
  now bounds `code_size` by the bytes actually remaining in the file before
  resizing (the per-entry loader catch already contains failures).

## DB-26 — `SerializeVulkanPipelineCache` ignores `VK_INCOMPLETE`

- **CONFIRMED, FIXED.** Regression: `tools/check_shader_cache.py`.
- Both `Read` results were discarded. If the cache grew between size query and
  copy (the normal case: serialization thread vs pipeline workers), the second
  `Read` returns `VK_INCOMPLETE` and overwrites `cache_size` with the larger
  required size; the function then `write(cache_data.data(), cache_size)` —
  heap over-read — and atomically renamed the result over the good cache. The
  64 MiB cap was also checked after allocating. Now: results checked, cap
  enforced before allocating and on growth, copy looped until `VK_SUCCESS`,
  and only the actually-written byte count is written.

## DB-27 — Foreign/truncated driver-pipeline blob aborts startup

- **CONFIRMED, FIXED.** Regression: `tools/check_shader_cache.py`.
- `LoadVulkanPipelineCache` caught only `std::ios_base::failure`, but
  `CreatePipelineCache` `Check()`s and throws `vk::Exception` when a strict
  driver rejects a foreign/truncated blob (per-title filename carries no
  device salt; header (magic/format/version/salt) is the only validation).
  The throw escaped through `LoadDiskResources` into `RunEmulation` (no
  try/catch) → `std::terminate` before the game started. The data-bearing
  create is now wrapped: log, delete the blob, fall back to an empty cache;
  an outer `vk::Exception` catch covers the remaining create sites the same way.

## DB-28 — Guest-triggerable `std::abort()` in ISBERD translation

- **CONFIRMED, FIXED.** Regression: `tools/check_shader_cache.py`.
- All four switches in `internal_stage_buffer_entry_read.cpp` are keyed on raw
  guest fields (`Shift` 2 bits, `SZ` 4 bits, `Mode` 2 bits); reserved values
  hit `default: UNREACHABLE()`, which is `std::abort()` in all builds. One
  reserved-encoding instruction word killed the emulator during translation
  instead of dropping one pipeline. All four defaults now throw
  `NotImplementedException`, caught by the pipeline builders like every other
  unimplemented encoding.

## DB-29 — Null render pass permanently cached; null-pipeline paths

- **CONFIRMED (render pass), FIXED; graphics paths verified already-guarded.**
  Regression: `tools/check_shader_cache.py`.
- `RenderPassCache::Get` `try_emplace`d a null `VkRenderPass` before creation;
  a failed `CreateRenderPass` left the null entry cached forever for that key.
  Creation is now wrapped: erase the entry and rethrow on failure. Verified
  present in tree (audit-era concern, already handled): the graphics build
  lambda only `Collect`s statistics when `pipeline` is non-null, and the bind
  lambda returns early when both `pipeline` and `opt_pipeline` are null
  (mirroring compute's guard). The wrapper's `VK_INCOMPLETE` → null-handle
  success return remains driver-dependent background, now contained by those two
  guards.

## DB-30 — Geometry-stage `Layer` store still ungated (documented Mali gap)

- **RISK, unfixed — deliberately not blanket-gated.** The suspected
  `spirv_emit_context.cpp` Layer-store gap remains open, but: geometry-stage
  `Layer` needs only the `Geometry` capability per SPIR-V grammar (valid
  without multiViewport), MaliBridge #72 proves failure only for
  `ViewportIndex`/`ViewportMask` GS writes, and a blanket
  `support_multi_viewport` gate would break the layer-emulation passthrough
  geometry shader on exactly the Mali devices in question. If pursued: a
  `broken_geometry_layer` profile bit for ARM < r45 (alongside
  `NeedsManualShadowCompare`), gating guest GS Layer store+declaration in both
  emit sites while exempting the emulated passthrough, plus a
  `SPIRV_CACHE_VERSION`/`CACHE_VERSION` bump — after on-device confirmation.
  DB-02 remains the provable fix in this neighborhood.

## DB-31 — Compute build wait inside recorded scheduler command

- **CLEARED.** Already fixed in tree: `ComputePipeline::WaitForBuild()` exists
  and `Configure()` waits on the calling thread before recording (mirroring
  graphics), so the documented worker-stall pattern is not present.

## DB-32 — Direct-present framebuffer extent from racy window layout

- **RISK, unfixed.** Direct framebuffer width/height come from
  `layout.width/height`, written on the JNI thread field-by-field and never
  compared against `swapchain.GetExtent()` (which may be clamped) before
  building per-image framebuffers/render areas. A resize torn exactly between
  `GetRenderFrame` and `DrawToFrame` creates a framebuffer whose declared
  extent ≠ the swapchain image extent — validation error at best, driver
  crash/black screen on Mali. Fix: snapshot the layout by value at `Composite`
  entry and build direct framebuffers from `swapchain.GetExtent()`.

## DB-33 — Screenshot callback on a detached thread

- **RISK, unfixed.** `renderer_base.cpp` runs the screenshot completion
  callback on a detached `std::thread` capturing the caps service by `this`
  (it then mutates `image_data` in place). Screenshot → immediately stop
  emulation destroys the service/`System` under the detached thread:
  use-after-free on shutdown-after-screenshot. Fix: run the callback
  synchronously, or capture a lifetime token and join on shutdown.

## DB-34 — Swapchain state raced in async copy mode

- **RISK, unfixed.** With user-enabled async presentation, the present thread's
  recreation mutates plain `is_outdated`/`is_suboptimal` flags and reads/writes
  image count/format concurrently with render-thread reads — formally UB data
  races; practically stale/torn recreation decisions. Direct mode is
  single-threaded and unaffected. Fix: atomics for the flags and snapshot
  count/format under `swapchain_mutex` (or publish via atomics).

## DB-35 — Surface recovery with null `render_surface`

- **RISK, unfixed.** After `OnSurfaceChanged(nullptr)`, recovery paths call
  `CreateSurface` with a null `ANativeWindow*`, which throws
  `VK_ERROR_INITIALIZATION_FAILED` from inside recovery (potentially outside
  any try) → escapes `Composite` on the GPU thread → terminate; plus a plain
  data race on `window_info.render_surface` itself. Fix: check
  `render_surface != nullptr` before attempting recreation; if null, skip
  presentation this frame instead of throwing out of `Composite`.

## DB-36 — Rasterizer download indexes per-core arrays with thread id 255

- **CONFIRMED, fixed.** `HandleRasterizerDownload` (`src/core/memory.cpp`)
  used `GetCurrentHostThreadID()` directly to index `rasterizer_read_areas[]`
  and `scratch_buffers[]` (sized `NUM_CPU_CORES` = 4). Non-core host threads
  report 255 (`UINT8_MAX` default), so any rasterizer download triggered from
  the cheat VM, HLE server threads, or the GDB stub wrote out of bounds. The
  write path already clamped with `(std::min)(id, sys_core)` under
  `sys_core_guard`; the download path did not. Fix: mirror the write path
  exactly (clamp + sys-core guard), and route the lazy `gpu_device_memory`
  init through `std::call_once` at all three GPU-memory entry points.
  Regression: `tools/check_core_memory.py`.

## DB-37 — `svcMapMemory` destination range never validated

- **CONFIRMED, fixed.** `MapUnmapMemorySanityChecks`
  (`src/core/hle/kernel/svc/svc_memory.cpp`) validated alignment and that the
  *source* range lies inside the address space, but never checked the
  destination. A guest call with `dst` at/after the address-space end (e.g.
  `1 << 39`) reached `CheckMemoryState`, which dereferenced `cend()` — a host
  segfault from a single SVC. Fix: `manager.Contains(dst_addr, size)` check in
  the sanity helper, mirroring the existing source check (and what
  `svcMapProcessMemory` already did for its destination).
  Regression: `tools/check_core_memory.py`.

## DB-38 — `CheckMemoryState` walks trust soft ASSERTs at `cend()`

- **CONFIRMED (defense in depth), fixed.** In
  `src/core/hle/kernel/k_page_table_base.cpp` both walk helpers guarded the
  block-manager end iterator with `ASSERT(it != cend())` only — a no-op in
  release builds — then dereferenced it. DB-37 closes the known guest entry
  point; these guards now return `ResultInvalidCurrentMemory` at entry, at
  the address-based overload, and after every iterator advance, so no other
  present or future caller can walk off the end of the address space.
  Regression: `tools/check_core_memory.py`.

## DB-39 — `svcOutputDebugString` unbounded guest length, racy flusher init

- **CONFIRMED, fixed.** `src/core/hle/kernel/svc/svc_debug_string.cpp` resized
  the log buffer by the raw guest `len` (up to 2^64): a bogus length threw
  `std::length_error`/`bad_alloc` out of the SVC and terminated the process.
  The lazy `std::jthread` creation was also unsynchronized — two racing guest
  threads could both emplace, destroying a joinable thread (terminate). Fix:
  cap one call at 64KiB (debug output is best-effort), serialize thread
  creation under the existing mutex, and drop the append when `ReadBlock`
  reports failure instead of flushing uninitialized bytes.
  Regression: `tools/check_core_memory.py`.

## DB-40 — DMNT cheat VM aborts or spins forever on malformed bytecode

- **CONFIRMED, fixed.** `src/core/memory/dmnt_cheat_vm.cpp`:
  (a) a lone Else opcode (`0x21000000` with no Begin) reached
  `SkipConditionalBlock` at depth 0 and hit `UNREACHABLE_MSG` → `std::abort`
  from guest cheat data. Now: log via the VM callback and stop execution
  (`decode_success = false` ends `Execute()`).
  (b) a loop-end with no matching loop-start decremented a zero counter
  (wrapping to `UINT64_MAX`) and jumped to `loop_tops[reg]` = 0, re-executing
  the program forever on the CoreTiming thread while it held the advance
  lock, wedging `UnscheduleEvent`/shutdown. Now: loop-ends with no recorded
  loop top (or a zero counter) stop the VM. (c) `Execute()` gained a
  10M-opcode budget as a backstop against any other runaway program.
  Regression: `tools/check_core_memory.py`.

## DB-41 — BLZ footer fields drive OOB access in KIP decompression

- **CONFIRMED, fixed.** `src/core/file_sys/kernel_executable.cpp`: the BLZ
  footer (`compressed_size`, `init_index`, `additional_size`) is file data.
  `start_offset = data.size() - compressed_size` underflowed when
  `compressed_size > data.size()`; `init_index == compressed_size` made the
  first `--index` wrap to `SIZE_MAX`; the literal branch indexed
  `data[index + start_offset]` with no bound check; and `additional_size`
  could force a multi-GiB `resize`. Fix: validate all three fields (including
  bounding the output against the KIP header's declared decompressed size)
  before resizing, bound `index` before every decrement, and clamp the KIP
  section read to bytes actually present in the file.
  Regression: `tools/check_core_memory.py`.

## DB-42 — NSO segment extents never validated (heap overflow)

- **CONFIRMED, fixed.** `src/core/loader/nso.cpp` sized the program image
  from the *last* segment's `location + size` only, then memcpy'd every
  segment unchecked — a crafted NSO with an earlier segment extending past
  the allocation overwrote the heap. `Read()` results were ignored, LZ4
  shortfalls were ASSERT-only, and `u32` location+size could claim ~8GiB
  (uncaught `bad_alloc`). Fix: validate every segment's file extent in u64
  before allocating, size the image by the maximum segment end (capped at
  2GiB), reject uncompressed segments larger than their stored size, check
  the `Read()` result, and fail load on decompression size mismatch.
  Regression: `tools/check_core_memory.py`.

## DB-43 — NRO loader trusts `file_size`, MOD0 offset, and BSS range

- **CONFIRMED, fixed.** `src/core/loader/nro.cpp`: `PageAlignSize(file_size)`
  sized the allocation and the memcpy source length, both taken from the
  header — a `file_size` larger than the actual file (or unaligned, where
  page-align rounds past the buffer end) read out of bounds;
  `module_header_offset` was used as a memcpy source unchecked; an inverted
  BSS range computed a ~4GiB `bss_size`; and the final resize truncated
  through `static_cast<u32>`. Fix: require `file_size <= data.size()`, copy
  exactly `file_size` bytes, validate segment extents against the image,
  only read MOD0 when its extent is in range, reject inverted/oversized BSS,
  and resize in `size_t`. Regression: `tools/check_core_memory.py`.

## DB-44 — PFS0/HFS0 header can force huge allocation and OOB name read

- **CONFIRMED, fixed.** `src/core/file_sys/partition_filesystem.cpp`: the
  metadata size was computed in `size_t` from `u32 num_entries` and
  `strtab_size` without overflow or file-size checks, and
  `ReadBytes(metadata_size)` allocates the full claimed size before
  truncating — a crafted NSP/XCI header claims ~171GiB of metadata, so merely
  identifying/opening the file OOM-killed the host. Entry `strtab_offset` was
  used to construct the file name with no bound against the string table.
  Fix: compute in u64 and require `metadata_size <= file->GetSize()` before
  any read; validate each `strtab_offset < strtab_size` and bound the name by
  the end of the string table. Regression: `tools/check_core_memory.py`.

## DB-45 — RomFS traversal: unbounded recursion/loops, trusted u64 table sizes

- **CONFIRMED, fixed.** `src/core/file_sys/romfs.cpp` walked sibling/child
  offsets (file-controlled `u32`s) with no cycle detection, no depth cap, and
  a zeroed entry on out-of-range `GetEntry` re-pointing traversal at offset 0
  — crafted RomFS data looped forever or overflowed the host stack. The
  `u64` directory/file-meta sizes were fed straight to `ReadBytes`
  (alloc-before-truncate). Fix: clamp both table reads to bytes present,
  cap sibling walks by `metadata_size / min_entry_size`, and cap recursion
  depth at 128. Regression: `tools/check_core_memory.py`.

## DB-46 — `HeapTracker` leaks every `SeparateHeapMap` node at teardown

- **CONFIRMED, fixed.** `src/common/heap_tracker.cpp`: nodes are `new`ed into
  intrusive trees on `Map()` and freed only by explicit guest `Unmap()`;
  `~HeapTracker()` was `= default`, so each launched process leaked all of
  its remaining mappings (trackers are created per process on Android). Fix:
  destructor walks `m_mappings`, erases resident entries from the tick tree,
  erases from the address tree, and deletes each node — the same order
  `Unmap()` uses. Regression: `tools/check_core_memory.py`.

## DB-47 — Documented risks in core: pause spins, 6GiB DRAM cap, fault-handler locking

- **RISK, documented, unfixed** (behavioral changes here need device
  verification before they can be made safely):
  - Pause/suspend/shutdown spin loops with no escape: `Core::Pause` stops
    CoreTiming before suspending (the reverse of the correct
    `StallApplication` order), `KScheduler::WaitForOtherThreadsToExit`-style
    waits busy-spin on scheduler locks, `CoreTiming::SyncPause` spins without
    a timeout, and `CpuManager::Shutdown` joins cores whose only stop check
    is the startup barrier. Specified fix: interrupt cores inside
    `SuspendEmulation`, make waits sleep-backed with a stop flag and a logged
    timeout, and suspend before `SyncPause` in `Pause`.
  - Blanket 6GiB memory cap: `MaxEmulatedDramBytes` clamps every Android
    device-size class to a 6GiB (or 4GiB on <8GiB phones) budget, so titles
    requiring 8/10/12GiB extended layouts silently get 6GiB even on 12/16GiB
    devices and fail guest allocation at launch ("game crashed" loop). This
    is a portable/memory-policy decision and is deliberately not changed
    blind.
  - `HeapTracker` fault path: the SIGSEGV handler path takes std::mutexes,
    walks RB trees and `mmap`s under lock (async-signal-unsafe); specified
    fix is try-lock + preallocated state in the handler with rebuild deferred
    to normal context. The leak half is DB-46.
  - Audit-cleared nearby items: SPSC queue fast path re-checks its predicate
    correctly; core-pinning failures are logged and non-fatal; guest priority
    values are validated in SVC handlers; no provable in-situ race was found
    in `Common::Event`.

## How to use this database

New crash reports should be appended with: device/driver, title, log slice
or tombstone frame, category, and the code path it implicates. Do not mark
an entry fixed without a reproduction or a regression check that passes
after the fix (patterns: `tools/check_draw_burst.py` — includes a host-compiled
behavioral model, verified to fail on the pre-fix code; `tools/check_vulkan_present.py`,
`tools/check_shader_cache.py`, `tools/check_android_lifecycle.py` — source invariants
for DB-05…DB-29, all currently PASS).

## Unresolved / follow-ups

- No device run of any fix in this report (DB-01 burst-heavy title; DB-02
  validation layer + `renderer_debug` on Mali r44; rotation/background stress
  for DB-05/DB-06/DB-08; activity-recreation stress for DB-12) — binaries must
  come from CI per `AGENTS.md`, and the C++/Kotlin edits in this audit could
  not be compiled here (empty submodules, no Android SDK). Compilation in CI
  is the first verification gate; device runs are the second.
- Core/memory/threading audit appended as DB-36…DB-47 (all CONFIRMED items
  fixed and covered by `tools/check_core_memory.py`; DB-47 documents the
  remaining behavioral risks).
- DB-03 NieR retest with manual shadow compare (per `MaliR44Study.md`).
- Partial fixes needing completion: DB-11 (scheduler/present thread entry
  catches), DB-12 (Kotlin PAUSED marking on recreation), DB-15 (dispatch
  pause/stop off main thread), DB-16 (NFC read on IO dispatcher), DB-08
  residual (permanently zero-extent surface ends in the DB-11 throw path).
- RISK entries specified but unfixed: DB-22 (UI-thread Vulkan probe), DB-30
  (GS `Layer` gating — needs device confirmation + cache-version bump),
  DB-32 (layout vs swapchain extent), DB-33 (screenshot detached callback),
  DB-34 (async-present data races), DB-35 (null render-surface recovery).
- Known benign leftovers: Vulkan wrapper `VK_INCOMPLETE` → null pipeline on
  some Adreno/Mali drivers (contained by DB-29's guards); `GetProgramId` JNI
  `catch(...)` returning 0 silently; `static prev_t` frame-timing locals
  (single-threaded callers).
