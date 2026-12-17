package dev.voxelcore.transform;

import dev.voxelcore.api.transform.ClassTransformRule;

import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassTransform;
import java.lang.constant.ClassDesc;
import java.lang.constant.MethodTypeDesc;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Injects the VoxelCore startup hand-off at the head of
 * {@code net.minecraft.client.main.Main#main}.
 *
 * <p>The hook runs before the body of Minecraft's main method, which means no
 * other Minecraft class has been initialized yet. Module transformation rules
 * registered from this point apply to every class the game loads later.</p>
 *
 * <p>This rule is shape-specific for Minecraft 26.3. If the target method is
 * missing or duplicated, the transformation is abandoned and the game fails to
 * start with an explicit message.</p>
 */
public final class VanillaMainIntegrationRule implements ClassTransformRule {
    public static final String TARGET = "net/minecraft/client/main/Main";
    private static final String MAIN_NAME = "main";
    private static final String MAIN_DESCRIPTOR = "([Ljava/lang/String;)V";
    private static final ClassDesc AGENT_CLASS =
            ClassDesc.of("dev.voxelcore.bootstrap.VoxelCoreAgent");
    private static final MethodTypeDesc CALLBACK_TYPE =
            MethodTypeDesc.ofDescriptor("()V");

    @Override
    public String id() {
        return "voxelcore.vanilla.main-entry";
    }

    @Override
    public String targetClassInternalName() {
        return TARGET;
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
                        builder.invokestatic(AGENT_CLASS, "onVanillaMainEnter", CALLBACK_TYPE);
                    }
                    builder.with(element);
                });

        byte[] transformed = classFile.transformClass(model, transform);
        if (matchingMethods.get() != 1) {
            throw new IllegalStateException(
                    "unsupported Minecraft main shape: expected one "
                            + MAIN_DESCRIPTOR + " method, found " + matchingMethods.get());
        }

        List<VerifyError> verificationErrors = classFile.verify(transformed);
        if (!verificationErrors.isEmpty()) {
            throw new IllegalStateException(
                    "Minecraft main hook bytecode failed verification: " + verificationErrors);
        }
        return transformed;
    }
}
