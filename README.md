# VoxelCore Loader

VoxelCore is a Java-first, startup-time injection loader and runtime enhancement framework for Minecraft Java Edition 26.3.

**Status: first injection prototype committed; external CI has not yet returned a run result.** The loader now has a JVM `premain` entrypoint, a target-filtered transformation registry, an ordered rule pipeline, core invariant checks, and a separate-JVM bytecode transformation probe. No Minecraft class is transformed yet, and no performance improvement is claimed.

## What this project is

VoxelCore enters the Minecraft JVM during startup, installs a controlled class-transformation pipeline, and will provide a runtime for independently managed enhancement modules.

It is **not** a mod downloader, a normal Fabric Mod, or a reimplementation of Minecraft. The goal is to enhance the existing game installed by the player. This repository does not bundle Minecraft binaries, assets, or copied game implementation.

## Current architecture

1. **Bootstrap agent** — `VoxelCoreAgent.premain` is called by the JVM when launched with `-javaagent`.
2. **Transformation pipeline** — rules are explicitly registered by internal class name; rules for a class run in registration order.
3. **Runtime core** — currently the registry and transformer boundary. Module discovery and lifecycle are not implemented yet.
4. **Game integration** — version-specific Minecraft targets are not implemented.
5. **Loader interoperability** — Fabric / NeoForge coexistence has not yet been verified.

The initial implementation uses Java Instrumentation plus the JDK's `java.lang.classfile` API (available since Java 24), so the first transformation probe has no third-party bytecode-library dependency.

## Build and verify

Install JDK 25 or newer, then run:

```sh
./gradlew clean check build
```

The `check` task runs dependency-free core invariant checks and launches a child JVM with the generated agent JAR. The probe registers a test-only rule and verifies that the target class returns `INJECTED` instead of `ORIGINAL`.

On Windows:

```bat
gradlew.bat clean check build
```

## Launching the agent

The built JAR is an agent JAR with the `Premain-Class` manifest attribute. A Java application can be started with:

```sh
java -javaagent:build/libs/voxelcore-loader-0.1.0.jar -jar application.jar
```

This is currently a standalone JVM demonstration, not yet a ready-to-use Minecraft launcher profile. Do not add it to a live Minecraft installation until the separate-JVM probe and a no-modification game launch have both been verified.

## Project layout

- `src/main/java/dev/voxelcore/bootstrap`: JVM startup entrypoint.
- `src/main/java/dev/voxelcore/transform`: rule contract, registry, and class transformer.
- `src/test/java`: dependency-free invariant checks.
- `src/agentProbe/java`: a child-JVM integration probe.
- `docs/`: architecture decisions and transformation research.

## Engineering constraints

- Understand the full class-loading and transformation chain before changing game bytecode.
- The bootstrap must not load Minecraft classes during its own initialization.
- Unmatched classes must pass through unchanged.
- If a rule in a multi-rule pipeline fails, the entire class transformation is abandoned; partial output is never returned.
- Preserve a reference path and behavior-parity tests for every optimization.
- Measure CPU time, allocations, frame-time percentiles, and GC effects.
- Do not add native code, `Unsafe`, JVM-private APIs, or manual machine-code patching without a demonstrated bottleneck.
- Do not claim Fabric / NeoForge compatibility until coexistence has been tested against real launch configurations.

## License

A project-wide license has not been selected yet. The Gradle Wrapper's upstream license notices are preserved.
