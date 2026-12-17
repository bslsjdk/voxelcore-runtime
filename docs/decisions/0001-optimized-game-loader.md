# Decision 0001: VoxelCore loads the optimized game, not Mods

- Status: Accepted
- Date: 2026-12-17

## Context

The previous prototype drifted into a generic Mod Loader: it contained a Java Agent, a Fabric Knot hook, a module API, ServiceLoader-based module discovery, module dependency ordering, and module JAR class loading. Those components solve a different problem from the intended project.

## Decision

VoxelCore is a Java-first toolchain and loader for a locally produced, optimized Minecraft Java Edition game artifact.

The loader's primary payload is the optimized Minecraft artifact. Build tools create or transform that artifact; the loader validates its distribution and starts it in a JVM.

The exact optimization/build method remains an open research decision. We will inspect Minecraft 26.3's source/development toolchain and launch metadata before choosing source rebuilding, remapped outputs, or build-time bytecode transformation.

## Consequences

- Remove the prior Mod Loader implementation rather than preserving it as the architectural foundation.
- Do not use -javaagent or Fabric-specific hooks as the default launch strategy.
- Do not model third-party Mods as VoxelCore modules.
- Keep the game artifact, its dependency classpath, and launch metadata explicit.
- Keep the original installation as a reference input and never claim parity or speedup without tests.
- Do not store or distribute Minecraft binaries or assets in this repository.

## Reconsideration criteria

A runtime transformation mechanism may be introduced later only for a demonstrated optimization or compatibility requirement, with a measured reason and an isolated design. It must not change the product boundary back into a Mod Loader.
