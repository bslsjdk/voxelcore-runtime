# VoxelCore Runtime

VoxelCore is a Java-first project for building, loading, and running our optimized Minecraft Java Edition 26.3.

## Goal

Understand Minecraft's real execution pipeline, identify its expensive paths, and improve those paths through carefully measured Java-level restructuring and runtime engineering.

The project focuses on the game itself. Its deliverable is a locally built optimized Minecraft artifact, launched and managed by VoxelCore.

## Architecture

~~~text
Local Minecraft installation
          |
          v
 Version-pinned analysis
          |
          v
 VoxelCore optimization tools
          |
          v
 Optimized Minecraft artifact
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

The build pipeline will use the method best supported by the exact 26.3 toolchain. Source-level rebuilding, remapped development outputs, and build-time bytecode transformation will be evaluated before choosing an implementation.

## Engineering principles

- Understand the full call chain and data model before changing a hot path.
- Prefer Java and the JVM's optimization capabilities; introduce other execution technologies only when measurements justify them.
- Preserve a reference implementation for behavior comparisons.
- Prove correctness before benchmarking.
- Record repeatable measurements, including workload, runtime, warm-up, variance, allocations, and frame-time percentiles.
- Treat hypotheses, analytical estimates, and measured results as different kinds of evidence.
- Keep Minecraft binaries, assets, credentials, worlds, and saves outside this repository. The user supplies their own local game installation.

## Current status

The repository currently contains the initial launch-plan model, process launcher boundary, build setup, and Minecraft 26.3 launch-contract research plan.

The launch code does not yet resolve the official version metadata, assemble all runtime dependencies, build the optimized game artifact, or launch a live Minecraft client. No performance improvement is claimed.

## Build and verify

Requires JDK 25 for building VoxelCore:

~~~sh
./gradlew clean check build
~~~

The Minecraft game runtime version will be derived from the inspected 26.3 launch metadata, independently of the VoxelCore build JDK.

## Research

- [Architecture overview](docs/architecture/overview.md)
- [Minecraft 26.3 launch contract](docs/research/minecraft-26.3-launch-contract.md)
