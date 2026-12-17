package dev.voxelcore.transform;

import dev.voxelcore.api.transform.ClassTransformRule;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

/**
 * Hooks the dedicated server's tick loop so server-side harnesses can run
 * inside the live game process.
 *
 * <p>The target is {@code net/minecraft/server/MinecraftServer#tickServer}
 * (package-private, descriptor {@code (Ljava/util/function/BooleanSupplier;)V}).
 * At method entry {@code this} is the server instance, so the injected call
 * hands it to the bootstrap bridge, which forwards it to whatever harness the
 * agent registered. The hook runs on the server thread, before the tick body,
 * which is where a benchmark wants to drive chunk loading.</p>
 *
 * <p>Like {@link EntryPointRule}, the call is inserted at offset 0 where the
 * stack is empty, so existing stack map frames stay valid and are copied
 * verbatim.</p>
 */
public final class ServerTickHookRule implements ClassTransformRule {
    public static final String TARGET = "net/minecraft/server/MinecraftServer";
    private static final String RULE_ID = "voxelcore.vanilla.server-tick";
    private static final String METHOD_NAME = "tickServer";
    private static final String METHOD_DESCRIPTOR =
            "(Ljava/util/function/BooleanSupplier;)V";
    private static final String BRIDGE_INTERNAL_NAME =
            "dev/voxelcore/bridge/GameEntry";
    private static final String CALLBACK_NAME = "onServerTick";
    private static final String CALLBACK_DESCRIPTOR =
            "(Ljava/lang/Object;)V";

    @Override
    public String id() {
        return RULE_ID;
    }

    @Override
    public String targetClassInternalName() {
        return TARGET;
    }

    @Override
    public byte[] transform(byte[] originalClassBytes) {
        ClassReader reader = new ClassReader(originalClassBytes);
        ClassWriter writer = new ClassWriter(reader, 0);
        int[] matches = new int[1];

        ClassVisitor visitor = new ClassVisitor(Opcodes.ASM9, writer) {
            @Override
            public MethodVisitor visitMethod(
                    int access,
                    String name,
                    String descriptor,
                    String signature,
                    String[] exceptions) {
                MethodVisitor delegate = super.visitMethod(
                        access, name, descriptor, signature, exceptions);
                if (!METHOD_NAME.equals(name)
                        || !METHOD_DESCRIPTOR.equals(descriptor)) {
                    return delegate;
                }
                matches[0]++;
                return new MethodVisitor(Opcodes.ASM9, delegate) {
                    @Override
                    public void visitCode() {
                        super.visitCode();
                        super.visitVarInsn(Opcodes.ALOAD, 0);
                        super.visitMethodInsn(
                                Opcodes.INVOKESTATIC,
                                BRIDGE_INTERNAL_NAME,
                                CALLBACK_NAME,
                                CALLBACK_DESCRIPTOR,
                                false);
                    }
                };
            }
        };

        reader.accept(visitor, 0);
        if (matches[0] != 1) {
            throw new IllegalStateException(
                    "unsupported " + TARGET + " tickServer shape: expected one "
                            + METHOD_DESCRIPTOR + " method, found " + matches[0]);
        }
        return writer.toByteArray();
    }
}
