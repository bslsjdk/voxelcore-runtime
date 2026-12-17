package dev.voxelcore.transform;

import dev.voxelcore.api.transform.ClassTransformRule;

import java.lang.instrument.ClassFileTransformer;
import java.security.ProtectionDomain;
import java.util.List;
import java.util.Objects;

/**
 * Dispatches transformations only to explicitly registered target classes.
 *
 * <p>If any rule fails, the pipeline returns no transformation for that class.
 * This avoids leaving a partially transformed class behind.</p>
 */
public final class VoxelCoreTransformer implements ClassFileTransformer {
    private final TransformRegistry registry;

    public VoxelCoreTransformer(TransformRegistry registry) {
        this.registry = Objects.requireNonNull(registry, "registry");
    }

    @Override
    public byte[] transform(
            Module module,
            ClassLoader loader,
            String className,
            Class<?> classBeingRedefined,
            ProtectionDomain protectionDomain,
            byte[] classfileBuffer) {
        if (className == null || classfileBuffer == null) {
            return null;
        }

        List<ClassTransformRule> rules = registry.rulesFor(className);
        if (rules.isEmpty()) {
            return null;
        }

        if (Boolean.getBoolean("voxelcore.debug.transform")) {
            System.err.println("[VoxelCore] transforming " + className
                    + " with " + rules.size() + " rule(s)");
        }

        byte[] currentBytes = classfileBuffer;
        try {
            for (ClassTransformRule rule : rules) {
                byte[] transformed = rule.transform(currentBytes);
                if (transformed != null) {
                    if (transformed.length == 0) {
                        throw new IllegalStateException(
                                "rule '" + rule.id() + "' returned an empty class file");
                    }
                    currentBytes = transformed;
                }
            }
            return currentBytes == classfileBuffer ? null : currentBytes;
        } catch (Exception failure) {
            System.err.println("[VoxelCore] transformation pipeline aborted for "
                    + className + ": " + failure.getClass().getSimpleName()
                    + ": " + failure.getMessage());
            if (Boolean.getBoolean("voxelcore.debug.transform")) {
                failure.printStackTrace(System.err);
            }
            return null;
        }
    }
}
