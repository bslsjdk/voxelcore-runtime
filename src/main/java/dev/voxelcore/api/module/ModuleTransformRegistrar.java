package dev.voxelcore.api.module;

import dev.voxelcore.api.transform.ClassTransformRule;

/**
 * Module-scoped staging area for class transformation rules.
 *
 * <p>Rules are committed to the global transformation pipeline only after all
 * discovered modules have initialized successfully. The registrar is closed
 * when {@code onInitialize} returns.</p>
 */
@FunctionalInterface
public interface ModuleTransformRegistrar {
    void register(ClassTransformRule rule);
}
