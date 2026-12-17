package dev.voxelcore.probe;

import dev.voxelcore.api.transform.ClassTransformRule;
import dev.voxelcore.transform.CachingHierarchyResolver;
import dev.voxelcore.transform.LenientHierarchyResolver;
import dev.voxelcore.transform.VanillaMainIntegrationRule;
import dev.voxelcore.transform.VanillaServerMainIntegrationRule;

import java.io.InputStream;
import java.lang.classfile.ClassHierarchyResolver;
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
 * references {@code VoxelCoreAgent.onGameMainEnter()V}. Full JVM verification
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
        checkEntry(jar, new VanillaMainIntegrationRule(lenientJarResolver(jar)),
                original, false);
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
            ClassTransformRule rule = new VanillaServerMainIntegrationRule(
                    "voxelcore.vanilla.server-main",
                    VanillaServerMainIntegrationRule.TARGET,
                    lenientJarResolver(temp));
            checkEntry(jar, rule, original, true);
        } finally {
            Files.deleteIfExists(temp);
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
                            + "VoxelCoreAgent.onGameMainEnter()V: " + rule.id());
        }

        System.out.println("VOXELCORE_MC_SHAPE_ENTRY_OK rule=" + rule.id()
                + " bytes=" + original.length + " -> " + transformed.length
                + " jar=" + jar.getFileName() + (server ? " (bundled server)" : ""));
    }

    private static ClassHierarchyResolver lenientJarResolver(Path jar) throws Exception {
        ZipFile zip = new ZipFile(jar.toFile());
        ClassHierarchyResolver base = new CachingHierarchyResolver(desc -> {
            String name = desc.descriptorString();
            if (name.startsWith("L") && name.endsWith(";")) {
                name = name.substring(1, name.length() - 1);
            }
            ZipEntry entry = zip.getEntry(name + ".class");
            if (entry == null) {
                return null;
            }
            try (InputStream stream = zip.getInputStream(entry)) {
                return stream.readAllBytes();
            } catch (Exception failure) {
                throw new IllegalStateException(
                        "cannot read class file for " + name, failure);
            }
        }, ClassHierarchyResolver.defaultResolver());
        return new LenientHierarchyResolver(base).cached();
    }

    /**
     * Checks the class file constant pool for a Methodref to
     * {@code dev/voxelcore/bootstrap/VoxelCoreAgent.onGameMainEnter()V}.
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
            if ("dev/voxelcore/bootstrap/VoxelCoreAgent".equals(owner)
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
