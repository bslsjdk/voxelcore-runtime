package dev.voxelcore.api.module;

/**
 * Entry point implemented by a VoxelCore module.
 *
 * <p>Modules are discovered from JAR service providers using
 * {@code META-INF/services/dev.voxelcore.api.module.VoxelCoreModule}.</p>
 */
public interface VoxelCoreModule {
    ModuleDescriptor descriptor();

    void onInitialize(VoxelCoreContext context) throws Exception;

    default void onShutdown() throws Exception {
        // Optional lifecycle callback.
    }
}
