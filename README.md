# VoxelCore Loader

VoxelCore is a Java-first, startup-time injection loader and runtime enhancement framework for Minecraft Java Edition 26.3.

**Status: architecture correction / research prototype.** The repository currently contains only this project overview. No injector, class transformer, module runtime, or Minecraft integration has been implemented yet. No performance improvement is claimed.

## What this project is

VoxelCore is intended to enter the Minecraft JVM during startup, install a controlled class-transformation pipeline, and provide a runtime for independently managed enhancement modules.

It is **not** a mod downloader, a normal Fabric Mod, or a reimplementation of Minecraft. The goal is to enhance the existing game installed by the player. The repository will not bundle Minecraft binaries, assets, or copied game implementation.

## Proposed architecture

1. **Bootstrap agent** — a small Java entrypoint loaded at JVM startup. The first prototype will evaluate the standard Java Instrumentation API and its `premain` entrypoint.
2. **Transformation pipeline** — narrowly scoped, ordered class transformations with target filters, diagnostics, and failure isolation.
3. **Runtime core** — Minecraft-independent module discovery, dependency validation, lifecycle, configuration, and telemetry.
4. **Game integration** — version-specific adapters for Minecraft internals.
5. **Loader interoperability** — measured compatibility with Fabric / NeoForge transformation systems. VoxelCore is not assumed to replace them.

The Java agent approach is a prototype direction, not yet a proven compatibility claim. The first milestone must prove early startup injection and transformation on a standalone test JVM before Minecraft is involved.

## First milestones

- [ ] Verify the Java agent starts before the application main method.
- [ ] Verify a transformer receives a test class before class definition.
- [ ] Transform a harmless test class and assert its observable behavior.
- [ ] Test transformer ordering, error handling, and retransformation capabilities.
- [ ] Launch an unchanged Minecraft 26.3 client with the bootstrap present and collect class-loader diagnostics.
- [ ] Only then introduce a narrowly scoped Minecraft transformation.

## Current research baseline

| Component | Target |
| --- | --- |
| Minecraft | 26.3 |
| Java | 25+ |
| Initial injection mechanism | Java Instrumentation agent (to be validated) |

## Engineering constraints

- Understand the full class-loading and transformation chain before changing game bytecode.
- Keep the bootstrap small and avoid loading Minecraft classes from the agent's own initialization path.
- Transform only explicitly selected classes; unrelated classes must pass through unchanged.
- Never assume a transformer can safely rewrite arbitrary classes or structural class members.
- Preserve a reference path and behavior-parity tests for every optimization.
- Measure CPU time, allocations, frame-time percentiles, and GC effects.
- Do not add native code, `Unsafe`, JVM-private APIs, or manual machine-code patching without a demonstrated bottleneck and a documented decision.
- Do not claim Fabric / NeoForge compatibility until coexistence has been tested against real launch configurations.

## Build status

Build files and implementation have not been committed yet. The project structure will be chosen around the actual bootstrap and transformation design, not around a normal Fabric Mod template.

## License

A project-wide license has not been selected yet. The Gradle Wrapper's upstream license notices will be preserved if the wrapper is added.
