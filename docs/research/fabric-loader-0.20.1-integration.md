# Fabric Loader 0.20.1 integration research

## Scope

This document records the exact integration point inspected for Minecraft 26.3's Fabric Loader 0.20.1 baseline. It is a source-level analysis, not yet a claim that a full Minecraft client launch has been tested.

Pinned source references:

- `Knot.java`: https://github.com/FabricMC/fabric-loader/blob/0.20.1/src/main/java/net/fabricmc/loader/impl/launch/knot/Knot.java
- `KnotClassDelegate.java`: https://github.com/FabricMC/fabric-loader/blob/0.20.1/src/main/java/net/fabricmc/loader/impl/launch/knot/KnotClassDelegate.java
- `KnotClassLoader.java`: https://github.com/FabricMC/fabric-loader/blob/0.20.1/src/main/java/net/fabricmc/loader/impl/launch/knot/KnotClassLoader.java
- `MinecraftGameProvider.java`: https://github.com/FabricMC/fabric-loader/blob/0.20.1/minecraft/src/main/java/net/fabricmc/loader/impl/game/minecraft/MinecraftGameProvider.java

## Verified launch sequence

The inspected implementation follows this order:

1. `Knot.launch(args, type)` creates a `Knot` instance.
2. `Knot.init(args)` creates the target Knot class loader and sets it as the thread context class loader.
3. Fabric initializes its game provider and mod set, freezes loader metadata, loads class tweakers, initializes Mixin, and calls `initializeTransformers()`.
4. Fabric unlocks its class path and invokes `preLaunch` entrypoints.
5. `Knot.init` returns the target class loader.
6. `Knot.launch` passes that loader to `GameProvider.launch(loader)`.

This gives VoxelCore a narrowly defined hand-off point: just before the `Knot.init` return. At that point Fabric's target class loader is ready and the game provider has not yet launched the game entrypoint.

## Transformation order

In `KnotClassDelegate`, the class loading path is:

1. Read the raw class bytes.
2. Apply the game provider's entrypoint transformer.
3. Apply Fabric's built-in `FabricTransformer`.
4. Apply Mixin through `IMixinTransformer.transformClassBytes`.
5. Pass the resulting byte array to `KnotClassLoader.defineClassFwd`.

The JVM invokes Java Instrumentation transformers on the bytes supplied to class definition. Therefore a VoxelCore `ClassFileTransformer` registered through `premain` sees the post-Knot / post-Mixin byte array for classes defined by Knot. It is an additional final transformation stage, not an earlier replacement for Mixin.

The VoxelCore adapter registers before Knot loads, then uses the `Knot.init` return hook to initialize modules before `GameProvider.launch` starts loading the game's main classes. Module rules are therefore ready for subsequent class definitions.

## Class-loader design and parent restrictions

The inspected `KnotClassDelegate` can restrict classes loaded from the original parent class loader. `MinecraftGameProvider` supplies a `validParentClassPath` derived from the launcher's classified system-library set. A Java Agent JAR is not guaranteed to be in that set.

Consequently, a normal child `URLClassLoader(gameLoader)` must not assume that Knot can always load VoxelCore API types from its original parent. VoxelCore uses a dedicated `ModuleClassLoader` that:

- delegates `dev.voxelcore.api.*` directly to the system class loader that loaded the agent;
- delegates Minecraft and other host classes through the Knot game class loader;
- defines module implementation classes from the module JARs itself.

This keeps a single class identity for `VoxelCoreModule`, `ModuleTransformRegistrar`, and other API types while respecting the game loader's class-path policy.

All VoxelCore modules currently share one module class loader. Duplicate library versions can still conflict; per-module isolation is not implemented.

## Module initialization transaction

Module discovery and metadata validation happen before module initialization. Modules are then initialized in dependency order. Each module receives a registrar that stages its transformation rules.

The registrar is sealed when `onInitialize` returns. Staged rules from all modules are committed atomically only after every module initializes successfully. If initialization or the final registry commit fails, initialized modules (including the module whose initialization failed partway) are shut down in reverse order, the module class loader is closed, and no staged rule batch is committed.

This does not sandbox module code. A module JAR is executable code and must be treated as trusted software.

## Failure and compatibility policy

- The adapter targets the exact class name and `Knot.init(String[]): ClassLoader` descriptor.
- It expects exactly one reference return site.
- If that shape is absent or the transformed bytecode fails verification, VoxelCore returns the original Knot class unchanged and reports the transformation failure.
- Only the 0.20.1 source shape has been inspected. Other Fabric Loader versions and other launchers are not yet claimed as supported.
- NeoForge integration is not implemented.

## Verification status

The CI probe uses a small shape-compatible fixture with the same class name and `init` method descriptor. It verifies the injected hand-off, loads a separately packaged service-provider module, blocks API lookups from the fake game loader's parent path, verifies system-loader API identity, and checks that the module registers a transformation which changes a later test class.

This proves the JVM and VoxelCore module path in isolation. It does not replace a live Minecraft 26.3 + Fabric 0.20.1 launch test.
