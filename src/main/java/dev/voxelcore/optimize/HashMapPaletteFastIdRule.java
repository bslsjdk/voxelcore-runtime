package dev.voxelcore.optimize;

import dev.voxelcore.api.transform.ClassTransformRule;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Label;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

/**
 * Adds a verified one-entry id cache to {@code HashMapPalette#idFor}.
 *
 * <p>Sampling shows {@code HashMapPalette.idFor} is one of the hottest frames
 * during chunk generation. The method hashes the block state's identity, mixes
 * the hash and linearly probes a small table on every single block write.
 * Chunk generation writes long runs of the same block state, so remembering the
 * last id turns most of those lookups into one table read.</p>
 *
 * <p>Correctness: only the integer id is cached, and a hit is confirmed against
 * the live palette map with {@code values.byId(lastId) == value}. That makes
 * the cache immune to palette re-reads (which {@code clear()} the map), to
 * palette growth, and to torn reads of a second field from another thread. Any
 * doubt falls back to the original method, which stays the only thing that
 * mutates the palette.</p>
 */
public final class HashMapPaletteFastIdRule implements ClassTransformRule {
    public static final String TARGET = "net/minecraft/world/level/chunk/HashMapPalette";
    private static final String RULE_ID = "voxelcore.opt.hashmap-palette-last-id";
    private static final String ID_FOR = "idFor";
    private static final String ID_FOR_DESC =
            "(Ljava/lang/Object;Lnet/minecraft/world/level/chunk/PaletteResize;)I";
    private static final String ORIGINAL = "idFor$voxelcore";
    private static final String LAST_ID = "voxelcore$lastId";
    private static final String VALUES = "values";
    private static final String VALUES_DESC =
            "Lnet/minecraft/util/CrudeIncrementalIntIdentityHashBiMap;";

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
                super.visitField(Opcodes.ACC_PRIVATE, LAST_ID,
                        "I", null, null).visitEnd();

                MethodVisitor mv = super.visitMethod(
                        Opcodes.ACC_PUBLIC, ID_FOR, ID_FOR_DESC, null, null);
                mv.visitCode();
                // int id = this.voxelcore$lastId;
                mv.visitVarInsn(Opcodes.ALOAD, 0);
                mv.visitFieldInsn(Opcodes.GETFIELD, TARGET, LAST_ID, "I");
                mv.visitVarInsn(Opcodes.ISTORE, 3);
                // if (value != null && this.values.byId(id) == value) return id;
                Label miss = new Label();
                mv.visitVarInsn(Opcodes.ALOAD, 1);
                mv.visitJumpInsn(Opcodes.IFNULL, miss);
                mv.visitVarInsn(Opcodes.ALOAD, 0);
                mv.visitFieldInsn(Opcodes.GETFIELD, TARGET, VALUES, VALUES_DESC);
                mv.visitVarInsn(Opcodes.ILOAD, 3);
                mv.visitMethodInsn(Opcodes.INVOKEVIRTUAL,
                        "net/minecraft/util/CrudeIncrementalIntIdentityHashBiMap",
                        "byId", "(I)Ljava/lang/Object;", false);
                mv.visitVarInsn(Opcodes.ALOAD, 1);
                mv.visitJumpInsn(Opcodes.IF_ACMPNE, miss);
                mv.visitVarInsn(Opcodes.ILOAD, 3);
                mv.visitInsn(Opcodes.IRETURN);
                mv.visitLabel(miss);
                // Stack map frame object types are internal names, not descriptors.
                mv.visitFrame(Opcodes.F_FULL, 4, new Object[]{
                        TARGET,
                        "java/lang/Object",
                        "net/minecraft/world/level/chunk/PaletteResize",
                        Opcodes.INTEGER}, 0, null);
                mv.visitVarInsn(Opcodes.ALOAD, 0);
                mv.visitVarInsn(Opcodes.ALOAD, 1);
                mv.visitVarInsn(Opcodes.ALOAD, 2);
                mv.visitMethodInsn(Opcodes.INVOKESPECIAL, TARGET, ORIGINAL,
                        ID_FOR_DESC, false);
                mv.visitVarInsn(Opcodes.ISTORE, 3);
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
