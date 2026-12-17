# OpenMali — a lightweight Switch-focused GPU API talking directly to EGL/GLES on Mali

**Status: milestone 0 (contract + command stream).** This page describes the design and the public
header contract in `src/video_core/openmali/`. The GLES backend, the GLSL ES shader path and
renderer integration are not implemented yet, nothing in Sakura includes OpenMali yet, and no FPS
or accuracy numbers have been measured. This tree could not be compiled or run while the headers
were written.

OpenMali is an internal renderer API for Sakura. It is **not** a Mali kernel/userspace driver, it
does not reimplement ARM's GPU stack, and it is not affiliated with ARM. OpenMali itself does
**not** use Vulkan. Its backend is a direct EGL + OpenGL ES 3.2 client of the vendor's Mali GLES
driver.

## What "direct fast connection" means here — and what it cannot mean

On Android, an app cannot issue commands to Mali silicon directly. The only way to reach the GPU
is through the vendor's userspace driver (`libEGL.so` / `libGLESv2.so`, or the Vulkan driver).
Anything below that is ARM's proprietary DDK, kernel driver and firmware, which apps cannot link
against or replace.

So OpenMali's "direct fast connection" is defined as the lowest-overhead legal path from Sakura to
the Mali GLES driver:

1. **No intermediate API runtime.** OpenMali does not sit on Vulkan, a Vulkan loader, validation
   layers, ANGLE, or a generic scene graph. Its packets are replayed straight into resolved
   `eglGetProcAddress` GLES entry points.
2. **One GPU thread, one EGL context.** Every GL call happens on the thread that owns the context;
   no cross-thread GL command queue, no marshalling through a second API, no per-draw lock.
3. **Flat binary command stream.** The render thread encodes POD packets into a contiguous buffer
   (no `std::function`, no heap allocation per command); the GPU thread replays them in one
   `switch` loop with minimal shadow state to suppress redundant `gl*` calls.
4. **Pre-baked pipelines.** GL programs, VAOs and fixed-function state come from immutable
   pipeline objects. The GPU thread applies only the state that actually differs from the last
   bound pipeline.
5. **Zero-copy / persistent memory where Android allows it.** `GL_EXT_buffer_storage` persistent
   coherent maps on UMA Mali, no staging copy for guest buffers when direct mapping is possible,
   `AHardwareBuffer`/`EGLImage` import for externally allocated images. Textures are not copied
   through a second CPU pass.
6. **Program binaries on disk.** Mali's GLSL compiler output is cached with
   `glGetProgramBinary` / `glProgramBinary` keyed by a deterministic hash of shader source + state,
   so later launches skip the source compiler.
7. **Background program builds.** Compiling/linking happens on a worker using a shared EGL
   context (and `KHR_parallel_shader_compile` when exposed) so the GPU thread never waits on a new
   pipeline; draws for a `Pending` pipeline are skipped until it is `Ready`.

That is the practical ceiling. The vendor driver and its shader compiler still exist between
OpenMali and the hardware; OpenMali removes *Sakura's* extra layers and the Vulkan API surface,
not ARM's driver.

## Why GLES was chosen over Vulkan for this pivot

| Vulkan pain for a Switch emulator on Mali | OpenMali GLES-first design |
|---|---|
| Pipeline caches, GPL libraries, descriptor set layouts, update templates, render passes | GL programs + VAOs + FBOs baked once per pipeline; descriptors flattened to texture/UBO/SSBO bindings by the pipeline |
| Vulkan loader/validation/extension plumbing | Direct resolved GLES 3.2 entry points on one EGL context |
| Explicit Vulkan is good for tiling, but its feature matrix is large | OpenMali keeps an explicit `BeginRenderPass` load/store model and maps it to FBO clears, `glClear`, `glInvalidateFramebuffer` and cached surface flips |
| SPIR-V already emitted by the current recompiler | Requires a new **GLSL ES 3.10/3.20 backend** in the shader recompiler; this is the biggest new piece and is listed as the main risk |

## Design goals

1. **No GPU-thread pipeline stalls.** GL program compile/link and binary reads run on workers
   whenever the driver allows; a pending pipeline causes its draw/dispatch to be skipped, never a
   blocking `glLinkProgram`.
2. **No per-draw state translation on the hot path.** Pipeline keys are compact and cached; the
   replay loop compares a small state snapshot and emits only the `gl*` calls that changed.
3. **Accuracy by construction.** Explicit formats, sRGB, swizzles, render area, clear values,
   color write masks, depth/stencil state and load/store intent. No silent precision changes; the
   existing opt-in precision settings stay opt-in.
4. **Built for tiled Mali.** Render passes remain first-class: `LoadOp::Clear` becomes a clear at
   pass start, `LoadOp::Discard` becomes an invalidate/don't-care, `StoreOp::Discard` maps to
   `glInvalidateFramebuffer` when valid, and the backend avoids format/layout conversions that
   force a full tile store.
5. **Cheap to record and replay.** 8-byte-aligned POD packets; no virtual dispatch per draw; no
   per-command heap allocations; one tight replay loop.
6. **Honest instrumentation.** `Telemetry` exposes packet, pass, barrier, descriptor, pipeline
   hit/miss/drop and replay timing counters so OpenMali can be compared against the legacy
   renderer with numbers, not claims.

## Hard consequences of dropping Vulkan

These are real; they are why milestone 1 is not a small patch:

- **Shaders must become GLSL ES.** The existing recompiler emits SPIR-V only. OpenMali's
  `ShaderDesc` takes GLSL ES 3.10/3.20 source. A new GLSL ES backend in the shader recompiler
  (uniform blocks, SSBOs in 3.10+, image load/store in 3.10+, explicit locations, precision
  qualifiers, integer ops) is required before any real Switch shader can run. There is no
  Android/Mali `GL_ARB_gl_spirv` path to reuse SPIR-V.
- **Geometry shaders are not in core GLES.** Switch games that use geometry shaders need a
  different strategy (stream expansion/CPU tessellation-style pass, or emulation where possible).
  Tessellation needs GLES 3.2 with `EXT_tessellation_shader` and even then coverage varies by Mali
  driver. This is an accuracy/coverage risk relative to the Vulkan backend.
- **No true Vulkan-style render passes/subpasses.** Load/store intent is approximated with FBO
  clears and `glInvalidateFramebuffer`; Mali's GLES driver may still perform tile stores where a
  Vulkan render pass would not. The API keeps the intent so a future backend can exploit it, but
  GLES itself limits the win.
- **GLES is still a state machine underneath.** OpenMali hides it behind packets and a small
  backend shadow-state cache, but redundant state suppression is the backend's job rather than a
  property of the API.
- **External images and UMA imports depend on extensions** (`AHardwareBuffer`, `EGLImage`,
  `EXT_buffer_storage`, compute in 3.1). The backend must feature-detect and fall back.
- **Accuracy is limited by what GLES exposes** (e.g. no descriptor indexing / bindless, no
  transform-feedback-independent raster control, fewer guaranteed sample/layout controls).
  Unsupported pipeline fields must fail loudly in validation, not silently render wrong.

## Architecture

```
  Maxwell/Pascal guest state (VideoCommon, ShaderCache, TextureCache, BufferCache)
            │
            ▼
  OpenMali state/front layer (future: openmali_state.*, openmali_shader_glsl.*)
    - guest state -> OpenMali pipeline keys, resources, packets
    - shader recompiler GLSL ES output
            │
            ▼
  OpenMali API: Context + CommandList  (openmali.h, openmali_cmd.h, openmali_types.h)
            │  flat packet stream
            ▼
  OpenMali GLES backend (future: openmali_egl.*, openmali_gles.*)
    - EGL context/surface, resource tables, GL program/VAO pipeline cache
    - FBO render-pass cache, binding plan, shadow state
    - packet replay loop -> direct gl* calls on the GPU thread
            │
            ▼
  Vendor libEGL / libGLESv2 (Mali)
```

## Command stream

`openmali_cmd.h` defines every packet and the `CommandList` encoder:

- 8-byte `PacketHeader { Opcode, flags, size }`; every payload is padded to 8 bytes.
- Payloads are trivially copyable structs. Variable-length data (descriptor tables, push
  constants, buffer updates, debug labels) follows its fixed header in the same packet.
- Replay walks `header = data + offset`, then `offset += header->size`.

Initial packet set:

- Render pass: `BeginRenderPass`, `EndRenderPass`
- Binding: `BindPipeline`, `BindVertexBuffer`, `BindIndexBuffer`, `SetDescriptors`,
  `PushConstants`
- Dynamic state: `SetViewport`, `SetScissor`, `SetDepthBias`, `SetBlendConstants`,
  `SetDepthBounds`, `SetStencilReference`, `SetPrimitiveTopology`
- Work: `Draw`, `DrawIndexed`, `DrawIndirect`, `Dispatch`, `DispatchIndirect`
- Synchronisation: `Barrier`
- Transfer: `CopyBufferToTexture`, `CopyTextureToBuffer`, `CopyTexture`, `BlitTexture`,
  `ClearTexture`, `UpdateBuffer`
- Debug: `DebugLabel`

State is not implicit across command buffers. The renderer emits only explicit packets; the
backend tracks just enough GL state (bound program, VAO, FBO, texture units, buffer ranges,
blend/depth/stencil state) to avoid redundant driver calls.

## Resources and memory

- `BufferDesc`: size, usage flags, optional persistent map and guest-memory aliasing. The GLES
  backend allocates `GL_EXT_buffer_storage` persistent coherent buffers when available and uploads
  directly into mapped memory on MediaTek UMA; otherwise it uses a reusable upload ring.
- `TextureDesc`: explicit type, format, dimensions, layers, levels, samples and usage. GLES
  formats are resolved once at device creation. `TexStorage` allocates immutable storage where
  supported; format/view compatibility is validated up front.
- `ImageViewDesc`: texture plus subresource range and optional format reinterpretation.
- `SamplerDesc`: immutable sampler objects cached by value; mapped to GL sampler objects.
- Handles are dense table indices (`Handle<Tag>`, invalid = 0); release is deferred until frame
  completion so the GPU thread never reads a destroyed object.

## Pipelines and descriptors

`GraphicsPipelineDesc` is the complete immutable state that affects GL program/VAO/state baking:
vertex input layout, stage shader handles, primitive/raster/depth/stencil/blend state, attachment
formats/samples and the `DynamicState` mask. `ComputePipelineDesc` holds the compute shader and
shared memory size.

- The backend canonicalises the descriptor to a compact key (two 64-bit hashes with a full compare
  on collision) and looks it up in the pipeline table.
- **Hit:** `PipelineHandle` is returned as `Ready`.
- **Miss:** a Pending entry is inserted, shader compile + program link + program-binary lookup are
  queued on a worker, and the call returns immediately.
- **Pending:** draws/dispatches using it are skipped (`QueryPipeline` never blocks); the backend
  also guards a bound Pending/Failed pipeline so a missed check cannot issue a partial draw.
- On miss, the GPU thread eventually builds the VAO and bakes the GL state snapshot; binary cache
  entries are stored under the app's shader cache directory with a format/version salt.

`SetDescriptors` carries a flat table of resolved buffer/view/sampler handles. Because GLES has
no descriptor sets, the backend bakes a **binding plan** per pipeline: each slot maps directly to
a texture unit, UBO binding or SSBO binding. Replay binds via `glBindTextures` (3.1),
`glBindBufferRange`, and `glUniform...`/`glProgramUniform...` only where the pipeline declares
them. Null handles bind default dummy textures/buffers so a missing binding cannot inherit the
previous draw's state.

## Render passes on GLES

`BeginRenderPass` carries attachments, load/store ops, clear values and render area. The backend:

- caches FBOs by attachment view set + layer/level/area;
- `LoadOp::Clear` → clear at pass start (with scissor only when partial);
- `LoadOp::Load` → bind previous contents;
- `LoadOp::Discard` → `glInvalidateFramebuffer` where available, or skip clear/load;
- `StoreOp::Discard` → `glInvalidateFramebuffer` after the pass only when the state layer proves
  nothing later reads/presents the attachment;
- resolves via `glBlitFramebuffer` only when the destination needs it;
- present via an EGL surface blit/swap on the same thread/context.

## Accuracy policy

- Explicit formats, color masks, depth/stencil state and clear values; sRGB handled by format.
- `LoadOp::Discard` / `StoreOp::Discard` require a proof that no later observer reads the target.
  Validation mode cross-checks resource usage.
- Dynamic state packets carry values verbatim; no hidden clamping or precision relaxation.
- Unsupported GLES features (geometry shaders, dual-source blend without extension, etc.) return
  `Result::Unsupported` or fail validation; they never silently drop state.
- `DeviceDesc::enable_validation` adds debug checks for missing bindings, pass imbalance, pending
  pipeline use, FBO completeness and invalid discard usage.

## Staged migration plan

| Milestone | Deliverable | Verification |
|---|---|---|
| **M0 (this change)** | `openmali_types.h`, `openmali_cmd.h`, `openmali.h`, this design doc | Header/API review; zero runtime effect |
| M1 | EGL context/surface + GLES backend skeleton; resource creation; packet replay for clear/blit/present | Build in CI; on-device smoke test with one clear + present |
| M2 | GLSL ES 3.10/3.20 shader backend for the recompiler (largest independent piece); program-binary cache | Golden shader translation tests against known SPIR-V semantics; on-device test shaders |
| M3 | Graphics pipeline cache, background compile/link, binding plan, FBO render-pass cache; route one draw test path behind `renderer_openmali` | Frame comparison with legacy renderer; `Telemetry` counters |
| M4 | Compute predicates/dispatches, copy/blit/upload paths, discard-load/store proof | Frame comparison, stutter instrumentation, program compile telemetry |
| M5 | Full Maxwell draw path through OpenMali; legacy path stays as fallback setting | Long-session stability, regression pass over Switch titles |
| M6 | Remove duplicated scaffolding after parity | GPL source/CI green |

M0 adds no build target and no renderer call-site changes, so it cannot affect the existing
emulator. Later milestones stay behind a default-off setting until measured; the existing Vulkan
renderer remains only as the reference/fallback while OpenMali is validated.

## Risks and open questions

- **GLSL ES shader backend is a prerequisite.** Without it no Switch shader can run through
  OpenMali. Its scope is comparable to a small compiler backend.
- **GLES feature gaps** (geometry shaders, tessellation availability, descriptor indexing, exact
  render-pass semantics) limit title coverage and accuracy compared with Vulkan; some guest
  features need emulation rather than direct mapping.
- **Pipeline state coverage.** `GraphicsPipelineDesc` must be validated field-by-field against
  `fixed_pipeline_state.h` and `vk_graphics_pipeline.cpp` before M3.
- **Thread lifetime.** EGL context ownership and shared-context program builds need an explicit
  handoff protocol; only the context-owning thread may issue GL calls for that context.
- **Driver variance.** Mali GLES exposes different extensions across Android/Mali versions;
  feature detection and fallbacks are mandatory.
- **No measurements yet.** FPS, compile-time and accuracy claims on this page are design intent,
  not results.
