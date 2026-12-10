# Sakura — Complete Architectural Audit

Date: 2026-12-10
Scope: whole tree at `src/` (Android app, `core`, `video_core`, `shader_recompiler`,
`common`, `audio_core`, `hid_core`, `input_common`, `network`, `web_service`,
`frontend_common`, vendored `src/dynarmic`, `externals/`, CI) plus top-level design docs.
Method: static inspection only (four parallel domain audits + spot re-verification of
load-bearing claims). No code was changed in producing this report except this file.
No build was run and no device measurement exists for any claim below.

> Companion document: `ARCHITECTURE_REPORT.md` (2026-11-19) is a narrower shader/Mali
> review. It is not superseded by this file; its optimizer-correctness findings are
> incorporated in §9.

## 0. Audit limitations (read first)

1. **This checkout has no `.git/`** (`git status` → “not a git repository”). Sakura-vs-upstream
   attribution is therefore inferred from in-tree markers (2026 suyu/Eden/suyu-mtk SPDX
   headers, `renderer_*`/`mali_*` setting names, design docs), not from a diff. Commit-level
   regression archaeology is impossible here; §9 uses the dated passes recorded in
   `PERFORMANCE_REPORT.md`, `ARCHITECTURE_REPORT.md`, and the feature docs.
2. Most `externals/*` submodules are empty in this checkout (expected per `AGENTS.md`;
   CI inits them). Pinned-commit safety of those dependencies could not be audited.
3. `audio_core`, `hid_core`, `input_common`, `network`, `web_service` received structural
   coverage only, not a line-level audit. A follow-up pass is recommended (§11).
4. “Confirmed” = evidenced in code as written. “Suspected” = needs a runtime interleaving
   or a device to prove/disprove. No FPS/RSS/thermal number is claimed anywhere in this
   report; where the tree itself made no measurement, that is stated.

## 1. Executive verdict

Sakura is **upstream yuzu/suyu architecture with a large, mostly well-gated Mali/Android
optimization layer on top** — and the layer is now the riskiest part of the tree, not the
inherited core. The inherited emulator (kernel slab objects, Dynarmic/NCE, Vulkan renderer,
shader recompiler) is coherent but carries classic yuzu-era lifetime debt: process-lifetime
singletons, raw-pointer borrows out of slab heaps, phase-separated locking justified by call
order rather than types, and no enforced shutdown contract.

The Sakura-specific risks concentrate in four places:

1. **Release integrity is currently broken by drift**: CI and the release workflow invoke
   Gradle tasks for product flavors that no longer exist (§7 P0-1).
2. **Second-launch / shutdown lifetime**: several independent paths can leave threads,
   slab objects, page tables, or the `System` itself in a state the next `Load` reuses
   unsafely (§5, §7 P0-2…P0-6). This is the most likely source of “worked yesterday,
   crashes on relaunch” reports.
3. **Unmeasured, correctness-sensitive features whose defaults no longer match their own
   safety docs** (flush governor, draw burst; §8.2, §9). The original rationale — “off ⇒
   legacy path bit-for-bit” — is void when the feature ships on.
4. **Three competing sources of truth for settings** (native INI, Android SharedPreferences,
   process env / pseudo-keys; §6.3), which already produced stale-cache code, INI-only
   unreachable settings, and plaintext-credential storage.

Nothing below requires a sweeping refactor to fix. Every P0/P1 item has a small,
local fix (join, clear, assert, reorder a member, flip a default, hold a `shared_ptr`)
listed beside it. Dead-code removal (§7 P2) should be done as separate, mechanical PRs,
one directory at a time, after the P0/P1 fixes land.

## 2. Overall structure

| Path | Contents | Approx. size |
|---|---|---|
| `src/android/` | Kotlin UI (279 `.kt`), resources (380 `.xml`), JNI glue (`app/src/main/jni/`, 10 `.cpp`) | 707 files |
| `src/core/` | Kernel, CPU interfaces, memory, HLE services, filesystem, loader | 1,231 files |
| `src/video_core/` | Vulkan/OpenGL/Metal renderers, engines, texture/buffer caches, frame-gen | 480 files |
| `src/shader_recompiler/` | Maxwell → IR → SPIR-V/GLSL/GLASM/MSL | 273 files |
| `src/dynarmic/` | Vendored Dynarmic fork actually built (`src/CMakeLists.txt:12`) | 464 files |
| `src/audio_core/`, `src/hid_core/`, `src/input_common/`, `src/network/`, `src/web_service/` | ADSP/audio, HID, input, RoomNet, web auth | 218 / 137 / 59 / 14 / 11 files |
| `src/common/` | Threads/fibers/queues, page table, host memory, settings registry (1,458 lines), logging | 200 files |
| `externals/` | 27 git submodules + vendored sources (astc-encoder, FidelityFX-FSR, …) | mostly empty here |

Build shape (`src/android/app/build.gradle.kts`, `CMakeLists.txt`, `src/CMakeLists.txt`):

- Android-only, `arm64-v8a` only, `-DENABLE_OPENGL=0`, `-DENABLE_QT=0`, `-DYUZU_CMD=OFF`,
  `-DBUILD_TESTING=OFF`/`-DYUZU_TESTS=OFF`. There is no maintained desktop target in practice,
  though large amounts of desktop/Windows/macOS code remain in-tree (§7 P2).
- Three product flavors actually defined: `mainline`, `optimized` (`-DSAKURA_OPTIMIZED=ON`,
  `armv8.2` preset, `-fno-stack-protector`, `-ffp-contract=fast`, mimalloc `MI_OVERRIDE`),
  `legacy` (`-DYUZU_LEGACY=ON`). See P0-1 for the flavors CI still references.
- Two C++ libraries-of-record problem: dependencies are declared **four ways at once** —
  `.gitmodules` (27 submodules), `cpmfile.json` (~35 hash-pinned CPM packages),
  `vcpkg.json` (still lists `sdl2`/`openssl`), `conanfile.txt` (boost 1.84/fmt 10.2 vs CPM
  boost 1.90/fmt 12.1). Which manifest wins depends on the build path (§8.4).
- `src/core/CMakeLists.txt` is a single hand-maintained ~1,314-line source list for one
  monolithic `core` static lib; `src/CMakeLists.txt:8` does a global `include_directories(.)`,
  so module isolation is by includer discipline only — this is load-bearing for the duplicate
  `SPSCQueue` problem in §5.4.

## 3. Cross-cutting architecture

### 3.1 Frontend ↔ native boundary

```
Kotlin UI (activities/fragments, ViewModels, Settings UI)
  │  NativeLibrary.kt (object, ~80 externals, loadLibrary("yuzu-android"))
  │  NativeConfig / NativeFreedrenoConfig / NativeInput / GpuDriverHelper (all objects)
  ▼
JNI: jni/native.cpp (EmulationSession singleton, s_instance)
     jni/native_config.cpp, android_config.cpp, native_input.cpp,
     native_freedreno.cpp, game_metadata.cpp, native_log.cpp, recomp_loader.cpp,
     emu_window/*, common/android/id_cache.cpp (JNI_OnLoad caches global refs/methodIDs)
  ▼
Core::System (src/core/core.{h,cpp}, pimpl) ── owns ── Kernel, CpuManager, Memory,
  │                                                  GPU/VideoCore, AudioCore, HID,
  │                                                  Services, FileSystemController
  ├─ CPU threads: CpuManager jthreads → fibers → NCE | Dynarmic64/32 | ArmRecomp
  ├─ GPU thread (SPSC queue) → Vulkan Scheduler → VulkanWorker thread → WSI present
  └─ Service threads: ServerManager loops + detached host-core service threads
```

Ownership at the boundary is **process-lifetime on both sides**: Kotlin `object` singletons;
C++ file-scope globals (`s_instance`, `global_config`, `play_time_manager`,
`multiplayer`, recomp `g_handles`, Freedreno `g_config`). Nothing is torn down short of
process death, and `EmulationSession::m_system` (`jni/native.h:81`) is a member reused
across games — `InitializeSystem` only resets pieces (`jni/native.cpp:359-377`). That single
design decision is the root cause of most P0 items in §7: every “reset for next game” path
must be perfect, and several are not.

Reverse callbacks (native → Kotlin) go through cached global refs/methodIDs
(`src/common/android/id_cache.{cpp,h}`; `JNI_OnUnload` at `id_cache.cpp:614-642`), and
fiber threads must pivot to a fresh OS thread to get a `JNIEnv*` (`RunJNIOnFiber` spawns
`std::async` per call). If `GetEnv` returns anything but `JNI_OK`/`JNI_EDETACHED`,
`env` stays null and callers deref it blindly (`id_cache.cpp:107-124`).

### 3.2 Initialization order

Android side (`YuzuApplication.kt:64-88` → `utils/DirectoryInitialization.kt:24-34`):
`setAppDirectory` (first touch loads the `.so` and runs `JNI_OnLoad`) →
`NativeConfig.initializeGlobalConfig` → `NativeLibrary.initializeSystem(false)`
(`System::Initialize` + logging + input subsystem) → Freedreno early-init →
`playTimeManagerInit` → `initializeGpuDriver` → `NativeInput.reloadInputDevices`.
All synchronously on the main thread (startup-jank risk, unmeasured). A stale comment claims
Freedreno init runs “BEFORE loading native library” (`YuzuApplication.kt:74-76`); it does not.

Core side (`src/core/core.cpp:117-143, 264-400`):
`device_memory.emplace()` (DRAM arena) → `CoreTiming::Initialize` (spawns timer jthread if
multicore) → default VFS/content-provider → `kernel.Initialize()` (hardware timer → slab
counts → memory layout → memory manager → shutdown threads → physical cores → **preemption
event scheduled here** → resource managers → hack shared memory) →
`cpu_manager.Initialize()` (spawns per-core jthreads that park on `gpu_barrier`) →
`CreateApplicationProcess` → `SetupForApplicationProcess` (Host1x → GPU/renderer → audio →
service manager → `Services` ctor spawns ~7 host-core detached threads + ~46 guest-core
service processes) → applet/process start. Only after `Load` succeeds does the frontend call
`GPU().Start()` + `CpuManager::OnGpuReady()` (`jni/native.cpp:439-440`), releasing the barrier.

### 3.3 Shutdown order (and why it is P0)

`System::Impl::ShutdownMainProcess` (`src/core/core.cpp:402-445`): set shutting-down →
`GPU().NotifyShutdown()` → `stop_event.request_stop()` → unpause timer →
`kernel.SuspendEmulation(true)` (busy-wait) → `kernel.CloseServices()` →
`kernel.ShutdownCores()` → reset services/service-manager/cheat/timing →
**reset app_loader, audio, GPU, Host1x, perf_stats** → **`cpu_manager.Shutdown()` (join)** →
reset debugger → `kernel.Shutdown()`.

Three structural problems: (a) CPU threads are joined *after* the GPU/audio/Host1x objects
guest fibers may still dereference (§7 P0-5); (b) `~System() = default` (`core.cpp:541`) means
a frontend that skips `ShutdownMainProcess` destroys `Impl` members in reverse declaration
order — locks/atomics (`core.cpp:518-529`) die before the CPU jthreads and kernel below them
(`core.cpp:470-529`) join; (c) `SuspendEmulation` (`kernel.cpp:1234-1236`) and
`CoreTiming::SyncPause` (`core_timing.cpp:119-120`) are unbounded spins with no timeout and
no yield guarantee if the timer thread has exited.

## 4. Subsystem notes

### 4.1 CPU: three backends, one interface

Selection in `KProcess::InitializeInterfaces` (`src/core/hle/kernel/k_process.cpp:1306-1354`):
ArmRecomp (application-only, if a recomp lookup exists) → ArmNCE (`#ifdef HAS_NCE`, arm64
Android/Linux, `CMakeLists.txt:242-244`) → ArmDynarmic64/32. All four core interfaces are
always created even in single-core mode. Dynarmic64 (`arm_dynarmic_64.cpp:207-370`) captures
the raw page-table `entries.data()` pointer and fastmem arena at JIT creation; nothing in the
types prevents a later `PageTable::Resize` from freeing that memory (today Resize only happens
during init, `k_page_table_base.cpp:194,438`). Memory-read callbacks ignore the
`CheckMemoryAccess` result while writes respect it (`arm_dynarmic_64.cpp:25-103`) — inconsistent
abort semantics. `AddTicks` divides by core count into plain (non-atomic) `CoreTiming` fields
mutated from up to four threads (`core_timing.h:154-155`) — a formal data race.

### 4.2 Kernel / memory / filesystem

There is no `VMManager` class; the role is split across `KMemoryManager`,
`KPageTableBase`/`KProcessPageTable`, `Common::PageTable`, `Common::HostMemory`/
`Core::DeviceMemory`, and per-process `Core::Memory::Memory` (pimpl, `memory.h:520-523`).
KProcess owns its `Memory` and page table by value (`k_process.h:84,94`) — which is why
`KProcess::Switch` is an empty no-op (`k_process.cpp:1176`) and its only call site is
commented out (`k_scheduler.cpp:371-374`). Sound today, a trap for any future code assuming
global page-table switching.

`Common::PageTable` packs pointer+type into one `atomic<uintptr_t>` but `PageEntryData::block/addr`
are plain `u64`s written non-atomically in `MapPages` (`memory.cpp:652-664`) and read by other
cores while guest fastmem reads bypass the kernel locks entirely (`page_table.h:136-141`).
`VirtualBuffer<T>` move-assign leaks the destination allocation (`virtual_buffer.h:45-52`).

Filesystem: `FileSystemController::Reset()` clears only the per-process registrations
(`filesystem.cpp:768-771`); factories, gamecard, and raw pointers registered into
`ContentProviderUnion` (`filesystem.cpp:725-736`, `core.cpp:829-832`) persist across sessions
bound to the first VFS. `Service::Services` is an empty class (`services.h:16-21`) whose ctor
spawns everything; `services.reset()` in shutdown stops nothing — teardown actually happens
via `kernel.CloseServices()`. `ServerManager` uses raw `new Port/Session` in intrusive lists
with a manual-delete destructor (`server_manager.cpp:97-130`).

### 4.3 Graphics / shader recompiler

Renderer selection (`video_core.cpp:26-53`): OpenGL (falls through to Vulkan if not compiled),
Vulkan, Malikan, Null. No Metal case. Object graph construction order in
`RendererVulkan` (`renderer_vulkan.cpp:121-177`, members `renderer_vulkan.h:117-142`):
Device → VMA → StateTracker → Scheduler → FrameGen → Swapchain → PresentManager →
3× BlitScreen → RasterizerVulkan → optional TurboMode (desktop-only, `#ifndef __ANDROID__`).

GPU emulation runs on a dedicated thread fed by a bounded SPSC queue
(`gpu_thread.h:94-135`); the render thread records type-erased lambdas into 256 KiB chunks
executed by `VulkanWorker` (`vk_scheduler.{h,cpp}`). Shader compilation is caller-parallel:
the recompiler spawns no threads and `ObjectPool` is explicitly not thread-safe
(`object_pool.h:88-99`), so each pipeline job must own its `ShaderPools` — an invariant held
by convention at `vk_pipeline_cache.h:95-105`, not by type.

Pipeline cache: per-title guest SPIR-V cache (`vulkan.bin`, `CACHE_VERSION=23`), per-title
driver cache, plus Sakura’s device-wide salted global driver cache merged at boot
(`vk_pipeline_cache.cpp:82-94,1040-1092`; 64 MiB cap at `:94`). Warmup (`LoadDiskResources`)
queues all cached pipelines, dedups by key-set, catches per-entry exceptions, waits, logs
`[ShaderWarmup] …` (`:1026-1317`). Cache files are hardened better than upstream practice:
magic + ≤64 MiB + FNV-1a checksum before anything reaches the driver (`:207-233`), SPIR-V
magic/version/id-bound validated (`:150-185`) — with one exception: `LoadPipelines` does
`envs.front()` without checking `num_envs` (`shader_environment.cpp:742-751`), UB on a
corrupt cache instead of a caught parse failure.

In-game, async pipeline builds **drop the draw** until ready (tiny draws ≤6 vertices block)
(`vk_pipeline_cache.cpp:1416-1432`). Sakura’s Maxwell-bypass fast path skips key derivation
on a dirty-flag epoch (`:920-1001`); the tree itself records that when this mis-skips,
“every game renders nothing” (`vulkan_device.cpp:478-481`). Cache maps are protected by a
mutex only during warmup; the render thread’s `try_emplace` takes no lock — correctness rests
entirely on `WaitForRequests` having completed (§7 P1).

Present: zero-copy direct-to-swapchain for Mali+Malikan (`vk_present_manager.cpp:147-157`),
gated additionally on `!frame_gen` — a clause absent from `ZERO_COPY_OVERDRIVE.md`’s gate
list. AFBC rest-layout tracking and opt-in AFRC live in `vk_texture_cache.{h,cpp}`
(`:129-196` storage-bit fix, `:277-341` AFRC shape/rate gates; note the 6bpc preference at
`:226-248` is unreachable because the toggle is passed as “aggressive”). “Malikan mode” is not
the Malikan backend: `IsMali()` includes PanVK (`vulkan_device.h:1067-1070`) and
`native_gpu_mode` also sets Malikan mode (`vulkan_device.cpp:462-487`), so zero-copy/AFBC/
Mailbox behavior follows the *mode*, while `RendererMalikan` itself is a 43-line log-only
shell (`renderer_malikan.cpp:11-39`).

### 4.4 Threading inventory (consolidated)

| Thread | Where | Notes |
|---|---|---|
| NativeEmulation (JNI `run()`, blocking) | `EmulationFragment.kt:2890` → `native.cpp:1536` | Holds `m_mutex` across entire ROM load |
| 1–4 guest CPU jthreads + fibers | `cpu_manager.cpp:28-35,174-211` | Park on `gpu_barrier` until `OnGpuReady` |
| CoreTiming timer | `core_timing.cpp` | Multicore only; manual lock juggling in `Advance` (`:252-277`) |
| GPU thread (render) | `gpu_thread.cpp:31` | Owns rasterizer + pipeline fast paths |
| VulkanWorker | `vk_scheduler.cpp:115` | Executes recorded lambdas; descriptor bank confined here by design |
| Master semaphore wait/debug | `vk_master_semaphore.{h,cpp}` | Polls fences → `gpu_tick` |
| Pipeline builders (≤4 boot) + serialization (1) | `vk_pipeline_cache.h:227-228` | Sizing from sysfs cpu_capacity; dtor-vs-checkpoint race (§7 P1) |
| Present thread | `vk_present_manager.cpp:514-544` | Copy path only, only with `async_presentation` |
| TextureDecoder (1), ImageTranscode (static pool) | `texture_cache_base.h:548`, `textures/workers.cpp:11-13` | Transcode pool is process-lifetime, never drained |
| ~7 host-core service threads (detached) | `services.cpp:89-99` | `.detach()`; capture `&system`/`&kernel` by reference |
| ServerManager loops | `server_manager.cpp` | Raw-pointer-after-unlock race (§7 P0) |
| Screenshot thread (detached per capture) | `renderer_base.cpp:45` | Unbounded detached thread per shot |
| LSFG/ASR/Delete threads | `present/asr.cpp:445`, frame-gen | ASR path dead-by-default (§7 P2) |

Formal data races confirmed by inspection (not merely “missing lock”): `CoreTiming::cpu_ticks/downcount`
(plain, multi-thread mutated), `PhysicalCore::m_is_interrupted` (plain bool, mixed locked/unlocked
access, `physical_core.h:74`), `PageTable::block/addr` (plain, fastmem readers), `System::Impl`
bitfields `is_multicore/exit_locked/…` (`core.cpp:525-529`), `m_rom_metadata_cache`
(`game_metadata.cpp:24`, no mutex at all), `PerfStats` mutation vs concurrent peek
(`native.cpp:301-304,1130-1134`), and public unlocked mutable channel vectors
(`core.h:424-425` vs locked push/pop at `core.cpp:948-969`).

### 4.5 Two incompatible `Common::SPSCQueue`s

`common/threadsafe_queue.h:21` defines unbounded `SPSCQueue<T,bool>`; `common/bounded_threadsafe_queue.h:22`
defines bounded ring `SPSCQueue<T,Capacity>` — same namespace, same names. Including both in
one TU is a redefinition error; which API a file gets depends only on its include (enabled by
the global `include_directories(.)`). Both are live (bounded: logging; unbounded: GPU thread,
ADSP mailbox). The unbounded `PopWait` without stop-token blocks forever on an empty queue;
the bounded `TryEmplace` is `noexcept` while `construct_at` may throw → `std::terminate`.
The Sakura fast-path notify gating in the bounded queue
(`PERFORMANCE_REPORT.md` 2026-11-25) is sound only under strict SPSC; the `MPSCQueue` wrapper
(`bounded_threadsafe_queue.h:184-197`) inherits it under a write mutex only.

## 5. Memory ownership summary

| Owner | Holds | Discipline |
|---|---|---|
| `Core::System` | everything via `unique_ptr<Impl>` | unique; non-movable |
| `System::Impl` | kernel, cpu_manager, timing, VFS (`shared_ptr`), services (optionals), `service_manager` (`shared_ptr`), content provider/loader (`unique_ptr`) | mixed; getters deref optionals unchecked (§7 P1) |
| `KernelCore` | slab container, `server_managers`, raw `KProcess*` list, raw shared-mem ptrs | manual refcount (`KAutoObject` CAS Open/Close) + slab; no RAII for guest objects — `KProcess::Finalize` resets by hand (`k_process.cpp:178-183`) |
| `KProcess` | 4× `unique_ptr<ArmInterface>` (always, even single-core), `Memory` + page table by value, raw `KResourceLimit*` etc. | unique + raw borrow |
| `CpuManager` | `shared_ptr<Fiber>` host contexts + jthreads; `optional<Barrier>` | shared_ptr/jthread |
| `PhysicalCore` | raw `ArmInterface*`, `KThread*` | cleared only on clean guest exit |
| `Memory::Impl` | raw `PageTable*`, `HostMemory*/HeapTracker*`, `MaxwellDeviceMemoryManager*`, span of GPU dirty managers | all borrow; null-deref paths §7 P1 |
| Vulkan renderer | Device→…→Rasterizer member order; deferred destruction by 8-tick ring (`delayed_destruction_ring.h:16-27`) | tick-count, not fence-count (§7 P1) |
| JNI layer | `s_instance` singleton, file-scope config/playtime/multiplayer globals | process-lifetime; never torn down |

## 6. Sakura-specific modifications inventory

### 6.1 Feature layer (all in-tree, all gated — verify defaults before trusting docs)

| Feature | Key files | Default in code | Measured? |
|---|---|---|---|
| Zero-copy direct present | `vk_present_manager.cpp:147-157`, `present/window_adapt_pass.cpp:41-83` | Mali+Malikan only; also requires `!frame_gen` (undocumented) | No (arithmetic only, `ZERO_COPY_OVERDRIVE.md`) |
| Global salted driver pipeline cache + warmup modes | `vk_pipeline_cache.cpp:94,1040-1317` | On; 64 MiB cap | Log-line hook only |
| Flush governor | `texture_cache.h:676`, `image_base.h:46,125` | **ON** (`settings.h:634`) — docs say off | No (`FLUSH_GOVERNOR.md`) |
| Draw Burst | `vk_rasterizer.cpp:412`, `vk_scheduler.h:45-56` | **ON** (`settings.h:622`, re-set in `settings.cpp:279`) — docs say off/profile-only | No (`MALI_DRAW_BURST.md`) |
| Maxwell bypass / transition cache / draw-state cache | `vk_pipeline_cache.cpp:920-1001` | Gated; mis-skip history in-tree (`vulkan_device.cpp:478`) | No |
| AFBC rest layouts / AFRC / BCn→ASTC / store elision / relaxed precision / Mali fast-math | `vk_texture_cache.cpp`, `settings.h:561,646`, `emit_spirv.cpp:397-408` | Mostly off except store-elision & feedback-loop-layout (on) | No; perf report says so repeatedly |
| 6 GiB memory budget clamp | `common/memory_budget.{h,cpp}`, `k_system_control.cpp`, `vulkan_device.cpp` | On (Android) | Arithmetic only |
| CPU pinning (cores 0-2 + GPU thread) | `cpu_manager.cpp`, `common/thread.cpp` | Setting-gated | No |
| LSFG frame generation | `frame_gen/lossless_dll.cpp`, `present/lsfg_*.cpp`, `frame_gen_pacer.cpp` (~3,000 lines, Eden/lsfg-vk port) | Off; 5 of 7 keys INI-only (§6.3) | No |
| Wallpaper online gallery + AES-GCM/Keystore store | `utils/background/SecureBackgroundStore.kt`, `OnlineBackgroundCatalog.kt`, `WallpaperHttp.kt` | On (feature) | n/a — design sound (§10) |
| Custom fonts | `utils/FontManager.kt` | On | n/a; unbounded copy §8.3 |
| Discord Rich Presence (Kotlin gateway) | `network/DiscordPresence.kt` (599L), `DiscordOAuth.kt` (PKCE) | Off by default | n/a; token storage §8.3 |
| Thread pinning / SPSC fast path / lock-free GPU tick | `bounded_threadsafe_queue.h`, `gpu.cpp`, `core_timing.cpp` | On | No |

### 6.2 Build-flavor layer

`optimized` concentrates risk deliberately: `-DSAKURA_OPTIMIZED` enables
`-ffunction-sections` + `--gc-sections --icf=safe --lto-O3` (`src/CMakeLists.txt:35-46`),
armv8.2-a+dotprod+fp16+lse (SIGILL on pre-ARMv8.2 hardware, documented), `-fno-stack-protector`,
`-ffp-contract=fast`, mimalloc replacing scudo process-wide (`externals/CMakeLists.txt:489-501`,
`MI_OVERRIDE`). `--icf=safe` over a hierarchy full of empty stub overrides is exactly the
pattern identical-code folding can silently merge; mimalloc makes allocator bugs
flavor-specific and hard to reproduce on `mainline`. None of this is wrong per se — it is
unmeasured and unreproducible across flavors, which is a development-stability problem (§11).

### 6.3 Settings: three sources of truth

1. **Native INI** (authoritative for emulator keys): Kotlin enums → `NativeConfig.kt`
   (`@Synchronized` externals) → `native_config.cpp` + `android_config.cpp`, merging two C++
   registries (`common/settings.h` 113 `Setting<>` + `jni/android_settings.h`) into
   `config.ini` / per-game `custom/<game>.ini` (`SettingsFile.kt:17-23`). No exact duplicate
   keys exist (script-verified); 124 C++ keys have no Kotlin enum (desktop/debug mostly, but
   also the five `frame_gen_*` keys and dead Discord keys below).
2. **Android SharedPreferences** (UI state): 27 default-prefs call sites + named files
   (`sakura_fonts`, `secure_library_background` — shared by two unrelated owners —
   `wallpaper_contributions`, `driver_test_mode`, `playtime_stats`, …). `ThemeController.kt:38,125-163`
   additionally caches a JSON copy of four INI theme keys in prefs as a “fallback” — a second
   copy that can go stale, acknowledged in its own comment (`:23-36`).
3. **Process env / pseudo-keys**: per-game Freedreno env via `setenv` (`native_freedreno.cpp:52-58`,
   reloaded only when `isAdrenoGpu()`), plus settings-UI entries that are not INI keys at all
   (`app_font`, `panvk_driver`, composite `fastmem_combined`/`dead_performance_combined` in
   `SettingsItem.kt`).

Consequences already visible: wallpaper needed a special atomic save path
(`WallpaperSettings.kt`, `android_config.cpp:40-64` — tmp+fsync+rename, rollback on failure)
because the normal full save is non-atomic; `NativeConfig` getters/setters are protected only
by Kotlin `@Synchronized` while core threads read `Settings::values` with no lock (race
acknowledged at `native_config.cpp:24-26`); three `save*Config` entry points deref
`global_config` without the null check a fourth one has (`native_config.cpp:92,97,125` vs `:102`).

### 6.4 Dead-but-running migration code

`DirectoryInitialization.migrateSettings()` (`DirectoryInitialization.kt:51-200`) still runs
every start: ~150 lines migrating legacy prefs keys (constants in `Settings.kt:43-113`,
literally commented “Deprecated…”) into INI. Inert after first run (keys deleted on read,
`PreferenceUtil.kt:14-36`) but permanently in the startup path and a standing source of
“my setting reverted” confusion.

## 7. Prioritized issues

Priority = (likelihood × blast radius) on the Android target. Fixes are deliberately the
smallest correct change; none requires the sweeping refactors this audit was told to avoid.

### P0 — release-breaking or credible crash/UAF on normal use

**P0-1. CI/release invoke product flavors that do not exist.**
`.github/workflows/android-ci.yml:16` offers `assembleChromeOSRelease`/`assembleGenshinSpoofRelease`;
`.github/workflows/release.yml:36` runs both unconditionally; `README.md:130` documents them as
part of the four-flavor build. `build.gradle.kts` defines only `mainline` (238), `optimized`
(250), `legacy` (287) — verified by grep. The release workflow therefore fails at the Gradle
step, and its `release` job (`if: always()`, `needs: [build-android]`) publishes whatever
partial artifacts exist. *Fix:* delete the two phantom tasks from both workflows and README (or
re-add the flavors if they are actually wanted — they appear nowhere else in the tree), and add
a trivial CI lint that every workflow Gradle task matches a defined flavor.

**P0-2. Stale thread-local dummy `KThread` survives across sessions.**
`KernelCore::Impl::tls_data` is `static thread_local` shared by all instances
(`kernel.cpp:80`); `GetHostDummyThread` caches `thread/raw_thread` and never clears them
(`kernel.cpp:374-385`); `KernelCore::Shutdown` never touches `tls_data`. The slab heap that
owned that `KThread` is freed on the next `kernel.Initialize` (`kernel.cpp:848`), so a reused
host thread (frontend/UI threads register via `RegisterHostThread`, `kernel.cpp:396-398`) can
yield a dangling dummy on the second launch. `tls_data.lock` is write-only dead state, and
`SetHostThreadId` asserts on recycled threads (`kernel.cpp:360`). *Fix:* clear
`tls_data.thread/raw_thread/current_thread` in `KernelCore::Shutdown` (and defensively at the
start of `Initialize`); delete the dead `lock` field.

**P0-3. Null-loader `Load` path leaks an initialized kernel + parked CPU threads.**
When `Loader::GetLoader` returns null, `CreateProcessImpl` returns nullptr without setting
`out_load_result` (`process_creation.cpp:44-53`); `Impl::Load` initialized that to `Success`
(`core.cpp:315`), so the failure branch is skipped and the `!app_loader` branch returns
`ErrorGetLoader` **without** `ShutdownMainProcess` (`core.cpp:321-324`). Kernel/CpuManager were
already initialized (`core.cpp:307`); CPU jthreads sit on `gpu_barrier` forever (only released
after successful Load, `native.cpp:440`). *Fix:* initialize `load_result` to a failure value
and call `ShutdownMainProcess()` on the `!app_loader` return, mirroring the other failure path.

**P0-4. `EmulationState.stop()` does not join; a second emulation thread can enter the same session.**
`stop()` sets `STOPPED` and calls native stop without joining (`EmulationFragment.kt:2755-2765`);
a subsequent `surfaceChanged → runWithValidSurface` can spawn a second `NativeEmulation`
thread into the same `s_instance`/`m_system`/`m_window` while the first is still in
`ShutdownEmulation`. ROM-swap mitigates its own path (`:2428-2471`) with a hand-rolled state
machine and a retry-forever 5 s timeout runnable (`EmulationActivity.kt:121-128`); `changeProgram`
instead `join()`s while holding the `@Synchronized` state lock from a main-thread collector
(`:2820-2828`, called at `:1290`) — ANR-shaped. `onDestroy` paths never stop/join at all
(`EmulationActivity.kt:304-315`, `EmulationFragment.kt:1821-1839`); intentional for config-change
reattach, unbounded otherwise. *Fix:* make `stop()` join (with the surface callbacks not holding
the state lock across the join), assert single-entry in `RunEmulation`, and bound the ROM-swap
retry loop. This is the Android-side twin of P0-5 and should be fixed together.

**P0-5. Shutdown joins CPU threads after destroying GPU/audio/Host1x; `~System` member order is unsafe.**
Order in `ShutdownMainProcess` (`core.cpp:425-432`) resets `audio_core`/`gpu_core`/`host1x_core`
before `cpu_manager.Shutdown()` joins the jthreads. Correctness depends wholly on
`ShutdownCores` having parked every guest fiber; guest paths deref `GPU()`, `Host1x()`, and a
cached raw `gpu_device_memory` (`memory.cpp:792,813,854`) with no guard, and nothing times out.
Separately, `~System() = default` (`core.cpp:541`) destroys `Impl` in reverse declaration order:
mutexes/atomics (`core.cpp:518-529`) die before the jthread-owning `cpu_manager` (`:476`) and
`kernel` (`:471`) join. *Fix:* join CPU threads before resetting GPU/audio/Host1x (or assert
`SuspendEmulation` left zero current threads); give `System` an explicit destructor that runs
`ShutdownMainProcess()` if still powered on.

**P0-6. `RunServer` uses a raw pointer after dropping the lock that owns it.**
`KernelCore::RunServer` (`kernel.cpp:984-997`) extracts raw `manager`, releases `server_lock`,
then calls `manager->LoopProcess()`. Concurrent `CloseServices` (`kernel.cpp:207-211`) destroys
the `ServerManager` on the shutdown thread; if shutdown lands between unlock and call, `manager`
dangles. Detached host-service threads (`services.cpp:98` `.detach()`) compound this — their
lambdas call `thread->Close(kernel)` (`kernel.cpp:1054`) on slab objects after services close.
*Fix:* hold a `shared_ptr<ServerManager>` (or a scoped open ref) across `LoopProcess`, replacing
the `unique_ptr` in `server_managers`.

**P0-7. `ANativeWindow` leak-by-design + unlocked window pointer.**
`surfaceChanged` acquires a new ref per call and deliberately never releases the replaced one,
with a comment acknowledging the leak (`native.cpp:831-837`); `surfaceDestroyed` releases only
the latest (`:840-845`). `m_native_window`/`m_window` are plain fields (`native.h:78`) derefed
without a lock in `SurfaceChanged` (`native.cpp:320`). Driver-info JNI also leaks per call:
`ANativeWindow_fromSurface` without release at `native.cpp:951-952,987-988`. Rotations/recreates
leak permanently; release on the UI thread races the render thread’s raw `render_surface`
pointer (`emu_window.cpp:47`, suspected UAF). *Fix:* release the replaced ref under the same
mutex that guards `m_window`, minuted as a deliberate behavior change with a rotation test.

### P1 — correctness / race / regression risk (fix before next feature work)

| # | Issue | Exact location | Smallest fix |
|---|---|---|---|
| P1-1 | `MapMemoryRegion/UnmapRegion/ProtectRegion` ignore their `page_table` arg, deref possibly-null `current_page_table`; same unchecked deref in `IsValidVirtualAddress`, `GetPointerImpl` | `memory.cpp:78-102,681,935-936` (only `GetPageTableView:918` null-checks) | Use the passed table (or assert non-null + document precondition); align all five call sites |
| P1-2 | `ReinitializeIfNecessary` → `device_memory.emplace()` frees the DRAM arena while old page tables/`host_buffer` still bake in its base; slab freed later in `kernel.Initialize` | `core.cpp:118,145-163,268-271`; `memory.cpp:50-58` | Reorder: free slab/processes before replacing `DeviceMemory`, or snapshot-and-assert no live `KProcess` |
| P1-3 | Plain-field page-table `block/addr` raced by fastmem readers | `page_table.h:136-141`, `memory.cpp:652-664` | Make `PageEntryData` fields atomic like `PageInfo`, or publish with release-store ordering |
| P1-4 | `PhysicalCore::m_is_interrupted` plain bool, locked/unlocked mixed access; `static bool announced` raced | `physical_core.h:74`, `physical_core.cpp:33-37,238-263` | `std::atomic<bool>`; thread_local or atomic for `announced` |
| P1-5 | `CoreTiming::cpu_ticks/downcount` plain, mutated from ≤4 CPU threads | `core_timing.h:154-155`, `arm_dynarmic_64.cpp:153-169` | Atomic counters (relaxed is fine) or confine updates to the timer thread |
| P1-6 | `CoreTiming::Advance` manual `unlock()/lock()` on a `scoped_lock` around callbacks; throwing callback = UB; looping-event heap ref read after unlock | `core_timing.cpp:252-296` | RAII unlock guard with exception safety; re-lookup event by id after callback |
| P1-7 | Preemption event scheduled before resource managers exist; multicore timer can fire it mid-init | `kernel.cpp:257-268` vs `:270-337` | Move `InitializePreemption` after `InitializeResourceManagers`, or gate on an `initialized` flag |
| P1-8 | `SuspendEmulation` empty-body busy spin; `SyncPause` spins forever if timer thread exited | `kernel.cpp:1234-1236`, `core_timing.cpp:114-120` | Add yield + bounded wait with stop-token check (fail loud, not hang) |
| P1-9 | `Pause` vs `StallApplication` suspend-order asymmetry; `Unstall` takes no lock | `core.cpp:218-250` | Single lock ordering helper used by all three |
| P1-10 | Scheduler `PassSlotRef` member-order hazard: reserve containers declared after `current_pass_slot`, so destruction can free the reserve before a held slot’s reset calls `ReleasePassSlot`; `~Scheduler` doesn’t close an open pass | `vk_scheduler.h:538-587`, `vk_scheduler.cpp:118,828,850` | Declare slot storage before `current_pass_slot`; close open pass in `~Scheduler` |
| P1-11 | `PresentManager::Frame*` points into `frames` vector that `RecreateSwapchainDirect` clears/resizes; safe only because frame-gen (which re-enters while holding the pointer) is gated off in direct mode. Copy path can also diverge pool size vs swapchain size | `vk_present_manager.cpp:219-266,331,546-580`; `renderer_vulkan.cpp:281-288` | Hand out index/handle, not pointer; resize `frames` in `RecreateSwapchain` |
| P1-12 | Deferred destruction is tick-count based (8-tick ring) but direct present exempts itself from the image cap — safety rests on `TickFrame` cadence, not fences | `delayed_destruction_ring.h:20-27`, `vk_present_manager.cpp:582-598` | Cap direct-present images like the copy path, or gate destruction on fence completion |
| P1-13 | Pipeline-cache maps locked only during warmup; render-thread `try_emplace` unlocked; `state.statistics` shared unlocked; salt/profile snapshotted at ctor while other toggles read live (Maxwell bypass, async present) | `vk_pipeline_cache.cpp:1149-1250,1393-1413,719-784,923-924` | One mutex for both phases (or an assert `warmup_complete_`); document/centralize which toggles are live vs restart-required |
| P1-14 | `~PipelineCache` serializes on the destroying thread while the serialization thread may checkpoint concurrently; thread joined only in member destruction | `vk_pipeline_cache.cpp:895-908,1894-1935` | Stop+join serialization thread at top of `~PipelineCache` before serializing |
| P1-15 | Async texture-decode worker captures raw `this`/context ptrs; contexts destroyed before worker joins (member order); no draining dtor | `texture_cache.h:1610-1650`, `texture_cache_base.h:548-549` | Drain queue in dtor before members die; or worker declared last |
| P1-16 |-placement-new `TypedCommand` destruction relies on virtual dispatch through explicit base-dtor call | `vk_scheduler.cpp:93-106` | Verify dispatch + add a leak-check test with capturing lambdas (suspected, needs runtime proof) |
| P1-17 | `LoadPipelines`: `envs.front()` with no `num_envs` check — corrupt cache is UB, not a parse error | `shader_environment.cpp:742-751` | Bounds-check → treated as cache miss |
| P1-18 | `FileSystemController::Reset()` partial: factories + raw content-provider pointers survive across sessions bound to first VFS | `filesystem.cpp:768-771,725-736` | Reset factories/slots too, or document+assert VFS never changes between loads |
| P1-19 | Kernel shutdown partial: `cores[]`, `memory_manager`, resource managers not reset; leftover `PhysicalCore` raw ptrs; registered objects logged-not-closed (slab leak) | `kernel.cpp:131-205` | Reset the optionals in `Shutdown`; close-or-clear registered set |
| P1-20 | Recomp loader: early return skips `dlclose`/clear, previous game’s handles + `ChainedLookup` dispatcher stay installed; handles never closed on shutdown | `recomp_loader.cpp:185-194,225-226` | Always run the unload block; uninstall dispatcher on shutdown |
| P1-21 | Software-keyboard fiber thread waits with no timeout/predicate; Activity death ⇒ emulation thread hangs forever. Same shape in dead `onCoreError` (§7 P2). ROM-swap 5 s retry is unbounded | `SoftwareKeyboard.kt:68-74`, `software_keyboard.cpp:146-149`, `EmulationActivity.kt:121-128` | Wait with predicate + timeout; notify from `onDestroy` too |
| P1-22 | `m_rom_metadata_cache` global map, no mutex; `CacheRomMetadata` derefs loader unchecked | `game_metadata.cpp:24,32,62-152` | Mutex (or UI-thread confinement + assert) |
| P1-23 | `PerfStats` destructive `get` vs non-destructive `peek` share one counter set; mutation unlocked | `native.cpp:301-304,1079-1134` | Single reader policy + lock, or per-reader snapshots |
| P1-24 | `multiplayer` global derefed unchecked in all NetPlay JNI; init is unsynchronized check-then-act | `native.cpp:1912-2001` | Null-check + `call_once` init |
| P1-25 | Unchecked optional derefs in `System` getters (`GPU()`, `Renderer()`, `ApplicationProcess()`, …) — UB before Load completes / after shutdown | `core.cpp:662-704,738-768,805-920` | Assert in debug + null-guard at JNI boundary (full audit per getter) |
| P1-26 | `GetUserChannel/GetGeneralChannel` return unlocked mutable refs while push/pop lock correctly | `core.h:424-425`, `core.cpp:940-975` | Return copies/snapshots or lock-documented accessors |

### P2 — duplication & dead code (remove mechanically, one PR each)

1. **`renderer_metal/` (27 files) + MSL backend (25 files)** — zero CMake entries, no factory
   case (`video_core.cpp:26-53`); MSL’s only referencer is the dead Metal cache
   (`mtl_pipeline_cache.cpp:386`). ~52 files of uncompilable code. *Delete outright.*
2. **`renderer_opengl/` + GLASM backend** — compiled out on Android (`-DENABLE_OPENGL=0`,
   `build.gradle.kts:96`; gated `video_core/CMakeLists.txt:299-355`), duplicating the entire
   present/texture/buffer/query stack. GLASM’s sole consumer is that renderer
   (`gl_shader_cache.cpp:551-556`). *Delete, or move behind an explicit desktop-only target —
   do not keep compiling it into no shipped artifact’s source graph.*
3. **`externals/dynarmic` submodule** — empty; build uses vendored `src/dynarmic` (`src/CMakeLists.txt:12`);
   `PERFORMANCE_REPORT.md:701-702` already notes it unused. *Remove submodule.*
4. **Native Discord RPC** — `externals/discord-rpc` + CPM `eden-emulator/discord-rpc` +
   `FindDiscordRPC.cmake`, gated by `USE_DISCORD_PRESENCE` which is never declared in-tree
   (only set in a Windows CI template) and referenced by no `src/core` file; superseded by the
   Kotlin gateway. *Delete the option plumbing and dependency.*
5. **Dead `onCoreError` + `CoreErrorDialogFragment`** — no C++ caller exists (grep-verified).
   If ever wired it is broken twice: `wait()` without predicate/timeout (`NativeLibrary.kt:374`),
   and the Negative button’s `false` is overwritten to `true` on dismiss
   (`CoreErrorDialogFragment.kt:22-34`) — abort always reports continue. *Delete or fix-and-wire;
   do not leave armed.*
6. **Duplicate GPU-model queries** — `NativeLibrary.getGpuModel` mints a fresh `VkInstance` per
   call and ignores custom-driver library (`native.cpp:1363-1475`, acknowledged at `:1459`);
   `GpuDriverHelper.getGpuModel` (`:977-1006`) does it again differently. Up to 4 instance
   creations per info dialog. *One implementation, cached instance.*
7. **Duplicate playtime stores** — native `PlayTimeManager` (by programId) vs Kotlin
   `PlaytimeStore` JSON prefs (by path, `PlaytimeTracker.kt:69-93`), written from different
   sites, read by different screens. *Pick one store; migrate the other.*
8. **Duplicate per-game config APIs** — `NativeConfig.initializePerGameConfig` (INI) vs
   `NativeFreedrenoConfig.load/savePerGameConfig*` (process env), same names, unrelated stores.
9. **Duplicate start notification** — `OnEmulationStarted` fired from both `InitializeEmulation`
   (`native.cpp:449`) and first-frame `OnFrameDisplayed` (`emu_window.cpp:67-76`).
10. **Dead Arm ASR path** — `SAKURA_ASR` never defined; `present/asr.cpp` absent from CMake and
    includes headers not in-tree; hot-path `asr_st` atomics still polled (`vk_rasterizer.cpp:1548`).
    *Delete the experiment or finish it; do not keep polling dead atomics.*
11. **TurboMode on Android** — registered only `#ifndef __ANDROID__` (`renderer_vulkan.cpp:183-190`),
    body is an adrenotools stub. *Delete Android branch or document desktop-only.*
12. **Core dead files** — `arm_dynarmic.cpp` (whole file dead; `ScopedJitExecution` undeclared,
    uncalled; `Memory::InvalidateSeparateHeap` likewise callerless), 7 further `.cpp` files absent
    from `core/CMakeLists.txt` (`anti_piracy_manager.cpp`, `crypto/sha_util.cpp`,
    `fssystem_pooled_buffer.cpp`, `applet_alternative_functions.cpp`,
    `system_process_common_functions.cpp`, `nintendo_switch_library.cpp`,
    `tools/hactool_integration.cpp`), stale 236 KB `recompiler/arm64_to_c.h`, empty
    `PrepareReschedule` (`kernel.cpp:960`) and `KProcess::Switch`, dead fields
    (`dynarmic_ticks`, `svc_ticks`, `hid_shared_mem`, `ThreadLocalData.lock`), callerless
    `Memory::Reset()`, leaked-static `GetRoomNetwork()` compat stub (`core.cpp:997-1000`).
    *Delete per file with a grep-proof each; the monolithic CMake list currently hides omissions.*
13. **Common dead files** — `spin_lock.cpp` duplicate definitions (would duplicate-symbol if
    built), 940-line vendored `reader_writer_queue.h` with zero includers, `#if 0` block in
    `video_core/host1x/ffmpeg/ffmpeg.cpp:220`, commented-out config readers
    (`android_config.cpp:251-252,408-409`), vestigial `Memory::HAS_FLUSH_INVALIDATION`.
14. **Dead settings keys & migration code** — `discord_token`/`discord_activity_json`/
    `discord_presence_mode` (`settings.h:1375-1387`, incl. a comment describing a ToS-violating
    self-bot mode) have no Kotlin reader beyond the enum definitions; five `frame_gen_*` keys
    are INI-only unreachable from the UI their doc describes (`SettingsItem.kt:1113-1128`);
    the completed prefs→INI migration (§6.4) still runs every start. *Wire or delete each key;
    delete the migration with a one-release compat shim if needed.*
15. **Counted debris**: 809 `TODO` / 13 `FIXME` / 28 `HACK` (word-boundary, `src/**`); 178 TODOs in
    vendored dynarmic, 127 in dead Metal. 5 `#if 0` sites total. These counts are mostly upstream
    inheritance — listed so nobody “fixes TODOs” instead of P0/P1.

### P3 — documentation & process drift (cheap, do with P0-1)

- `renderer_flush_governor` / `renderer_draw_burst`: code defaults **on**
  (`settings.h:634,622`); `FLUSH_GOVERNOR.md:9-15` and `MALI_DRAW_BURST.md:51-53` say
  off/opt-in. Either flip defaults to match the safety argument or update docs **and** record a
  device measurement. Shipping both silently is the worst option (§9).
- `ZERO_COPY_OVERDRIVE.md` gate list omits `!frame_gen` (`vk_present_manager.cpp:156`).
- `PERFORMANCE_REPORT.md` 2026-11-07 entry still says global pipeline cache “capped at 128 MiB”;
  code and later entry say 64 MiB. Historical entries should be marked superseded, not rewritten.
- Unreachable branch after clamp: `if (desired==0)` at `vk_pipeline_cache.cpp:530-532`.
- `YuzuApplication.kt:74-76` comment about load order is false (§3.2).
- `README.md` four-flavor build instructions (P0-1); `AGENTS.md` cloud-build flavor list should
  be rechecked against `build.gradle.kts` whenever flavors change.

## 8. Dangerous dependencies & trust boundaries

### 8.1 Native code from third parties (by design — treat as the widest hole)

- **Custom GPU drivers**: `DriverResolver.kt:57-62,242,316` downloads driver packages from four
  GitHub repos via unauthenticated GitHub API, writes to external cache with **no
  hash/signature verification found**, extracts and loads via libadrenotools/linkernsbypass.
  *Fix:* pin expected SHA-256 per release (or at minimum TOFU-pin + show fingerprint in UI);
  never silently replace a previously-loaded driver.
- **AdrenoTools BCn patching**: rewrites a driver function pointer at runtime, log line reads
  “BCn patch failed! Driver code may now crash” (`vulkan_device.cpp:565-590`), Android-arm64 only.
  *Fix:* gate behind explicit setting (default off), keep the warning in UI not just logcat.
- **Externally supplied Vulkan loader**: `vulkan_library.cpp:19-21` loads whatever
  `GetDriverLibrary()` returns. Any driver-path bug is a native-code-exec bug. Already
  salt-anticipated in the pipeline cache — extend the same suspicion to driver *files*.

### 8.2 Untrusted-input parsers

- **LSFG `Lossless.dll`**: import validation is “≥1024 bytes + `MZ`” (`LosslessDllHelper.kt:37-72`);
  the PE/RCDATA parser itself is properly bounds-checked (`lossless_dll.cpp:72-91`) — good — but
  extracted SPIR-V is translated and executed by the GPU driver. A crafted DLL is a
  driver-corruption vector. Acceptable only as explicit user import; *record hash at import,
  warn on change.*
- **Custom fonts**: `FontManager.copyToCache()` (`:227-240`) streams with **no size cap** into
  cache for Android’s native font parser, unlike wallpaper’s 24 MiB bound. *Reuse the bounded-read
  helper.*
- **Shader/pipeline cache files**: mostly hardened (§4.3) except P1-17.

### 8.3 Credential & IPC exposure

- **Discord OAuth tokens in plaintext INI**: access+refresh tokens as JSON in
  `discord_oauth_json` (`DiscordOAuth.kt:95-122`) under `Category::Ui` ⇒ plain text in
  `config.ini` in external files — while wallpaper images get Keystore AES-GCM. `DiscordPresence.kt:34`
  (“never written anywhere else”) is true of that file and misleading overall.
  *Fix:* move tokens to a Keystore-backed store mirroring `SecureBackgroundStore`; delete the
  dead token keys (P2-14).
- **Exported activities**: `DiscordOAuthCallbackActivity` (`exported=true`, schemes incl. bare
  `sakura`, `AndroidManifest.xml:142-155`) — any app can invoke it; treat intent data as hostile.
  `WallpaperContributionsActivity` (`exported=true`, `:161-176`) accepts `ACTION_SEND image/*`
  plus an `APPLY` extra that replaces the library background unreviewed; bounds are 24 MiB × 32
  files ≈ 768 MiB of blobs. The trust note in `THEME_BACKGROUNDS.md:131-133` concedes this.
  *Fix:* confirm-dialog on first external contribution / on APPLY; cap total store size.

### 8.4 Supply-chain sprawl

Four dependency manifests disagree (§2): `.gitmodules` pins `suyu-emu/discord-rpc` while CPM
fetches `eden-emulator/discord-rpc`; vcpkg still lists SDL2/OpenSSL after the SDL3 migration;
conanfile versions lag CPM by majors. CI additionally rewrites a submodule header with `printf`
if it contains a `C:/Users` path (`.github/workflows/android-ci.yml:48-53`) — a sign the pinned
dynarmic tree is not pristine. CPM entries carry SHA-256 hashes (good); submodules do not verify
beyond git. *Fix:* one manifest per platform (CPM for native as today), delete vcpkg/conan
artifacts if unused, and fail CI if the header-patch path triggers. Also verify the
`secrets/` keystore path referenced in `ZERO_COPY_OVERDRIVE.md:218` can never enter a distributed
tree (absent in this checkout; `src/android/app/debug.keystore` is the standard Android debug
key — fine, but keep release signing env-only as `build.gradle.kts:152-168` does).

### 8.5 Sound areas (keep, do not “fix”)

Wallpaper AES-256-GCM-at-rest with Keystore-held key, 12-byte IV, atomic tmp+rename, bounded
https-only catalog fetching (`SecureBackgroundStore.kt`, `WallpaperHttp.kt`); LSFG PE parser
bounds checks; pipeline-cache file magic/size/checksum validation; `KernelCore::GetProcessList`
snapshot under lock (`kernel.cpp:894-900`); member-order-safe destruction in `PresentManager`/
`MasterSemaphore`; `PERFORMANCE_REPORT.md`’s consistent refusal to invent FPS numbers.

## 9. Regression-risk register (previous changes)

Evidence-based, from in-tree records — no git history was available (§0.1).

1. **Shader IR optimizer correctness** — `ARCHITECTURE_REPORT.md:29-32` records two
   optimizer bugs (equal-arm Select comparing wrong operands; GVN operand ordering) that caused
   a black screen and were fixed after the fact. The passes (algebraic/GVN/copy/CSE/DCE in
   `shader_recompiler/ir_opt/`) have **no test harness in-tree** (§11). Any future IR pass must
   land with a `renderer_debug` verification run + a golden-shader corpus, or not land.
2. **Flush governor & Draw Burst default flips** — both were designed and documented as
   opt-in safety-first experiments, then defaulted on in code (§8.1/§6.1) with no device
   measurement recorded. This voids their own “off ⇒ bit-for-bit legacy” argument and is the
   single most likely source of a silent visual-correctness regression across titles.
3. **Maxwell bypass** — fast path with a documented history of rendering nothing when it
   mis-skips; index/descriptor/vertex dirty flags explicitly unwatched (`vk_pipeline_cache.cpp:989-1000`),
   guarded only by a direct `Dirty::VertexInput` check (`:927-930`).
4. **Bounded SPSC fast-path notify gating** — correct only under strict SPSC; the MPSC wrapper
   inherits it. Re-audit before any new multi-producer use (§4.5).
5. **Memory-budget pass (2026-11-14)** — 6 GiB layout clamp, JIT cache 128→64 MiB, pipeline
   workers capped at 4, global cache 128→64 MiB, stream buffer 64→32 MiB: all arithmetic,
   none measured. Risk shapes are thrash/recompile storms and cache-eviction churn on exactly
   the 8 GiB devices it targets, not crashes. Measure with the hooks the report itself names.
6. **Store-elision (default on) / feedback-loop-layout (default on)** — correctness-sensitive
   render-target traffic changes shipped ahead of Mali measurement (`PERFORMANCE_REPORT.md` 2026-11-12).
7. **CPU timing fast paths** (NCE/Dynarmic `svcGetSystemTick` inlining, barrier-free counter
   reads, `CoreTiming` identity path — `PERFORMANCE_REPORT.md` 2026-10-24): condition snapshot
   taken at module-patch time; changing timing settings mid-game silently keeps the old path
   until restart. Documented in-tree, but a recurring “setting has no effect” bug report shape.
8. **`optimized`-flavor-only hazards** (§6.2): `-fno-stack-protector`, `--icf=safe`, mimalloc,
   `-ffp-contract=fast` — each individually defensible, collectively they make `optimized`
   crashes irreproducible on `mainline` and vice versa. Require crash repro on mainline before
   accepting optimized-only fixes.
9. **Block-linear segment copies** — the tree’s best-verified pass (783,860-case differential
   test, `PERFORMANCE_REPORT.md` 2026-10-27). Keep as the template for items 1–6 above.
10. **Zero-copy present** — removes the copy+barriers+present-thread hop on the Mali path;
    residual risks are P1-11/P1-12 (pointer-into-vector, tick-based destruction) and the
    undocumented `!frame_gen` coupling.

## 10. What blocks stable development (process, not code)

1. **No regression harness.** Android build sets `BUILD_TESTING=OFF`/`-DYUZU_TESTS=OFF`
   (`build.gradle.kts:109-111`); the entire test suite is two Kotlin unit tests
   (`PlaytimeLogicTest.kt`, `WallpaperLogicTest.kt`) plus disabled dynarmic tests. There is no
   shader-IR golden corpus, no kernel/memory unit test run in CI, no smoke-boot test. Every
   P1 in §7 therefore needs a new targeted test as part of its fix — budget for that.
2. **Builds are CI-only and slow** (40–90 min, `AGENTS.md` Step 5) with a submodule-header
   patch hack in the workflow (§8.4). Until a fast path exists (ccache, mainline-only shards),
   iteration pressure will keep producing unmeasured “mechanism” passes like §9.2/9.5.
3. **Settings sprawl** (§6.3): three stores, snapshot-vs-live toggles with no per-setting
   metadata (`vk_pipeline_cache.cpp:719-722` even logs `TEMP-DEBUG` about it), INI-only keys.
   Add `live|restart` + `ui|ini-only` metadata to the setting registry before adding keys.
4. **Monolithic `core` CMake list + global `include_directories`** (§2): silent omissions
   (12+ dead files), and the duplicate-`SPSCQueue` accident waiting for one include.
5. **Flavor divergence** (§6.2): three flavors × signing families (debug-key installs block
   release-key upgrades, recorded repeatedly in `PERFORMANCE_REPORT.md`). Document the matrix
   in README next to P0-1’s fix.
6. **`TEMPORARY DEBUG` scaffolding in production paths** — Mali shadow-compare/no-conditional-
   rendering/bypass workarounds (`vk_pipeline_cache.cpp:657-688,1559`,
   `vulkan_device.cpp:1107-1118,1208`, `pipeline_helper.h:236`). They are now mostly opt-in;
   either promote each to a named setting with a test or remove it.

## 11. Recommended sequence (no sweeping refactors)

1. **Week 0 (release integrity):** P0-1 flavor fix + CI lint; P3 doc-default reconciliation
   decision for flush-governor/draw-burst (flip defaults back *or* measure-and-document).
2. **Shutdown integrity cluster:** P0-2, P0-3, P0-5, P0-6 + P1-7/P1-8/P1-19 — all small,
   all in `core.cpp`/`kernel.cpp`, all testable by a boot→shutdown→boot loop test.
3. **Android lifecycle cluster:** P0-4, P0-7, P1-20/P1-21 — join discipline, window-ref
   release under lock, recomp unload. Test: rotation + rapid relaunch loop.
4. **Race cluster (atomics/asserts only):** P1-1…P1-6, P1-22…P1-26. No redesign; TSan on a
   desktop build would catch most of the remainder.
5. **Renderer lifetime cluster:** P1-10…P1-17. Member-order and index-not-pointer fixes;
   needs a present-path smoke test per change.
6. **Security cluster:** Discord token storage (§8.3), driver hash pinning (§8.1), font cap (§8.2),
   exported-activity confirmation (§8.3).
7. **Dead-code sweep (mechanical, separate PRs):** P2 in order 1→14. Each deletion PR should
   include the grep-proof that nothing references the removed code.
8. **Follow-up audits:** `audio_core` ADSP/mailbox threading, `hid_core`/`input_common`
   event paths, `network` RoomNet lifetime (cf. leaked static in P2-12), `web_service`
   auth (`cpp-jwt`/`cpp-httplib` versions), and a dynarmic-fork diff against upstream
   (the fork carries Sakura’s `fast_svc_get_system_tick`).

## Appendix A — Key entry points index

| Concern | File:symbol |
|---|---|
| App start | `YuzuApplication.kt:64-88`, `DirectoryInitialization.kt:24-34` |
| Session singleton | `jni/native.cpp:182 s_instance`, `native.h:81 m_system` |
| System init/load/shutdown | `core/core.cpp:117-143, 304-400, 402-445` |
| Kernel init/shutdown | `core/hle/kernel/kernel.cpp:90-119, 131-205` |
| CPU backend select | `k_process.cpp:1306-1354` |
| GPU thread → scheduler → worker | `gpu_thread.h:94`, `vk_scheduler.cpp:93-115` |
| Pipeline cache/warmup | `vk_pipeline_cache.cpp:1026-1317` |
| Present (zero-copy gate) | `vk_present_manager.cpp:147-157` |
| Settings registries | `common/settings.h`, `jni/android_settings.h`, `features/settings/model/*.kt` |
| Suspicious defaults | `common/settings.h:622,634` |

## Appendix B — Audit coverage & reproducibility

Static reads covered: `src/android` (Kotlin + JNI), `src/core/core.*`, `cpu_manager.*`,
`arm/dynarmic/*`, `hle/kernel/*`, `hle/service/{services,server_manager,filesystem}`,
`memory.*`, `src/common/{thread,fiber,spin_lock,*queue*,thread_worker,detached_tasks,page_table,host_memory,virtual_buffer}`,
`src/video_core/**` (renderer, present, frame_gen, texture/buffer caches),
`src/shader_recompiler/**` (frontend, ir_opt, spirv backend, profile), top-level docs
(`README.md`, `PERFORMANCE_REPORT.md`, `ZERO_COPY_OVERDRIVE.md`, `SHADER_WARMUP_AND_CACHE.md`,
`FLUSH_GOVERNOR.md`, `MALI_DRAW_BURST.md`, `LSFG_FRAME_GEN.md`, `THEME_BACKGROUNDS.md`,
`CUSTOM_FONTS.md`), `build.gradle.kts`, both GitHub workflows, `externals/CMakeLists.txt`,
`cpmfile.json`, `vcpkg.json`, `.gitmodules`. Quantitative claims (file counts, TODO counts,
key-duplicate check, flavor grep) were produced by script over this checkout and are
reproducible as-is. Suspected items are labeled as such in §7; everything else cites the
exact line it was read at.
