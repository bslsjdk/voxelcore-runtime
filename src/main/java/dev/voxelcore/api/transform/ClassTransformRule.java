package dev.voxelcore.api.transform;

/**
 * A transformation rule exposed to VoxelCore modules.
 *
 * <p>The target uses a JVM internal class name such as
 * {@code net/minecraft/example/Target}. Return {@code null} to leave the input
 * unchanged. Implementations must treat the provided byte array as read-only.</p>
 */
public interface ClassTransformRule {
    String id();

    String targetClassInternalName();

    byte[] transform(byte[] originalClassBytes) throws Exception;
}
