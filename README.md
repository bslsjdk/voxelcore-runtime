# VoxelCore Loader

VoxelCore is a Java-first, startup-time injection loader and runtime enhancement framework for Minecraft Java Edition 26.3.

**Status: early loader prototype.** The JVM agent, targeted transformation pipeline, Fabric 0.20.1 Knot hand-off, module discovery, dependency ordering, module class loading, and staged rule registration are implemented. CI uses a separate JVM and a separately packaged module JAR. A live Minecraft client launch and NeoForge integration have not yet been verified. No performance improvement is claimed.

## What this project is

VoxelCore is a mod loader, not a mod downloader or an ordinary Fabric Mod. It enters the Minecraft JVM during startup, attaches to the game class loader, loads VoxelCore modules, and provides a controlled bytecode transformation pipeline.

It enhances the game installed by the player. This repository does not bundle Minecraft binaries, assets, or copied game implementation.

## Current architecture

1. **Bootstrap agent** — `VoxelCoreAgent.premain` runs when the JVM starts with `-javaagent`.
2. **Transformation pipeline** — explicitly registered class rules are applied only to matching internal class names.
3. **Fabric adapter** — for Fabric Loader 0.20.1, the adapter hands off the target Knot class loader just before `Knot.init` returns.
4. **Module runtime** — discovers module JARs through Java `ServiceLoader`, validates dependency metadata, and initializes modules in deterministic dependency-first order.
5. **Module class loader** — modules share a child loader whose parent is the game loader. The VoxelCore API package is explicitly delegated to the system loader to avoid Fabric Knot parent-classpath restrictions; Minecraft classes continue through Knot.

For the inspected Fabric sequence and exact hand-off point, see [Fabric Loader 0.20.1 integration research](docs/research/fabric-loader-0.20.1-integration.md).

The transformation implementation uses Java Instrumentation and the JDK's `java.lang.classfile` API (standard since Java 24); the core has no third-party bytecode-library dependency.

## Build and verify

Install JDK 25 or newer, then run:

```sh
./gradlew clean check build
```

The verification pipeline checks dependency graph invariants and atomic transformation registration, starts a child JVM with the generated agent JAR, transforms a test class, runs the Fabric Knot hand-off fixture, loads a separate module JAR through `ServiceLoader`, confirms API class identity despite a simulated restricted parent loader, and verifies that the module's transformation changes a later class.

On Windows:

```bat
gradlew.bat clean check build
```

## Module layout

Place VoxelCore module JARs in `voxelcore/mods` under the process working directory, or set the JVM system property `-Dvoxelcore.modsDir=/absolute/path/to/mods`.

A module JAR provides an implementation of `dev.voxelcore.api.module.VoxelCoreModule` through this service descriptor:

```
META-INF/services/dev.voxelcore.api.module.VoxelCoreModule
```

Each module supplies a `ModuleDescriptor` containing its ID, version, and required module IDs, then implements `onInitialize(VoxelCoreContext)`. The context exposes the target game class loader and a module-scoped transformation registrar.

Rules are staged during module initialization and committed to the global pipeline only after every module initializes successfully. A failed module causes already-started modules to shut down in reverse order; no staged rules are committed. The registrar is closed when `onInitialize` returns, so modules must not register rules asynchronously.

All modules currently share one class loader. Dependency isolation, optional dependencies, richer metadata, and a user-facing mod configuration UI are not implemented yet.

## Launching

The built JAR is a Java agent. The generic launch form is:

```sh
java -javaagent:build/libs/voxelcore-loader-0.1.0.jar -jar application.jar
```

For Minecraft, the agent must be included in the launcher's JVM arguments. The Fabric adapter currently targets the inspected 0.20.1 Knot method shape. This is not yet a ready-to-use launcher profile or installer. Do not treat this prototype as compatible with every Fabric version or with NeoForge.

## Engineering constraints

- Understand the complete class-loading and transformation chain before modifying game bytecode.
- Unmatched classes must pass through unchanged.
- If a rule in a multi-rule pipeline fails, the entire transformation is abandoned; partial output is never returned.
- Module initialization is dependency-ordered; staged transformation rules are committed atomically.
- Preserve behavior-parity tests and a reference path for every optimization.
- Measure CPU time, allocations, frame-time percentiles, and GC effects.
- Do not add native code, `Unsafe`, JVM-private APIs, or manual machine-code patching without a demonstrated bottleneck.

## License

A project-wide license has not been selected yet. The Gradle Wrapper's upstream license notices are preserved.
