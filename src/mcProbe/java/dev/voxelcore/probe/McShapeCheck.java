package dev.voxelcore.probe;

import dev.voxelcore.api.transform.ClassTransformRule;
import dev.voxelcore.transform.VanillaMainIntegrationRule;
import dev.voxelcore.transform.VanillaServerMainIntegrationRule;
import dev.voxelcore.optimize.HashMapPaletteFastIdRule;
import org.objectweb.asm.ClassReader;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Applies the entry point rules to the real Minecraft 26.3 client and server
 * jars and checks the results structurally.
 *
 * <p>The check confirms three things on the actual game build: the rule's
 * method shape still matches the game's {@code main}, the transformed class is
 * larger (a call was inserted), and the transformed constant pool now
 * references {@code GameEntry.onGameMainEnter()V}. Full JVM verification
 * needs every referenced library type, which is not available outside a game
 * launch.</p>
 *
 * <p>Usage: {@code McShapeCheck [clientJar [serverJar]]}. Missing jars are
 * resolved from the official Mojang version manifest and cached under
 * {@code build/mc-cache}.</p>
 */
public final class McShapeCheck {
    private static final String VERSION = MinecraftJars.VERSION;
    private static final String CLIENT_ENTRY = "net/minecraft/client/main/Main.class";
    private static final String SERVER_ENTRY = "net/minecraft/server/Main.class";

    private McShapeCheck() {
    }

    public static void main(String[] args) throws Exception {
        Path cache = Path.of("build/mc-cache").toAbsolutePath();
        Path clientJar = args.length > 0
                ? Path.of(args[0]).toAbsolutePath()
                : MinecraftJars.clientJar(cache);
        Path serverJar = args.length > 1
                ? Path.of(args[1]).toAbsolutePath()
                : MinecraftJars.serverJar(cache);

        checkClientJar(clientJar);
        checkServerJar(serverJar);
        checkPaletteRule(serverJar);
        System.out.println("VOXELCORE_MC_SHAPE_OK version=" + VERSION);
    }

    private static void checkClientJar(Path jar) throws Exception {
        byte[] original;
        try (ZipFile zip = new ZipFile(jar.toFile())) {
            ZipEntry entry = zip.getEntry(CLIENT_ENTRY);
            if (entry == null) {
                throw new IllegalStateException("client jar has no " + CLIENT_ENTRY);
            }
            original = zip.getInputStream(entry).readAllBytes();
        }
        checkEntry(jar, new VanillaMainIntegrationRule(), original, false);
    }

    private static void checkServerJar(Path jar) throws Exception {
        String innerJarPath = "META-INF/versions/" + VERSION + "/server-" + VERSION + ".jar";
        Path temp = Files.createTempFile("voxelcore-server", ".jar");
        try {
            try (ZipFile outer = new ZipFile(jar.toFile())) {
                ZipEntry innerJar = outer.getEntry(innerJarPath);
                if (innerJar == null) {
                    throw new IllegalStateException("server jar has no " + innerJarPath);
                }
                Files.write(temp, outer.getInputStream(innerJar).readAllBytes());
            }
            byte[] original;
            try (ZipFile inner = new ZipFile(temp.toFile())) {
                ZipEntry entry = inner.getEntry(SERVER_ENTRY);
                if (entry == null) {
                    throw new IllegalStateException("server jar has no " + SERVER_ENTRY);
                }
                original = inner.getInputStream(entry).readAllBytes();
            }
            checkEntry(jar, new VanillaServerMainIntegrationRule(), original, true);
        } finally {
            Files.deleteIfExists(temp);
        }
    }

    /**
     * Applies the palette fast-path rule to the real 26.3 HashMapPalette and
     * checks the result structurally: the original idFor body is renamed, the
     * cache fields exist, and ASM can re-parse the produced class file.
     */
    private static void checkPaletteRule(Path serverJar) throws Exception {
        String innerJarPath = "META-INF/versions/" + VERSION + "/server-" + VERSION + ".jar";
        String paletteEntry = "net/minecraft/world/level/chunk/HashMapPalette.class";
        byte[] original;
        Path temp = Files.createTempFile("voxelcore-palette", ".jar");
        try {
            try (ZipFile outer = new ZipFile(serverJar.toFile())) {
                Files.write(temp, outer.getInputStream(outer.getEntry(innerJarPath)).readAllBytes());
            }
            try (ZipFile inner = new ZipFile(temp.toFile())) {
                original = inner.getInputStream(inner.getEntry(paletteEntry)).readAllBytes();
            }
        } finally {
            Files.deleteIfExists(temp);
        }

        byte[] transformed = new HashMapPaletteFastIdRule().transform(original);
        if (transformed == null || transformed.length <= original.length) {
            throw new IllegalStateException(
                    "palette rule did not grow the class: sizes " + original.length
                            + " -> " + (transformed == null ? -1 : transformed.length));
        }
        String text = new String(transformed, StandardCharsets.ISO_8859_1);
        for (String required : new String[]{
                "idFor$voxelcore", "voxelcore$lastId", "values"}) {
            if (!text.contains(required)) {
                throw new IllegalStateException(
                        "transformed palette is missing " + required);
            }
        }
        // Re-parsing catches a malformed constant pool or method body before
        // the game ever loads the class. The same pass also rejects stack map
        // entries that are JVM descriptors ("Ljava/lang/Object;") instead of
        // internal names ("java/lang/Object"); the JVM only reports that as a
        // ClassFormatError at class load time, which is far too late.
        int[] frames = new int[1];
        new ClassReader(transformed).accept(
                new org.objectweb.asm.ClassVisitor(org.objectweb.asm.Opcodes.ASM9) {
                    @Override
                    public org.objectweb.asm.MethodVisitor visitMethod(
                            int access, String name, String descriptor,
                            String signature, String[] exceptions) {
                        return new org.objectweb.asm.MethodVisitor(
                                org.objectweb.asm.Opcodes.ASM9) {
                            @Override
                            public void visitFrame(int type, int numLocal,
                                    Object[] local, int numStack,
                                    Object[] stack) {
                                frames[0]++;
                                checkFrameTypes(local, numLocal, name);
                                checkFrameTypes(stack, numStack, name);
                            }
                        };
                    }
                }, 0);
        if (frames[0] == 0) {
            throw new IllegalStateException(
                    "transformed palette has no stack map frames; the JVM would reject it");
        }
        System.out.println("VOXELCORE_MC_SHAPE_PALETTE_OK rule="
                + new HashMapPaletteFastIdRule().id()
                + " bytes=" + original.length + " -> " + transformed.length);
    }

    private static void checkFrameTypes(Object[] entries, int count, String method) {
        if (entries == null) {
            return;
        }
        for (int i = 0; i < count; i++) {
            Object entry = entries[i];
            if (entry instanceof String name
                    && (name.indexOf(';') >= 0 || name.indexOf('.') >= 0
                            || name.startsWith("["))) {
                throw new IllegalStateException(
                        "stack map entry in " + method + " is not an internal "
                                + "class name: " + name);
            }
        }
    }

    private static void checkEntry(
            Path jar, ClassTransformRule rule, byte[] original, boolean server)
            throws Exception {
        if (hasCallbackReference(original)) {
            throw new IllegalStateException(
                    "unmodified entry already references the VoxelCore callback: " + rule.id());
        }

        byte[] transformed = rule.transform(original);
        if (transformed == null || transformed.length <= original.length) {
            throw new IllegalStateException(
                    "entry hook did not add the startup call for " + rule.id()
                            + "; sizes " + original.length + " -> "
                            + (transformed == null ? -1 : transformed.length));
        }
        if (!hasCallbackReference(transformed)) {
            throw new IllegalStateException(
                    "transformed entry has no reference to "
                            + "GameEntry.onGameMainEnter()V: " + rule.id());
        }

        System.out.println("VOXELCORE_MC_SHAPE_ENTRY_OK rule=" + rule.id()
                + " bytes=" + original.length + " -> " + transformed.length
                + " jar=" + jar.getFileName() + (server ? " (bundled server)" : ""));
    }

    /**
     * Checks the class file constant pool for a Methodref to
     * {@code dev/voxelcore/bootstrap/GameEntry.onGameMainEnter()V}.
     */
    private static boolean hasCallbackReference(byte[] classBytes) {
        int offset = 8;
        int poolCount = u2(classBytes, offset);
        offset += 2;

        String[] utf8 = new String[poolCount];
        int[] classNameIndex = new int[poolCount];
        int[] nameAndTypeName = new int[poolCount];
        int[] nameAndTypeType = new int[poolCount];
        int[] methodClass = new int[poolCount];
        int[] methodNameType = new int[poolCount];

        int index = 1;
        while (index < poolCount) {
            int tag = classBytes[offset] & 0xFF;
            offset++;
            switch (tag) {
                case 1 -> {
                    int length = u2(classBytes, offset);
                    offset += 2;
                    utf8[index] = new String(classBytes, offset, length,
                            StandardCharsets.UTF_8);
                    offset += length;
                }
                case 7 -> {
                    classNameIndex[index] = u2(classBytes, offset);
                    offset += 2;
                }
                case 8, 16, 19, 20 -> offset += 2;
                case 15 -> offset += 3;
                case 3, 4, 9, 11, 12, 17, 18 -> {
                    if (tag == 12) {
                        nameAndTypeName[index] = u2(classBytes, offset);
                        nameAndTypeType[index] = u2(classBytes, offset + 2);
                    }
                    offset += 4;
                }
                case 10 -> {
                    methodClass[index] = u2(classBytes, offset);
                    methodNameType[index] = u2(classBytes, offset + 2);
                    offset += 4;
                }
                case 5, 6 -> {
                    offset += 8;
                    index++;
                }
                default -> throw new IllegalStateException(
                        "unexpected constant pool tag " + tag);
            }
            index++;
        }

        for (int i = 1; i < poolCount; i++) {
            if (methodClass[i] == 0) {
                continue;
            }
            String owner = utf8[classNameIndex[methodClass[i]]];
            int nat = methodNameType[i];
            String name = utf8[nameAndTypeName[nat]];
            String descriptor = utf8[nameAndTypeType[nat]];
            if ("dev/voxelcore/bridge/GameEntry".equals(owner)
                    && "onGameMainEnter".equals(name)
                    && "()V".equals(descriptor)) {
                return true;
            }
        }
        return false;
    }

    private static int u2(byte[] data, int offset) {
        return ((data[offset] & 0xFF) << 8) | (data[offset + 1] & 0xFF);
    }
}
