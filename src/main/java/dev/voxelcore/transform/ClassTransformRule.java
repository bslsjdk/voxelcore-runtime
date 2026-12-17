package dev.voxelcore.transform;

/**
 * One narrowly scoped transformation rule.
 *
 * <p>The target uses the JVM internal class name format, for example
 * {@code net/minecraft/example/Target}. The input byte array must be treated
 * as read-only. Return {@code null} when the class should remain unchanged.</p>
 */
public interface ClassTransformRule {
    String id();

    String targetClassInternalName();

    byte[] transform(byte[] originalClassBytes) throws Exception;
}
