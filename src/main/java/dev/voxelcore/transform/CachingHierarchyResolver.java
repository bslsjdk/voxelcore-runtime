package dev.voxelcore.transform;

import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassHierarchyResolver;
import java.lang.classfile.ClassModel;
import java.lang.constant.ClassDesc;
import java.util.HashMap;
import java.util.Map;
import java.util.function.Function;

/**
 * Resolves class hierarchy information from class file bytes, caching every
 * answer so each type is read at most once.
 *
 * <p>The JDK's resource-parsing resolver re-reads and re-walks the superclass
 * chain on every query, which becomes extremely slow on a game jar with deep
 * inheritance trees. This resolver reads a class file once, stores its direct
 * superclass or interface flag, and never walks a chain twice.</p>
 */
public final class CachingHierarchyResolver implements ClassHierarchyResolver {
    private static final ClassDesc OBJECT = ClassDesc.of("java.lang.Object");

    private final Function<ClassDesc, byte[]> classBytes;
    private final Map<ClassDesc, ClassHierarchyInfo> cache = new HashMap<>();
    private final ClassHierarchyResolver fallback;

    public CachingHierarchyResolver(
            Function<ClassDesc, byte[]> classBytes, ClassHierarchyResolver fallback) {
        this.classBytes = classBytes;
        this.fallback = fallback;
    }

    @Override
    public synchronized ClassHierarchyInfo getClassInfo(ClassDesc classDesc) {
        if (cache.containsKey(classDesc)) {
            return cache.get(classDesc);
        }
        ClassHierarchyInfo info = resolve(classDesc);
        cache.put(classDesc, info);
        return info;
    }

    private ClassHierarchyInfo resolve(ClassDesc classDesc) {
        byte[] bytes;
        try {
            bytes = classBytes.apply(classDesc);
        } catch (RuntimeException failure) {
            bytes = null;
        }

        if (bytes != null) {
            try {
                ClassModel model = ClassFile.of().parse(bytes);
                if ((model.flags().flagsMask() & ClassFile.ACC_INTERFACE) != 0) {
                    return ClassHierarchyInfo.ofInterface();
                }
                ClassDesc superClass = model.superclass()
                        .map(entry -> entry.asSymbol())
                        .orElse(OBJECT);
                return ClassHierarchyInfo.ofClass(superClass);
            } catch (RuntimeException ignored) {
                // Fall through to the fallback resolver.
            }
        }

        if (fallback != null) {
            try {
                ClassHierarchyInfo info = fallback.getClassInfo(classDesc);
                if (info != null) {
                    return info;
                }
            } catch (RuntimeException ignored) {
                // Fall through to the lenient default.
            }
        }
        return null;
    }
}
