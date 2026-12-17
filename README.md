# VoxelCore Runtime

VoxelCore is a Java-first project for building, loading, and running a locally produced, optimized Minecraft Java Edition 26.3 distribution.

**Status: foundation reset.** The previous prototype implemented a third-party Mod Loader. That was the wrong product direction, so its Agent, Fabric hook, module API, module JAR discovery, module class loader, and related probes have been removed. The project now starts from the correct boundary: the game being launched must be the VoxelCore-optimized game artifact.

## Project goal

VoxelCore is intended to:

1. Inspect and understand the exact Minecraft 26.3 startup and runtime pipeline.
2. Develop original tooling and narrowly scoped changes that produce an optimized game artifact from a game installation supplied locally by the player.
3. Assemble a reproducible local runtime distribution around that optimized artifact.
4. Launch that distribution as a normal Java application.
5. Prove behavior parity and measure performance against an unmodified reference before claiming an improvement.

The project is **not** a Mod Loader, Mod downloader, Fabric replacement, or NeoForge replacement. Third-party Mod support is not a core requirement.

## Intended pipeline

~~~text
Player's local Minecraft installation
                 |
                 v
      Version-pinned analysis
                 |
                 v
     VoxelCore build / patch tools
                 |
                 v
      Local optimized game artifact
                 |
                 v
       VoxelCore distribution
                 |
                 v
          VoxelCore Loader
                 |
                 v
                JVM
~~~

The exact source/build strategy is deliberately not fixed yet. We must compare source-level rebuilding, remapped development artifacts, and build-time bytecode transformation after understanding the 26.3 toolchain. Runtime Java Agent injection is not the assumed architecture.

## Engineering rules

- Minecraft binaries, assets, libraries, account data, worlds, and saves are local inputs; they are not committed to this repository.
- Only original VoxelCore code, build tooling, documentation, tests, and appropriately scoped patch material belong here.
- Pin and inspect the exact Minecraft version before relying on class names, launch arguments, or internal implementation details.
- Keep an unmodified reference path for behavior comparisons.
- Validate correctness before benchmarking.
- Report measured results separately from estimates and hypotheses.
- Do not add Rust, C++, low-level JVM internals, or manual machine-code patching without a demonstrated need.

## Current implementation

The first retained code is a small, dependency-free launch-plan model. It ensures the optimized game JAR is the first classpath entry and preserves argument boundaries when constructing a JVM command. It does not yet resolve Minecraft metadata or launch a real 26.3 client.

## Build and verify

Requires JDK 25 for the VoxelCore build:

~~~sh
./gradlew clean check build
~~~

The game JVM version will be determined from the inspected Minecraft 26.3 runtime metadata; it is not assumed to be identical to the build JDK.

## Documentation

- Architecture and boundaries: docs/architecture/overview.md
- Decision 0001: docs/decisions/0001-optimized-game-loader.md
- Minecraft 26.3 launch contract research plan: docs/research/minecraft-26.3-launch-contract.md

No performance improvement or live Minecraft launch is currently claimed.
