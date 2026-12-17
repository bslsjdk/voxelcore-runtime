package dev.voxelcore.transform;

import dev.voxelcore.api.transform.ClassTransformRule;

import java.lang.classfile.ClassFile;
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
 * <p>Bytecode verification needs class hierarchy information that is not
 * available while the game classes are still being loaded, so verification is
 * performed by the shape check against the real game jar instead.</p>
 */
public final class EntryPointRule implements ClassTransformRule {
    private static final String MAIN_NAME = "main";
    private static final String MAIN_DESCRIPTOR = "([Ljava/lang/String;)V";
    private static final ClassDesc AGENT_CLASS =
            ClassDesc.of("dev.voxelcore.bootstrap.VoxelCoreAgent");
    private static final MethodTypeDesc CALLBACK_TYPE =
            MethodTypeDesc.ofDescriptor("()V");

    private final String ruleId;
    private final String targetClass;

    public EntryPointRule(String ruleId, String targetClass) {
        this.ruleId = ruleId;
        this.targetClass = targetClass;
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
        ClassFile classFile = ClassFile.of();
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
}
