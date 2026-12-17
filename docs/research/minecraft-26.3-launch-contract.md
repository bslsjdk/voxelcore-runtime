# Minecraft 26.3 launch contract — research plan

## Purpose

Before implementing a launcher, establish the real launch contract for the exact Minecraft 26.3 client and supported operating systems. Do not infer it from an older Minecraft release or from a Fabric fixture.

## Facts to collect

- Exact version metadata and metadata inheritance rules.
- Required Java runtime version and JVM vendor constraints, if any.
- Client main class.
- Ordered JVM arguments and game arguments, including placeholders and escaping rules.
- Library coordinates, platform rules, and classpath ordering.
- Native library classifiers, extraction rules, and native path arguments.
- Asset index and asset directory requirements.
- Game working directory and version-specific files.
- Logging configuration and JVM properties.
- Any version-specific launch behavior introduced by the official launcher.

## Source-of-truth hierarchy

1. The exact version metadata and files from the player's local Minecraft 26.3 installation.
2. Official launcher/runtime behavior that consumes that metadata.
3. Source-level inspection of the exact launcher implementation where available.
4. Controlled launch experiments with a clean local installation.

Record hashes and observed values. Keep credentials and session tokens out of logs, tests, and repository files.

## Build strategy questions

The optimized game artifact may eventually be produced by one of several approaches:

- Rebuild from a locally prepared/remapped source workspace.
- Transform compiled game bytecode during the build.
- Combine source-level changes with narrowly scoped build-time transformations.

Evaluate each approach for source availability, mapping stability, reproducibility, compatibility, behavior parity, and performance. Runtime Agent injection is not the default.

## Exit criteria

Research is complete only when a version-pinned launch manifest can be described field by field and a baseline client can be launched reproducibly without relying on undocumented assumptions.

At present, none of the above facts are claimed as verified by this repository.
