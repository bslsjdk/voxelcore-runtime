# VoxelCore Runtime

VoxelCore Runtime is a Java-first, client-side runtime enhancement framework for Minecraft Java Edition 26.3.

**Status: early research prototype.** The current baseline proves the Fabric entrypoint and a small, deterministic module-dependency graph. It does not yet transform Minecraft classes or optimize any game hot path. No performance improvement is claimed.

## Goals

- Improve an existing Minecraft runtime without bundling Minecraft itself.
- Keep the core API and runtime algorithms independent of Minecraft and Fabric classes.
- Prefer ordinary Java and the JVM's supported optimization paths.
- Introduce bytecode transformation only after the target call path, invariants, compatibility risks, and baseline measurements are understood.
- Make every optimization reversible and compare it against the unmodified behavior.

The repository contains no Minecraft binaries, game assets, mappings, or copied game implementation.

## Current target

| Component | Baseline |
| --- | --- |
| Minecraft | 26.3 |
| Java | 25+ |
| Fabric Loader | 0.20.1+ |
| Fabric Loom | 1.19-SNAPSHOT |
| Gradle Wrapper | 9.8.2 |

The current bootstrap is client-only and does not require Fabric API yet.

## Build and test

Install JDK 25 or newer, then run:

```sh
./gradlew clean test build
```

On Windows:

```bat
gradlew.bat clean test build
```

To launch the Fabric development client:

```sh
./gradlew runClient
```

## Project layout

- `src/main/java/dev/voxelcore/api`: Minecraft-independent public contracts.
- `src/main/java/dev/voxelcore/runtime`: Minecraft-independent runtime algorithms.
- `src/client/java/dev/voxelcore/fabric`: Fabric client adapter only.
- `src/test/java`: deterministic unit tests for the pure-Java core.
- `docs/`: architecture decisions, runtime research, and measurement methodology.

## Engineering rules

1. Understand and document the real call chain before changing it.
2. Keep game-thread ownership explicit; do not read or mutate live world state from arbitrary worker threads.
3. Preserve a reference path and behavior-parity tests for every optimization.
4. Measure allocation, CPU time, frame-time percentiles, and GC effects rather than relying on source-level intuition.
5. Do not add JNI, Unsafe, JVM-private APIs, manual machine-code patching, or native dependencies without a demonstrated bottleneck and a documented decision.

## License

A project-wide license has not been selected yet. The Gradle Wrapper includes its upstream license notices.