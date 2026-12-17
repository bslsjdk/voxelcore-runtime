# VoxelCore architecture

## Product boundary

VoxelCore builds, loads, and runs **our optimized Minecraft game artifact**. The game itself—not third-party Mod JARs—is the primary payload.

The loader is responsible for preparing a verified game distribution and starting its declared main class in a JVM. The optimization toolchain is responsible for creating the optimized game artifact. Runtime support code may provide diagnostics and controlled runtime services, but it must not turn the project into a general-purpose Mod Loader.

## Pipeline

1. **Local input** — locate a player-provided Minecraft 26.3 installation and its version metadata. Never assume that a guessed directory or a cached copy is authoritative.
2. **Runtime research** — map the exact launch contract: Java requirement, main class, ordered JVM/game arguments, libraries, natives, assets, working directory, and platform rules.
3. **Optimization build** — evaluate source-level rebuilding, remapped development outputs, and build-time bytecode transformation. Select only after inspecting the actual 26.3 toolchain and measuring the costs and correctness implications.
4. **Distribution assembly** — produce a local manifest and place the VoxelCore-built game artifact alongside the required local runtime dependencies.
5. **Launch** — validate the distribution, construct an argument-safe JVM command, and start the optimized game.
6. **Verification** — compare behavior with the unmodified reference, then benchmark representative workloads.

## Main components

### Build and patch tools

Create the optimized game artifact. Inputs must be explicit and version-pinned. Intermediate outputs must be reproducible where practical. Original Minecraft implementation and assets are not copied into this repository.

### Distribution model

Describes a locally assembled optimized game: Minecraft version, optimized game JAR, ordered dependency JARs, main class, runtime requirements, and launch metadata. The manifest format is not frozen until the 26.3 launch contract has been researched.

### Loader

Validates the distribution and starts the selected Java executable with the optimized game artifact first on the classpath. Argument values must remain separate process arguments; never build a shell command by concatenating user-controlled strings.

### Runtime diagnostics

Records launch identity, selected artifact hashes, JVM version, and diagnostic measurements. It must distinguish the optimized artifact from the original reference.

## Explicit non-goals

- Loading arbitrary third-party Mod JARs as the main product.
- Providing a Mod downloader or Mod marketplace.
- Replacing Fabric or NeoForge.
- Requiring a Java Agent to transform an otherwise unmodified game at startup.
- Shipping Minecraft binaries, assets, credentials, worlds, or saves.
- Introducing native code before Java's measured limits are established.

## Performance and correctness model

A speedup is meaningful only when comparing equivalent work:

~~~text
speedup = reference_time / optimized_time
~~~

Every optimization must first pass behavior checks. Benchmarks must record workload, environment, warm-up policy, sample count, and variance. Report end-to-end launch and frame-time results separately from isolated microbenchmarks.

## Current boundary

The current code only models a safe JVM launch command. It does not yet parse Mojang version metadata, resolve libraries or natives, build the optimized game, authenticate a player, or launch Minecraft. Those capabilities require research and dedicated tests before implementation.
