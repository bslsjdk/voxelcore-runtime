# VoxelCore architecture

## Product goal

VoxelCore builds, loads, and runs our optimized Minecraft Java Edition game artifact. The game itself is the primary product.

The loader prepares a verified local distribution and starts its declared game entry point in a JVM. The optimization toolchain creates the optimized game artifact. Runtime services provide controlled diagnostics and support for the optimized game.

## Execution pipeline

1. **Local input** — identify the player's Minecraft 26.3 installation and exact version metadata.
2. **Runtime research** — establish the real launch contract: Java requirement, main class, ordered JVM and game arguments, libraries, native files, assets, working directory, and platform rules.
3. **Optimization build** — evaluate source-level rebuilding, remapped development outputs, and build-time bytecode transformation against the actual 26.3 toolchain.
4. **Distribution assembly** — produce a local manifest and assemble the optimized game artifact with its required runtime dependencies.
5. **Launch** — validate the distribution, create an argument-safe JVM process command, and start the optimized game.
6. **Verification** — compare behavior with the unmodified reference, then benchmark representative workloads.

## Components

### Optimization toolchain

Creates the optimized game artifact from explicit, version-pinned local inputs. Build outputs should be reproducible where practical. Minecraft implementation files and assets are not stored in this repository.

### Distribution manifest

Describes the locally assembled game: Minecraft version, optimized game artifact, ordered dependency libraries, main class, runtime requirements, and launch metadata. The format will be defined after the 26.3 launch contract is verified.

### Loader

Validates the distribution and starts the selected Java executable with the optimized game artifact and required libraries on the classpath. Argument values remain separate process arguments; shell command concatenation is not used.

### Runtime diagnostics

Records launch identity, artifact hashes, JVM version, and diagnostic measurements. It distinguishes the optimized artifact from the original reference.

## Correctness and performance

A speedup is meaningful only when both implementations perform equivalent work:

~~~text
speedup = reference_time / optimized_time
~~~

Every optimization must pass behavior checks before performance is considered. Benchmarks record the workload, environment, warm-up policy, sample count, and variance. End-to-end launch time, frame-time percentiles, CPU time, allocations, and GC effects are reported separately.

## Current implementation boundary

The current code models a safe JVM launch command and exposes a process-launch boundary. It does not yet parse official Minecraft version metadata, resolve platform-specific libraries or natives, build the optimized game, authenticate a player, or launch Minecraft. These capabilities require version-pinned research and dedicated tests before implementation.
