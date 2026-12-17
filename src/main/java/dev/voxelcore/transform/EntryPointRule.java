package dev.voxelcore.transform;

import dev.voxelcore.api.transform.ClassTransformRule;

import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassHierarchyResolver;
import java.lang.classfile.ClassTransform;
import java.lang.constant.ClassDesc;
import java.lang.constant.MethodTypeDesc;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Injects the VoxelCore startup hand-off at the head of a game entry point's
 * {@code main(String[])} method.
 *
 * <p>The hook runs before the body of the game's main method, which means no
 * other game class has been initialized yet. Module transformation rules
 * registered from this point apply to every class the game loads later.</p>
 *
 * <p>This rule is shape-specific. If the target method is missing or
 * duplicated, the transformation is abandoned and the game fails to start with
 * an explicit message.</p>
 *
 * <p>Producing a valid stack map table for the transformed class needs the
 * class hierarchy of the types used in the method's exception handlers. The
 * resolver is taken from the game's own class files (resource parsing) so no
 * game class has to be loaded during transformation.</p>
 */
public class EntryPointRule implements ClassTransformRule {
    private static final String MAIN_NAME = "main";
    private static final String MAIN_DESCRIPTOR = "([Ljava/lang/String;)V";
    private static final ClassDesc AGENT_CLASS =
            ClassDesc.of("dev.voxelcore.bootstrap.VoxelCoreAgent");
    private static final MethodTypeDesc CALLBACK_TYPE =
            MethodTypeDesc.ofDescriptor("()V");

    private final String ruleId;
    private final String targetClass;
    private final ClassHierarchyResolver suppliedResolver;
    private volatile ClassHierarchyResolver cachedResolver;

    public EntryPointRule(String ruleId, String targetClass) {
        this(ruleId, targetClass, null);
    }

    public EntryPointRule(
            String ruleId, String targetClass, ClassHierarchyResolver suppliedResolver) {
        this.ruleId = ruleId;
        this.targetClass = targetClass;
        this.suppliedResolver = suppliedResolver;
    }

    @Override
    public String id() {
        return ruleId;
    }

    @Override
    public String targetClassInternalName() {
        return targetClass;
    }

    @Override
    public byte[] transform(byte[] originalClassBytes) {
        ClassFile classFile = ClassFile.of(
                ClassFile.ClassHierarchyResolverOption.of(resolver()));
        var model = classFile.parse(originalClassBytes);

        AtomicInteger matchingMethods = new AtomicInteger();
        AtomicBoolean injected = new AtomicBoolean();

        ClassTransform transform = ClassTransform.transformingMethodBodies(
                method -> {
                    boolean matches = method.methodName().stringValue().equals(MAIN_NAME)
                            && method.methodType().stringValue().equals(MAIN_DESCRIPTOR);
                    if (matches) {
                        matchingMethods.incrementAndGet();
                    }
                    return matches;
                },
                (builder, element) -> {
                    if (injected.compareAndSet(false, true)) {
                        builder.invokestatic(AGENT_CLASS, "onGameMainEnter", CALLBACK_TYPE);
                    }
                    builder.with(element);
                });

        byte[] transformed = classFile.transformClass(model, transform);
        if (matchingMethods.get() != 1) {
            throw new IllegalStateException(
                    "unsupported " + targetClass + " main shape: expected one "
                            + MAIN_DESCRIPTOR + " method, found " + matchingMethods.get());
        }
        return transformed;
    }

    private static byte[] readClassBytes(java.lang.constant.ClassDesc desc) {
        String name = desc.descriptorString();
        if (name.startsWith("L") && name.endsWith(";")) {
            name = name.substring(1, name.length() - 1);
        }
        try (java.io.InputStream stream = ClassLoader.getSystemClassLoader()
                .getResourceAsStream(name + ".class")) {
            return stream == null ? null : stream.readAllBytes();
        } catch (java.io.IOException failure) {
            return null;
        }
    }

    private ClassHierarchyResolver resolver() {
        ClassHierarchyResolver resolver = cachedResolver;
        if (resolver != null) {
            return resolver;
        }
        resolver = suppliedResolver != null
                ? suppliedResolver
                : new LenientHierarchyResolver(new CachingHierarchyResolver(
                        EntryPointRule::readClassBytes,
                        ClassHierarchyResolver.defaultResolver())).cached();
        cachedResolver = resolver;
        return resolver;
    }
}
