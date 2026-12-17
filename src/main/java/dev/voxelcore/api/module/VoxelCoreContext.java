package dev.voxelcore.api.module;

import java.nio.file.Path;
import java.util.Objects;

/**
 * Services made available to a module during initialization.
 *
 * <p>The game class loader is supplied explicitly. A module must not assume
 * Minecraft classes are initialized merely because the loader exists.</p>
 */
public record VoxelCoreContext(
        ClassLoader gameClassLoader,
        ModuleTransformRegistrar transformations,
        Path modulesDirectory) {
    public VoxelCoreContext {
        Objects.requireNonNull(gameClassLoader, "gameClassLoader");
        Objects.requireNonNull(transformations, "transformations");
        Objects.requireNonNull(modulesDirectory, "modulesDirectory");
    }
}
