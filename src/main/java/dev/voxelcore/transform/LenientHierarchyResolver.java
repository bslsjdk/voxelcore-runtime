package dev.voxelcore.transform;

import java.lang.classfile.ClassHierarchyResolver;
import java.lang.constant.ClassDesc;

/**
 * Wraps a hierarchy resolver so that types it cannot see are treated as plain
 * classes extending {@code java.lang.Object}.
 *
 * <p>Stack map generation for an entry point method needs hierarchy data for
 * every type used in its exception handlers, including third-party library
 * types that are not on the agent's own class path. Treating an unknown type as
 * a direct subclass of Object is sufficient for those frames.</p>
 */
public final class LenientHierarchyResolver implements ClassHierarchyResolver {
    private static final ClassDesc OBJECT = ClassDesc.of("java.lang.Object");
    private final ClassHierarchyResolver delegate;

    public LenientHierarchyResolver(ClassHierarchyResolver delegate) {
        this.delegate = delegate;
    }

    @Override
    public ClassHierarchyInfo getClassInfo(ClassDesc classDesc) {
        try {
            ClassHierarchyInfo info = delegate.getClassInfo(classDesc);
            if (info != null) {
                return info;
            }
        } catch (RuntimeException ignored) {
            // Fall through to the lenient default below.
        }
        return ClassHierarchyInfo.ofClass(OBJECT);
    }
}
