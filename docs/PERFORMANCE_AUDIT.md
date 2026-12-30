# Performance and stability follow-up (candidate, not release evidence)

Baseline: Veyra 1.2.0, `bacafbc657122657bdc4311fd3f1509ab2c6c0d0`.

## Findings and changes

| Path | Observed cost | Change | Validation needed |
| --- | --- | --- | --- |
| Terrain material context | Fresh record per block; clearing the thread locals also causes a new origin array on the next block | Reuse a primitive-only context per chunk worker and reset every field | Chunk build allocation rate, terrain and water material fixtures |
| Block material ID cache misses | Scan all direct selectors, construct tag sets, scan selectors again | Immutable index by block identifier, separate ordered tag scan; missing predicate now returns false rather than throwing | Selector precedence, missing properties, material IDs across pack switches |
| Compute load/validation | Re-read color target settings for every compute file | Read once in each load/validation operation | Real shaderpack load and reload timing |
| Compute dispatch | Repeated regex matching, scans, sorting and temporary lists per frame | Index dispatch groups at pipeline creation; cache interleaved schedule per frame plan, and depth flags | Compute-only and mixed-pass fixtures and pack replacement |
| Geometry color input binding | Every binding walks all 15 possible sampler names, including absent entries | Resolve once per native graphics pipeline and store only actual descriptors, invalidated with geometry registration | Entity colortex feedback, MRT and pack replacement |
| Geometry MRT routing | Allocate per-attachment extent records, stream/list and immutable cache keys even on cache hits | Compare live extents directly and copy attachment keys only on a cache miss | Equal/mismatched dimensions, shadow MRT, resize and pack replacement |
| Shader preprocessing cache | Retains the original shader strings but budgets only the processed output; eviction checks usage before accounting for new entries | Enforce both entry and retained source/result character caps after each insertion; skip oversized inputs and evict multiple LRU entries when required | Cache eviction, replacement and macro-environment consistency tests |

No change to the shader quality, Vulkan synchronization barriers, or buffer lifetimes is intended. These are source-level reductions in unnecessary CPU work, not measured FPS gains. Compare the candidate and 1.2.0 with identical GPU/driver, world, settings and shaderpack; warm up first, then record at least three runs of frame-time median/p95/p99, chunk build rates, allocation rates and pack-load time. Do not treat Lavapipe timings as representative of hardware GPUs.

## Compatibility and release gates

The Modrinth VulkanMod version API was checked on 2026-12-30: no artifacts list MC 1.21.6, 1.21.7 or 1.21.8. Those versions need a VulkanMod port upstream before Veyra can honestly support them. The nine existing exact targets stay pinned. Legacy sky routing fixes are now proposed for the old position/position_tex_color pipelines, including sun/moon routing at draw time and the 1.21.3 horizon buffer binding. These must pass the skybasic and skytextured graphics fixtures before the existing limitations can be removed. Independent sampler aliases and subrange texture bindings remain open correctness work (see MULTIVERSION.md).

The proposed graphics CI matrix retains the existing full 1.21.11 fixtures and extends eleven representative fixtures to all eight older targets. An unexpected skip must fail. Before a stable release, require green build/shader validation and graphics evidence across the matrix, investigate validation failures, and collect representative hardware regression/performance results. No release version is bumped merely for landing this candidate.

Local validation: 7 Python utility tests passed; the Gradle wrapper bootstrap needed a proxy and the subsequent Gradle build could not resolve Fabric Loom 1.14.10 in the execution environment. Native Vulkan tests are not available locally. GitHub CI must verify the actual Java build and graphics paths.

The immutable geometry sampler plan resolves 15 indices once at registration and does not resolve them again per draw; actual descriptor binding, source image selection, copies, render-pass boundaries and layout transitions remain live. This is a deterministic work-count reduction, not a hardware frame-time benchmark.
