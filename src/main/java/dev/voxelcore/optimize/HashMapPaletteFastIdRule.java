package dev.voxelcore.optimize;

import dev.voxelcore.api.transform.ClassTransformRule;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Label;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

/**
 * Adds a one-entry identity cache to {@code HashMapPalette#idFor}.
 *
 * <p>Sampling shows {@code HashMapPalette.idFor} is the single hottest frame
 * during chunk generation (~10% of all execution samples). The method hashes
 * the block state's identity, mixes the hash and linearly probes a small
 * table on every single block write. Chunk generation writes long runs of the
 * same block state, so a last-value cache turns most of those lookups into one
 * reference comparison.</p>
 *
 * <p>The original method is renamed to a private {@code idFor$voxelcore} and a
 * new public {@code idFor} overrides the {@code Palette} interface method. The
 * new body is generated from scratch with its own stack map frame, so no frame
 * recomputation (and therefore no game class hierarchy lookup) is needed.</p>
 *
 * <p>Correctness: the cache is a pure memo of the original method's last
 * result, keyed by object identity. The original method is still the only
 * thing that touches the palette, and every cache miss delegates to it.</p>
 */
public final class HashMapPaletteFastIdRule implements ClassTransformRule {
    public static final String TARGET = "net/minecraft/world/level/chunk/HashMapPalette";
    private static final String RULE_ID = "voxelcore.opt.hashmap-palette-last-id";
    private static final String ID_FOR = "idFor";
    private static final String ID_FOR_DESC =
            "(Ljava/lang/Object;Lnet/minecraft/world/level/chunk/PaletteResize;)I";
    private static final String ORIGINAL = "idFor$voxelcore";
    private static final String LAST_KEY = "voxelcore$lastKey";
    private static final String LAST_ID = "voxelcore$lastId";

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
        int[] found = new int[1];

        ClassVisitor visitor = new ClassVisitor(Opcodes.ASM9, writer) {
            @Override
            public MethodVisitor visitMethod(
                    int access,
                    String name,
                    String descriptor,
                    String signature,
                    String[] exceptions) {
                if (ID_FOR.equals(name) && ID_FOR_DESC.equals(descriptor)) {
                    found[0]++;
                    int renamed = (access
                            & ~(Opcodes.ACC_PUBLIC | Opcodes.ACC_PROTECTED))
                            | Opcodes.ACC_PRIVATE;
                    return super.visitMethod(
                            renamed, ORIGINAL, descriptor, signature, exceptions);
                }
                return super.visitMethod(
                        access, name, descriptor, signature, exceptions);
            }

            @Override
            public void visitEnd() {
                super.visitField(Opcodes.ACC_PRIVATE, LAST_KEY,
                        "Ljava/lang/Object;", null, null).visitEnd();
                super.visitField(Opcodes.ACC_PRIVATE, LAST_ID,
                        "I", null, null).visitEnd();

                MethodVisitor mv = super.visitMethod(
                        Opcodes.ACC_PUBLIC, ID_FOR, ID_FOR_DESC, null, null);
                mv.visitCode();
                mv.visitVarInsn(Opcodes.ALOAD, 0);
                mv.visitVarInsn(Opcodes.ALOAD, 1);
                // this.lastKey must be read from the receiver, so reload this
                // before the getfield (stack: this, arg, this -> this, arg, lastKey).
                mv.visitVarInsn(Opcodes.ALOAD, 0);
                mv.visitFieldInsn(Opcodes.GETFIELD, TARGET, LAST_KEY,
                        "Ljava/lang/Object;");
                Label miss = new Label();
                mv.visitJumpInsn(Opcodes.IF_ACMPNE, miss);
                mv.visitVarInsn(Opcodes.ALOAD, 0);
                mv.visitFieldInsn(Opcodes.GETFIELD, TARGET, LAST_ID, "I");
                mv.visitInsn(Opcodes.IRETURN);
                mv.visitLabel(miss);
                mv.visitFrame(Opcodes.F_SAME, 0, null, 0, null);
                mv.visitVarInsn(Opcodes.ALOAD, 0);
                mv.visitVarInsn(Opcodes.ALOAD, 1);
                mv.visitVarInsn(Opcodes.ALOAD, 2);
                mv.visitMethodInsn(Opcodes.INVOKESPECIAL, TARGET, ORIGINAL,
                        ID_FOR_DESC, false);
                mv.visitVarInsn(Opcodes.ISTORE, 3);
                mv.visitVarInsn(Opcodes.ALOAD, 0);
                mv.visitVarInsn(Opcodes.ALOAD, 1);
                mv.visitFieldInsn(Opcodes.PUTFIELD, TARGET, LAST_KEY,
                        "Ljava/lang/Object;");
                mv.visitVarInsn(Opcodes.ALOAD, 0);
                mv.visitVarInsn(Opcodes.ILOAD, 3);
                mv.visitFieldInsn(Opcodes.PUTFIELD, TARGET, LAST_ID, "I");
                mv.visitVarInsn(Opcodes.ILOAD, 3);
                mv.visitInsn(Opcodes.IRETURN);
                mv.visitMaxs(3, 4);
                mv.visitEnd();
                super.visitEnd();
            }
        };

        reader.accept(visitor, 0);
        if (found[0] != 1) {
            throw new IllegalStateException(
                    "unsupported " + TARGET + " idFor shape: expected one "
                            + ID_FOR_DESC + " method, found " + found[0]);
        }
        return writer.toByteArray();
    }
}
