package dev.voxelcore.transform;

import dev.voxelcore.api.transform.ClassTransformRule;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

/**
 * Injects the VoxelCore startup hand-off at the head of a game entry point's
 * {@code main(String[])} method.
 *
 * <p>The hook runs before the body of the game's main method, which means no
 * other game class has been initialized yet. Module transformation rules
 * registered from this point apply to every class the game loads later.</p>
 *
 * <p>The call targets the bootstrap-visible bridge class, because the game's
 * own class loader may not see the agent classes.</p>
 *
 * <p>The call is inserted at offset 0 of the method, where the stack is empty
 * and no branch can target it. The existing stack map frames therefore stay
 * valid once their offsets shift, so frames are copied verbatim instead of
 * being recomputed. That keeps transformation fast and independent of the
 * game's class hierarchy, which is not loadable while classes are being
 * defined.</p>
 *
 * <p>This rule is shape-specific. If the target method is missing or
 * duplicated, the transformation is abandoned and the game fails to start with
 * an explicit message.</p>
 */
public class EntryPointRule implements ClassTransformRule {
    private static final String MAIN_NAME = "main";
    private static final String MAIN_DESCRIPTOR = "([Ljava/lang/String;)V";
    private static final String BRIDGE_INTERNAL_NAME =
            "dev/voxelcore/bridge/GameEntry";
    private static final String CALLBACK_NAME = "onGameMainEnter";
    private static final String CALLBACK_DESCRIPTOR = "()V";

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
                if (!MAIN_NAME.equals(name) || !MAIN_DESCRIPTOR.equals(descriptor)) {
                    return delegate;
                }
                matches[0]++;
                return new MethodVisitor(Opcodes.ASM9, delegate) {
                    @Override
                    public void visitCode() {
                        super.visitCode();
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
                    "unsupported " + targetClass + " main shape: expected one "
                            + MAIN_DESCRIPTOR + " method, found " + matches[0]);
        }
        return writer.toByteArray();
    }
}
