package dev.voxelcore.transform;

import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassTransform;
import java.lang.classfile.Opcode;
import java.lang.classfile.instruction.ReturnInstruction;
import java.lang.constant.ClassDesc;
import java.lang.constant.MethodTypeDesc;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Adds the VoxelCore runtime hand-off to Fabric Loader 0.20.1's Knot.init().
 *
 * <p>The hook runs immediately before Knot.init returns its target class loader.
 * At that point Fabric has completed mod discovery, Mixin bootstrap,
 * transformer initialization, class-path unlock, and preLaunch entrypoints;
 * GameProvider.launch has not yet been called.</p>
 *
 * <p>This adapter is deliberately version-shape-specific. If the target method
 * changes, transformation is abandoned and the unmodified class is defined.</p>
 */
public final class FabricKnotIntegrationRule implements ClassTransformRule {
    public static final String TARGET =
            "net/fabricmc/loader/impl/launch/knot/Knot";
    private static final String INIT_DESCRIPTOR =
            "([Ljava/lang/String;)Ljava/lang/ClassLoader;";
    private static final ClassDesc AGENT_CLASS =
            ClassDesc.of("dev.voxelcore.bootstrap.VoxelCoreAgent");
    private static final MethodTypeDesc CALLBACK_TYPE =
            MethodTypeDesc.ofDescriptor("(Ljava/lang/ClassLoader;)V");

    @Override
    public String id() {
        return "voxelcore.fabric.knot-init";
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
        AtomicInteger returnSites = new AtomicInteger();

        ClassTransform transform = ClassTransform.transformingMethodBodies(
                method -> {
                    boolean matches = method.methodName().stringValue().equals("init")
                            && method.methodType().stringValue().equals(INIT_DESCRIPTOR);
                    if (matches) {
                        matchingMethods.incrementAndGet();
                    }
                    return matches;
                },
                (builder, element) -> {
                    if (element instanceof ReturnInstruction instruction
                            && instruction.opcode() == Opcode.ARETURN) {
                        // Preserve the return value while passing the same loader to VoxelCore.
                        builder.dup();
                        builder.invokestatic(
                                AGENT_CLASS,
                                "onFabricClassLoaderReady",
                                CALLBACK_TYPE);
                        returnSites.incrementAndGet();
                    }
                    builder.with(element);
                });

        byte[] transformed = classFile.transformClass(model, transform);
        if (matchingMethods.get() != 1 || returnSites.get() != 1) {
            throw new IllegalStateException(
                    "unsupported Fabric Knot.init shape: expected one "
                            + INIT_DESCRIPTOR + " method and one ARETURN; found methods="
                            + matchingMethods.get() + ", returns=" + returnSites.get());
        }

        List<VerifyError> verificationErrors = classFile.verify(transformed);
        if (!verificationErrors.isEmpty()) {
            throw new IllegalStateException(
                    "Fabric Knot integration bytecode failed verification: "
                            + verificationErrors);
        }
        return transformed;
    }
}
