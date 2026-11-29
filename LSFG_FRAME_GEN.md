# LSFG Frame Generation

Sakura uses Lossless Scaling Frame Generation (LSFG) on the Vulkan presentation
path, ported from the Eden emulator's implementation, which in turn is derived
from the GPL-3.0 `lsfg-vk` project.

## How it works

- `src/video_core/frame_gen/lossless_dll.cpp` reads a **user-supplied**
  `Lossless.dll` (from your own Lossless Scaling installation), extracts its
  embedded SPIR-V shader resources and translates them. No proprietary shader
  data is shipped with the emulator.
- The extracted shaders run as a Vulkan compute pipeline
  (`src/video_core/renderer_vulkan/present/lsfg_*.cpp`): optical-flow mipmaps,
  alpha/beta/gamma/delta passes and a final generate pass that writes
  interpolated frames into presentation targets.
- `frame_gen.cpp` + `frame_gen_pacer.cpp` decide when frames are generated and
  how many, based on pacing, device capability and the configured multiplier.
  `vk_present_manager.cpp` sizes the frame pool to cover the generated frames.

## Enabling it

1. Copy `Lossless.dll` from your own copy of Lossless Scaling to
   `<suyu data folder>/lossless/Lossless.dll` on the device.
2. Enable **LSFG frame generation** in settings (advanced renderer settings).
3. Pick a multiplier (2x–4x). Optionally set a target frame rate, the optical
   flow scale (auto by default) and the queued-composite count.

If the DLL is missing, unreadable or its shaders cannot be translated, frame
generation silently stays off (the game runs unmodified). Device requirements:
Vulkan memory model, 16-bit floats, null descriptors, and a presented format
that supports storage-image + sampled-image use.

A `frame_gen_dump_flow` debug setting dumps flow/intermediate images to
`lossless/debug/` for diagnosis.
